package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.KeyInput;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * Network thread: the keys a 1.21.2+ client reports, tick by tick, and whether they can start a sprint. {@code
 * LocalPlayer.aiStep} starts one only while the sprint key is held, or when the forward key goes down within the double
 * tap's window after it last did ({@code sprintTriggerTime}).
 */
final class SprintKeys {

    /** Ticks {@code sprintTriggerTime} starts from, counted down before it is read: a second press counts one less. */
    private static final int WINDOW = 7;
    /** The most the option of 1.21.9+ allows. */
    private static final int LONGEST_WINDOW = 10;

    /** {@link #reported}. */
    private int reported = -1;
    /** The keys were known in the tick before: a sprint from before them has been sent. */
    private boolean known;
    private boolean forward;
    /** Ticks since the forward key last went down, and since something last may have scaled the keys. */
    private int sincePress;
    private int sinceSlow;

    /** {@link ClientTick#keys} of the last tick. */
    int reported() {
        return reported;
    }

    /**
     * At a tick, once: true if its keys start no sprint. {@code slow}: an item or the crouching pose may scale the keys
     * or have done so in the tick before. Up to 1.21.4 the forward key counts as let go then ({@code
     * hasEnoughImpulseToStartSprinting}).
     */
    boolean tick(PlayerContext player, int protocol, boolean slow) {
        if (!player.ends().read()) {
            return false;
        }
        KeyInput input = player.keys();
        if (!input.inputReported() || player.respawnPending() || player.loadingWorld()
                || player.riding().possiblyRiding(player.selfEntityId(), player.latency().ackedSequence())) {
            // A rider sends its sprint only where it steers, the rest once it stands on its feet again.
            reported = -1;
            known = false;
            forward = false;
            sincePress = 0;
            sinceSlow = 0;
            return false;
        }
        int keys = input.inputKeys();
        reported = ClientTick.reportedKeys(InputKeys.forward(keys), InputKeys.strafe(keys));
        boolean down = InputKeys.forward(keys) > 0;
        boolean press = down && !forward;
        sinceSlow = slow ? 0 : Math.min(sinceSlow + 1, LONGEST_WINDOW);
        int window = protocol >= Protocols.V1_21_9 ? LONGEST_WINDOW : WINDOW;
        boolean pressedLately = sincePress < window;
        boolean twice = press && pressedLately
                || protocol < Protocols.V1_21_5 && sinceSlow <= window && (press || pressedLately);
        boolean none = known && (keys & InputKeys.SPRINT) == 0 && !twice;
        sincePress = press ? 1 : Math.min(sincePress + 1, LONGEST_WINDOW);
        forward = down;
        known = true;
        return none;
    }
}
