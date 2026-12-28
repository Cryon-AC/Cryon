package com.rajozost.anticheat.core.check.velocity;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VelocityE and VelocityI for clients whose jump key is not seen (1.8.9 and others), in fights with the hits of recorded
 * ones. A hand knows no more than a player does: the beat of a combo (a hit every 10 ticks as long as the hurt time is
 * the limit) and, after a pause, roughly when the opponent comes into reach.
 */
class JumpHandTimingTest {

    private static final int KNOCKBACKS = 300;
    private static final double LIFT = 0.36D;
    /** Ticks between the hits of two recorded fights, pauses cut to 60. */
    private static final int[] RECORDED = {
            28, 30, 14, 10, 12, 16, 10, 20, 10, 22, 10, 26, 10, 12, 10, 18, 10, 10, 16, 10, 10, 10, 10, 24, 12, 18, 10, 10,
            24, 10, 10, 10, 16, 14, 10, 12, 12, 10, 16, 10, 10, 10, 12, 12, 12, 16, 10, 20, 12, 18, 12, 12, 12, 10, 22, 40,
            10, 20, 34, 12, 10, 10, 24, 12, 12, 10, 20, 12, 18, 12, 34, 12, 12, 12, 10, 14, 12, 14, 18, 12, 30, 14, 16, 12,
            10, 18, 10, 28, 12, 10, 26, 14, 14, 26, 14, 20, 12, 48, 20, 10, 24, 10, 20, 12, 14, 10, 10, 10, 10, 10, 10, 10,
            10, 22, 12, 14, 14, 18, 36, 10, 16, 26, 26, 16, 24, 12, 10, 10, 10,
            10, 10, 16, 10, 12, 18, 17, 10, 10, 14, 10, 10, 14, 14, 16, 10, 10, 10, 14, 10, 10, 10, 10, 60, 10, 50, 10, 14,
            14, 10, 10, 10, 10, 10, 10, 10, 12, 10, 24, 10, 12, 20, 10, 10, 16, 14, 18, 12, 18, 18, 10, 26, 28, 32, 12, 26,
            12, 26, 10, 46, 10, 10, 10, 10, 26, 22, 12, 32, 24, 20, 18, 20, 12, 18, 22, 10, 10, 12, 10, 34, 28, 26, 18, 10,
            10, 10, 10, 10, 30, 20, 34, 10, 10, 10, 10, 26, 14, 10, 14, 10, 10, 28, 10, 10, 10, 10, 12, 14, 22, 10, 14, 10,
            10, 10, 16, 10, 26, 22, 10, 12, 10, 12, 10, 10, 16, 12, 10, 10, 16, 12, 10, 12, 24, 22, 19, 13};

    /** The recorded hits from a random one on. */
    private static JumpKeyDuel.Fight recorded() {
        int[] at = {-1};
        return r -> {
            at[0] = at[0] < 0 ? r.nextInt(RECORDED.length) : (at[0] + 1) % RECORDED.length;
            return RECORDED[at[0]];
        };
    }

    /** One long combo: the hurt time is the only limit. */
    private static JumpKeyDuel.Fight combo() {
        return r -> 10;
    }

    /** Keeps the beat of a combo with this spread, sees the hits after a pause coming with {@code sight} (ms). */
    private static JumpKeyDuel.Hand hand(double spread, double sight, double late) {
        return new JumpKeyDuel.Hand() {
            @Override
            public double aim(double last, double hit, Random r) {
                boolean beat = hit - last <= 12.0D;
                double error = late + (beat ? spread : sight) * r.nextGaussian();
                return (beat ? last + 10.0D : hit) - 0.5D + error / 50.0D;
            }
        };
    }

    private static JumpKeyDuel.Hand module(double share) {
        return new JumpKeyDuel.Hand() {
            @Override
            public double module() {
                return share;
            }
        };
    }

    private static void neverConfirmed(String who, JumpKeyDuel.Hand hand, JumpKeyDuel.Fight fight, int seeds) {
        for (int seed = 0; seed < seeds; seed++) {
            for (boolean keys : new boolean[]{false, true}) {
                JumpKeyDuel.Result res = JumpKeyDuel.run(seed, hand, keys, KNOCKBACKS, fight, LIFT);
                assertEquals(0, res.confirmedE, who + ", keys " + keys + ", seed " + seed + ": VelocityE");
                assertEquals(0, res.confirmed, who + ", keys " + keys + ", seed " + seed + ": VelocityI");
            }
        }
    }

    /**
     * Who holds the jump key jumps in the tick after each landing. In a long combo a knockback lands as the next hit
     * comes, so every one of these jumps is a perfect jump reset, and none is ever early.
     */
    @Test
    void aHeldJumpKeyInALongComboIsNoJumpReset() {
        JumpKeyDuel.Hand held = new JumpKeyDuel.Hand() {
            @Override
            public boolean holds() {
                return true;
            }
        };
        neverConfirmed("held key, combo", held, combo(), 5);
        neverConfirmed("held key, recorded hits", held, recorded(), 5);
    }

    /** Pressed a little early the key is still down at the landing: the same perfect jump. */
    @Test
    void handsThatKeepTheBeatOfALongComboAreNotConfirmed() {
        for (double late : new double[]{-40.0D, 0.0D, 25.0D, 40.0D}) {
            neverConfirmed("combo, " + late + " ms late", hand(35.0D, 70.0D, late), combo(), 10);
        }
    }

    @Test
    void handsInRecordedFightsAreNotConfirmed() {
        for (double spread : new double[]{25.0D, 35.0D, 50.0D}) {
            for (double late : new double[]{-40.0D, 0.0D, 25.0D, 40.0D}) {
                neverConfirmed("spread " + spread + " ms, " + late + " ms late", hand(spread, 70.0D, late), recorded(),
                        10);
            }
        }
    }

    /** Also the jumps in the tick after a landing count once the player is seen to land without jumping. */
    @Test
    void modulesInRecordedFightsAreConfirmed() {
        for (double share : new double[]{1.0D, 0.7D, 0.5D}) {
            for (int seed = 0; seed < 20; seed++) {
                JumpKeyDuel.Result res = JumpKeyDuel.run(seed, module(share), false, KNOCKBACKS, recorded(), LIFT);
                assertTrue(res.confirmedE > 0 && res.confirmed > 0, "resets " + share + ", seed " + seed);
            }
        }
    }
}
