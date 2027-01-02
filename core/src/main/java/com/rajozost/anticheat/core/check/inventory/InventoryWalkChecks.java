package com.rajozost.anticheat.core.check.inventory;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.self.ScreenKeys;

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
 * <p>
 * The one key a vanilla 1.21.9-26.1 client may hold is {@link ScreenKeys}'. It is not judged until the client was asked
 * for its debug modifier key (modern servers), and never if it is that one: InventoryWalkE tells staff once.
 */
public final class InventoryWalkChecks extends CheckFamily implements PlayerContext.TickListener {

    private final SubCheck walkC = sub(CheckType.INVENTORY_WALK_C);
    private final SubCheck debugKey = sub(CheckType.INVENTORY_WALK_E);
    private boolean toldStaff;

    /** The previous tick ended with the window certainly open and the jump key down. */
    private boolean jumpHeld;
    private long judged;
    private long keyTicks;

    public InventoryWalkChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.INVENTORY_WALK_C, CheckType.INVENTORY_WALK_E);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (!player.keys().inputReported()) {
            return;
        }
        if (!player.window().certainlyOpen()) {
            jumpHeld = false;
            return;
        }
        int keys = player.keys().inputKeys();
        int held = keys & InputKeys.screenReleases(player.protocol());
        boolean jump = (keys & InputKeys.JUMP) != 0;
        if (jump && jumpHeld) {
            held |= InputKeys.JUMP;
        }
        jumpHeld = jump;
        ScreenKeys screen = player.keys().behindScreen();
        screen.held(held);
        if (screen.mayHold(held, player.protocol())) {
            tellStaff(player, screen, held);
            return;
        }
        CheckSettings s = settings(CheckType.INVENTORY_WALK_C);
        if (!s.enabled) {
            return;
        }
        judged++;
        if (held == 0) {
            walkC.pass(s);
            return;
        }
        keyTicks++;
        walkC.failWeighted(player, s, sink, 1.0D, Integer.bitCount(held),
                "keys " + InputKeys.names(held) + " down with window " + player.window().openWindow()
                        + " open (proven by a click); a screen lets go of every key");
    }

    private void tellStaff(PlayerContext player, ScreenKeys screen, int held) {
        if (toldStaff || !screen.known() || !settings(CheckType.INVENTORY_WALK_E).enabled) {
            return;
        }
        toldStaff = true;
        debugKey.fail(player, 0.0D, "holds " + InputKeys.names(held) + " with a window open: its debug modifier key"
                + " (Options, Controls) is on the same key. The game allows it, no cheat needed");
    }

    /** Ticks judged with the window certainly open. */
    public long judged() {
        return judged;
    }

    /** Of them, ticks that ended with keys down. */
    public long keyTicks() {
        return keyTicks;
    }
}
