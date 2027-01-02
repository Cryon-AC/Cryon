package com.rajozost.anticheat.core.check.automine;

/**
 * AutoMineD: a look that shakes from side to side, tick after tick, while it hardly moves up or down. Software that
 * walks and digs by itself works its yaw out anew every tick and adds a random offset, so that no two ticks look alike;
 * the pitch it leaves alone until it needs another. A hand on a mouse that turns back and forth moves both axes, and goes
 * one way for several ticks. Only a hand that clicks as fast as it can shakes too, so a window with more than
 * {@value #CLICKS} clicks says nothing.
 *
 * <p>Judged in windows of {@value #WINDOW} ticks one after another. No allocation.
 */
final class ShakenLook {

    /** {@link #tick}: no window ended, or one in which the look mostly rested. */
    static final int NONE = 0;
    static final int CALM = 1;
    static final int SHAKEN = 2;

    static final int WINDOW = 40;
    /** Ticks of the window that turned sideways alone, and of those the ones that turned back from the tick before. */
    static final int SIDEWAYS = 20;
    static final int TURNED_BACK = 10;
    /** At most one tick with a step up or down for this many sideways alone. */
    private static final int LEVEL = 3;
    /** Two a second: software holds the button. */
    static final int CLICKS = 4;
    /** A window with fewer turns says nothing of a hand either. */
    private static final int TURNS = 10;
    /** A shake is small: more than this is a turn. */
    private static final float MOST_DEGREES = 3.0F;

    private boolean looking;
    private float yaw;
    private float pitch;
    /** The last tick's turn if it was sideways alone and small, else 0. */
    private float shook;
    private int ticks;
    private int turns;
    private int sideways;
    private int back;
    private int vertical;
    private int clicks;
    /** {@link #sideways} and {@link #back} of the window that ended last, for the alert. */
    private int lastSideways;
    private int lastBack;

    /** Something else than the player's hand moved the look, or may have. */
    void lookSet() {
        looking = false;
    }

    /** A tick ended with this look; {@code clicked}: clicks of either button in it. */
    int tick(float toYaw, float toPitch, int clicked) {
        if (!looking) {
            looking = true;
            yaw = toYaw;
            pitch = toPitch;
            shook = 0.0F;
            clear();
            return NONE;
        }
        float turn = toYaw - yaw;
        boolean level = toPitch == pitch;
        yaw = toYaw;
        pitch = toPitch;
        if (turn != 0.0F || !level) {
            turns++;
        }
        if (!level) {
            vertical++;
        }
        clicks += clicked;
        boolean shakes = level && turn != 0.0F && Math.abs(turn) <= MOST_DEGREES;
        if (shakes) {
            sideways++;
            if (turn * shook < 0.0F) {
                back++;
            }
        }
        shook = shakes ? turn : 0.0F;
        return ++ticks < WINDOW ? NONE : ended();
    }

    private int ended() {
        int result = NONE;
        if (clicks <= CLICKS) {
            boolean shaken = sideways >= SIDEWAYS && back >= TURNED_BACK && sideways >= LEVEL * vertical;
            result = shaken ? SHAKEN : turns >= TURNS ? CALM : NONE;
        }
        lastSideways = sideways;
        lastBack = back;
        clear();
        return result;
    }

    private void clear() {
        ticks = 0;
        turns = 0;
        sideways = 0;
        back = 0;
        vertical = 0;
        clicks = 0;
    }

    int sideways() {
        return lastSideways;
    }

    int turnedBack() {
        return lastBack;
    }
}
