package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * RefillA and RefillB: the own inventory (window 0) used without opening it, or faster than a hand. See
 * {@code docs/checks/refill.md}.
 *
 * <ul>
 *   <li><b>RefillA</b>: a click ({@code C0E}) in window 0 with no {@code C16} since the inventory was last closed
 *       ({@code C0D}, the server's {@code S2E}, another window opened, respawn). {@code Minecraft.runTick} sends
 *       {@code C16 OPEN_INVENTORY_ACHIEVEMENT} right before {@code displayGuiScreen(new GuiInventory)}, so every own
 *       inventory a 1.8.9 client clicks in was announced. Refill/InventoryFill modules that move potions or soup to
 *       the hotbar without opening the screen fail it. Exact; one failure (weight 2) per closed span, the
 *       second is confirmed. A close by the server ({@code S2E}, another {@code S2D}) counts once the client answered
 *       a transaction written after it. Not judged before the first C16 or close of the session (a trace or a plugin
 *       reload may start with the inventory open), or in creative.</li>
 *   <li><b>RefillB</b>: the first click after {@code C16} came at most {@value #FAST_TICKS} client tick and
 *       {@value #FAST_MS} ms later (as ChestStealerA): the screen opens in the C16's tick, the mouse starts at its
 *       centre, and a human needs 150 ms or more to see it and reach a slot. A click pressed just before the screen
 *       appeared lands once, so a failure adds 1 and a slower first click removes {@code decay}: the third fast
 *       inventory in a row is confirmed.</li>
 * </ul>
 * O(1) per packet, no allocation unless it reports.
 */
public final class RefillChecks implements PlayerContext.WindowListener, PlayerContext.TickListener {

    static final int FAST_TICKS = 1;
    static final int FAST_MS = 110;
    private static final long MS = 1_000_000L;
    private static final int OWN_INVENTORY = 0;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck unopened = new SubCheck(CheckType.REFILL_A);
    private final SubCheck reaction = new SubCheck(CheckType.REFILL_B);

    /** The state of window 0 is known (a C16 or a close was seen). */
    private boolean known;
    private boolean announced;
    /** One RefillA failure per span without C16. */
    private boolean failedThisSpan;
    /** Client ticks since the C16, or -1 once the first click was judged. */
    private int ticksSinceOpen = -1;
    private long openNanos;
    /** Transaction written before the last server close, -1 for a client close. */
    private long serverCloseSeq = -1L;
    private long clicksJudged;
    private long opensJudged;

    public RefillChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onOpenInventory(PlayerContext player, long nanos) {
        known = true;
        announced = true;
        failedThisSpan = false;
        ticksSinceOpen = 0;
        openNanos = nanos;
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        closed(player, true);
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        closed(player, fromServer);
    }

    /** A server close counts once the client answered a transaction written after it (a click may cross it). */
    private void closed(PlayerContext player, boolean fromServer) {
        known = true;
        announced = false;
        ticksSinceOpen = -1;
        serverCloseSeq = fromServer ? player.latency().sentSequence() : -1L;
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        if (windowId != OWN_INVENTORY || !known || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        clicksJudged++;
        if (!announced) {
            if (serverCloseSeq >= 0 && player.latency().ackedSequence() <= serverCloseSeq) {
                return;
            }
            CheckSettings s = config.get().get(CheckType.REFILL_A);
            if (s.enabled && !failedThisSpan) {
                failedThisSpan = true;
                unopened.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, "clicked slot " + slot + " (mode " + mode
                        + ") in the inventory without opening it");
            }
            return;
        }
        if (ticksSinceOpen >= 0) {
            int ticks = ticksSinceOpen;
            ticksSinceOpen = -1;
            CheckSettings s = config.get().get(CheckType.REFILL_B);
            if (!s.enabled) {
                return;
            }
            opensJudged++;
            long elapsed = nanos - openNanos;
            if (ticks <= FAST_TICKS && elapsed <= FAST_MS * MS) {
                reaction.fail(player, s, sink, 0.0D, String.format("first click %d tick%s (%.0f ms) after opening the"
                        + " inventory", ticks, ticks == 1 ? "" : "s", elapsed / 1e6));
            } else {
                reaction.pass(s);
            }
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (ticksSinceOpen >= 0 && ++ticksSinceOpen > 200) {
            ticksSinceOpen = -1;
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.REFILL_A || type == CheckType.REFILL_B;
    }

    public long clicksJudged() {
        return clicksJudged;
    }

    public long opensJudged() {
        return opensJudged;
    }

    public long failures(CheckType type) {
        return sub(type).failures();
    }

    public int violations(CheckType type) {
        return sub(type).violations();
    }

    public double buffer(CheckType type) {
        return sub(type).buffer();
    }

    private SubCheck sub(CheckType type) {
        return type == CheckType.REFILL_A ? unopened : reaction;
    }
}
