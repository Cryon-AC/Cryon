package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * The player's mouse step ({@link MouseStep}), learnt from the pitch changes of calm play only: no attack within
 * {@value #CALM_TICKS} ticks before or after. An aura turns the camera around its attacks, so its turns never teach a
 * step. A turn is therefore read {@value #CALM_TICKS} ticks late. Pitch within {@value #CLAMP_GUARD} degrees of +-90 is
 * not used: a frame inside the tick may have been clamped.
 */
final class CalmMouseStep {

    static final int CALM_TICKS = 20;
    static final double CLAMP_GUARD = 15.0D;
    private static final int LINE = 2 * CALM_TICKS + 2;

    private final MouseStep mouse = new MouseStep();
    private boolean havePrev;
    private float prevPitch;
    private long tick;
    // Indexed by tick % LINE; a turn of 0 is one that is not used.
    private final boolean[] attack = new boolean[LINE];
    private final double[] turn = new double[LINE];

    /** {@code unknown}: the span since the previous flying packet is not judged; {@code forced}: the server turned it. */
    void onTick(PlayerContext player, boolean attacked, boolean unknown, boolean forced) {
        float pitch = player.self().pitch();
        boolean look = player.self().hasLook();
        int slot = (int) (tick % LINE);
        attack[slot] = attacked;
        boolean usable = havePrev && !forced && !unknown && look && Math.abs(prevPitch) < 90.0D - CLAMP_GUARD
                && Math.abs(pitch) < 90.0D - CLAMP_GUARD;
        turn[slot] = usable ? Math.abs((double) pitch - (double) prevPitch) : 0.0D;
        havePrev = look;
        prevPitch = pitch;
        learn(tick - CALM_TICKS);
        tick++;
    }

    private void learn(long t) {
        if (t < 0 || turn[(int) (t % LINE)] <= 2.0D * MouseStep.PITCH_TOLERANCE) {
            return;
        }
        for (long u = Math.max(0L, t - CALM_TICKS); u <= t + CALM_TICKS; u++) {
            if (attack[(int) (u % LINE)]) {
                return;
            }
        }
        mouse.add(turn[(int) (t % LINE)]);
        mouse.update();
    }

    /** Degrees per mouse count, or 0 while unknown. */
    double step() {
        return mouse.step();
    }
}
