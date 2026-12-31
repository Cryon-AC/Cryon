package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PacketOrderH: digging and right-clicking at once, on hand-written ticks of each client release. */
class TwoButtonsTest {

    private static final long MS = 1_000_000L;
    /** Clients whose use button waits for a dig, whatever mods they have. */
    private static final int[] GUARDED = {Protocols.V1_17, 763, 774};
    /** Clients of which common mods let both buttons work, or one of them. */
    private static final int[] MODDED = {340, 498, 754};

    /** One connection. */
    private static final class Client {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final PacketOrderChecks checks = new PacketOrderChecks(CheckConfig::defaults, raised::add);
        long t = 10 * MS;
        short sent;

        Client(int protocol) {
            ctx.addListeners(checks);
            ctx.clientVersion(0, protocol);
            ctx.serverJoinGame(0, 1);
            for (int i = 0; i < 5; i++) {
                tick();
            }
        }

        /** The flying packet that ends a tick, with a turn, and the next one's transaction. */
        void tick() {
            ctx.clientFlying(t, true, 0.5, 64, 0.5, true, t / (float) MS % 90F, 30F, true);
            ctx.serverTransaction(t, 0, --sent, false);
            ctx.clientTransaction(t + 20 * MS, 0, sent, true);
            t += 50 * MS;
        }

        void dig(int action, int x) {
            ctx.clientSwing(t);
            ctx.clientDigging(t, action);
            ctx.digTarget(t, x, 63, 1, 1, 0, 0);
        }

        void start(int x) {
            dig(ConnectionEvents.DIG_START, x);
        }

        void place() {
            ctx.clientBlockPlace(t, 1);
            ctx.placeTarget(t, 5, 63, 1, 8, 16, 8);
        }

        void use(int kind) {
            ctx.traceItemUse(t, kind);
            ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
        }

        void release() {
            ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        }

        long fails() {
            return raised.stream().filter(v -> v.check == CheckType.PACKETORDER_H).count();
        }
    }

    @Test
    void oneButtonAtATimePasses() {
        for (int protocol : GUARDED) {
            Client c = new Client(protocol);
            for (int i = 0; i < 20; i++) {
                c.start(1);
                c.tick();
                c.tick();
                c.dig(ConnectionEvents.DIG_FINISH, 1); // broken: the button that places works again
                c.tick();
                c.place();
                c.tick();
                c.start(2);
                c.tick();
                c.dig(ConnectionEvents.DIG_ABORT, 2); // let go, or on to the next block
                c.start(3);
                c.tick();
                c.dig(ConnectionEvents.DIG_ABORT, 3);
                c.tick();
                c.place();
                c.tick();
            }
            assertEquals(0, c.fails(), "protocol " + protocol + " " + c.raised);
            assertTrue(c.checks.judgedDigs() >= 60);
        }
    }

    /** A block that breaks at once gets neither ABORT nor FINISH, and leaves the client free to place. */
    @Test
    void placingAfterBlocksThatBreakAtOncePasses() {
        for (int protocol : GUARDED) {
            Client c = new Client(protocol);
            for (int i = 0; i < 20; i++) {
                c.start(i % 2);
                c.tick();
                c.place();
                c.tick();
                c.start(7);
                c.tick();
                c.dig(ConnectionEvents.DIG_ABORT, 7);
                c.tick();
            }
            assertEquals(0, c.fails(), "protocol " + protocol + " " + c.raised);
        }
    }

    /**
     * The crosshair left the block and came back with the button still down: the client digs on without a START and
     * without {@code isHittingBlock}, so a right click in between is free.
     */
    @Test
    void placingBeforeAResumedDigIsFinishedPasses() {
        for (int protocol : GUARDED) {
            Client c = new Client(protocol);
            for (int i = 0; i < 20; i++) {
                c.start(1);
                c.tick();
                c.dig(ConnectionEvents.DIG_ABORT, 1);
                c.tick();
                c.place();
                c.tick();
                c.dig(ConnectionEvents.DIG_FINISH, 1);
                c.tick();
            }
            assertEquals(0, c.fails(), "protocol " + protocol + " " + c.raised);
        }
    }

    @Test
    void placingWhileBreakingFails() {
        for (int protocol : GUARDED) {
            for (int end : new int[]{ConnectionEvents.DIG_FINISH, ConnectionEvents.DIG_ABORT}) {
                Client c = new Client(protocol);
                for (int i = 0; i < 3; i++) {
                    c.start(i);
                    c.tick();
                    c.place();
                    c.tick();
                    c.dig(end, i);
                    c.tick();
                }
                assertEquals(3, c.fails(), "protocol " + protocol + ", dig action " + end);
                assertTrue(c.raised.get(1).confirmed);
            }
        }
    }

    /** As an old animations mod for 1.8.9 lets it, and those for 1.12 to 1.16. */
    @Test
    void placingWhileBreakingPassesWhereModsAllowIt() {
        for (int protocol : new int[]{Protocols.V1_8, 340, 498, 754}) {
            Client c = new Client(protocol);
            for (int i = 0; i < 20; i++) {
                c.start(i);
                c.tick();
                c.place();
                c.tick();
                c.dig(ConnectionEvents.DIG_FINISH, i);
                c.tick();
            }
            assertEquals(0, c.fails(), "protocol " + protocol + " " + c.raised);
        }
    }

    @Test
    void rightClickingAPlayerWhileBreakingFails() {
        Client c = new Client(774);
        c.start(1);
        c.tick();
        c.ctx.clientInteractEntity(c.t, 9, false, 0F, 0F, 0F);
        c.tick();
        c.dig(ConnectionEvents.DIG_FINISH, 1);
        c.tick();
        assertEquals(1, c.fails());
    }

    /** A client keeps the block it broke, so a FINISH after a second START for it proves nothing. */
    @Test
    void aSecondStartForTheSameBlockProvesNothing() {
        Client c = new Client(774);
        c.start(1);
        c.tick();
        c.dig(ConnectionEvents.DIG_ABORT, 1);
        c.start(1);
        c.tick();
        c.place();
        c.tick();
        c.dig(ConnectionEvents.DIG_FINISH, 1);
        c.tick();
        assertEquals(0, c.fails());
    }

    private static long digsDuringUses(int protocol, int kind) {
        Client c = new Client(protocol);
        for (int i = 0; i < 3; i++) {
            c.use(kind);
            c.tick();
            c.tick();
            c.start(1);
            c.tick();
            c.dig(ConnectionEvents.DIG_FINISH, 1);
            c.release();
            c.tick();
            c.tick();
        }
        return c.fails();
    }

    @Test
    void diggingWhileUsingAnItemFails() {
        assertEquals(3, digsDuringUses(Protocols.V1_8, ConnectionEvents.USE_BLOCK));
        for (int protocol : new int[]{Protocols.V1_8, Protocols.V1_17, 763, 774}) {
            assertEquals(3, digsDuringUses(protocol, ConnectionEvents.USE_CONSUME), "protocol " + protocol);
        }
        for (int protocol : MODDED) {
            assertEquals(0, digsDuringUses(protocol, ConnectionEvents.USE_CONSUME), "protocol " + protocol);
        }
    }

    /** The release comes first in its tick, and the button held down digs in the same one. */
    @Test
    void diggingInTheTickOfTheReleasePasses() {
        Client c = new Client(Protocols.V1_8);
        for (int i = 0; i < 20; i++) {
            c.use(ConnectionEvents.USE_BLOCK);
            c.tick();
            c.tick();
            c.release();
            c.start(1);
            c.tick();
            c.dig(ConnectionEvents.DIG_FINISH, 1);
            c.tick();
        }
        assertEquals(0, c.fails(), c.raised.toString());
    }

    /** A key takes the client to another slot, which ends the use, and an {@code S09} back before it reports that. */
    @Test
    void theServersSlotMayHideASwitch() {
        for (int protocol : new int[]{Protocols.V1_8, Protocols.V1_17, 774}) {
            Client c = new Client(protocol);
            c.ctx.clientHeldItemChange(c.t, 0);
            c.use(ConnectionEvents.USE_CONSUME);
            c.tick();
            c.tick();
            c.ctx.serverHeldItemChange(c.t, 0);
            c.start(1);
            c.tick();
            assertEquals(0, c.fails(), "protocol " + protocol);
        }
    }

    /** 1.7.10 has neither guard: it places while it breaks and breaks while it eats. */
    @Test
    void aLegacyClientMayUseBothButtons() {
        Client c = new Client(5);
        for (int i = 0; i < 20; i++) {
            c.start(1);
            c.tick();
            c.place();
            c.tick();
            c.dig(ConnectionEvents.DIG_FINISH, 1);
            c.use(ConnectionEvents.USE_CONSUME);
            c.tick();
            c.start(2);
            c.tick();
            c.release();
            c.tick();
        }
        assertEquals(0, c.fails(), c.raised.toString());
    }
}
