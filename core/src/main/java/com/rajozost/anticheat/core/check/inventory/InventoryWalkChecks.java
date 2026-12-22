package com.rajozost.anticheat.core.check.inventory;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * InventoryWalkC for 1.21.2+ clients whose keys are reported ({@code PlayerContext.inputKeys}, read before ViaVersion),
 * the version branch that needs no movement engine (1.8.9's is in {@code PredictionChecks}). Decompiled 1.21.11: any
 * screen lets go of every key ({@code Minecraft.setScreen}: {@code KeyMapping.releaseAll}), and while one is open a key
 * press never reaches a key mapping ({@code KeyboardHandler.keyPress} sets them only without a screen), so the keys a
 * tick sends ({@code LocalPlayer.tick}, before its movement packet) are all up. A click proves the window open
 * ({@code PlayerContext.windowCertainlyOpen}); the screen opened before the click, so every tick that ends after it ran
 * with the screen open, until the client's own close ({@code C0D}) or the server's ({@code S2E}, as sent).
 * <p>
 * Held keys at the end of such a tick are InventoryMove. Movement keys always count; the jump key only from the second
 * tick in a row (auto-jump presses it for one tick, {@code LocalPlayer.aiStep: input.makeJump()}, armed before the
 * screen opened); the sneak and sprint keys only from 1.21.9, before which a toggled one stays down behind a screen
 * ({@code ToggleKeyMapping.release} lets go of it from 1.21.9).
 */
public final class InventoryWalkChecks implements PlayerContext.TickListener {

    static final int MOVE_KEYS = InputKeys.FORWARD | InputKeys.BACKWARD | InputKeys.LEFT | InputKeys.RIGHT;
    static final int TOGGLE_KEYS = InputKeys.SHIFT | InputKeys.SPRINT;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck walkC = new SubCheck(CheckType.INVENTORY_WALK_C);

    /** The previous tick ended with the window certainly open and the jump key down. */
    private boolean jumpHeld;
    private long judged;
    private long keyTicks;

    public InventoryWalkChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    /** The keys ({@code InputKeys}) a client of this 1.21.2+ protocol cannot hold in a tick with any screen open. */
    public static int screenReleases(int protocol) {
        return MOVE_KEYS | (protocol >= Protocols.V1_21_9 ? TOGGLE_KEYS : 0);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (!player.inputReported()) {
            return;
        }
        if (!player.windowCertainlyOpen()) {
            jumpHeld = false;
            return;
        }
        CheckSettings s = config.get().get(CheckType.INVENTORY_WALK_C);
        if (!s.enabled) {
            return;
        }
        int keys = player.inputKeys();
        int held = keys & screenReleases(player.protocol());
        boolean jump = (keys & InputKeys.JUMP) != 0;
        if (jump && jumpHeld) {
            held |= InputKeys.JUMP;
        }
        jumpHeld = jump;
        judged++;
        if (held == 0) {
            walkC.pass(s);
            return;
        }
        keyTicks++;
        walkC.failWeighted(player, s, sink, 1.0D, Integer.bitCount(held),
                "keys " + InputKeys.names(held) + " down with window " + player.openWindow()
                        + " open (proven by a click); a screen lets go of every key");
    }

    /** Ticks judged with the window certainly open. */
    public long judged() {
        return judged;
    }

    /** Of them, ticks that ended with keys down. */
    public long keyTicks() {
        return keyTicks;
    }

    public long failures() {
        return walkC.failures();
    }

    public int violations() {
        return walkC.violations();
    }

    public double buffer() {
        return walkC.buffer();
    }
}
