package com.rajozost.anticheat.core.check.nuker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** Exercises the real BlockSync -> NukerB callback with modeled world states, not Bukkit. */
class NukerBBlockSyncTest {
    private static final long S = 1_000_000_000L;
    private static final int STONE = 1 << 4;
    private static final int[] PROTOCOLS = {4, 5, 47};
    private static final int[] UNPICKABLE = {0, 8 << 4, 9 << 4, 10 << 4, 11 << 4, 51 << 4};

    private enum Control {
        SOLID, UNKNOWN_READ, UNLOADED_CHUNK, UNACKNOWLEDGED_CHUNK, RECENT_CHUNK, WORLD_CHANGED, BLOCK_EVENT
    }

    @Test
    void settledUnpickableDigsReachNukerB() {
        for (int protocol : PROTOCOLS) {
            for (CheckConfig config : new CheckConfig[]{CheckConfig.defaults(), ClaudeConfig.checks()}) {
                for (boolean finish : new boolean[]{false, true}) {
                    for (int state : UNPICKABLE) {
                        Fixture f = new Fixture(protocol, config);
                        f.sync.chunkLoaded(-1, -1, 1, 0);
                        for (int i = 0; i < 6; i++) {
                            int x = -1 - i;
                            long now = (10 + i) * S;
                            f.dig(x, state, finish, now, 2);
                            if ((i & 1) != 0) {
                                f.sync.blockSent(x, 64, -1, state, 3, now + 1, 2);
                                f.sync.reconcile((a, b, c) -> state);
                            }
                            f.drain(x, state, finish, state, false, true);
                            assertEquals(i + 1, f.check.airJudged());
                            assertEquals(i + 1, f.check.failures(CheckType.NUKER_B));
                        }
                        assertTrue(f.raised.stream().anyMatch(v -> v.check == CheckType.NUKER_B && v.confirmed));
                    }
                }
            }
        }
    }

    @Test
    void legitimateAndUncertainWorldDigsDoNotFlag() {
        for (int protocol : PROTOCOLS) {
            for (CheckConfig config : new CheckConfig[]{CheckConfig.defaults(), ClaudeConfig.checks()}) {
                for (boolean finish : new boolean[]{false, true}) {
                    for (Control scenario : Control.values()) {
                        Fixture f = new Fixture(protocol, config);
                        if (scenario != Control.UNLOADED_CHUNK) {
                            f.sync.chunkLoaded(-1, -1, 1, scenario == Control.RECENT_CHUNK ? 9 * S : 0);
                        }
                        for (int i = 0; i < 6; i++) {
                            int x = -1 - i;
                            long now = 10 * S + i;
                            int state = scenario == Control.SOLID ? STONE : scenario == Control.UNKNOWN_READ ? -1 : 0;
                            long acked = scenario == Control.UNACKNOWLEDGED_CHUNK ? 1 : 2;
                            f.dig(x, state, finish, now, acked);
                            int world = scenario == Control.WORLD_CHANGED ? STONE : state;
                            f.drain(x, state, finish, world, scenario == Control.BLOCK_EVENT, false);
                        }
                        assertEquals(0, f.check.airJudged(), scenario.name());
                        assertEquals(0, f.check.failures(CheckType.NUKER_B), scenario.name());
                        assertTrue(f.raised.isEmpty(), scenario.name());
                    }
                }
            }
        }
    }

    private static final class Fixture {
        final BlockSync sync = new BlockSync();
        final PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final NukerChecks check;

        Fixture(int protocol, CheckConfig config) {
            check = new NukerChecks(() -> config, raised::add);
            player.clientVersion(0, protocol);
            player.serverJoinGame(0, 1);
            player.clientFlying(S, true, -0.5, 64, -0.5, true, 0F, 30F, true);
        }

        void dig(int x, int state, boolean finish, long now, long acked) {
            // Same gate/order as InboundBridge, without a Bukkit world or packet library.
            if (state >= 0 && ScaffoldChecks.unpickable(state >>> 4)) {
                sync.digTarget(x, 64, -1, finish, state, now, acked);
            }
            sync.blockDug(x, 64, -1, finish, true, state, 3, now, acked);
        }

        void drain(int x, int state, boolean finish, int world, boolean changed, boolean expected) {
            int[] callbacks = {0};
            BlockSync.ClickJudge judge = new BlockSync.ClickJudge() {
                @Override
                public void clicked(int a, int b, int c, int actual) {
                    fail("Dig must not reach click callback");
                }

                @Override
                public void dug(int a, int b, int c, int actual, boolean finished) {
                    assertEquals(x, a);
                    assertEquals(64, b);
                    assertEquals(-1, c);
                    assertEquals(state, actual);
                    assertEquals(finish, finished);
                    callbacks[0]++;
                    check.dugBlock(player, a, b, c, actual, finished);
                }
            };
            sync.drainClickTargets((a, b, c) -> world, (a, b, c) -> changed, judge);
            assertEquals(expected ? 1 : 0, callbacks[0]);
            sync.drainClickTargets((a, b, c) -> world, (a, b, c) -> changed, judge);
            assertEquals(expected ? 1 : 0, callbacks[0], "Drain must consume each target exactly once");
        }
    }
}
