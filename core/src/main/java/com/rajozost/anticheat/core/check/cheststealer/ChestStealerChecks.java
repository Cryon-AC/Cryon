package com.rajozost.anticheat.core.check.cheststealer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SlotPace;
import com.rajozost.anticheat.core.check.StackRelease;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.TickSpans;

import java.util.function.Supplier;

/**
 * ChestStealerA to D: container windows emptied faster than a hand can (D: {@link SlotPace}). See
 * {@code docs/checks/cheststealer.md}.
 */
public final class ChestStealerChecks extends CheckFamily
        implements PlayerContext.WindowListener, PlayerContext.TransactionListener,
        PlayerContext.TickListener, PlayerContext.PlaceListener {

    static final int FAST_TICKS = 1;
    static final int FAST_MS = 110;
    /** Fewest distinct shift-clicked slots in one tick that fail ChestStealerB (before the margin). */
    static final int BURST_SLOTS = 4;
    /**
     * As many where the ticks before and after took slots too : a mouse that flicks over the window with a
     * mod that takes each slot it passes (Mouse Tweaks) is spread over ticks, a stealer without delay is not.
     */
    private static final int SWEEP_SLOTS = 8;
    /** A frame that hung reads all its presses at once: one more slot for each of these ms, {@link #HUNG_SLOTS} at most. */
    private static final long HUNG_NANOS = 50_000_000L;
    private static final int HUNG_SLOTS = 10;
    /** A container block opens in the server tick that handles the click; a second covers a lagging server. */
    static final int OPEN_AFTER_CLICK_MS = 1000;
    /** ChestStealerA before the answer: the longest reaction the S2D's send time allows, in ms. One client tick. */
    static final int PRE_ANSWER_FAST_MS = 50;
    private static final long MS = 1_000_000L;
    private static final int MODE_SHIFT = 1;
    /** ChestStealerC: most aimed clicks on a new slot in {@link #RATE_TICKS} client ticks. */
    public static final int RATE_LIMIT = 15;
    static final int RATE_TICKS = 20;
    /** ChestStealerC: a window with this many counted clicks and no failure removes decay. */
    static final int RATE_PASS_CLICKS = 8;
    /**
     * Distinct shift-clicked slots of one tick whose stack is kept. A release covers one inventory (54 slots of a
     * double chest at most), plus the few presses of the tick; a tick with more is judged without excuse. Bounds the
     * scan per click and {@link #releaseItem} ({@value}^2/2 steps).
     */
    static final int TICK_CLICKS = 64;
    /** {@link #rateItems}: a counted click that is not a shift-click (pick up, number key, drop). */
    private static final int OTHER_CLICK = Integer.MIN_VALUE + 1;
    private static final int OUTSIDE = -999;
    private static final int NO_STACK = -1;
    /** {@link #releaseItem}: no release in the tick. */
    private static final int NO_ITEM_RELEASE = Integer.MIN_VALUE + 2;

    private final SubCheck reaction = sub(CheckType.CHESTSTEALER_A);
    private final SubCheck burst = sub(CheckType.CHESTSTEALER_B);
    private final SubCheck rate = sub(CheckType.CHESTSTEALER_C);
    private final SubCheck paceCheck = sub(CheckType.CHESTSTEALER_D);
    private final SlotPace pace = new SlotPace();
    private final TickSpans spans = new TickSpans();

    // ChestStealerA
    private int window = -1;
    /** Transaction written before the S2D the client has not answered past yet, or -1. */
    private long openSeq = -1;
    /** Client ticks since the client handled the window, or -1 when not yet handled / already judged. */
    private int ticksSinceOpen = -1;
    private long openNanos;
    /** When the S2D of {@link #window} was written. */
    private long openSentNanos;
    /** The transaction sent last when the server closed {@link #window} before any click in it, or -1. */
    private long closedSeq = -1;
    private long windowsJudged;
    private long lastBlockClickNanos = Long.MIN_VALUE;

    // ChestStealerB
    private final StackRelease release = new StackRelease();
    /** Distinct slots shift-clicked in the tick before, and in the one before that. */
    private int slotsBefore;
    private int slotsEarlier;
    /** The tick before took this many over the limit and waits for the tick after it, or 0; its slots and release. */
    private int over;
    private int overSlots;
    private int overReleased;
    private long lastTickNanos = Long.MAX_VALUE;
    /** This tick's distinct shift-clicked slots and the first stack each carried ({@link #NO_STACK} for none). */
    private final int[] slots = new int[TICK_CLICKS];
    private final int[] slotItems = new int[TICK_CLICKS];
    private int slotCount;
    /** More distinct slots this tick than {@link #slots} holds: no excuse. */
    private boolean slotsOverflowed;
    /** A shift-click this tick came without its item record (a trace from before 2026-11-23). */
    private boolean unknownItems;

    // ChestStealerC: counted clicks per client tick over the last RATE_TICKS ticks.
    private final int[] rateRing = new int[RATE_TICKS];
    private int rateIndex;
    private int rateSum;
    private int rateThisTick;
    /** The stack each of this tick's counted clicks carried, {@link #OTHER_CLICK} when it was not a shift-click. */
    private final int[] rateItems = new int[TICK_CLICKS];
    /** Most counted clicks in any {@value #RATE_TICKS} ticks this session, before a failure. */
    private int maxRateSum;
    private int rateWindow = Integer.MIN_VALUE;
    private int rateLastSlot = OUTSIDE;
    private int rateWindowClicks;
    private boolean rateFailed;
    private long rateWindowsJudged;

    private long rightFirst;

    public ChestStealerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.CHESTSTEALER_A, CheckType.CHESTSTEALER_B, CheckType.CHESTSTEALER_C,
                CheckType.CHESTSTEALER_D);
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        lastBlockClickNanos = nanos;
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        boolean fromBlock = lastBlockClickNanos != Long.MIN_VALUE
                && nanos - lastBlockClickNanos <= OPEN_AFTER_CLICK_MS * MS;
        lastBlockClickNanos = Long.MIN_VALUE;
        endRateWindow();
        pace.open(windowId, 0, player.window().chestSlots());
        if (!fromBlock) {
            // NPC, command or item menu: not a container block, not judged.
            window = -1;
            openSeq = -1;
            ticksSinceOpen = -1;
            return;
        }
        // A second click on the block went out before its window was there, and opens it again: the hand is on its way to
        // a slot since the first.
        boolean again = (window > 0 || closedSeq == player.latency().sentSequence())
                && (openSeq >= 0 || ticksSinceOpen >= 0);
        window = windowId;
        closedSeq = -1;
        if (again) {
            return;
        }
        openSeq = player.latency().sentSequence();
        openSentNanos = nanos;
        ticksSinceOpen = -1;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        pace.acked(player, sequence, nanos);
        if (openSeq >= 0 && sequence > openSeq) {
            openSeq = -1;
            ticksSinceOpen = 0;
            openNanos = nanos;
        }
    }

    @Override
    public void onOpenInventory(PlayerContext player, long nanos) {
        release.close();
        endRateWindow();
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        endRateWindow();
        pace.close();
        if (!fromServer) {
            release.close();
        }
        closedSeq = fromServer && window > 0 ? player.latency().sentSequence() : -1;
        window = -1;
        if (closedSeq >= 0) {
            return;
        }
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
            } else if (player.skipsTicks()) {
                if (ticksSinceOpen >= 0 || openSeq >= 0) {
                    // Its ticks are not counted: only the send time bounds the reaction.
                    judgeBeforeAnswer(player, nanos);
                }
            } else if (ticksSinceOpen >= 0) {
                // An answer that came late, behind a lost segment say, brings the click closer to it than it was.
                judgeReaction(player, ticksSinceOpen, Math.max(nanos - openNanos, longestReaction(player, nanos)));
            } else if (openSeq >= 0) {
                judgeBeforeAnswer(player, nanos);
            }
            // Only the first click of a window is a reaction.
            window = -1;
            openSeq = -1;
            ticksSinceOpen = -1;
        }
        release.click(slot, mode);
        boolean shift = mode == MODE_SHIFT && slot != OUTSIDE && slot >= 0;
        int item = player.window().clickedItem();
        judgePace(player, pace.click(player, windowId, slot, mode, item, nanos));
        countRate(player, windowId, slot, mode, shift ? item : OTHER_CLICK);
        if (!shift) {
            return;
        }
        if (item == PlayerContext.NO_ITEM) {
            unknownItems = true;
        }
        for (int i = 0; i < slotCount; i++) {
            if (slots[i] == slot) {
                if (!hasStack(slotItems[i]) && hasStack(item)) {
                    slotItems[i] = item;
                }
                return;
            }
        }
        if (slotCount < slots.length) {
            slots[slotCount] = slot;
            slotItems[slotCount] = item;
            slotCount++;
        } else {
            slotsOverflowed = true;
        }
    }

    /** A click's stack is known and not empty (old traces carry none). */
    private static boolean hasStack(int item) {
        return item != PlayerContext.NO_ITEM && item != NO_STACK && item != OTHER_CLICK;
    }

    /**
     * ChestStealerB: the item of the tick's release, the one on the most of its {@code count} distinct slots; the
     * slots whose click moved nothing go with it. {@link #NO_STACK} when only those, {@link #NO_ITEM_RELEASE} when
     * the release would span fewer than two slots (no burst to excuse). Only in a tick with two or more
     * shift-clicked slots, at most {@value #TICK_CLICKS}.
     */
    private int releaseItem(int count) {
        int best = 0;
        int item = NO_STACK;
        int empty = 0;
        for (int i = 0; i < count; i++) {
            int it = slotItems[i];
            if (!hasStack(it)) {
                empty++;
                continue;
            }
            int n = 0;
            for (int j = i; j < count; j++) {
                if (slotItems[j] == it) {
                    n++;
                }
            }
            if (n > best) {
                best = n;
                item = it;
            }
        }
        return best + empty >= 2 ? item : NO_ITEM_RELEASE;
    }

    /** ChestStealerC: a click a hand aims at a slot it did not hit last. */
    private void countRate(PlayerContext player, int windowId, int slot, int mode, int item) {
        if (windowId != rateWindow) {
            endRateWindow();
            rateWindow = windowId;
        }
        if (slot < 0 || mode > 4 || mode == 3 || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        if (slot != rateLastSlot) {
            if (rateThisTick < rateItems.length) {
                rateItems[rateThisTick] = item;
            }
            rateThisTick++;
        }
        rateLastSlot = slot;
    }

    /** ChestStealerC: the window the counted clicks were in is done. */
    private void endRateWindow() {
        if (rateWindowClicks >= RATE_PASS_CLICKS && !rateFailed) {
            CheckSettings s = settings(CheckType.CHESTSTEALER_C);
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

    /**
     * {@code releaseClicks}: of this tick's counted clicks, those of an excused release (they count as two).
     * {@code skipped}: ticks the span may hold besides its own, each an empty tick of the window.
     */
    private void judgeRate(PlayerContext player, int releaseClicks, int skipped) {
        int counted = rateThisTick - releaseClicks + Math.min(2, releaseClicks);
        rateThisTick = 0;
        for (int k = Math.min(skipped, RATE_TICKS); k > 0; k--) {
            rateSum -= rateRing[rateIndex];
            rateRing[rateIndex] = 0;
            rateIndex = (rateIndex + 1) % RATE_TICKS;
        }
        rateSum += counted - rateRing[rateIndex];
        rateRing[rateIndex] = counted;
        rateIndex = (rateIndex + 1) % RATE_TICKS;
        rateWindowClicks += counted;
        if (counted == 0 || rateFailed) {
            return;
        }
        if (rateSum > maxRateSum) {
            maxRateSum = rateSum;
        }
        CheckSettings s = settings(CheckType.CHESTSTEALER_C);
        int limit = RATE_LIMIT + (int) s.margin;
        if (!s.enabled || rateSum <= limit) {
            return;
        }
        rateFailed = true;
        rateWindowsJudged++;
        rate.fail(player, s, sink, rateSum - limit, String.format("clicked %d different slots in %d ticks in %s",
                rateSum, RATE_TICKS, rateWindow == 0 ? "the inventory" : "window " + rateWindow));
    }

    /** ChestStealerD: {@code result} is the evidence's answer to the last click. */
    private void judgePace(PlayerContext player, int result) {
        if (result == 0) {
            return;
        }
        CheckSettings s = settings(CheckType.CHESTSTEALER_D);
        if (result < 0) {
            paceCheck.pass(s);
        } else if (s.enabled) {
            paceCheck.fail(player, s, sink, 1.0D, pace.detail("a chest"));
        }
    }

    private void judgeReaction(PlayerContext player, int ticks, long elapsedNanos) {
        CheckSettings s = settings(CheckType.CHESTSTEALER_A);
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
     * The client handled the S2D no earlier than its send time plus the trip down, and the click took the trip up: the
     * time from the send to the click, less the fastest round trip, bounds the reaction from above. -1 if not known.
     */
    private long longestReaction(PlayerContext player, long nanos) {
        long floor = player.latency().floorNanos(nanos);
        return floor < 0 ? -1L : Math.max(0L, nanos - openSentNanos - floor);
    }

    /** The first click came before the client answered the transaction written after the S2D. */
    private void judgeBeforeAnswer(PlayerContext player, long nanos) {
        long bound = longestReaction(player, nanos);
        if (bound < 0 || bound > PRE_ANSWER_FAST_MS * MS) {
            return;
        }
        CheckSettings s = settings(CheckType.CHESTSTEALER_A);
        if (!s.enabled) {
            return;
        }
        windowsJudged++;
        reaction.fail(player, s, sink, 0.0D, String.format("first click at most %.0f ms after the window opened,"
                + " before the client answered past it", bound / 1e6));
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        pace.tick(player, nanos);
        int count = slotCount;
        int clicked = count;
        int releaseClicks = 0;
        int released = 0;
        if (count >= 2 && !slotsOverflowed && release.possible()) {
            // Old traces: the clicks cannot be told apart, the burst is excused whole.
            int item = unknownItems ? PlayerContext.NO_ITEM : releaseItem(count);
            if (item != NO_ITEM_RELEASE) {
                int others = 0;
                for (int i = 0; i < count; i++) {
                    if (hasStack(slotItems[i]) && slotItems[i] != item) {
                        others++;
                    }
                }
                released = count - others;
                count = others;
                int kept = Math.min(rateThisTick, rateItems.length);
                for (int i = 0; i < kept; i++) {
                    int it = rateItems[i];
                    if (it != OTHER_CLICK && (!hasStack(it) || it == item)) {
                        releaseClicks++;
                    }
                }
            }
        }
        release.endTick();
        int hung = (int) Math.min(HUNG_SLOTS, Math.max(0L, nanos - lastTickNanos - HUNG_NANOS) / HUNG_NANOS);
        lastTickNanos = nanos;
        slotCount = 0;
        slotsOverflowed = false;
        unknownItems = false;
        if (ticksSinceOpen >= 0 && ++ticksSinceOpen > 200) {
            ticksSinceOpen = -1;
        }
        if (player.camera().cameraAwayThisTick()) {
            rateThisTick = 0;
            releaseClicks = 0;
        }
        boolean oneTick = spans.next(player);
        judgeRate(player, releaseClicks, player.skipsTicks() ? player.spans().skippedBeforeTick() : 0);
        judgeBurst(player, count, released, clicked, hung, !player.camera().cameraAwayThisTick() && oneTick);
    }

    /**
     * ChestStealerB: {@code count} slots of the tick beside a release of {@code released}, {@code clicked} with it;
     * {@code hung}: slots a frame that hung may have added.
     */
    private void judgeBurst(PlayerContext player, int count, int released, int clicked, int hung, boolean known) {
        CheckSettings s = settings(CheckType.CHESTSTEALER_B);
        if (over > 0 && slotsEarlier + clicked == 0 && s.enabled) {
            failBurst(player, s, over, overSlots, overReleased);
        }
        over = 0;
        slotsEarlier = slotsBefore;
        slotsBefore = clicked;
        if (!known || !s.enabled || count < 2) {
            return;
        }
        int limit = BURST_SLOTS + (int) s.margin + hung;
        int sweep = limit + SWEEP_SLOTS - BURST_SLOTS;
        if (count >= sweep) {
            failBurst(player, s, count - limit + 1, count, released);
        } else if (count < limit) {
            burst.pass(s);
        } else {
            over = count - limit + 1;
            overSlots = count;
            overReleased = released;
        }
    }

    private void failBurst(PlayerContext player, CheckSettings s, int magnitude, int count, int released) {
        burst.fail(player, s, sink, magnitude, released == 0
                ? String.format("shift-clicked %d%s different slots in one tick", count, count == TICK_CLICKS ? "+" : "")
                : String.format("shift-clicked %d different slots in one tick besides a release of %d", count, released));
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** ChestStealerA: windows whose first click was a right click (not judged). */
    public long rightFirstClicks() {
        return rightFirst;
    }

    public long windowsJudged() {
        return windowsJudged;
    }

    /**
     * ChestStealerC: most counted clicks in any {@value #RATE_TICKS} ticks, up to the first failure of each window.
     * For {@code /ac margins}, from sessions that never failed C: the legit maximum, against {@value #RATE_LIMIT}.
     */
    public int maxRateSum() {
        return maxRateSum;
    }

    /** ChestStealerD: ways from slot to slot that were judged. */
    public long waysJudged() {
        return pace.judged();
    }

    /** ChestStealerD: what speaks against a hand, reported from {@code Evidence.FIRST} on. */
    public double paceEvidence() {
        return pace.evidence();
    }

    /** ChestStealerC: windows with a failure or with enough counted clicks to pass. */
    public long rateWindowsJudged() {
        return rateWindowsJudged;
    }
}
