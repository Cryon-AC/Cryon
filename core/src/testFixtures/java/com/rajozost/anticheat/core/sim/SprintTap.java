package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * A 1.21.2+ client's double tap of the forward key ({@code LocalPlayer.aiStep}, {@code sprintTriggerTime}): the second
 * press within the window starts the sprint without the sprint key. Up to 1.21.4 a press is judged by the impulse after
 * the item and the crouching pose scaled it, and only on the ground; from 1.21.5 by the keys alone.
 */
public final class SprintTap {

    /** {@code Options.sprintWindow}: 7 on every release, 0-10 from 1.21.9. */
    int window = 7;
    private final boolean byKeys;
    private int trigger;
    private boolean pressed;

    public SprintTap(int protocol) {
        byKeys = protocol >= Protocols.V1_21_5;
    }

    /**
     * One tick: true if it starts a sprint. {@code canStart}: {@code canStartSprinting}; {@code shift}: the shift key of
     * the tick before; {@code impulse}: the forward key as the item and the pose left it.
     */
    public boolean tick(boolean canStart, boolean onGround, boolean shift, boolean item, boolean sprintKey,
                        int forward, float impulse) {
        boolean before = pressed;
        pressed = byKeys ? forward > 0 : impulse >= 0.8F;
        trigger = Math.max(trigger - 1, 0);
        if (shift || item || byKeys && forward < 0) {
            trigger = 0;
        }
        if (!canStart || before || !byKeys && (!onGround || shift)) {
            return false;
        }
        if (trigger > 0) {
            return true;
        }
        trigger = byKeys || !sprintKey ? window : 0;
        return false;
    }
}
