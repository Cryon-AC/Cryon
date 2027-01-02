package com.rajozost.anticheat.core.check.refill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ModernCheckSet;
import com.rajozost.anticheat.core.check.ModernGates;
import com.rajozost.anticheat.core.sim.ArmourSwapSimulation;
import com.rajozost.anticheat.core.sim.ArmourSwapSimulation.Config;
import com.rajozost.anticheat.core.sim.ArmourSwapSimulation.Move;
import com.rajozost.anticheat.core.sim.ArmourSwapSimulation.Way;
import com.rajozost.anticheat.core.sim.ModernHost;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** Chestplate and elytra changed in every way there is, against every check of a modern server. */
class ArmourClickChecksTest {

    private static final double[] ONE_WAY = {5D, 25D, 75D, 150D};
    private static final int[] CLIENTS = {Protocols.V1_21_11, Protocols.V1_20_3};

    /** What was reported, and after how many changes it was confirmed first (0: not). */
    private static final class Fight {
        final Map<CheckType, Integer> flags = new EnumMap<>(CheckType.class);
        final ArmourSwapSimulation sim;
        int confirmed;

        Fight(int seed, int protocol, Consumer<Config> tweak) {
            Config c = new Config();
            c.seed = seed;
            c.protocol = protocol;
            c.oneWay = ONE_WAY[seed % 4];
            c.jitter = seed / 4 % 3 * 5D;
            tweak.accept(c);
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
            sim = new ArmourSwapSimulation(c, player);
            new ModernCheckSet(new ModernHost(player), new ModernGates(protocol, Protocols.V1_21_11, false, true, false),
                    CheckConfig::defaults, v -> {
                        flags.merge(v.check, 1, Integer::sum);
                        confirmed = v.confirmed && confirmed == 0 ? sim().swaps : confirmed;
                    }).add(protocol);
            sim.run();
        }

        private ArmourSwapSimulation sim() {
            return sim;
        }
    }

    /** Also at four frames a second, where two clicks can fall into one, with frames that hang, and with the quickest mouse. */
    @Test
    void noHandIsFlagged() {
        for (int protocol : CLIENTS) {
            for (Way way : new Way[] {Way.HAND_HOTBAR, Way.HAND_KEY, Way.HAND_CLICKS}) {
                for (int seed = 0; seed < 48; seed++) {
                    int kind = seed / 4;
                    Fight fight = new Fight(seed, protocol, c -> {
                        c.way = way;
                        c.move = Move.values()[kind % 4];
                        c.fps = new double[] {144D, 20D, 7D, 4D}[kind / 4 % 4];
                        c.hitches = kind % 2 == 0 ? 0.05D : 1D;
                        c.perBit = kind % 3 == 0 ? 45D : 70D;
                        c.pauseMax = 120;
                        c.ticks = 6_000;
                    });
                    assertEquals(new EnumMap<>(CheckType.class), fight.flags, protocol + " " + way + " " + seed);
                }
            }
        }
    }

    /** Clicks without a screen while the player goes, looks around or glides, and items used from the hotbar. */
    @Test
    void modulesAreCaughtWithinSomeChanges() {
        for (int protocol : CLIENTS) {
            for (Way way : new Way[] {Way.CLICKS, Way.SWAP, Way.SWAPS, Way.CLICKS_APART, Way.HOTBAR, Way.HOTBAR_APART}) {
                for (Move move : new Move[] {Move.STAND, Move.RUN, Move.GLIDE}) {
                    for (int seed = 0; seed < 6; seed++) {
                        boolean closes = seed % 2 == 0;
                        Fight fight = new Fight(seed, protocol, c -> {
                            c.way = way;
                            c.move = move;
                            c.closes = closes;
                            c.ticks = 6_000;
                        });
                        assertTrue(fight.confirmed > 0 && fight.confirmed <= 30,
                                protocol + " " + way + " " + move + " " + seed + ": " + fight.confirmed);
                    }
                }
            }
        }
    }

    /** Nothing gives it away but the clicks: it stands still, or waits until its player has the inventory open. */
    @Test
    void clicksAtOneMomentAreEnough() {
        for (int protocol : CLIENTS) {
            for (Way way : new Way[] {Way.CLICKS, Way.SWAPS, Way.SCREEN_CLICKS, Way.SCREEN_SWAPS}) {
                for (int seed = 0; seed < 12; seed++) {
                    Fight fight = new Fight(seed, protocol, c -> {
                        c.way = way;
                        c.move = Move.STILL;
                        c.closes = true;
                        c.ticks = 6_000;
                    });
                    String what = protocol + " " + way + " " + seed + " " + fight.flags;
                    assertTrue(fight.flags.getOrDefault(CheckType.REFILL_F, 0) >= 2, what);
                    assertTrue(fight.confirmed > 0 && fight.confirmed <= 10, what + ": " + fight.confirmed);
                }
            }
        }
    }
}
