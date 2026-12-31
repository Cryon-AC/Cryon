package com.rajozost.anticheat.core.check.client;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * When a client can be asked without its player noticing. A question opens and closes a window within one frame. That
 * would close another screen, let go of the mouse buttons and lose a click, so it waits for a player who turns the mouse
 * (no screen is open then) and does nothing else.
 */
final class QuietMoment {

    /** Ticks without a step, a click, a dig, a used item or a window before a question. */
    static final int CALM_TICKS = 10;

    private long swings;
    private int calm;
    private float yaw;
    private float pitch;
    private boolean turned;

    /** After each tick: whether this is one. */
    boolean after(PlayerContext player) {
        float yawNow = player.self().yaw();
        float pitchNow = player.self().pitch();
        boolean turns = yawNow != yaw || pitchNow != pitch;
        // Two ticks in a row: a teleport turns the player in one.
        boolean byHand = turns && turned;
        turned = turns;
        yaw = yawNow;
        pitch = pitchNow;
        calm = idle(player) ? calm + 1 : 0;
        return byHand && calm >= CALM_TICKS;
    }

    private boolean idle(PlayerContext player) {
        long before = swings;
        swings = player.clicks().swings();
        return swings == before && player.self().movedSq() == 0.0D && player.self().onGround()
                && !player.self().sneaking() && !player.digs().digging() && !player.hand().serverUsesItem()
                && player.window().openWindow() < 0 && player.keys().inputKeys() == 0 && !player.selfPossiblyRiding();
    }

    /** A question was sent. */
    void used() {
        calm = 0;
    }
}
