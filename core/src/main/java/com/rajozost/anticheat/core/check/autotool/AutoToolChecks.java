package com.rajozost.anticheat.core.check.autotool;

import com.rajozost.anticheat.core.check.RuleSource;
import java.util.function.Consumer;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.DugBlock;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.movement.BreakSpeed;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.tracking.SkipClock;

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
 * item dug with breaks the block faster than a hand. {@value #STREAK} such starts in a row fail, all of them in the
 * START's tick or all a tick late, and every further one; one start whose switch came earlier ends the streak. A hand
 * that presses the key and the button together is in one tick about half the time, and spreads over both kinds.
 *
 * <p>1.9+ clients ({@code docs/CLIENT-1.9.md}): from 1.14 {@code startDestroyBlock} sends START without syncing the
 * slot, so a number key in the click's tick sends its {@code C09} after the START (from {@code continueDestroyBlock}),
 * and a {@code C09} before a fresh START is a scroll of the frames before the tick or a module that switches on the dig
 * (as on 1.8.9). A switch while the button holds sends {@code C09}, ABORT, START, as on 1.8.9. A client that skips idle
 * ticks may send a switch and a later tick's START between two flying packets: a start whose switch may belong to a tick
 * the client skipped is not judged and uses that tick up ({@link SkipClock}). O(1) per packet, no allocation unless it
 * reports.
 *
 * <p>AutoToolB: the hotbar switched to another slot in the very tick of a hit on a player, hit after hit (AutoWeapon,
 * attribute and axe swap macros: the server takes the enchantments of the item in hand at the hit and the damage of the
 * one it ticked with; and a switch at every hit keeps a 1.9+ client's attack charge unknown, {@code AttackCharge}). A
 * hand switches to its weapon once and then hits, and it switched away to use something: a hit after another slot's
 * item was used since the last hit (a rod, food, a block) does not count. {@code margin} (14) or more of the last
 * {@value #HIT_WINDOW} hits fail each further one. Every bundled and archived trace: 21 of 53,232 hits came in a
 * switch's tick, at most 3 of 16; the rest of the margin is for a hand that plays with the wheel while it clicks (7
 * notches and 10 clicks a second reach 13). A 1.9+ client's switch is the hit's own where the span is one tick ({@link
 * TickSpans#likelyGap}); otherwise the hit is not counted.
 */
public final class AutoToolChecks implements RuleSource, PlayerContext.FlagListener, PlayerContext.DigListener,
        PlayerContext.PlaceListener, PlayerContext.TickListener {

    /**
     * Switched digs of one kind in a row that fail (before the margin). Legit traces: 4 in a row, for a hand that takes
     * the bow and draws it.
     */
    static final int STREAK = 12;
    /** A slot change at most this many ticks before a start makes it a "switched" dig. */
    static final int RECENT_TICKS = 20;
    /** AutoToolB: hits on players looked at. */
    public static final int HIT_WINDOW = 16;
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
    // A fresh START without a same-tick switch, judged at the end of the next tick (a switch then may still belong).
    private boolean held;
    private long heldTick;
    private int heldX;
    private int heldY;
    private int heldZ;
    private int heldBlock;
    private double heldDamage;
    private boolean heldRecent;
    /** A client that skips ticks: those that explained a switch, and whether one was left at the START and since. */
    private final SkipClock skips = new SkipClock();
    /** The span up to the START may hold more ticks than its own. */
    private boolean pendingGap;
    private boolean heldGap;
    private int streak;
    /** The switches of the {@link #streak} came a tick after the START. */
    private boolean streakLate;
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

    public AutoToolChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.ATTACK) {
            // On a modern server a mace or an axe is taken out for the hit by hand too: WeaponSwapChecks.
            if (!hitThisTick && player.modernSelf() == null && player.entities().get(target) != null) {
                hitThisTick = true;
                hitAfterSwitch = switchedThisTick;
            }
            return;
        }
        if (cause == PlayerContext.FlagCause.USE_ITEM) {
            usedInSlot = true;
            return;
        }
        if (cause != PlayerContext.FlagCause.HELD_ITEM || player.hand().slotRepeated()) {
            return;
        }
        int s = player.hand().slotPacket();
        if (s < 0 || s > 8 || s == slot) {
            return;
        }
        slot = s;
        usedOtherSlot |= usedInSlot;
        usedInSlot = false;
        switchedThisTick = true;
        switchTick = tick;
    }

    /** AutoToolB at the end of a tick with a hit on a player. */
    private void judgeHit(PlayerContext player) {
        CheckSettings s = config.get().get(CheckType.AUTOTOOL_B);
        if (!s.enabled) {
            return;
        }
        boolean swap = hitAfterSwitch && !usedOtherSlot;
        usedOtherSlot = false;
        if (swap && player.spans().likelyGap() != 0) {
            return;
        }
        hits++;
        if (swapped[swapNext]) {
            swapCount--;
        }
        swapped[swapNext] = swap;
        swapNext = (swapNext + 1) % HIT_WINDOW;
        if (!swap) {
            swaps.pass(s);
            return;
        }
        mostSwaps = Math.max(mostSwaps, ++swapCount);
        if (swapCount >= s.margin) {
            swaps.fail(player, s, sink, 0.0D, String.format("switched to slot %d in the tick of the hit, %d of the last"
                    + " %d hits like that", slot, swapCount, HIT_WINDOW));
        }
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        usedInSlot = true;
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        if (action == ConnectionEvents.DIG_ABORT) {
            abortThisTick = true;
        } else if (action == ConnectionEvents.DIG_START) {
            usedInSlot = true;
            pendingStart = true;
            pendingRestart = abortThisTick;
            pendingGap = player.skipsTicks() && skips.mostAt(player, nanos) > 0;
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (!pendingStart) {
            return;
        }
        pendingStart = false;
        DugBlock own = player.digs().dug(); // a modern server's own numbers
        if (own != null) {
            blockId = own.block();
        }
        double damage = own != null ? own.damage() : BreakSpeed.damage(blockId, itemId, efficiency);
        if (pendingRestart) {
            // Switching while the button holds on a block aborts and restarts it (PlayerControllerMP.clickBlock):
            // a switch to the tool one tick after the fresh START is the module that switches on the dig.
            if (held && tick == heldTick + 1 && x == heldX && y == heldY && z == heldZ && blockId == heldBlock
                    && switchedThisTick && damage > heldDamage) {
                held = false;
                if (heldGap || pendingGap) {
                    // More than one tick may lie between them: one the client skipped, used up here.
                    skips.take(1);
                } else {
                    judge(player, true, true, true, itemId, blockId);
                }
            }
            return;
        }
        if (blockId < 0 || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        if (switchedThisTick && pendingGap) {
            // The switch may belong to an earlier tick of the span, one the client skipped.
            skips.take(1);
            return;
        }
        if (switchedThisTick) {
            boolean tool = own != null ? own.tool() : damage > BreakSpeed.damage(blockId, 0, 0);
            judge(player, true, false, tool, itemId, blockId);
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
        heldDamage = damage;
    }

    /** A fresh START no switch followed in the next tick: picked a tick or more before the click. */
    private void resolveHeld(PlayerContext player) {
        if (held) {
            held = false;
            if (heldRecent) {
                judge(player, false, false, false, 0, heldBlock);
            }
        }
    }

    /** {@code late}: the switch came in the tick after the START. */
    private void judge(PlayerContext player, boolean switched, boolean late, boolean tool, int itemId, int blockId) {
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
        streak = late == streakLate ? streak + 1 : 1;
        streakLate = late;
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
            heldGap = player.skipsTicks() && skips.most(player, nanos) > 0;
        }
        if (player.skipsTicks()) {
            skips.settle(player);
        }
        tick++;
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

    public long failures() {
        return failures(CheckType.AUTOTOOL_A);
    }

    public long failures(CheckType type) {
        return check(type).failures();
    }

    public int violations(CheckType type) {
        return check(type).violations();
    }

    private SubCheck check(CheckType type) {
        return type == CheckType.AUTOTOOL_B ? swaps : sub;
    }

    @Override
    public void rules(Consumer<SubCheck> each) {
        each.accept(sub);
        each.accept(swaps);
    }
}
