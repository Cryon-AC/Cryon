package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a 1.21.2+ client's own tick ends prove (docs/checks/packetorder.md): one movement packet a tick, nothing behind it,
 * and the key packet between the clicks and the movement. Every release from 1.21.2 to 26.4.
 */
class TickEndOrderTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 7;
    private static final int[] RELEASES = {768, 769, 770, 771, 772, 773, 774, 775, 776, 777, 778, 779};

    /** One client and its server, no delay between them; a tick is {@link #clicks}, {@link #keys}, {@link #move}, {@link #end}. */
    private static final class Client {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final ViolationSink sink = raised::add;
        final PacketOrderChecks order = new PacketOrderChecks(CheckConfig::defaults, sink);
        final BadPacketsChecks bad = new BadPacketsChecks(CheckConfig::defaults, sink);
        final KillAuraChecks aura = new KillAuraChecks(CheckConfig::defaults, sink);
        final int protocol;
        final boolean ends;
        long t = 10 * MS;
        short tx = -1;
        double x = 0.5D;
        float yaw = 30.0F;
        int held;
        boolean sneaks;

        Client(int protocol, boolean ends) {
            this.protocol = protocol;
            this.ends = ends;
            ctx.addListeners(order);
            ctx.addListeners(bad);
            ctx.addListeners(aura);
            ctx.clientVersion(0, protocol);
            ctx.clientTickEnd(0);
            ctx.clientInput(0, InputKeys.STATE);
            ctx.serverJoinGame(0, 1);
            ctx.serverSpawnPlayer(0, TARGET, 80, 64 * 32, 16);
            for (int i = 0; i < 20; i++) {
                server();
                move();
                end();
            }
        }

        /** The server's tick, answered in the client's next frame. */
        void server() {
            ctx.serverTransaction(t, 0, tx, false);
            ctx.clientTransaction(t, 0, tx--, true);
        }

        void attack() {
            ctx.clientAttack(t, TARGET);
            ctx.clientSwing(t);
        }

        void place() {
            ctx.clientBlockPlace(t, 1);
            ctx.placeTarget(t, 0, 63, 0, 8, 16, 8);
            ctx.clientSwing(t);
        }

        void keys(int keys) {
            if (keys != held) {
                held = keys;
                ctx.clientInput(t, keys);
            }
            boolean shift = (keys & InputKeys.SHIFT) != 0;
            if (shift != sneaks) {
                sneaks = shift; // up to 1.21.5 the client's own action, from 1.21.6 ViaVersion's
                sneak(shift);
            }
        }

        void sneak(boolean start) {
            ctx.clientEntityAction(t, start ? ConnectionEvents.ACTION_START_SNEAKING
                    : ConnectionEvents.ACTION_STOP_SNEAKING);
        }

        void move() {
            x += 0.1D;
            yaw += 1.0F;
            ctx.clientFlying(t, true, x, 64.0D, 0.5D, true, yaw, 10.0F, true);
        }

        void idle() {
            ctx.clientFlying(t, false, 0, 0, 0, false, 0, 0, true);
        }

        void end() {
            if (ends) {
                ctx.clientTickDone(t);
            }
            t += 50 * MS;
        }

        void teleport() {
            x += 3.0D;
            ctx.serverPlayerPosLook(t, x, 64.0D, 0.5D, yaw, 10.0F, 0);
            ctx.clientFlying(t, true, x, 64.0D, 0.5D, true, yaw, 10.0F, false);
        }

        void use() {
            ctx.clientUseRotation(t, x, 64.0D, 0.5D, yaw, 10.0F, true);
            ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
        }

        long fails(CheckType type) {
            return type.id().startsWith("PacketOrder") ? order.failures(type)
                    : type.id().startsWith("BadPackets") ? bad.failures(type) : aura.failures(type);
        }

        String all() {
            StringBuilder b = new StringBuilder();
            for (Violation v : raised) {
                b.append(v.check.id()).append(' ').append(v.detail).append("; ");
            }
            return protocol + ": " + b;
        }
    }

    /** Clicks, uses, keys, sneaking, standing still, teleports, respawns and lag that runs many ticks in one frame. */
    @Test
    void aHandPasses() {
        for (int protocol : RELEASES) {
            Client c = new Client(protocol, true);
            Random r = new Random(protocol);
            int keys = 0;
            for (int i = 0; i < 6000; i++) {
                if (r.nextInt(4) > 0) {
                    c.server();
                }
                if (r.nextInt(200) == 0) {
                    c.teleport();
                }
                if (r.nextInt(800) == 0) {
                    c.ctx.serverRespawn(c.t);
                    c.server();
                    if (r.nextBoolean()) {
                        c.held = 0; // a player that keeps no keys sends the held ones again
                    }
                }
                if (r.nextInt(5) == 0) {
                    c.attack();
                }
                if (r.nextInt(9) == 0) {
                    c.place();
                } else if (r.nextInt(9) == 0) {
                    c.use();
                }
                if (r.nextInt(6) == 0) {
                    keys = r.nextInt(InputKeys.ALL + 1);
                }
                c.keys(keys);
                if (r.nextInt(3) == 0) {
                    c.idle();
                } else {
                    c.move();
                }
                c.end();
            }
            for (CheckType type : new CheckType[]{CheckType.PACKETORDER_F, CheckType.PACKETORDER_G,
                    CheckType.BADPACKETS_K, CheckType.KILLAURA_A}) {
                assertEquals(0, c.fails(type), type + " " + c.all());
            }
            assertTrue(c.order.judgedMoveTicks() > 5900, "F judged " + c.order.judgedMoveTicks());
            assertTrue(c.order.judgedKeyTicks() > 500, "G judged " + c.order.judgedKeyTicks());
        }
    }

    /** Packet criticals: two made-up positions and the attack, then the tick's own movement. */
    @Test
    void packetCriticalsFailF() {
        for (int protocol : RELEASES) {
            Client c = new Client(protocol, true);
            c.server();
            c.ctx.clientFlying(c.t, true, c.x, 64.0625D, 0.5D, false, 0, 0, false);
            c.ctx.clientFlying(c.t, true, c.x, 64.0D, 0.5D, false, 0, 0, false);
            c.attack();
            c.move();
            c.end();
            assertEquals(2, c.fails(CheckType.PACKETORDER_F), c.all());
        }
    }

    /** MaceKill and TPAura: status-only packets that let the server take the far position behind them. */
    @Test
    void manyStatusPacketsFailF() {
        Client c = new Client(774, true);
        for (int i = 0; i < 4; i++) {
            c.idle();
        }
        c.move();
        c.end();
        assertEquals(4, c.fails(CheckType.PACKETORDER_F), c.all());
        // Two in one tick each half a minute never add up.
        assertTrue(c.raised.stream().anyMatch(v -> v.check == CheckType.PACKETORDER_F && v.confirmed));
    }

    /** No answer to the server lies behind the attack, so nothing but the tick end shows where it was. */
    @Test
    void attackBehindTheMovementFailsKillAuraA() {
        for (int protocol : RELEASES) {
            for (boolean ends : new boolean[]{true, false}) {
                Client c = new Client(protocol, ends);
                c.server();
                c.move();
                c.attack();
                c.end();
                c.move();
                c.end();
                assertEquals(ends ? 1 : 0, c.fails(CheckType.KILLAURA_A), c.all());
                assertEquals(ends ? 1 : 0, c.fails(CheckType.BADPACKETS_K), c.all());
            }
        }
    }

    @Test
    void placeBehindTheMovementFailsBadPacketsK() {
        Client c = new Client(770, true);
        c.server();
        c.idle();
        c.place();
        c.end();
        c.move();
        c.end();
        assertEquals(1, c.fails(CheckType.BADPACKETS_K), c.all());
    }

    /** A teleport, the pause menu and any screen that opens abort the dig between two ticks; behind the tick's movement nothing does. */
    @Test
    void anAbortBetweenTwoTicksPassesFrom26() {
        for (int protocol : RELEASES) {
            for (int action : new int[]{ConnectionEvents.DIG_ABORT, ConnectionEvents.DIG_RELEASE_USE_ITEM}) {
                Client c = new Client(protocol, true);
                c.ctx.clientDigging(c.t, action);
                c.server();
                c.move();
                c.end();
                boolean passes = action == ConnectionEvents.DIG_ABORT && protocol >= Protocols.V26_3;
                assertEquals(passes ? 0 : 1, c.fails(CheckType.BADPACKETS_K), c.all());
                c.move();
                c.ctx.clientDigging(c.t, action);
                c.end();
                c.move();
                c.end();
                assertEquals(passes ? 1 : 2, c.fails(CheckType.BADPACKETS_K), c.all());
            }
        }
    }

    /** {@code LocalPlayer.tick}: on foot the sprint comes before the movement, in a boat it is the tick's last packet. */
    @Test
    void theSprintOfARiderFollowsItsLook() {
        for (int protocol : RELEASES) {
            for (boolean rides : new boolean[]{true, false}) {
                Client c = new Client(protocol, true);
                if (rides) {
                    c.ctx.serverAttachEntity(c.t, 1, 9);
                }
                c.server();
                c.idle();
                c.ctx.clientEntityAction(c.t, ConnectionEvents.ACTION_START_SPRINTING);
                c.end();
                c.idle();
                c.end();
                assertEquals(rides ? 0 : 1, c.fails(CheckType.BADPACKETS_K), protocol + c.all());
            }
        }
    }

    @Test
    void attackBehindTheKeysFailsKillAuraA() {
        Client c = new Client(774, true);
        c.keys(InputKeys.FORWARD);
        c.attack();
        c.move();
        c.end();
        assertEquals(1, c.fails(CheckType.KILLAURA_A), c.all());
    }

    @Test
    void keyPacketsOutOfPlaceFailG() {
        // Twice in a tick: a spoofed key and the real ones again.
        Client twice = new Client(774, true);
        twice.keys(InputKeys.FORWARD | InputKeys.SHIFT);
        twice.keys(InputKeys.FORWARD);
        twice.move();
        twice.end();
        assertEquals(1, twice.fails(CheckType.PACKETORDER_G), twice.all());
        // Unchanged.
        Client same = new Client(774, true);
        same.keys(InputKeys.FORWARD);
        same.move();
        same.end();
        same.ctx.clientInput(same.t, InputKeys.FORWARD);
        same.move();
        same.end();
        assertEquals(1, same.fails(CheckType.PACKETORDER_G), same.all());
        // Behind the movement.
        Client late = new Client(774, true);
        late.move();
        late.keys(InputKeys.FORWARD);
        late.end();
        late.move();
        late.end();
        assertEquals(1, late.fails(CheckType.PACKETORDER_G), late.all());
        // Before the tick's use.
        Client early = new Client(774, true);
        early.keys(InputKeys.FORWARD);
        early.place();
        early.move();
        early.end();
        assertEquals(1, early.fails(CheckType.PACKETORDER_G), early.all());
    }

    /** Up to 1.21.5 the client sends both the key and the action; from 1.21.6 only the key. */
    @Test
    void sneakingWithoutTheKeyFailsG() {
        for (int protocol : RELEASES) {
            Client c = new Client(protocol, true);
            c.sneak(true);
            for (int i = 0; i < 3; i++) {
                c.move();
                c.end();
            }
            assertEquals(protocol < Protocols.V1_21_6 ? 3 : 0, c.fails(CheckType.PACKETORDER_G), c.all());
        }
    }

    /** The tick after a teleport's answer has its own flying packet once the ends are read: nothing is hidden. */
    @Test
    void noTickIsHiddenBehindATeleport() {
        for (boolean ends : new boolean[]{true, false}) {
            Client c = new Client(774, ends);
            assertEquals(!ends, c.ctx.answersHideTicks());
            int[] skipped = new int[1];
            c.ctx.addTickListener((p, nanos) -> skipped[0] = p.spans().skippedBeforeTick());
            c.server();
            c.teleport();
            c.idle();
            c.end();
            assertEquals(ends ? 0 : 1, skipped[0]);
        }
    }
}
