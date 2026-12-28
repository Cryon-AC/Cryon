package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VelocityE, G and I on clients whose frames are longer than a tick or hang ({@link FrameDuel}): a knockback's tick then
 * holds the clicks and keys of the whole frame, and the ticks beside it none. Until 2026-12-28 that looked like a hit or
 * a jump aimed at the knockback, and so did two knockbacks in one tick, counted as two resets.
 */
class SlowFramesTest {

    private static final int FIGHTS = 10;
    private static final int KNOCKBACKS = 300;
    /** Skips idle ticks. */
    private static final int V1_12_2 = 340;

    /** Far enough apart to stand on the ground again before the next one. */
    private static final JumpKeyDuel.Fight SPACED = r -> 14 + r.nextInt(12);
    private static final Map<String, FrameDuel.Frames> SLOW = new LinkedHashMap<>();
    private static final Map<String, FrameDuel.Frames> FAST = new LinkedHashMap<>();

    static {
        SLOW.put("30 fps", FrameDuel.fps(30.0D));
        SLOW.put("25 fps", FrameDuel.fps(25.0D));
        SLOW.put("15 fps", FrameDuel.fps(15.0D));
        SLOW.put("12 fps", FrameDuel.fps(12.0D));
        SLOW.put("10 fps", FrameDuel.fps(10.0D));
        SLOW.put("60 fps, 3 % hang", FrameDuel.stutters(60.0D, 0.03D, 100.0D, 250.0D));
        SLOW.put("40 fps, 10 % hang", FrameDuel.stutters(40.0D, 0.10D, 80.0D, 150.0D));
        FAST.put("60 fps", FrameDuel.fps(60.0D));
        FAST.put("30 fps", FrameDuel.fps(30.0D));
        FAST.put("25 fps", FrameDuel.fps(25.0D));
        FAST.put("20 fps", FrameDuel.fps(20.0D));
        FAST.put("60 fps, 3 % hang", FrameDuel.stutters(60.0D, 0.03D, 100.0D, 250.0D));
    }

    /** In how many fights each of {@code types} was confirmed. */
    private static int[] confirmed(Consumer<FrameDuel> setup, CheckType... types) {
        FrameDuel[] fights = IntStream.range(0, FIGHTS).mapToObj(seed -> {
            FrameDuel duel = new FrameDuel();
            setup.accept(duel);
            return duel.run(seed, KNOCKBACKS);
        }).toArray(FrameDuel[]::new);
        return Arrays.stream(types).mapToInt(type -> (int) Arrays.stream(fights)
                .filter(duel -> duel.confirmed(type) > 0).count()).toArray();
    }

    private static final int[] NONE = {0, 0};
    private static final int[] ALL = {FIGHTS, FIGHTS};

    /**
     * Sees the hits coming to within 50 ms (one standard deviation, {@code docs/checks/velocity.md}) and presses {@code
     * late} ms after them.
     */
    private static JumpKeyDuel.Hand hand(double late) {
        return new JumpKeyDuel.Hand() {
            @Override
            public double aim(double hit, Random r) {
                return hit - 0.5D + (late + 50.0D * r.nextGaussian()) / 50.0D;
            }
        };
    }

    @ParameterizedTest
    @ValueSource(ints = {Protocols.V1_8, V1_12_2})
    void aFastClickerIsNoHitModule(int protocol) {
        SLOW.forEach((name, frames) -> assertEquals(0, confirmed(duel -> {
            duel.protocol = protocol;
            duel.still = 0.4D;
            duel.frames = frames;
            duel.cps = 13.0D;
        }, CheckType.VELOCITY_G)[0], name));
    }

    @ParameterizedTest
    @ValueSource(ints = {Protocols.V1_8, V1_12_2})
    void aHitModuleIsStillFound(int protocol) {
        FAST.forEach((name, frames) -> assertEquals(FIGHTS, confirmed(duel -> {
            duel.protocol = protocol;
            duel.still = 0.4D;
            duel.frames = frames;
            duel.cps = 9.0D;
            duel.hitModule = 0.8D;
        }, CheckType.VELOCITY_G)[0], name));
    }

    @ParameterizedTest
    @ValueSource(ints = {Protocols.V1_8, V1_12_2, Protocols.V1_21_11})
    void aHandThatTimesItsJumpsIsNoModule(int protocol) {
        SLOW.forEach((name, frames) -> {
            int[] confirmed = confirmed(duel -> {
                duel.protocol = protocol;
                duel.still = 0.4D;
                duel.frames = frames;
                duel.fight = SPACED;
                duel.jumps = hand(0.0D);
            }, CheckType.VELOCITY_E, CheckType.VELOCITY_I);
            assertEquals(0, confirmed[0], name);
            // A frame of 83 ms holds most of what such a good hand presses for a hit: half of them failed before.
            assertTrue(confirmed[1] <= (name.equals("12 fps") ? 1 : 0), name + " " + confirmed[1]);
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {Protocols.V1_8, V1_12_2, Protocols.V1_21_11})
    void aJumpModuleIsStillFound(int protocol) {
        FAST.forEach((name, frames) -> assertArrayEquals(ALL, confirmed(duel -> {
            duel.protocol = protocol;
            duel.still = 0.4D;
            duel.frames = frames;
            duel.fight = SPACED;
            duel.jumpModule = 1.0D;
        }, CheckType.VELOCITY_E, CheckType.VELOCITY_I), name));
        FAST.forEach((name, frames) -> assertEquals(FIGHTS, confirmed(duel -> {
            duel.protocol = protocol;
            duel.still = 0.4D;
            duel.frames = frames;
            duel.fight = SPACED;
            duel.jumpModule = 0.6D;
        }, CheckType.VELOCITY_I)[0], name + ", 60 %"));
    }

    /** Two or three attackers in one server tick, or a plugin that sends its own velocity after the server's. */
    @Test
    void severalKnockbacksInOneTickAreOneReset() {
        assertArrayEquals(NONE, confirmed(duel -> {
            duel.lifts = new int[] {2880, 2880, 2880};
            duel.fight = SPACED;
            duel.jumps = hand(25.0D);
        }, CheckType.VELOCITY_E, CheckType.VELOCITY_I));
    }

    /** The second velocity lifts exactly as a jump does (0.42), and the player never jumps. */
    @Test
    void aVelocityLikeAJumpIsNoReset() {
        assertArrayEquals(NONE, confirmed(duel -> {
            duel.lifts = new int[] {2880, 3360};
            duel.fight = SPACED;
        }, CheckType.VELOCITY_E, CheckType.VELOCITY_I));
    }

    /** Until 2026-12-28 the reset of one knockback was the early jump of the next, a few ticks later. */
    @Test
    void aJumpModuleIsFoundWhenHitInPairs() {
        for (int gap = 1; gap <= 3; gap++) {
            int apart = gap;
            assertEquals(FIGHTS, confirmed(duel -> {
                int[] hits = {0};
                duel.fight = r -> hits[0]++ % 2 == 0 ? apart : SPACED.next(r);
                duel.jumpModule = 1.0D;
            }, CheckType.VELOCITY_E)[0], apart + " ticks apart");
        }
    }

    /** A client that skips idle ticks shows in its answers that a long wait was no long frame. */
    @Test
    void anAnswerInBetweenShowsAnIdleTick() {
        InputTime time = new InputTime();
        long tick = 50_000_000L;
        assertEquals(0L, time.onTick(tick, true));
        assertEquals(tick, time.onTick(2L * tick, true));
        time.onAnswer(4L * tick);
        assertEquals(2L * tick, time.onTick(4L * tick, true), "answered in the tick's own frame");
        time.onAnswer(7L * tick);
        time.onAnswer(8L * tick);
        assertEquals(tick, time.onTick(8L * tick, true));
        assertEquals(4L * tick, time.sinceLast());
        time.onAnswer(11L * tick);
        assertEquals(4L * tick, time.onTick(12L * tick, false), "this client sends every tick");
        time.onAnswer(12L * tick + tick);
        assertEquals(tick + tick / 2L, time.onTick(13L * tick + tick / 2L, true), "too short for a skipped tick");
    }
}
