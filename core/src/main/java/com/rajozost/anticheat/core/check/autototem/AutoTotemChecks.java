package com.rajozost.anticheat.core.check.autototem;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.PutDown;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.TickGrid;
import com.rajozost.anticheat.core.version.TickStream;

import java.util.function.Supplier;

/**
 * AutoTotemA: totems of undying brought back into a hand by a module (1.11+ clients on a modern server). The client learns
 * that its totem popped from entity status 35, handled at the start of a frame, before the frame's ticks. A hand fills
 * the off hand with the swap key ({@code handleKeybinds}, in a tick) or, in an open inventory, with that key on a slot or
 * a click on the off-hand slot; or it takes a totem into the main hand with a slot key. The first of these after the pop
 * counts, for each hand on its own ({@link Hand}). One {@link Evidence}, with two kinds for each hand and one for both:
 *
 * <ul>
 *   <li><b>Fast</b>: it comes in the tick that saw the pop or one of the next two, within {@value #FAST_MS} ms. The pop
 *       is on the screen a frame later and a hand needs over 150 ms from there, so for a hand it was on its way already.
 *       That happens now and then, and before the pop too: an action before it, or
 *       {@link #REACTION} ticks after it and more, counts against, and {@value #HAND_FAST} is above a hand that expects
 *       every pop and is off by 50 ms (one standard deviation).</li>
 *   <li><b>Steady</b>: the same number of ticks from pop to totem, pop after pop. A hand's reaction spreads by 20 ms (one
 *       standard deviation) and more; cut to ticks the same number comes back at most {@value #HAND_SAME} of the time. A
 *       module is known after about 70. One pop in other ticks takes 8 of them back. Within {@link #GUESS} ticks it is
 *       {@value #HAND_GUESS} at most, and 25 pops are enough.</li>
 *   <li><b>Together</b>: in the inventory, the click that takes something up and the one that puts it into the off hand come
 *       at one moment, pop or not ({@link PutDown}).</li>
 * </ul>
 *
 * <p>The key repeats while it is held ({@code KeyboardHandler.keyPress} counts repeats as clicks), so a pop with such an
 * action in the {@link #QUIET} ticks before it says nothing for the speed. A pop right after the player's own explosion is
 * left out: that one a hand knows. Network thread only; no allocation unless the check reports.
 */
public final class AutoTotemChecks extends CheckFamily
        implements PlayerContext.TickListener, PlayerContext.TransactionListener,
        PlayerContext.WindowListener, PlayerContext.OffhandListener, PlayerContext.LeftClickListener,
        PlayerContext.PlaceListener, TickStream.Listener {

    /** The first tick after the pop's in which a hand's key can be an answer to it. */
    static final int REACTION = 3;
    /** Ticks before the pop without an off-hand action. */
    static final int QUIET = 10;
    /** A refill later than this is not an answer to the pop. */
    static final int LONGEST = 40;
    /** Ticks that are not certain are at most so many fewer. */
    private static final int ABOUT = 2;
    private static final long FAST_MS = 140L;
    private static final long FAST_NANOS = FAST_MS * 1_000_000L;
    /** Share of refills that are fast: more than a hand's that foresees some pops, and a module's. */
    private static final double HAND_FAST = 0.65D;
    private static final double MODULE_FAST = 0.996D;
    private static final double EARLY = Math.log(MODULE_FAST / HAND_FAST);
    private static final double LATE = Math.log((1D - MODULE_FAST) / (1D - HAND_FAST));
    /** Share of refills as many ticks after the pop as the one before: more than any hand's, and a module's. */
    private static final double HAND_SAME = 0.75D;
    private static final double MODULE_SAME = 0.97D;
    private static final double SAME = Math.log(MODULE_SAME / HAND_SAME);
    private static final double OTHER = Math.log((1D - MODULE_SAME) / (1D - HAND_SAME));
    /**
     * The same within {@link #GUESS} ticks, before any hand can answer: it goes by when it expects the pop, off by 40 ms
     * (one deviation) and more.
     */
    private static final double HAND_GUESS = 0.5D;
    private static final int GUESS = 1;
    private static final double SAME_FAST = Math.log(MODULE_SAME / HAND_GUESS);
    private static final double OTHER_FAST = Math.log((1D - MODULE_SAME) / (1D - HAND_GUESS));
    /** A pop this soon after the player's own explosion came in is that one's: the server's next tick handles it. */
    private static final long OWN_NANOS = 75_000_000L;
    /** Kinds of evidence: a hand's {@link Hand#kind} plus one of these. */
    private static final int SPEED = 0;
    private static final int RHYTHM = 1;
    private static final int CLICKS = 4;

    /** Window 0's off-hand slot, and the button of a swap with it ({@code Inventory.SLOT_OFFHAND}). */
    private static final int OFFHAND_SLOT = 45;
    private static final int OFFHAND_BUTTON = 40;
    private static final int MODE_PICKUP = 0;
    private static final int MODE_SWAP = 2;
    private static final long NONE = Long.MIN_VALUE;

    /** {@link #onEvent}: a totem popped (after which transaction, and whether by the player's own doing). */
    private static final int POP = 0;
    /** ... and a totem into the off hand or the main hand, with the last transaction answered before it. */
    private static final int OFF = 1;
    private static final int MAIN = 2;

    private final SubCheck check = sub(CheckType.AUTOTOTEM_A);
    private final Evidence evidence = new Evidence(5);
    private final TickStream stream = new TickStream(this);
    private final TickGrid grid = stream.grid();

    // The pop followed: the transaction before it (NONE: no pop), the first tick that may have seen it and the first
    // that surely had (0: not yet), and when that transaction was answered.
    private long pop = NONE;
    private long popNanos;
    private long seen;
    private long surelySeen;
    private long seenNanos;
    /** Every tick since the one that may have seen it is certain. */
    private boolean certain;
    /** When the player last set off a crystal or an anchor. */
    private long exploded = NONE;
    private final Hand off = new Hand(0);
    private final Hand main = new Hand(2);
    private long judged;

    /** Items put into the off hand by clicks since those last spoke for a hand, and those taken up at the same moment. */
    private final PutDown clicks = new PutDown();
    private int moves;
    private int atOnce;

    public AutoTotemChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.AUTOTOTEM_A);
    }

    // ---- the pop and the refill ------------------------------------------------------------------------------------

    @Override
    public void onTotemPop(PlayerContext player, long nanos) {
        boolean own = exploded != NONE && nanos - exploded <= OWN_NANOS;
        stream.note(player, POP, player.latency().sentSequence(), own ? 1 : 0, nanos);
    }

    @Override
    public void onEvent(PlayerContext player, int kind, long value, int extra, long nanos) {
        if (kind == POP) {
            popped(value, extra == 1, nanos);
        } else {
            action(player, kind == OFF ? off : main, value, nanos);
        }
    }

    private void popped(long sequence, boolean own, long nanos) {
        pop = sequence;
        popNanos = nanos;
        seen = 0L;
        surelySeen = 0L;
        seenNanos = 0L;
        certain = true;
        off.popped();
        main.popped();
        if (own) {
            // Its own doing: a hand knows when, and has the next totem on its way.
            pop = NONE;
            off.done();
            main.done();
        }
    }

    @Override
    public void onAttackClick(PlayerContext player, int entityId, long nanos) {
        TrackedPlayer mob = player.mobs().get(entityId);
        exploded = mob != null && mob.mobType() == MobSizes.ENDER_CRYSTAL ? nanos : exploded;
    }

    /** An anchor goes off with any item but glowstone; which block was clicked is not known here. */
    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        int item = player.hand().usedItemId();
        exploded = item == ConnectionEvents.ITEM_GLOWSTONE || item == ConnectionEvents.ITEM_END_CRYSTAL
                || item == ConnectionEvents.ITEM_OBSIDIAN ? exploded : nanos;
    }

    @Override
    public void onOffhandSwap(PlayerContext player, int item, long nanos) {
        moved(player, OFF, nanos);
    }

    @Override
    public void onTotemHeld(PlayerContext player, long nanos) {
        moved(player, MAIN, nanos);
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        if (mode == MODE_SWAP && button == OFFHAND_BUTTON
                || mode == MODE_PICKUP && windowId == 0 && slot == OFFHAND_SLOT) {
            moved(player, OFF, nanos);
        }
        double says = clicks.click(player, windowId, slot, mode == MODE_PICKUP, nanos);
        if (says != 0D && slot == OFFHAND_SLOT) {
            moves++;
            atOnce += says > 0D ? 1 : 0;
            if (!evidence.add(CLICKS, says)) {
                moves = 0;
                atOnce = 0;
            }
            settle(player, off);
        }
    }

    private void moved(PlayerContext player, int kind, long nanos) {
        stream.event(player, kind, player.latency().ackedSequence(), 0, nanos);
    }

    private void action(PlayerContext player, Hand hand, long answered, long nanos) {
        if (!hand.waiting || answered < pop && !mayKnow(player, nanos)) {
            hand.earlier = grid.open();
            hand.earlierAnswered = false;
        } else if (hand.refill == 0L) {
            hand.refill = grid.open();
            hand.refillNanos = nanos;
        }
    }

    /**
     * A module may fill the hand before its client answers the transaction: one fastest round trip after the pop was
     * written it can know of it. Hands that foresee the pop have those few ms more to be in time.
     */
    private boolean mayKnow(PlayerContext player, long nanos) {
        long floor = player.latency().floorNanos(nanos);
        return floor >= 0L && nanos - popNanos >= floor;
    }

    // ---- ticks -----------------------------------------------------------------------------------------------------

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        stream.acked(player, sequence, rttNanos, nanos);
        clicks.answered(nanos);
    }

    @Override
    public void onAnswered(PlayerContext player, long sequence, long nanos) {
        if (seenNanos == 0L && pop != NONE && sequence >= pop) {
            seenNanos = nanos;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        clicks.tick();
        stream.tick(player, nanos);
    }

    @Override
    public void onTickClosed(PlayerContext player, boolean idle) {
        if (pop == NONE) {
            return;
        }
        long tick = grid.last();
        if (seen == 0L && grid.maybeAnswered(tick) >= pop) {
            seen = tick;
        }
        if (seen == 0L) {
            return;
        }
        if (surelySeen == 0L && grid.answered(tick) > pop) {
            surelySeen = tick;
        }
        certain &= grid.single(tick);
        if (tick - seen > LONGEST) {
            off.done();
            main.done();
        } else if (surelySeen != 0L) {
            judge(player, off);
            judge(player, main);
        }
        pop = off.waiting || main.waiting ? pop : NONE;
    }

    private void judge(PlayerContext player, Hand hand) {
        if (hand.refill == 0L) {
            return;
        }
        if (certain) {
            judged++;
            hand.judgeSpeed();
            hand.judgeRhythm((int) (hand.refill - surelySeen));
        } else if (hand.refill - surelySeen >= REACTION + ABOUT) {
            // Late refills are the least often certain: left out, a hand's others would look like a module's.
            hand.judgeSpeed();
        }
        hand.done();
        settle(player, evidence.strongest() < main.kind ? off : main);
    }

    private void settle(PlayerContext player, Hand hand) {
        int result = evidence.settle();
        CheckSettings s = settings(CheckType.AUTOTOTEM_A);
        if (result < 0) {
            check.pass(s);
        } else if (result > 0 && s.enabled) {
            check.fail(player, s, sink, 1.0D, evidence.strongest() != CLICKS ? hand.detail()
                    : String.format("moved an item into the off hand with two clicks at the same moment, %d of %d times",
                    atOnce, moves));
        }
    }

    /** What the player does to get a totem back into one of its hands. */
    private final class Hand {

        private final int kind;
        /** The pop followed has had no answer from this hand yet. */
        private boolean waiting;
        /** The tick of the first action since the pop (0: none), and when it came. */
        private long refill;
        private long refillNanos;
        /** The last action before the pop; {@link #NONE} for none. */
        private long earlier = NONE;
        /** {@link #earlier} was itself the answer to a pop. */
        private boolean earlierAnswered;

        /** Refills since the speed last spoke for a hand, and the fast ones. */
        private int fastOf;
        private int fast;
        private int same;
        private int other;
        private int delay = Integer.MIN_VALUE;

        private Hand(int kind) {
            this.kind = kind;
        }

        private void popped() {
            done();
            waiting = true;
        }

        private void done() {
            if (refill != 0L) {
                earlier = refill;
                earlierAnswered = true;
            }
            waiting = false;
            refill = 0L;
        }

        /** No action right before the pop. */
        private boolean quiet() {
            return earlier == NONE || seen - earlier > QUIET;
        }

        private void judgeSpeed() {
            boolean quiet = quiet();
            boolean early = refill - seen < REACTION && quiet;
            if (early) {
                if (refillNanos - seenNanos > FAST_NANOS) {
                    return; // a frame that took long: its ticks came after the key
                }
            } else if (refill - surelySeen < REACTION && (quiet || earlierAnswered)) {
                return; // perhaps soon enough; or the answer to the pop before was just sent
            }
            fastOf++;
            fast += early ? 1 : 0;
            if (!evidence.add(kind + SPEED, early ? EARLY : LATE)) {
                fastOf = 0;
                fast = 0;
            }
        }

        private void judgeRhythm(int ticks) {
            boolean again = ticks == delay;
            same += again ? 1 : 0;
            other += again ? 0 : 1;
            // A key that is held or pressed all the time comes soon after every pop.
            boolean guess = delay <= GUESS && quiet();
            if (!evidence.add(kind + RHYTHM, again ? guess ? SAME_FAST : SAME : guess ? OTHER_FAST : OTHER)) {
                // Nothing speaks for that delay any more: from here on, the one just seen.
                same = 1;
                other = 0;
                delay = ticks;
            }
        }

        private String detail() {
            String where = this == off ? "off" : "main";
            return evidence.strongest() == kind + SPEED
                    ? String.format("had a new totem in the %s hand within 2 ticks after %d of %d totem pops", where, fast,
                            fastOf)
                    : String.format("had a new totem in the %s hand exactly %d ticks after %d of %d totem pops", where,
                            delay, same, same + other);
        }
    }

    // ---- for /ac info and tests ------------------------------------------------------------------------------------

    /** Pops whose refill was judged. */
    public long judged() {
        return judged;
    }

    /** Reported from {@link Evidence#FIRST} on. */
    public double evidence() {
        return evidence.value();
    }
}
