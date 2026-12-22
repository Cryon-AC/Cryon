package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.lag.FlushChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.ViaSettings;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The status-only packet that changes nothing, of a client that skips idle ticks ({@code PlayerContext.idlePacket}):
 * ViaVersion's on a proxy, or one the client wrote itself. TimerA judges when it comes
 * ({@code PlayerContext.IdlePacketListener}); every other verdict of Timer, Blink, TickBase and the packet checks is the
 * same with and without them, wherever they lie. From any other client the same packet is a tick.
 */
class IdlePacketTest {

    private static final double MS = 1_000_000D;
    private static final int A = 7;
    private static final int B = 8;

    private final List<String> raised = new ArrayList<>();
    private int ticks;

    private PlayerContext connect(int protocol) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        raised.clear();
        ticks = 0;
        ViolationSink sink = v -> raised.add(v.check + " " + v.confirmed + " " + v.detail);
        ctx.clientVersion(at(0), protocol);
        ctx.addTickListener((player, nanos) -> ticks++);
        for (Object check : new Object[]{new TimerChecks(CheckConfig::defaults, sink),
                new LagChecks(CheckConfig::defaults, sink), new FlushChecks(CheckConfig::defaults, sink),
                new TickBaseChecks(CheckConfig::defaults, sink),
                new KillAuraChecks(CheckConfig::defaults, sink),
                new BadPacketsChecks(CheckConfig::defaults, sink),
                new PacketOrderChecks(CheckConfig::defaults, sink),
                new FastPlaceChecks(CheckConfig::defaults, sink)}) {
            ctx.addListeners(check);
        }
        return ctx;
    }

    private static long at(double ms) {
        return (long) ((ms + 1000D) * MS);
    }

    private enum Cheat {
        /** Every tick after 30 ms. */
        TIMER("TIMER_A"),
        /** Every tick after 80 ms, falling. */
        SLOW_TIMER("TIMER_B"),
        /** Holds everything it sends for 1.5 s, every 4 s. */
        BLINK("BLINK_"),
        /** Stands still for 8 ticks every 3 s, then runs them at once and attacks. */
        TICK_BASE("TIMER_A"),
        /** Two players in one tick, a slot change between two clicks. */
        AURA("KILLAURA_B");

        /** A check that fails it. */
        private final String check;

        Cheat(String check) {
            this.check = check;
        }
    }

    /**
     * Two minutes of a client that runs and jumps with {@code cheat}. With {@code idle} it also writes idle packets of
     * its own: one before each packet, one after it and one every 10 ms while it sends nothing.
     */
    private List<String> play(int protocol, Cheat cheat, boolean idle) {
        PlayerContext ctx = connect(protocol);
        ctx.serverJoinGame(at(0), 1);
        ctx.serverSpawnPlayer(at(0), A, 64, 64 * 32, 0);
        ctx.serverSpawnPlayer(at(0), B, 64, 64 * 32, 32);
        double y = cheat == Cheat.SLOW_TIMER ? 20_000D : 64D;
        ctx.serverPlayerPosLook(at(0), 0, y, 0, -90F, 0F, 0);
        ctx.clientFlying(at(1), true, 0, y, 0, true, -90F, 0F, false);
        Random r = new Random(5);
        short transaction = -1;
        short answered = -1;
        double server = 10D;
        double sent = 10D;
        double heldUntil = 0D;
        double x = 0D;
        double up = 0D;
        for (int tick = 1; tick < 2400; tick++) {
            double step = cheat == Cheat.TIMER && tick > 200 ? 30D : cheat == Cheat.SLOW_TIMER && tick > 200 ? 80D : 50D;
            if (cheat == Cheat.TICK_BASE && tick > 200) {
                step = tick % 60 < 8 ? 50D * 8D * (tick % 60 == 0 ? 1D : 0D) + 0.5D : step;
            }
            double time = sent + step;
            if (cheat == Cheat.BLINK && tick > 200 && tick % 80 == 0) {
                heldUntil = time + 1500D;
            }
            sent = time;
            // What is held arrives together, a hundredth of a millisecond apart.
            double arrives = Math.max(time, heldUntil) + tick * 0.0001D;
            for (; server < arrives; server += 50D) {
                ctx.serverTransaction(at(server), 0, transaction--, false);
            }
            if (idle) {
                for (double t = sent - step + 10D; t < arrives; t += 10D) {
                    idle(ctx, Math.max(t, time - step + 5D));
                }
            }
            while (answered > transaction + 1 && (cheat != Cheat.BLINK || arrives == time + tick * 0.0001D
                    || answered > transaction + 30)) {
                ctx.clientTransaction(at(arrives), 0, answered--, true);
                idleBetween(ctx, arrives, idle);
            }
            boolean ground = y == 64D && up == 0D;
            if (ground && tick % 13 == 0) {
                up = 0.42D;
                ground = false;
            }
            if (cheat == Cheat.AURA && tick % 7 == 0) {
                for (int target : new int[]{A, B}) {
                    ctx.clientAttack(at(arrives), target);
                    ctx.clientSwing(at(arrives));
                    idleBetween(ctx, arrives, idle);
                    ctx.clientHeldItemChange(at(arrives), (tick + target) % 9);
                    idleBetween(ctx, arrives, idle);
                }
            } else if (cheat == Cheat.TICK_BASE && tick % 60 == 7) {
                ctx.clientAttack(at(arrives), A);
                ctx.clientSwing(at(arrives));
            }
            if (!ground) {
                y += up;
                up = (up - 0.08D) * 0.98F;
                if (y <= 64D) {
                    y = 64D;
                    up = 0D;
                }
            }
            x += 0.26D + 0.02D * r.nextDouble();
            ctx.clientFlying(at(arrives), true, x, y, 0D, tick % 3 == 0, -90F + tick % 5, 0F, y == 64D);
            idleBetween(ctx, arrives, idle);
        }
        return new ArrayList<>(raised);
    }

    private static void idleBetween(PlayerContext ctx, double time, boolean idle) {
        if (idle) {
            idle(ctx, time);
        }
    }

    private static void idle(PlayerContext ctx, double time) {
        ctx.clientFlying(at(time), false, 0, 0, 0, false, 0F, 0F, ctx.self().onGround());
    }

    private static long timerA(List<String> raised) {
        return raised.stream().filter(v -> v.startsWith("TIMER_A true")).count();
    }

    private static List<String> others(List<String> raised) {
        List<String> others = new ArrayList<>(raised);
        others.removeIf(v -> v.startsWith("TIMER_A"));
        return others;
    }

    @Test
    void writingThemGivesACheatNothing() {
        for (int protocol : new int[]{Protocols.V1_9, Protocols.V1_12, Protocols.V1_16_2, Protocols.V1_21}) {
            for (Cheat cheat : Cheat.values()) {
                List<String> without = play(protocol, cheat, false);
                int own = ticks;
                List<String> with = play(protocol, cheat, true);
                assertEquals(own, ticks);
                // TimerA fails the packets themselves: ViaVersion writes none where the client just sent a packet.
                assertEquals(others(without), others(with), protocol + " " + cheat);
                assertTrue(timerA(with) > timerA(without), protocol + " " + cheat);
                assertTrue(without.stream().anyMatch(v -> v.startsWith(cheat.check)), protocol + " " + cheat + " is not"
                        + " judged at all: " + without);
            }
        }
    }

    /** A 1.8.9 client sends one in every tick in which it stands still. */
    @Test
    void fromA189ClientItIsATick() {
        assertEquals(1, ticksOf(Protocols.V1_8, false, -1));
    }

    /** ViaVersion ends every tick of a 1.21.2+ client with one if the tick sent nothing else. */
    @Test
    void afterATickEndItIsATick() {
        assertEquals(1, ticksOf(Protocols.V1_21_11, true, -1));
    }

    /** Without the tick end: a 1.21.2+ client that touches a wall, where ViaVersion's idle packet never comes. */
    @Test
    void ofA1212ClientItIsATickWhereNoneCanBeViaVersions() {
        assertEquals(1, ticksOf(Protocols.V1_21_2, false, ViaSettings.SIMULATE_PT | ViaSettings.NMS_PLAYER_TICKING));
        assertEquals(1, ticksOf(Protocols.V1_21_2, false, 0));
        assertEquals(0, ticksOf(Protocols.V1_21_2, false, ViaSettings.SIMULATE_PT));
        assertEquals(0, ticksOf(Protocols.V1_21_2, false, -1), "ViaVersion on a proxy: not known");
    }

    @Test
    void from19To1211ItIsNoTick() {
        assertEquals(0, ticksOf(Protocols.V1_9, false, -1));
        assertEquals(0, ticksOf(Protocols.V1_21, false, ViaSettings.SIMULATE_PT | ViaSettings.NMS_PLAYER_TICKING));
    }

    /** A new ground state is the client's own packet in every release. */
    @Test
    void withANewGroundItIsATick() {
        PlayerContext ctx = stand(Protocols.V1_12, false, -1);
        ctx.clientFlying(at(100), false, 0, 0, 0, false, 0F, 0F, false);
        assertEquals(1, ticks);
    }

    private PlayerContext stand(int protocol, boolean tickEnd, int settings) {
        PlayerContext ctx = connect(protocol);
        if (tickEnd) {
            ctx.clientTickEnd(at(0));
        }
        if (settings >= 0) {
            ctx.clientViaSettings(at(0), settings);
        }
        ctx.serverJoinGame(at(0), 1);
        ctx.clientFlying(at(1), true, 0.5, 64, 0.5, true, 0F, 0F, true);
        ticks = 0;
        return ctx;
    }

    private int ticksOf(int protocol, boolean tickEnd, int settings) {
        PlayerContext ctx = stand(protocol, tickEnd, settings);
        ctx.clientFlying(at(51), false, 0, 0, 0, false, 0F, 0F, true);
        return ticks;
    }
}
