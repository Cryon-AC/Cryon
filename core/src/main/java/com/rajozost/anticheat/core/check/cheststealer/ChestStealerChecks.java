package com.rajozost.anticheat.core.check.cheststealer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * ChestStealerA and ChestStealerB: container windows emptied faster than a hand can. See
 * {@code docs/checks/cheststealer.md}.
 *
 * <ul>
 *   <li><b>ChestStealerA</b> (reaction): the first click in a container window the server opened ({@code S2D}) came
 *       at most {@value #FAST_TICKS} client tick and {@value #FAST_MS} ms after the client handled the window. The
 *       client handles {@code S2D} and answers the transaction written after it in one frame, and reads the mouse in
 *       {@code runTick} afterwards (as AutoFishA). A human needs to see the window and move the mouse to a slot: 150 ms
 *       or more. One fast first click can be a click pressed just before the window appeared (LWJGL queues it), so a
 *       failure adds 1 and a slower first click removes {@code decay}: the third fast window in a row is
 *       confirmed. Only a window the server opened within {@value #OPEN_AFTER_CLICK_MS} ms after a block click
 *       ({@code C08} with a face: a chest, furnace, hopper ...) is judged. A plugin menu opened from an NPC
 *       ({@code C02} interact), a command or an item in the air comes with no block click, and the server may open
 *       it at once after the click that led to it, so a fast first click there is no proof (the owner, 2026-11-22: false
 *       flag on an NPC menu).</li>
 *   <li><b>ChestStealerB</b> (burst): {@value #BURST_SLOTS} or more shift-clicks ({@code mode 1}) on different slots in
 *       one client tick. A hand moves the mouse between slots; butterfly clicking gives at most two presses in a tick.
 *       The one vanilla burst is shift + double-click ({@code GuiContainer.mouseReleased}: every slot holding the same
 *       item in the same inventory, in one frame, when the second press of a double click on one slot is released).
 *       Two shift-clicks on one slot within {@value #DOUBLE_CLICK_TICKS} ticks therefore excuse the next burst.</li>
 * </ul>
 * O(1) per packet, no allocation unless it reports.
 */
public final class ChestStealerChecks implements PlayerContext.WindowListener, PlayerContext.TransactionListener,
        PlayerContext.TickListener, PlayerContext.PlaceListener {

    static final int FAST_TICKS = 1;
    static final int FAST_MS = 110;
    /** Fewest distinct shift-clicked slots in one tick that fail ChestStealerB (before the margin). */
    static final int BURST_SLOTS = 4;
    /** 250 ms double-click time, generously in client ticks. */
    static final int DOUBLE_CLICK_TICKS = 6;
    /** A container block opens in the server tick that handles the click; a second covers a lagging server. */
    static final int OPEN_AFTER_CLICK_MS = 1000;
    private static final long MS = 1_000_000L;
    private static final int MODE_SHIFT = 1;
    private static final int OUTSIDE = -999;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck reaction = new SubCheck(CheckType.CHESTSTEALER_A);
    private final SubCheck burst = new SubCheck(CheckType.CHESTSTEALER_B);

    // ChestStealerA
    private int window = -1;
    /** Transaction written before the S2D the client has not answered past yet, or -1. */
    private long openSeq = -1;
    /** Client ticks since the client handled the window, or -1 when not yet handled / already judged. */
    private int ticksSinceOpen = -1;
    private long openNanos;
    private long windowsJudged;
    private long lastBlockClickNanos = Long.MIN_VALUE;

    // ChestStealerB
    private long tick;
    private final int[] slots = new int[BURST_SLOTS + 8];
    private int slotCount;
    private int lastShiftSlot = OUTSIDE;
    private long lastShiftTick = Long.MIN_VALUE;
    /** A double click on one slot was seen; its release may send one burst. */
    private boolean doubleClickArmed;
    private long burstTicksJudged;

    public ChestStealerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        lastBlockClickNanos = nanos;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        boolean fromBlock = lastBlockClickNanos != Long.MIN_VALUE
                && nanos - lastBlockClickNanos <= OPEN_AFTER_CLICK_MS * MS;
        lastBlockClickNanos = Long.MIN_VALUE;
        if (!fromBlock) {
            // NPC, command or item menu: not a container block, not judged.
            window = -1;
            openSeq = -1;
            ticksSinceOpen = -1;
            return;
        }
        window = windowId;
        openSeq = player.latency().sentSequence();
        ticksSinceOpen = -1;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (openSeq >= 0 && sequence > openSeq) {
            openSeq = -1;
            ticksSinceOpen = 0;
            openNanos = nanos;
        }
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        window = -1;
        openSeq = -1;
        ticksSinceOpen = -1;
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        if (windowId == window && window > 0) {
            if (ticksSinceOpen >= 0) {
                judgeReaction(player, ticksSinceOpen, nanos - openNanos);
            }
            // Only the first click of a window is a reaction; a click before the client was proven to have handled
            // the window (its answer may come a frame later) is not judged.
            window = -1;
            openSeq = -1;
            ticksSinceOpen = -1;
        }
        if (mode != MODE_SHIFT || slot == OUTSIDE || slot < 0) {
            return;
        }
        if (button == 0 && slot == lastShiftSlot && tick - lastShiftTick <= DOUBLE_CLICK_TICKS) {
            doubleClickArmed = true;
        }
        lastShiftSlot = slot;
        lastShiftTick = tick;
        for (int i = 0; i < slotCount; i++) {
            if (slots[i] == slot) {
                return;
            }
        }
        if (slotCount < slots.length) {
            slots[slotCount++] = slot;
        }
    }

    private void judgeReaction(PlayerContext player, int ticks, long elapsedNanos) {
        CheckSettings s = config.get().get(CheckType.CHESTSTEALER_A);
        if (!s.enabled) {
            return;
        }
        windowsJudged++;
        if (ticks <= FAST_TICKS && elapsedNanos <= FAST_MS * MS) {
            reaction.fail(player, s, sink, 0.0D, String.format("first click %d tick%s (%.0f ms) after the window opened",
                    ticks, ticks == 1 ? "" : "s", elapsedNanos / 1e6));
        } else {
            reaction.pass(s);
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        int count = slotCount;
        slotCount = 0;
        if (ticksSinceOpen >= 0 && ++ticksSinceOpen > 200) {
            ticksSinceOpen = -1;
        }
        boolean excused = doubleClickArmed && count >= 2;
        if (excused) {
            doubleClickArmed = false;
        }
        tick++;
        if (count == 0 || player.cameraAwayThisTick()) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.CHESTSTEALER_B);
        if (!s.enabled || count < 2 || excused) {
            return;
        }
        burstTicksJudged++;
        int limit = BURST_SLOTS + (int) s.margin;
        if (count >= limit) {
            burst.fail(player, s, sink, count - limit + 1, String.format(
                    "shift-clicked %d%s different slots in one tick", count, count == slots.length ? "+" : ""));
        } else {
            burst.pass(s);
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.CHESTSTEALER_A || type == CheckType.CHESTSTEALER_B;
    }

    public long windowsJudged() {
        return windowsJudged;
    }

    public long burstTicksJudged() {
        return burstTicksJudged;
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
        return type == CheckType.CHESTSTEALER_A ? reaction : burst;
    }
}
