package com.rajozost.anticheat.core.check.autotool;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.fastbreak.BreakSpeed;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * AutoToolA: the hotbar switched to the tool for the block in the very tick digging started, dig after dig. See
 * {@code docs/checks/autotool.md}.
 *
 * <p>The 1.8.9 client sends {@code C09} from {@code syncCurrentPlayItem} right before the {@code C07} START of a click
 * when the number key (or scroll) came in the same tick; a hand mostly picks the tool a tick or more before it clicks.
 * AutoTool hooks the dig start and switches in that tick every time. Judged are fresh starts (no {@code ABORT} in the
 * same tick: switching while holding the button on a block aborts and restarts it) that came with a slot change in the
 * last {@value #RECENT_TICKS} ticks; a switch to a better tool in the tick after a fresh START, which restarts the same
 * block ({@code C09}, ABORT, START: {@code onPlayerDamageBlock} syncs the slot first), counts as switched at the start
 * too (AutoTool that switches on the dig, a tick late); a start counts as "switched in the same tick" only when the
 * item dug with breaks the block faster than a hand. {@value #STREAK} such starts in a row fail, every further one too; one start whose
 * switch came earlier ends the streak. Corpus and archive: legit maximum 1 in a row (33 switched digs).
 *
 * <p>1.9+ clients ({@code docs/CLIENT-1.9.md}): from 1.14 {@code startDestroyBlock} sends START without syncing the
 * slot, so a number key in the click's tick sends its {@code C09} after the START (from {@code continueDestroyBlock}),
 * and a {@code C09} before a fresh START is a scroll of the frames before the tick or a module that switches on the dig
 * (as on 1.8.9). A switch while the button holds sends {@code C09}, ABORT, START, as on 1.8.9. A client that skips idle ticks may send a switch and a later tick's START between two flying
 * packets: a switch is taken as the START's own only where the span is certainly one tick ({@link
 * PlayerContext#tickGapAt}); otherwise the start is not judged. O(1) per packet, no allocation unless it reports.
 *
 * <p>AutoToolB: the hotbar switched to another slot in the very tick of a hit on a player, hit after hit, faster or
 * steadier than a hand (AutoWeapon, attribute and axe swap macros: the server takes the enchantments of the item in hand
 * at the hit and the damage of the one it ticked with; and a switch at every hit keeps a 1.9+ client's attack charge
 * unknown, {@code AttackCharge}). A hit after another slot's item was used since the last hit (a rod, food, a block) does
 * not count. The switch alone is no proof: a practised hand presses the key with the click at every timed hit (attribute
 * swapping), and a key up to a tick early sends its {@code C09} in the click's tick too. What no hand does:
 * <ul>
 *   <li><b>Fast</b>: {@code margin} (14) or more of the last {@value #HIT_WINDOW} hits switched, all within
 *       {@value #FAST_TICKS} ticks (over 6 hits a second, each with its key). A hand that plays with the wheel while it
 *       clicks (7 notches and 10 clicks a second) reaches 13.</li>
 *   <li><b>Steady</b>: the switch away again comes the same number of ticks after the hit, hit after hit. Two presses
 *       {@code x} ms apart are always {@code floor} or {@code ceil} of {@code x / 50} ticks apart, whichever the ticks'
 *       phase says, so a hand whose gap spreads by only 5 ms still leaves its usual count at one hit in thirteen
 *       ({@link #HAND_SAME}). A run is weighed against that hand; about {@value #STEADY_HITS} hits with one count fail.</li>
 * </ul>
 * Every bundled and archived trace: 21 of 53,232 hits came in a switch's tick. A 1.9+ client's switch is the hit's own
 * where the span is one tick ({@link PlayerContext#likelyGap}); otherwise the hit is not counted.
 */
public final class AutoToolChecks implements PlayerContext.FlagListener, PlayerContext.DigListener,
        PlayerContext.PlaceListener, PlayerContext.TickListener {

    /** Same-tick switched digs in a row that fail (before the margin); legit traces at most 1. */
    static final int STREAK = 2;
    /** A slot change at most this many ticks before a start makes it a "switched" dig. */
    static final int RECENT_TICKS = 20;
    /** AutoToolB: hits on players looked at. */
    public static final int HIT_WINDOW = 16;
    /** AutoToolB: the most ticks the last {@value #HIT_WINDOW} hits may take for each to be too fast for a key of its own. */
    static final int FAST_TICKS = 48;
    /** AutoToolB: the largest share of its switches back a hand can make after its usual number of ticks. */
    static final double HAND_SAME = 0.92D;
    /** AutoToolB: hits in a row with one count that fail: {@link #HAND_SAME} to the power of it is about 1 in 9,000. */
    public static final int STEADY_HITS = 110;
    /** What a hit with another count takes from the run: a module misses its own count at most once in 50 hits. */
    private static final double STEADY_MISS = Math.log((1.0D - HAND_SAME) / 0.02D) / Math.log(0.98D / HAND_SAME);
    /** A switch back later than this is not the hit's. */
    private static final int MAX_BACK_TICKS = 40;
    private static final long NEVER = Long.MIN_VALUE / 2;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck sub = new SubCheck(CheckType.AUTOTOOL_A);
    private final SubCheck swaps = new SubCheck(CheckType.AUTOTOOL_B);

    private long tick;
    private int slot = -1;
    private long switchTick = NEVER;
    private boolean switchedThisTick;
    private boolean abortThisTick;
    private boolean pendingStart;
    /** The START of this tick came with an ABORT before it (the held button restarted the block). */
    private boolean pendingRestart;
    /** The span up to the START may hold more ticks than its own (a client that skips idle ticks). */
    private boolean pendingGap;
    // A fresh START without a same-tick switch, judged at the end of the next tick (a switch then may still belong).
    private boolean held;
    private long heldTick;
    private int heldX;
    private int heldY;
    private int heldZ;
    private int heldBlock;
    private double heldDamage;
    private boolean heldRecent;
    /** The held START's span was certainly one tick (its restart a span later is then a tick later). */
    private boolean heldExact;
    private int streak;
    private int longestStreak;
    private long judged;
    // AutoToolB.
    /** The item in hand was used or dug with since the switch to it. */
    private boolean usedInSlot;
    /** Another slot's item was used since the last hit: the reason for the switch. */
    private boolean usedOtherSlot;
    private boolean hitThisTick;
    private boolean hitAfterSwitch;
    private final boolean[] swapped = new boolean[HIT_WINDOW];
    private int swapNext;
    private int swapCount;
    private int mostSwaps;
    private long hits;
    /** The tick each of the last hits came in. */
    private final long[] hitTicks = new long[HIT_WINDOW];
    /** The tick of the last switched hit while its switch back is awaited, else {@link #NEVER}. */
    private long swapHit = NEVER;
    /** The slot changed again in this tick, after the tick of the switched hit. */
    private boolean backThisTick;
    /** The run's number of ticks from the hit to the switch back, and its hits (less what others took). */
    private int steadyTicks;
    private double steady;
    private double mostSteady;

    public AutoToolChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.ATTACK) {
            if (!hitThisTick && player.entities().get(target) != null) {
                hitThisTick = true;
                hitAfterSwitch = switchedThisTick;
            }
            return;
        }
        if (cause == PlayerContext.FlagCause.USE_ITEM) {
            usedInSlot = true;
            return;
        }
        if (cause != PlayerContext.FlagCause.HELD_ITEM || player.slotRepeated()) {
            return;
        }
        int s = player.slotPacket();
        if (s < 0 || s > 8 || s == slot) {
            return;
        }
        slot = s;
        usedOtherSlot |= usedInSlot;
        usedInSlot = false;
        switchedThisTick = true;
        switchTick = tick;
        backThisTick |= !hitThisTick && swapHit != NEVER;
    }

    /** AutoToolB at the end of a tick with a hit on a player. */
    private void judgeHit(PlayerContext player) {
        CheckSettings s = config.get().get(CheckType.AUTOTOOL_B);
        if (!s.enabled) {
            return;
        }
        boolean swap = hitAfterSwitch && !usedOtherSlot;
        usedOtherSlot = false;
        if (swap && player.likelyGap() != 0) {
            swapHit = NEVER;
            return;
        }
        hits++;
        long span = tick - hitTicks[swapNext];
        hitTicks[swapNext] = tick;
        if (swapped[swapNext]) {
            swapCount--;
        }
        swapped[swapNext] = swap;
        swapNext = (swapNext + 1) % HIT_WINDOW;
        if (!swap) {
            swapHit = NEVER;
            swaps.pass(s);
            return;
        }
        swapHit = tick;
        mostSwaps = Math.max(mostSwaps, ++swapCount);
        if (swapCount >= s.margin && span <= FAST_TICKS) {
            swaps.fail(player, s, sink, 0.0D, String.format("switched to slot %d in the tick of the hit, %d of the last"
                    + " %d hits like that, in %d ticks", slot, swapCount, HIT_WINDOW, span));
        }
    }

    /** AutoToolB at the end of the tick in which the weapon of the last switched hit was put away. */
    private void judgeBack(PlayerContext player) {
        int back = (int) (tick - swapHit);
        swapHit = NEVER;
        CheckSettings s = config.get().get(CheckType.AUTOTOOL_B);
        if (!s.enabled) {
            return;
        }
        if (back != steadyTicks) {
            steady -= STEADY_MISS;
            if (steady <= 0.0D) {
                steady = 1.0D;
                steadyTicks = back;
            }
            return;
        }
        steady = Math.min(STEADY_HITS, steady + 1.0D);
        mostSteady = Math.max(mostSteady, steady);
        if (steady >= STEADY_HITS) {
            swaps.fail(player, s, sink, 0.0D, String.format("switched to another slot in the tick of the hit and away"
                    + " again exactly %d ticks after it, %d hits like that", back, STEADY_HITS));
        }
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        usedInSlot = true;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        if (action == ConnectionEvents.DIG_ABORT) {
            abortThisTick = true;
        } else if (action == ConnectionEvents.DIG_START) {
            usedInSlot = true;
            pendingStart = true;
            pendingRestart = abortThisTick;
            pendingGap = player.tickGapAt(nanos) > 0;
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (!pendingStart) {
            return;
        }
        pendingStart = false;
        if (pendingRestart) {
            // Switching while the button holds on a block aborts and restarts it (PlayerControllerMP.clickBlock):
            // a switch to the tool one tick after the fresh START is the module that switches on the dig.
            if (held && tick == heldTick + 1 && heldExact && !pendingGap && x == heldX && y == heldY && z == heldZ
                    && blockId == heldBlock && switchedThisTick
                    && BreakSpeed.damage(blockId, itemId, efficiency) > heldDamage) {
                held = false;
                judge(player, true, true, itemId, blockId);
            }
            return;
        }
        if (blockId < 0 || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        if (switchedThisTick && pendingGap) {
            // The switch may belong to an earlier tick of the span.
            return;
        }
        if (switchedThisTick) {
            boolean tool = BreakSpeed.damage(blockId, itemId, efficiency) > BreakSpeed.damage(blockId, 0, 0);
            judge(player, true, tool, itemId, blockId);
            return;
        }
        resolveHeld(player);
        held = true;
        heldRecent = tick - switchTick <= RECENT_TICKS;
        heldTick = tick;
        heldX = x;
        heldY = y;
        heldZ = z;
        heldBlock = blockId;
        heldDamage = BreakSpeed.damage(blockId, itemId, efficiency);
    }

    /** A fresh START no switch followed in the next tick: picked a tick or more before the click. */
    private void resolveHeld(PlayerContext player) {
        if (held) {
            held = false;
            if (heldRecent) {
                judge(player, false, false, 0, heldBlock);
            }
        }
    }

    private void judge(PlayerContext player, boolean switched, boolean tool, int itemId, int blockId) {
        CheckSettings s = config.get().get(CheckType.AUTOTOOL_A);
        if (!s.enabled) {
            return;
        }
        if (!switched || !tool) {
            // Picked a tick or more before the click, or switched to something that is no tool for this block.
            streak = 0;
            judged++;
            sub.pass(s);
            return;
        }
        judged++;
        streak++;
        longestStreak = Math.max(longestStreak, streak);
        int limit = STREAK + (int) s.margin;
        if (streak >= limit) {
            sub.fail(player, s, sink, 0.0D, String.format(
                    "switched to the tool (item %d for block %d) at the tick it started digging, %d digs in a row",
                    itemId, blockId, streak));
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (held && tick > heldTick) {
            resolveHeld(player);
        } else if (held) {
            heldExact = player.tickGap() == 0;
        }
        tick++;
        if (swapHit != NEVER && (player.likelyGap() != 0 || tick - swapHit > MAX_BACK_TICKS)) {
            // Ticks may be missing between the hit and the switch back, or it is none.
            swapHit = NEVER;
        } else if (backThisTick) {
            judgeBack(player);
        }
        backThisTick = false;
        if (hitThisTick) {
            hitThisTick = false;
            judgeHit(player);
        }
        switchedThisTick = false;
        abortThisTick = false;
        pendingStart = false;
        pendingRestart = false;
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.AUTOTOOL_A || type == CheckType.AUTOTOOL_B;
    }

    public long judged() {
        return judged;
    }

    public int longestStreak() {
        return longestStreak;
    }

    /** AutoToolB: hits on players looked at, and the most of {@value #HIT_WINDOW} that came in a switch's tick. */
    public long hits() {
        return hits;
    }

    public int mostSwaps() {
        return mostSwaps;
    }

    /** AutoToolB: the longest run of switches back with one number of ticks (fails at {@value #STEADY_HITS}). */
    public double mostSteady() {
        return mostSteady;
    }

    public long failures() {
        return failures(CheckType.AUTOTOOL_A);
    }

    public int violations() {
        return violations(CheckType.AUTOTOOL_A);
    }

    public double buffer() {
        return buffer(CheckType.AUTOTOOL_A);
    }

    public long failures(CheckType type) {
        return check(type).failures();
    }

    public int violations(CheckType type) {
        return check(type).violations();
    }

    public double buffer(CheckType type) {
        return check(type).buffer();
    }

    private SubCheck check(CheckType type) {
        return type == CheckType.AUTOTOOL_B ? swaps : sub;
    }
}
