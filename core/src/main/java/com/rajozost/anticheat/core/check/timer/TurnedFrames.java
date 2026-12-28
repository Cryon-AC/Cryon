package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;

import java.util.Arrays;

/**
 * 1.7 answers in every tick, so its answers do not show when a frame counted its ticks: the timer read the clock before
 * the first of them, and the next frame catches up from there, not from the last answer. This is the earliest that may
 * have been for the frame of the last tick, by the clocks its ticks proved. A frame runs at most ten ticks, and the view
 * turns only between frames. One instance per connection; ten steps per tick, no allocation.
 */
final class TurnedFrames {

    private static final int TICKS = FastTicks.CATCH_UP_TICKS;
    static final long UNKNOWN = Long.MIN_VALUE / 4;

    /** The clock that each of the last ticks proved. */
    private final long[] clocks = new long[TICKS + 1];
    private long count;
    /** Ticks since the view last turned, that one included. */
    private int sinceTurn = TICKS;
    private float yaw;
    private float pitch;
    /** Teleports and new worlds that set the view, and whether a click may have. */
    private long set;
    private boolean clicked;

    TurnedFrames() {
        Arrays.fill(clocks, UNKNOWN);
    }

    /**
     * At a tick that proves {@code clock}: how far the client's own time had certainly come with the ticks before it, if
     * it runs one per {@code length}. If the view turned since the last tick, that one was the last of its frame; if not,
     * the frame may go on with what it has left of its ten ticks.
     */
    long next(PlayerContext player, long clock, long length) {
        boolean turned = turned(player);
        long least = Long.MAX_VALUE;
        // The last tick's frame began with it, or up to nine ticks sooner, but not before the view turned.
        for (int sooner = 0; sooner < Math.min(TICKS, sinceTurn); sooner++) {
            long began = clocks[(int) Math.floorMod(count - 2L - sooner, (long) clocks.length)];
            least = Math.min(least, turned ? began : began - (TICKS - 1L - sooner) * length);
        }
        clocks[(int) (count++ % clocks.length)] = clock;
        sinceTurn = turned ? 1 : Math.min(TICKS, sinceTurn + 1);
        return least;
    }

    /** A right click on an entity: a horse turns the view of who mounts it to its own, in that tick. */
    void clicksEntity() {
        clicked = true;
    }

    /** Whether the mouse turned the view: a teleport, a new world and a horse turn it within a tick. */
    private boolean turned(PlayerContext player) {
        long sets = player.teleportAnswers() + player.respawns();
        boolean turned = (player.self().yaw() != yaw || player.self().pitch() != pitch) && sets == set && !clicked;
        yaw = player.self().yaw();
        pitch = player.self().pitch();
        set = sets;
        clicked = false;
        return turned;
    }
}
