package com.rajozost.anticheat.core.check.cheststealer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;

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
 *       flag on an NPC menu). A first click that arrives before the client answered the transaction written after the
 *       {@code S2D} (that answer came a frame later, or the client held it back) is judged from the {@code S2D}'s send
 *       time instead: the client cannot have handled the window before it was sent plus a one-way trip, so the time
 *       from the send to the click, less the fastest round trip of the last 30 s ({@code floorNanos}), is the
 *       longest the reaction can have been. At most {@value #PRE_ANSWER_FAST_MS} ms fails like a fast first click; a
 *       longer bound proves nothing and is not judged.</li>
 *   <li><b>ChestStealerB</b> (burst): {@value #BURST_SLOTS} or more shift-clicks ({@code mode 1}) on different slots in
 *       one client tick. A hand moves the mouse between slots; butterfly clicking gives at most two presses in a tick.
 *       The one vanilla burst is shift + double-click ({@code GuiContainer.mouseReleased}: every slot holding the same
 *       item in the same inventory, in one frame, when the second press of a double click on one slot is released).
 *       Two shift-clicks on one slot within {@value #DOUBLE_CLICK_TICKS} ticks therefore excuse the next burst, but
 *       only when every click in it that carries a stack carries the same item: the release moves only slots that
 *       can merge with the stack the first press took ({@code Container.canAddItemToSlot}). A second shift-click on a
 *       slot the first one emptied costs nothing, so without this a stealer could excuse any burst.</li>
 *   <li><b>ChestStealerC</b> (rate, provisional, 2026-12-20): more than {@value #RATE_LIMIT} clicks on a new slot
 *       within {@value #RATE_TICKS} client ticks (one second), in any window. Counted are clicks a hand aims with the
 *       mouse: pick up, shift-click, number key and drop key on a slot (modes 0, 1, 2, 4); a click on the slot the
 *       previous one hit is free (butterfly repeats move nothing new), and so are drags (mode 5, one packet per slot
 *       painted) and double-click collects (mode 6). A shift double-click burst ChestStealerB excuses counts as two
 *       clicks. The limit is NoCheatPlus' {@code inventory.fastclick.limit.normal} (15 per second, GPL-3.0, see
 *       {@code CREDITS.md}), which counts every click; this one counts fewer. Counted in client ticks, so lag that
 *       bunches the packets changes nothing. One failure per window (weight 2), the second window is confirmed; a
 *       window closed after 8+ counted clicks without failing removes {@code decay}. Provisional: no legit trace of fast
 *       looting yet. Catches stealers, Refill and InvManager with a start delay and one click per tick (20 per
 *       second), which A and B miss.</li>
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
    /** ChestStealerA before the answer: the longest reaction the S2D's send time allows, in ms. One client tick. */
    static final int PRE_ANSWER_FAST_MS = 50;
    private static final long MS = 1_000_000L;
    private static final int MODE_SHIFT = 1;
    /** ChestStealerC: most aimed clicks on a new slot in {@link #RATE_TICKS} client ticks (NoCheatPlus' normal limit). */
    static final int RATE_LIMIT = 15;
    static final int RATE_TICKS = 20;
    /** ChestStealerC: a window with this many counted clicks and no failure removes decay. */
    static final int RATE_PASS_CLICKS = 8;
    private static final int OUTSIDE = -999;
    private static final int NO_STACK = -1;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck reaction = new SubCheck(CheckType.CHESTSTEALER_A);
    private final SubCheck burst = new SubCheck(CheckType.CHESTSTEALER_B);
    private final SubCheck rate = new SubCheck(CheckType.CHESTSTEALER_C);

    // ChestStealerA
    private int window = -1;
    /** Transaction written before the S2D the client has not answered past yet, or -1. */
    private long openSeq = -1;
    /** Client ticks since the client handled the window, or -1 when not yet handled / already judged. */
    private int ticksSinceOpen = -1;
    private long openNanos;
    /** When the S2D of {@link #window} was written. */
    private long openSentNanos;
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
    /** The item of this tick's shift-clicks that carry a stack ({@link #NO_STACK} for none yet), and whether two differ. */
    private int burstItem = NO_STACK;
    private boolean burstMixed;
    private long burstTicksJudged;

    // ChestStealerC: counted clicks per client tick over the last RATE_TICKS ticks.
    private final int[] rateRing = new int[RATE_TICKS];
    private int rateIndex;
    private int rateSum;
    private int rateThisTick;
    private int rateWindow = Integer.MIN_VALUE;
    private int rateLastSlot = OUTSIDE;
    private int rateWindowClicks;
    private boolean rateFailed;
    private long rateWindowsJudged;

    private long rightFirst;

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
        endRateWindow();
        if (!fromBlock) {
            // NPC, command or item menu: not a container block, not judged.
            window = -1;
            openSeq = -1;
            ticksSinceOpen = -1;
            return;
        }
        window = windowId;
        openSeq = player.latency().sentSequence();
        openSentNanos = nanos;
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
    public void onOpenInventory(PlayerContext player, long nanos) {
        endRateWindow();
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        endRateWindow();
        window = -1;
        openSeq = -1;
        ticksSinceOpen = -1;
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        if (windowId == window && window > 0) {
            if (mode == 0 && button == 1) {
                // A right click: the opening right click repeated (spam-clicking a chest, crate or menu block) lands
                // in the new screen at once. Stealers take items with left or shift clicks.
                rightFirst++;
            } else if (ticksSinceOpen >= 0) {
                judgeReaction(player, ticksSinceOpen, nanos - openNanos);
            } else if (openSeq >= 0) {
                judgeBeforeAnswer(player, nanos);
            }
            // Only the first click of a window is a reaction.
            window = -1;
            openSeq = -1;
            ticksSinceOpen = -1;
        }
        countRate(player, windowId, slot, mode);
        if (mode != MODE_SHIFT || slot == OUTSIDE || slot < 0) {
            return;
        }
        int item = player.clickedItem();
        if (item != PlayerContext.NO_ITEM && item != NO_STACK) {
            if (burstItem == NO_STACK) {
                burstItem = item;
            } else if (item != burstItem) {
                burstMixed = true;
            }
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

    /** ChestStealerC: a click a hand aims at a slot it did not hit last. */
    private void countRate(PlayerContext player, int windowId, int slot, int mode) {
        if (windowId != rateWindow) {
            endRateWindow();
            rateWindow = windowId;
        }
        if (slot < 0 || mode > 4 || mode == 3 || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        if (slot != rateLastSlot) {
            rateThisTick++;
        }
        rateLastSlot = slot;
    }

    /** ChestStealerC: the window the counted clicks were in is done. */
    private void endRateWindow() {
        if (rateWindowClicks >= RATE_PASS_CLICKS && !rateFailed) {
            CheckSettings s = config.get().get(CheckType.CHESTSTEALER_C);
            if (s.enabled) {
                rateWindowsJudged++;
                rate.pass(s);
            }
        }
        rateWindow = Integer.MIN_VALUE;
        rateLastSlot = OUTSIDE;
        rateWindowClicks = 0;
        rateFailed = false;
    }

    private void judgeRate(PlayerContext player, boolean burstExcused) {
        int counted = burstExcused ? Math.min(2, rateThisTick) : rateThisTick;
        rateThisTick = 0;
        rateSum += counted - rateRing[rateIndex];
        rateRing[rateIndex] = counted;
        rateIndex = (rateIndex + 1) % RATE_TICKS;
        rateWindowClicks += counted;
        if (counted == 0 || rateFailed) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.CHESTSTEALER_C);
        int limit = RATE_LIMIT + (int) s.margin;
        if (!s.enabled || rateSum <= limit) {
            return;
        }
        rateFailed = true;
        rateWindowsJudged++;
        rate.fail(player, s, sink, rateSum - limit, String.format("clicked %d different slots in %d ticks in %s",
                rateSum, RATE_TICKS, rateWindow == 0 ? "the inventory" : "window " + rateWindow));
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

    /**
     * The first click came before the client answered the transaction written after the S2D. The client handled the
     * S2D no earlier than its send time plus the trip down, and the click took the trip up: the time from the send to
     * the click, less the fastest round trip, bounds the reaction from above.
     */
    private void judgeBeforeAnswer(PlayerContext player, long nanos) {
        long floor = player.latency().floorNanos(nanos);
        if (floor < 0) {
            return;
        }
        long bound = nanos - openSentNanos - floor;
        if (bound > PRE_ANSWER_FAST_MS * MS) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.CHESTSTEALER_A);
        if (!s.enabled) {
            return;
        }
        windowsJudged++;
        reaction.fail(player, s, sink, 0.0D, String.format("first click at most %.0f ms after the window opened,"
                + " before the client answered past it", Math.max(0L, bound) / 1e6));
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        int count = slotCount;
        slotCount = 0;
        boolean mixed = burstMixed;
        burstItem = NO_STACK;
        burstMixed = false;
        if (ticksSinceOpen >= 0 && ++ticksSinceOpen > 200) {
            ticksSinceOpen = -1;
        }
        boolean excused = false;
        if (doubleClickArmed && count >= 2) {
            doubleClickArmed = false;
            excused = !mixed;
        }
        tick++;
        if (player.cameraAwayThisTick()) {
            rateThisTick = 0;
        }
        judgeRate(player, excused);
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
        return type == CheckType.CHESTSTEALER_A || type == CheckType.CHESTSTEALER_B
                || type == CheckType.CHESTSTEALER_C;
    }
    /** ChestStealerA: windows whose first click was a right click (not judged). */
    public long rightFirstClicks() {
        return rightFirst;
    }


    public long windowsJudged() {
        return windowsJudged;
    }

    public long burstTicksJudged() {
        return burstTicksJudged;
    }

    /** ChestStealerC: windows with a failure or with enough counted clicks to pass. */
    public long rateWindowsJudged() {
        return rateWindowsJudged;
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
        return type == CheckType.CHESTSTEALER_A ? reaction : type == CheckType.CHESTSTEALER_B ? burst : rate;
    }
}
