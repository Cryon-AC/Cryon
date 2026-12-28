package com.rajozost.anticheat.replay.clip;

import java.util.Collections;
import java.util.List;

/**
 * The seconds around a flag, ready to be shown: one frame per client tick of the flagged player, with every player it
 * fought where its own client had them. Made by {@link ClipReader}; never changes.
 */
public final class FightClip {

    /** A flag that fired in a frame. */
    public static final class Flag {
        public final int frame;
        public final String check;
        public final boolean confirmed;
        public final String detail;

        Flag(int frame, String check, boolean confirmed, String detail) {
            this.frame = frame;
            this.check = check;
            this.confirmed = confirmed;
            this.detail = detail;
        }
    }

    public static final int FRAMES_PER_SECOND = 20;

    /** The flagged player's name. */
    public final String player;
    /** Where the fight was; null in a replay saved before 2026-12-28. */
    public final String world;
    public final int frames;
    /** The frame of the flag the replay was saved for. */
    public final int focus;
    /** The flagged player first, then the players it fought, the one it hit most first. */
    public final List<Figure> figures;
    public final List<Flag> flags;
    /** Per frame: the reach of the hit in it ({@link #hit}). */
    private final float[] hits;
    /** Per frame: the ping in milliseconds, -1 before it is known. */
    private final int[] pings;

    FightClip(String player, String world, int frames, int focus, List<Figure> figures, List<Flag> flags, float[] hits,
              int[] pings) {
        this.player = player;
        this.world = world;
        this.frames = frames;
        this.focus = focus;
        this.figures = Collections.unmodifiableList(figures);
        this.flags = Collections.unmodifiableList(flags);
        this.hits = hits;
        this.pings = pings;
    }

    /**
     * The frame's longest hit as the checks measure it: blocks from the eye to the hit box along the look, negative (to
     * the nearest point of the box) if the look passed it, NaN without a hit whose distance is known.
     */
    public float hit(int frame) {
        return hits[frame];
    }

    public int ping(int frame) {
        return pings[frame];
    }

    /** Swings of the flagged player in the second up to {@code frame}. */
    public int clicksPerSecond(int frame) {
        return figures.get(0).count(Figure.SWING, Math.max(0, frame - FRAMES_PER_SECOND + 1), frame + 1);
    }
}
