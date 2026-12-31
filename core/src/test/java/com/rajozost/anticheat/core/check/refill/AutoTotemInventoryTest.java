package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ModernGates;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.sim.TotemSimulation;
import com.rajozost.anticheat.core.sim.TotemSimulation.Hand;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An AutoTotem that takes its totem out of an inventory it never opened, on a modern server: RefillA, RefillB and
 * InventoryWalkC, whatever it waits after the pop.
 */
class AutoTotemInventoryTest {

    private static final int[] VERSIONS = {Protocols.V1_21_2, Protocols.V1_21_6, Protocols.V1_21_11};
    /** They tell neither their keys nor where a tick ends. */
    private static final int[] OLDER = {Protocols.V1_16, Protocols.V1_20, Protocols.V1_21};

    private int[] versions = VERSIONS;

    private final Map<CheckType, Integer> flags = new EnumMap<>(CheckType.class);

    /** Fights of 3 minutes; how many of them had a confirmed flag. */
    private int fights(int runs, Consumer<TotemSimulation.Config> tweak) {
        int caught = 0;
        for (int seed = 0; seed < runs; seed++) {
            TotemSimulation.Config c = new TotemSimulation.Config();
            c.seed = seed;
            c.protocol = versions[seed % versions.length];
            c.fps = new double[]{30D, 60D, 144D, 240D}[seed / 2 % 4];
            c.oneWay = new double[]{5D, 25D, 75D, 150D}[seed / 3 % 4];
            c.jitter = seed % 4 * 5D;
            c.ticks = 3600;
            c.walks = true;
            tweak.accept(c);
            boolean[] confirmed = new boolean[1];
            ViolationSink sink = v -> {
                flags.merge(v.check, 1, Integer::sum);
                confirmed[0] |= v.confirmed;
            };
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
            ctx.addListeners(new ModernRefillChecks(CheckConfig::defaults, sink));
            ctx.addListeners(new InventoryWalkChecks(CheckConfig::defaults, sink));
            new TotemSimulation(c, ctx).run();
            caught += confirmed[0] ? 1 : 0;
        }
        return caught;
    }

    @Test
    void caughtAtAnyDelay() {
        for (int[] delay : new int[][]{{0, 0}, {1, 3}, {3, 6}, {5, 30}}) {
            for (boolean closes : new boolean[]{false, true}) {
                flags.clear();
                assertEquals(24, fights(24, c -> {
                    c.delayMin = delay[0];
                    c.delayMax = delay[1];
                    c.clicks = true;
                    c.closes = closes;
                }), delay[0] + "-" + delay[1] + " closes " + closes + " " + flags);
                assertTrue(flags.containsKey(closes ? CheckType.REFILL_A : CheckType.INVENTORY_WALK_C), flags::toString);
            }
        }
    }

    /** It stands still, so no key is down: its mouse still turns the player right before the clicks. */
    @Test
    void caughtWhileItStands() {
        assertEquals(24, fights(24, c -> {
            c.delayMin = 3;
            c.delayMax = 6;
            c.clicks = true;
            c.closes = true;
            c.walks = false;
        }), flags::toString);
        assertTrue(flags.containsKey(CheckType.REFILL_B), flags::toString);
    }

    /** One press of the swap key on the totem, by a client that tells neither keys nor tick ends, on a newer server. */
    @Test
    void caughtOnOlderClientsWhileTheyTurn() {
        versions = OLDER;
        for (int version : versions) {
            assertTrue(new ModernGates(version, Protocols.V1_21_11, false, true, false).judges(ModernRefillChecks.class));
        }
        for (boolean walks : new boolean[]{false, true}) {
            assertEquals(24, fights(24, c -> {
                c.delayMin = 2;
                c.delayMax = 8;
                c.clicks = true;
                c.swaps = true;
                c.closes = true;
                c.walks = walks;
            }), flags::toString);
        }
        assertEquals(EnumSet.of(CheckType.REFILL_B), flags.keySet());
    }

    @Test
    void handsNeverFlag() {
        neverFlags();
        versions = OLDER;
        neverFlags();
    }

    private void neverFlags() {
        for (Hand hand : Hand.values()) {
            fights(24, c -> {
                c.hand = hand;
                c.hotbar = hand == Hand.REACT && c.seed % 2 == 1;
            });
        }
        assertTrue(flags.isEmpty(), flags::toString);
    }
}
