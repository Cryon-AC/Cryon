package com.rajozost.anticheat.core.check.autototem;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ModernCheckSet;
import com.rajozost.anticheat.core.check.ModernGates;
import com.rajozost.anticheat.core.sim.ModernHost;
import com.rajozost.anticheat.core.sim.TotemSimulation;
import com.rajozost.anticheat.core.sim.TotemSimulation.Hand;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The best hands with a totem, against every check of a modern server: the inventory opened, a totem taken and the
 * inventory closed within a fifth of a second, one pop after another, while running and turning, at up to 300 ms of ping
 * with jitter and a line that holds packets back and delivers them at once.
 */
class QuickTotemHandsTest {

    private static final int FIGHTS = 12;
    private static final int[] CLIENTS = {Protocols.V1_20, Protocols.V1_21, Protocols.V1_21_11};
    private static final double[] ONE_WAY = {5D, 40D, 150D};

    private final Set<String> raised = Collections.synchronizedSet(new TreeSet<>());

    private void fights(Consumer<TotemSimulation.Config> tweak) {
        IntStream.range(0, FIGHTS).parallel().forEach(seed -> {
            TotemSimulation.Config c = new TotemSimulation.Config();
            c.seed = seed;
            c.protocol = CLIENTS[seed % CLIENTS.length];
            c.oneWay = ONE_WAY[seed / 4 % ONE_WAY.length];
            c.jitter = seed % 3 * 15D;
            c.stalls = seed % 2 * 0.2D;
            c.fps = seed % 4 == 0 ? 60D : 240D;
            c.ticks = 3_000;
            c.popMin = 12;
            c.popMax = 40;
            c.walks = true;
            c.reaction = 190D;
            tweak.accept(c);
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
            new ModernCheckSet(new ModernHost(player), new ModernGates(c.protocol, Protocols.V1_21_11, false, true, false),
                    CheckConfig::defaults, v -> {
                if (v.confirmed) {
                    raised.add(c.hand + " " + v.check);
                }
            }).add(c.protocol);
            TotemSimulation sim = new TotemSimulation(c, player);
            sim.run();
            assertTrue(sim.pops > 20, c.hand + " " + seed + ": " + sim.pops);
        });
    }

    @ParameterizedTest
    @EnumSource(value = Hand.class, names = {"TAP", "FLICK", "CLICK"})
    void everyCheckPassesThem(Hand hand) {
        fights(c -> {
            c.hand = hand;
            c.spread = 15D + c.seed % 3 * 10D;
        });
        assertEquals(Collections.emptySet(), raised);
    }

    /** Keys pressed within 20 to 40 ms of each other, the mouse still flying from the fight. */
    @Test
    void soDoKeysPressedAllAtOnce() {
        fights(c -> {
            c.hand = Hand.TAP;
            c.tap = 30D;
            c.drift = 1D + c.seed % 3;
        });
        assertEquals(Collections.emptySet(), raised);
    }

    /** A frame that takes longer than the hand for both clicks sends them together: explosions make a slow client hang. */
    @Test
    void soDoQuickClicksAtAFewFramesASecond() {
        fights(c -> {
            c.hand = Hand.CLICK;
            c.fps = 4D + c.seed % 4 * 2D;
            c.hitches = 1D;
            c.perBit = 40D;
            c.tap = 40D;
            c.ticks = 12_000;
        });
        assertEquals(Collections.emptySet(), raised);
    }
}
