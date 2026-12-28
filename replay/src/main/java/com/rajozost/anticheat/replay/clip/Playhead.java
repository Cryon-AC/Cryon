package com.rajozost.anticheat.replay.clip;

/** Where the playing of a {@link FightClip} is: moves on once per server tick, at full speed, slower or not at all. */
public final class Playhead {

    /** Ticks per frame when slowed down. */
    public static final int SLOW = 4;

    private final int frames;
    private int frame;
    /** Ticks since {@link #frame} was reached; below {@link #SLOW}. */
    private int part;
    private boolean paused;
    private boolean slow;

    public Playhead(int frames) {
        this.frames = frames;
    }

    /** One tick on: the frame reached by it, or -1 if it is the same as before. */
    public int advance() {
        if (paused || atEnd()) {
            return -1;
        }
        if (slow && ++part < SLOW) {
            return -1;
        }
        part = 0;
        return ++frame;
    }

    public void restart() {
        frame = 0;
        part = 0;
        paused = false;
    }

    public void togglePause() {
        paused = !paused;
    }

    public void toggleSlow() {
        slow = !slow;
        part = 0;
    }

    public int frame() {
        return frame;
    }

    /** How far it is on the way to the next frame, 0 to 1. */
    public double between() {
        return atEnd() ? 0.0D : (double) part / SLOW;
    }

    public boolean atEnd() {
        return frame >= frames - 1;
    }

    public boolean paused() {
        return paused;
    }

    public boolean slow() {
        return slow;
    }
}
