package com.rajozost.anticheat.core.check.criticals;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CriticalsA, B and D for 1.9+ clients through ViaVersion: the release's send rule ({@code LocalPlayer.sendPosition}:
 * a position past the release's move threshold or every 20 ticks, a status-only packet when onGround changes, nothing
 * in an idle tick unless the translator ends every tick), with and without the translator's idle packets.
 */
class ModernCriticalsTest {

    private static final long MS = 1_000_000L;
    private static final long TICK = 50 * MS;
    private static final int TARGET = 7;
    /** 1.9, 1.12.2 and 1.18.1 (threshold 0.03); 1.18.2, 1.20.4, 1.21 and 1.21.4 (0.0002). */
    private static final int[] SKIPPING = {Protocols.V1_9, 340, 757, Protocols.V1_18_2, 765, Protocols.V1_21, 769};

    private static PlayerContext client(int protocol, boolean tickEnd, CriticalsChecks checks) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
        ctx.clientVersion(0L, protocol);
        if (tickEnd) {
            ctx.clientTickEnd(0L);
        }
        ctx.addListeners(checks);
        return ctx;
    }

    private static CriticalsChecks checks() {
        return new CriticalsChecks(CheckConfig::defaults, v -> { });
    }

    // ---- A and B -------------------------------------------------------------------------------------------------

    /** Packet criticals: extra positions in one burst right before the attack, then the tick's own packet. */
    private static CriticalsChecks packetCriticals(int protocol, double... offsets) {
        CriticalsChecks checks = checks();
        PlayerContext ctx = client(protocol, false, checks);
        long t = 0;
        double x = 0;
        for (int round = 0; round < 6; round++) {
            for (int i = 0; i < 12; i++) {
                t += TICK;
                x += 0.2D;
                ctx.clientFlying(t, true, x, 64, 0, false, 0, 0, true);
            }
            for (double offset : offsets) {
                t += MS / 1000;
                ctx.clientFlying(t, true, x, 64 + offset, 0, false, 0, 0, false);
            }
            ctx.clientAttack(t, TARGET);
            ctx.clientSwing(t);
            t += TICK;
            x += 0.2D;
            ctx.clientFlying(t, true, x, 64, 0, false, 0, 0, true);
        }
        return checks;
    }

    @Test
    void packetCriticalsFailOnEveryRelease() {
        for (int protocol : SKIPPING) {
            String name = Protocols.name(protocol);
            CriticalsChecks ncp = packetCriticals(protocol, 0.11D, 0.1100013579D, 0.0000013579D);
            assertEquals(6, ncp.failures(CheckType.CRITICALS_A), name + " NCP offsets");
            assertTrue(ncp.violations(CheckType.CRITICALS_A) > 0, name);
            CriticalsChecks hop = packetCriticals(protocol, 0.0625D, 0.0D);
            assertEquals(6, hop.failures(CheckType.CRITICALS_B), name + " 0.0625, 0");
            assertEquals(0, hop.failures(CheckType.CRITICALS_A), name + " 0.0625, 0");
        }
    }

    @Test
    void stepsBetweenTheThresholdsFailOnlyUpTo1181() {
        for (int protocol : SKIPPING) {
            CriticalsChecks c = packetCriticals(protocol, 0.01D, 0.02D, 0.03D);
            int expected = protocol >= Protocols.V1_18_2 ? 0 : 6;
            assertEquals(expected, c.failures(CheckType.CRITICALS_A), Protocols.name(protocol));
        }
    }

    /**
     * Standing still without turning, hitting now and then: the client sends nothing (or the translator's idle
     * packets) until its 20-tick reminder repeats the position. The ticks it ran without a packet count.
     */
    @Test
    void reminderAfterIdleTicksPasses() {
        for (int protocol : SKIPPING) {
            for (boolean fillers : new boolean[]{false, true}) {
                CriticalsChecks checks = checks();
                PlayerContext ctx = client(protocol, false, checks);
                Random random = new Random(protocol);
                long t = 0;
                int reminder = 0;
                for (int i = 0; i < 400; i++) {
                    t += TICK;
                    long jitter = random.nextInt(30) * MS;
                    if (i % 7 == 3) {
                        ctx.clientAttack(t + jitter - MS, TARGET);
                        ctx.clientSwing(t + jitter - MS);
                    }
                    if (i == 0 || ++reminder >= 20) {
                        reminder = 0;
                        ctx.clientFlying(t + jitter, true, 0.5D, 64, 0.5D, true, 10, 5, true);
                    } else if (fillers) {
                        ctx.clientFlying(t + jitter, false, 0, 0, 0, false, 0, 0, true);
                    }
                }
                String name = Protocols.name(protocol) + (fillers ? " with idle packets" : "");
                assertEquals(0, checks.failures(CheckType.CRITICALS_A), name);
                assertEquals(0, checks.unattached(CheckType.CRITICALS_A), name);
            }
        }
    }

    /** Steps of a client that stands still, a packet every 300 ms: its skipped ticks do not hide them. */
    @Test
    void stepAfterIdleTicksStillFails() {
        CriticalsChecks checks = checks();
        PlayerContext ctx = client(765, false, checks);
        long t = TICK;
        ctx.clientFlying(t, true, 0.5D, 64, 0.5D, true, 10, 5, true);
        for (int round = 0; round < 8; round++) {
            t += 250 * MS;
            ctx.serverTransaction(t, 0, (short) (-1 - round), false);
            t += TICK;
            ctx.clientTransaction(t, 0, (short) (-1 - round), false);
            ctx.clientFlying(t, true, 0.5D, 64.00001D, 0.5D, false, 0, 0, false);
            ctx.clientAttack(t, TARGET);
            ctx.clientSwing(t);
            t += TICK;
            ctx.clientFlying(t, true, 0.5D, 64, 0.5D, false, 0, 0, true);
        }
        assertEquals(8, checks.failures(CheckType.CRITICALS_A));
    }

    // ---- D -------------------------------------------------------------------------------------------------------

    @Test
    void lagCriticalsFailD() {
        for (int protocol : SKIPPING) {
            for (boolean fillers : new boolean[]{false, true}) {
                for (long delay : new long[]{100, 200, 300}) {
                    CriticalsChecks c = fight(protocol, false, fillers, delay, 1.0D, false, 0.0D, 1);
                    assertTrue(c.violations(CheckType.CRITICALS_D) > 0, Protocols.name(protocol) + " held " + delay
                            + (fillers ? " with idle packets" : ""));
                }
            }
        }
        for (long delay : new long[]{100, 200, 300}) {
            CriticalsChecks c = fight(769, true, false, delay, 1.0D, false, 0.0D, 1);
            assertTrue(c.violations(CheckType.CRITICALS_D) > 0, "1.21.4 tick end, held " + delay);
        }
    }

    /** Half the falls held, from 200 ms on with the answers too. */
    @Test
    void lagCriticalsOnHalfTheFallsFailD() {
        for (int protocol : SKIPPING) {
            for (long delay : new long[]{50, 200}) {
                int confirmed = 0;
                for (int seed = 0; seed < 20; seed++) {
                    confirmed += fight(protocol, false, true, delay, 0.5D, delay > 100, 0.0D, seed)
                            .violations(CheckType.CRITICALS_D) > 0 ? 1 : 0;
                }
                assertTrue(confirmed >= 16, Protocols.name(protocol) + " held " + delay + ": " + confirmed + " of 20");
            }
        }
    }

    /** A line that loses one packet in twenty splits ticks on the ground and on the way up as in the fall. */
    @Test
    void packetLossPassesD() {
        for (int protocol : SKIPPING) {
            for (int seed = 0; seed < 20; seed++) {
                CriticalsChecks c = fight(protocol, false, true, 0, 0.0D, false, 0.05D, seed);
                assertEquals(0, c.violations(CheckType.CRITICALS_D), Protocols.name(protocol) + " seed " + seed);
            }
        }
    }

    @Test
    void legitFightsPassD() {
        for (int protocol : SKIPPING) {
            for (boolean fillers : new boolean[]{false, true}) {
                for (int seed = 0; seed < 10; seed++) {
                    CriticalsChecks c = fight(protocol, false, fillers, 0, 0.0D, false, seed < 5 ? 0.0D : 0.03D,
                            seed);
                    String name = Protocols.name(protocol) + " seed " + seed + (fillers ? " with idle packets" : "");
                    assertEquals(0, c.failures(CheckType.CRITICALS_D), name);
                    assertEquals(0, c.failures(CheckType.CRITICALS_A), name);
                    assertEquals(0, c.failures(CheckType.CRITICALS_B), name);
                    assertEquals(0, c.failures(CheckType.CRITICALS_C), name);
                }
            }
        }
        for (int seed = 0; seed < 10; seed++) {
            CriticalsChecks c = fight(769, true, false, 0, 0.0D, false, seed < 5 ? 0.0D : 0.03D, seed);
            assertEquals(0, c.failures(CheckType.CRITICALS_D), "1.21.4 tick end seed " + seed);
            assertEquals(0, c.failures(CheckType.CRITICALS_A), "1.21.4 tick end seed " + seed);
        }
    }

    /**
     * A jump-and-hit fight of a 1.9+ client on a 20 ms connection (as {@code CriticalsChecksTest.lagFight}), half the
     * jumps straight up without moving, ground spells standing still. Frames every 10 ms answer the transactions, then
     * run the due ticks; a tick sends what its release sends (nothing when idle unless {@code tickEnd}: then the
     * translator's status-only packet). With {@code fillers} the translator sends a status-only packet whenever no
     * flying packet arrived for 50 ms (its idle task). {@code holdMs > 0}: a {@code share} of the falls holds the
     * flying packets after its first one (with {@code holdAll} the answers too) that long while attacks go through.
     * {@code loss}: chance per packet that it is lost: TCP holds it and what follows until it is resent 60-260 ms
     * later, so an attack can arrive that much before its tick's flying packet.
     */
    private static CriticalsChecks fight(int protocol, boolean tickEnd, boolean fillers, long holdMs, double share,
                                         boolean holdAll, double loss, long seed) {
        Random random = new Random(seed);
        double thresholdSq = Protocols.movementThresholdSquared(protocol);
        // {arrival, kind, a, b, c}: 0 tx sent, 1 answer, 2 position, 3 attack, 4 status-only, 5 no position (look)
        List<long[]> events = new ArrayList<>();
        long end = 60_000L;
        List<long[]> downlink = new ArrayList<>();
        short id = -1;
        for (long t = 5; t < end; t += 50) {
            events.add(new long[]{t * MS, 0, id, 0, 0});
            downlink.add(new long[]{(t + 10) * MS, id});
            id = (short) (id == Short.MIN_VALUE + 1 ? -1 : id - 1);
        }
        List<long[]> held = new ArrayList<>();
        long holdUntil = -1;
        long stallUntil = -1;
        int next = 0;
        long nextTick = 0;
        double x = 0;
        double y = 64;
        double motion = 0;
        double speed = 0.25D;
        boolean walking = true;
        boolean onGround = true;
        int groundTicks = 0;
        boolean heldThisJump = false;
        boolean falling = false;
        double sentX = 0;
        double sentY = 64;
        boolean sentGround = true;
        int reminder = 0;
        for (long t = 0; t < end - 1000; t += 10) {
            long uplink = Math.max(t, stallUntil) + 10;
            if (holdUntil >= 0 && t >= holdUntil) {
                for (long[] e : held) {
                    e[0] = uplink * MS + e[0];
                    events.add(e);
                }
                held.clear();
                holdUntil = -1;
            }
            boolean holding = holdUntil >= 0;
            while (next < downlink.size() && downlink.get(next)[0] <= t * MS) {
                if (random.nextDouble() < loss) {
                    stallUntil = Math.max(t, stallUntil) + 60 + random.nextInt(200);
                    uplink = stallUntil + 10;
                }
                if (holding && holdAll) {
                    held.add(new long[]{100_000L, 1, downlink.get(next)[1], 0, 0});
                } else {
                    events.add(new long[]{uplink * MS, 1, downlink.get(next)[1], 0, 0});
                }
                next++;
            }
            while (nextTick <= t) {
                nextTick += 50;
                if (onGround) {
                    groundTicks++;
                    if (groundTicks >= 4 + random.nextInt(8)) {
                        motion = 0.42D;
                        groundTicks = 0;
                        heldThisJump = false;
                        walking = random.nextBoolean();
                    } else if (groundTicks == 1) {
                        walking = random.nextBoolean();
                    }
                }
                speed = speed * (onGround ? 0.546D : 0.91D) + (walking ? onGround ? 0.127D : 0.026D : 0.0D);
                if (speed < 0.003D) {
                    speed = 0.0D;
                }
                x += speed;
                if (motion != 0 || !onGround) {
                    y += motion;
                    motion = (motion - 0.08D) * 0.98D;
                    onGround = y <= 64;
                    if (onGround) {
                        y = 64;
                        motion = 0;
                    }
                }
                if (holdMs > 0 && !onGround && falling && !heldThisJump) {
                    heldThisJump = true;
                    if (random.nextDouble() < share) {
                        holdUntil = t + holdMs;
                        holding = true;
                    }
                }
                if (random.nextInt(3) == 0) {
                    if (random.nextDouble() < loss) {
                        stallUntil = Math.max(t, stallUntil) + 60 + random.nextInt(200);
                        uplink = stallUntil + 10;
                    }
                    events.add(new long[]{uplink * MS, 3, 0, 0, 0});
                }
                double dx = x - sentX;
                double dy = y - sentY;
                long[] packet = null;
                reminder++;
                if (dx * dx + dy * dy > thresholdSq || reminder >= 20) {
                    packet = new long[]{0, 2, Double.doubleToLongBits(x), Double.doubleToLongBits(y), onGround ? 1 : 0};
                    sentX = x;
                    sentY = y;
                    reminder = 0;
                } else if (onGround != sentGround || tickEnd) {
                    packet = new long[]{0, 4, 0, 0, onGround ? 1 : 0};
                }
                sentGround = onGround;
                // The server gives a critical once a packet went down, so the hold starts after the first one.
                falling = !onGround && packet != null && dy < 0;
                if (packet == null) {
                    continue;
                }
                if (random.nextDouble() < loss) {
                    stallUntil = Math.max(t, stallUntil) + 60 + random.nextInt(200);
                    uplink = stallUntil + 10;
                }
                packet[0] = 100_000L;
                if (holding) {
                    held.add(packet);
                } else {
                    packet[0] += uplink * MS;
                    events.add(packet);
                }
            }
        }
        // Stable sort: packets of one arrival time keep the order they were sent in.
        events.sort((a, b) -> Long.compare(a[0], b[0]));
        if (fillers) {
            List<long[]> withIdle = new ArrayList<>();
            long lastFlying = 0;
            long task = 25 * MS;
            boolean ground = true;
            for (long[] e : events) {
                while (task < e[0]) {
                    if (task - lastFlying > TICK) {
                        withIdle.add(new long[]{task, 4, 0, 0, ground ? 1 : 0});
                        lastFlying = task;
                    }
                    task += TICK;
                }
                if (e[1] == 2 || e[1] == 4) {
                    lastFlying = e[0];
                    ground = e[4] != 0;
                }
                withIdle.add(e);
            }
            events = withIdle;
        }
        CriticalsChecks checks = checks();
        PlayerContext ctx = client(protocol, tickEnd, checks);
        for (long[] e : events) {
            if (e[1] == 0) {
                ctx.serverTransaction(e[0], 0, (short) e[2], false);
            } else if (e[1] == 1) {
                ctx.clientTransaction(e[0], 0, (short) e[2], false);
            } else if (e[1] == 3) {
                // 1.9+: the attack, then its swing.
                ctx.clientAttack(e[0], TARGET);
                ctx.clientSwing(e[0]);
            } else if (e[1] == 2) {
                ctx.clientFlying(e[0], true, Double.longBitsToDouble(e[2]), Double.longBitsToDouble(e[3]), 0, false,
                        0, 0, e[4] != 0);
            } else {
                ctx.clientFlying(e[0], false, 0, 0, 0, false, 0, 0, e[4] != 0);
            }
        }
        return checks;
    }
}
