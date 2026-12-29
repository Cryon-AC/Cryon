package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * PredictionA, {@link InputRule#START}: the double tap's window to the tick, and what may start a sprint without a key.
 * The client stands still: only the start is looked at.
 */
class SprintKeysTest {

    private static final int W = InputKeys.FORWARD;
    private static final int CTRL = InputKeys.SPRINT;
    private static final int SHIFT = InputKeys.SHIFT;
    private static final int[] RELEASES = {Protocols.V1_21_2, Protocols.V1_21_4, Protocols.V1_21_5, Protocols.V1_21_9,
        Protocols.V26_4};

    private static final int UPPER_SLAB = 44 << 4 | 8;

    private static final class Client {
        final ClientHasteTest.World world = new ClientHasteTest.World() {
            @Override
            public int state(int x, int y, int z) {
                return low && y == 1 ? UPPER_SLAB : super.state(x, y, z);
            }
        };
        /** A ceiling at one and a half blocks. */
        boolean low;
        final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.PREDICTION_A && v.detail.startsWith(InputRule.START.cheat)) {
                this.flags++;
            }
        });
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        int flags;
        long nanos = 1_000_000_000L;
        short id = -1;
        int sentKeys;
        boolean sentSprint;
        boolean answers = true;

        Client(int protocol) {
            ctx.addListeners(checks);
            ctx.addTickListener((p, n) -> checks.drain(world));
            ctx.clientVersion(nanos, protocol);
            ctx.clientTickEnd(nanos);
            ctx.clientInput(nanos, InputKeys.STATE);
            ctx.serverSelfFlags(nanos, -1);
            ctx.serverJoinGame(nanos, 1);
            ticks(5, 0, false);
        }

        /** Ticks with these keys, the sprint sent if it changed. */
        Client ticks(int n, int keys, boolean sprint) {
            for (int i = 0; i < n; i++) {
                ctx.serverTransaction(nanos, 0, id, false);
                if (answers) {
                    ctx.clientTransaction(nanos + 1, 0, id, true);
                }
                id--;
                if (((keys ^ sentKeys) & SHIFT) != 0) {
                    ctx.clientEntityAction(nanos, (keys & SHIFT) != 0 ? ConnectionEvents.ACTION_START_SNEAKING
                            : ConnectionEvents.ACTION_STOP_SNEAKING);
                }
                if (keys != sentKeys) {
                    ctx.clientInput(nanos, keys);
                    sentKeys = keys;
                }
                if (sprint != sentSprint) {
                    ctx.clientEntityAction(nanos, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                            : ConnectionEvents.ACTION_STOP_SPRINTING);
                    sentSprint = sprint;
                }
                ctx.clientFlying(nanos, true, 0.5, 0.0, 0.5, true, 0.0F, 0.0F, true);
                ctx.clientTickDone(nanos);
                nanos += 50_000_000L;
            }
            return this;
        }
    }

    /** The second press at most 6 ticks after the first; from 1.21.9 the option allows up to 9. */
    @Test
    void doubleTapStartsWithinItsWindowOnly() {
        for (int protocol : RELEASES) {
            int last = protocol >= Protocols.V1_21_9 ? 9 : 6;
            for (int apart = 2; apart <= last + 3; apart++) {
                for (int held = 1; held < apart; held++) {
                    Client c = new Client(protocol).ticks(held, W, false).ticks(apart - held, 0, false).ticks(5, W, true);
                    assertEquals(apart <= last ? 0 : 1, c.flags, protocol + ", " + apart + " ticks apart");
                }
            }
        }
    }

    @Test
    void theSprintKeyStartsInAnyTick() {
        for (int protocol : RELEASES) {
            assertEquals(0, new Client(protocol).ticks(5, W | CTRL, true).flags);
            assertEquals(0, new Client(protocol).ticks(20, W, false).ticks(5, W | CTRL, true).flags);
            assertEquals(1, new Client(protocol).ticks(20, W, false).ticks(5, W, true).flags);
            // Let go in the tick of the start: no longer down.
            assertEquals(1, new Client(protocol).ticks(20, CTRL, false).ticks(5, W, true).flags);
            // A running sprint goes on without the key.
            assertEquals(0, new Client(protocol).ticks(20, W | CTRL, true).ticks(20, W, true).flags);
        }
    }

    /** Up to 1.21.4 a sneak or an item that ends counts as a press: the impulse, not the key, is looked at. */
    @Test
    void endedSneakCountsAsAPressUpTo1214() {
        for (int protocol : RELEASES) {
            // The pose ends a tick after the key: the press is in the second tick without it, the next 6 later.
            Client c = new Client(protocol).ticks(10, W | SHIFT, false).ticks(4, W, false).ticks(3, 0, false)
                    .ticks(5, W, true);
            assertEquals(protocol < Protocols.V1_21_5 ? 0 : 1, c.flags, "" + protocol);
        }
    }

    /** Up to 1.21.4 as well the end of a ceiling that makes the client crouch, which no packet tells. */
    @Test
    void lowCeilingsCountAsPressesUpTo1214() {
        for (int protocol : RELEASES) {
            Client c = new Client(protocol).ticks(20, W, false);
            for (int i = 0; i < 2; i++) {
                c.low = true;
                c.ticks(2, W, false);
                c.low = false;
                c.ticks(1, W, i == 1);
            }
            assertEquals(protocol < Protocols.V1_21_5 ? 0 : 1, c.ticks(4, W, true).flags, "" + protocol);
            c = new Client(protocol);
            c.low = true;
            c.ticks(2, W, false);
            c.low = false;
            assertEquals(1, c.ticks(20, W, false).ticks(5, W, true).flags, "long after one, " + protocol);
        }
    }

    /** The server's own sprint flag starts one without a key. */
    @Test
    void theServersFlagStartsOne() {
        for (int protocol : RELEASES) {
            Client c = new Client(protocol).ticks(20, W | CTRL, true).ticks(1, 0, false).ticks(12, 0, false);
            c.ctx.serverSelfFlags(c.nanos, 8);
            c.ticks(1, W, true).ticks(5, W, true);
            assertEquals(0, c.flags, "" + protocol);
        }
    }

    /** Whether the client is the old player or the new one is not known yet. */
    @Test
    void aRespawnUnderWayIsNotJudged() {
        for (int protocol : RELEASES) {
            Client c = new Client(protocol).ticks(20, W, false);
            c.answers = false;
            c.ctx.serverRespawn(c.nanos);
            c.ticks(5, W, true);
            assertEquals(0, c.flags, "" + protocol);
        }
    }

    /** A sprint started on a horse is told once the player stands again. */
    @Test
    void theFirstTickAfterARideIsFree() {
        for (int protocol : RELEASES) {
            Client c = new Client(protocol).ticks(20, W, false);
            c.ctx.serverAttachEntity(c.nanos, 1, 77);
            c.ticks(20, W, false);
            c.ctx.serverAttachEntity(c.nanos, 1, -1);
            c.ticks(1, W, true).ticks(5, W, true);
            assertEquals(0, c.flags, "" + protocol);
        }
    }

    /** Without the tick ends (ViaVersion on the proxy) the keys tell no tick. */
    @Test
    void withoutReportsNothingIsJudged() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.clientVersion(0L, Protocols.V1_21_5);
        assertEquals(false, new SprintKeys().tick(ctx, Protocols.V1_21_5, false));
        assertEquals(-1, new SprintKeys().reported());
    }
}
