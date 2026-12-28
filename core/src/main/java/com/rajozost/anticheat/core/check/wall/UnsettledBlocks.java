package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.blocks.ClickEffects;
import com.rajozost.anticheat.core.movement.BlockStates;

import static com.rajozost.anticheat.core.check.wall.BlockRecord.ACT_ONLY;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.BROKE;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.CLICKED;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.CLICK_ONLY;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.DIG_ONLY;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.DOOR_HALF;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.PLACED;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.PLACE_ONLY;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.PRIOR_AIR;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SENT_AIR;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SENT_MIXED;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SENT_MOVING;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SENT_SOLID;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SNOW_LAYER;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.UNANSWERED;

/**
 * What the client holds of a block that has not settled ({@link BlockSync#clientState}), from the block's
 * {@link BlockRecord} and what the client's version does with its own clicks and digs.
 */
final class UnsettledBlocks {
    /**
     * The transactions after a click, a dig or its echo within which the answer that ends a 1.19+ client's own block
     * change is there: ViaVersion sends it two ticks after the action, each tick starts with a transaction, and a
     * knockback adds its own.
     */
    private static final int ANSWER_WITHIN = 5;
    /** The client is 1.7 (ViaRewind): it sees an iron trapdoor as a wooden one and opens it by hand. */
    private volatile boolean legacy;
    /** {@link #ANSWER_WITHIN} for a 1.19+ client, 0 for one that takes every block packet at once. */
    private volatile int held;
    /** The answer may also come before the server has handled the action (ViaVersion on the proxy). */
    private volatile boolean answeredEarly;

    void legacyClient(boolean is) {
        legacy = is;
    }

    boolean legacyClient() {
        return legacy;
    }

    /** See {@link BlockSync#predicts}. */
    void predicts(boolean predicts, boolean proxy) {
        held = predicts ? ANSWER_WITHIN : 0;
        answeredEarly = predicts && proxy;
    }

    /** A 1.19+ client keeps its own change past the block packets, until the answer to its action. */
    boolean predicts() {
        return held > 0;
    }

    /** See {@link BlockSync#clientState(int, int, int, int, BlockSync.StartBreaks, long, long, long)}. */
    int state(BlockRecord b, int world, BlockSync.StartBreaks startBreaks, long ackedSequence, long now,
            long tickNanos) {
        long flags = b.flags;
        if (world < 0) {
            return -1;
        }
        if ((flags & SNOW_LAYER) != 0 && ((flags & CLICK_ONLY) != 0 || b.elapsed(ackedSequence, now))) {
            return DoorClicks.wetOrVine(world) && tickNanos - b.firstDig >= 0
                    ? BlockStates.either(DoorClicks.SNOW << 4, world) : world;
        }
        if ((flags & ACT_ONLY) != 0) {
            // Only clicks and their echoes: only onBlockActivated may have changed it on the client.
            int s0 = b.actPrior >= 0 ? b.actPrior : world;
            int act = b.actHere == 0 && b.actAbove == 0 || s0 == 0 ? ClickEffects.KEEPS
                    : activation(s0, b.actHere > 0, b.actAbove > 0);
            if (act == ClickEffects.TOGGLES || act == ClickEffects.EATS) {
                return activatedState(b, flags, s0, world, act, ackedSequence, tickNanos);
            }
            if (act == ClickEffects.OTHER) {
                return -1;
            }
            // The clicks left this block as it was on the client: as for clicks that set nothing (below).
        } else if ((flags & CLICKED) != 0 && ClickEffects.activatable(world >>> 4)) {
            return -1;
        }
        if ((flags & CLICK_ONLY) != 0) {
            if (b.actPrior >= 0 && b.actPrior != world) {
                return serverChanged(b, flags, world, ackedSequence);
            }
            // Only clicks that set no block and their echoes: the echoes must carry the world's state.
            if ((flags & SENT_MIXED) != 0 || (flags & SENT_SOLID) != 0 && b.sentState != world
                    || (flags & SENT_AIR) != 0 && world != 0) {
                return -1;
            }
            return world;
        }
        if ((flags & PLACE_ONLY) != 0) {
            return placedState(b, flags, world, ackedSequence, tickNanos);
        }
        return (flags & DIG_ONLY) == 0 ? -1 : dugState(b, flags, world, startBreaks, ackedSequence, tickNanos);
    }

    /**
     * A block the client's click left as it was, but the server did not (a plugin opens an iron door): the state before
     * the click until a block change may have been handled, then either, and the world's once the last one has been. Not
     * known if a third state was sent.
     */
    private int serverChanged(BlockRecord b, long flags, int world, long ackedSequence) {
        int prior = b.actPrior;
        long others = SENT_MIXED | (prior == 0 ? SENT_SOLID : SENT_AIR);
        boolean onlyPriorSent = b.lastState == prior && (flags & others) == 0;
        if (b.echoSeq < 0 || ackedSequence < b.echoSeq || onlyPriorSent) {
            return prior;
        }
        if ((flags & SENT_AIR) != 0 && prior != 0 && world != 0
                || (flags & SENT_SOLID) != 0 && b.sentState != prior && b.sentState != world
                || b.lastState != prior && b.lastState != world) {
            return -1;
        }
        return b.lastState == world && ackedSequence > b.seq + held ? world : BlockStates.either(prior, world);
    }

    /** A {@link BlockRecord#DIG_ONLY} block. */
    private int dugState(BlockRecord b, long flags, int world, BlockSync.StartBreaks startBreaks, long ackedSequence,
            long tickNanos) {
        boolean afterDig = tickNanos - b.firstDig >= 0;
        // The client breaks a block itself at the FINISH of its dig (PlayerControllerMP.onPlayerDamageBlock, before
        // the tick's move), or at a START that breaks it at once (clickBlock).
        boolean broken = (flags & BROKE) != 0 && tickNanos - b.firstBreak >= 0;
        if (world == 0) {
            if ((flags & SENT_SOLID) != 0) {
                return -1;
            }
            if (broken || afterDig && (flags & BROKE) == 0) {
                return answeredEarly && ackedSequence <= b.seq + held && b.digState > 0
                        ? b.digState | BlockSync.OR_AIR : 0;
            }
            // Not yet broken on the client: the block it dug at, as the world held it when the dig arrived. A dig that
            // finished had not broken it at an earlier START either (the client never digs at air).
            int dug = b.digState;
            return dug > 0 ? dug : -1;
        }
        if ((flags & SENT_AIR) != 0 || (flags & SENT_MIXED) != 0
                || ((flags & SENT_SOLID) != 0 && b.sentState != world)) {
            return -1;
        }
        if (!afterDig) {
            // A restore sent before the tick may have replaced another state the client held: only sure if none was.
            return (flags & SENT_SOLID) == 0 ? world : -1;
        }
        if (!broken && ((flags & BROKE) != 0 && (flags & SENT_SOLID) == 0
                || startBreaks != null && !startBreaks.mayBreakAtStart(world))) {
            // Before the first FINISH: the client still holds the block (a restore sent the same state back); a START
            // broke it at once only if it can, and not before a later FINISH unless a restore brought it back.
            return world;
        }
        return world | BlockSync.OR_AIR;
    }

    /** {@link ClickEffects#activation} on the block the client sees. */
    private int activation(int state, boolean here, boolean above) {
        return ClickEffects.activation(legacy && state >>> 4 == 167 ? 96 << 4 | (state & 15) : state, here, above);
    }

    /**
     * A block only activating clicks and their echoes changed since it settled, one that the 1.8.9 client changes in
     * {@code onBlockActivated} ({@code act}: {@link ClickEffects#TOGGLES} or {@link ClickEffects#EATS}), which held
     * {@code s0} before the first click (the server's state when it handled it, or the world's if it has not yet):
     * <ul>
     * <li>before the first click: {@code s0};</li>
     * <li>after the last click, with every block change sent since handled and the last one sent after that click:
     * the world's state (the server's answer replaced whatever the client set);</li>
     * <li>after the last click, before it can have handled any echo: {@code s0} flipped once per click
     * ({@link ClickEffects#toggled}); a cake {@code s0} or one slice less (only the client knows whether it could
     * eat);</li>
     * <li>after one toggling click whose echoes all carry the toggled shape: that;</li>
     * <li>otherwise either of the two.</li>
     * </ul>
     * A 1.19+ client ({@link BlockSync#predicts}): either of the two until the answer to the last click, then the
     * world's state. Not known if the world or a state sent is neither of the two, or for two clicks on a cake.
     */
    private int activatedState(BlockRecord b, long flags, int s0, int world, int act, long ackedSequence,
            long tickNanos) {
        long clicks = act == ClickEffects.TOGGLES && ClickEffects.activation(s0, false, true) == ClickEffects.TOGGLES
                ? b.actHere + b.actAbove : b.actHere;
        if (act == ClickEffects.EATS && clicks > 1) {
            return -1;
        }
        int t0 = act == ClickEffects.TOGGLES ? ClickEffects.toggled(s0) : ClickEffects.eaten(s0);
        if (!ClickEffects.sameShape(world, s0) && !ClickEffects.sameShape(world, t0)) {
            return -1;
        }
        if ((flags & SENT_MOVING) != 0 || (flags & SENT_AIR) != 0 && t0 != 0
                || (flags & SENT_SOLID) != 0 && !ClickEffects.sameShape(b.sentState, s0)
                && !ClickEffects.sameShape(b.sentState, t0)
                || (flags & SENT_MIXED) != 0 && !ClickEffects.sameShape(b.lastState, s0)
                && !ClickEffects.sameShape(b.lastState, t0)) {
            return -1;
        }
        if (tickNanos - b.firstAct < 0) {
            return s0;
        }
        boolean afterAll = tickNanos - b.lastAct >= 0;
        if (held > 0) {
            // Its own flip until the answer to the last click, then the server's state.
            return !afterAll || ackedSequence <= b.seq + held ? BlockStates.either(t0, s0)
                    : b.actEcho < 0 || ClickEffects.sameShape(b.lastState, world) ? world : -1;
        }
        if (afterAll && b.actEcho >= 0 && ackedSequence > b.seq && b.nanos - b.lastClick > 0) {
            return ClickEffects.sameShape(b.lastState, world) ? world : -1;
        }
        if (afterAll && act == ClickEffects.TOGGLES && (b.actEcho < 0 || ackedSequence < b.actEcho)) {
            return (clicks & 1) == 0 ? s0 : t0;
        }
        if (afterAll && act == ClickEffects.TOGGLES && clicks == 1 && (flags & (SENT_AIR | SENT_MIXED)) == 0
                && ClickEffects.sameShape(b.sentState, t0)) {
            // One click, every echo since carries what it set: whichever the client handled, that shape.
            return t0;
        }
        return BlockStates.either(t0, s0);
    }

    /**
     * A {@link BlockRecord#PLACE_ONLY} block: where the server placed the block over air, air before the first click,
     * the world's state {@link BlockSync#OR_AIR} from it on (the client may not have placed it itself, or not yet) and
     * the world's state once the client has handled the echo; where it did not place, the world's state if the client
     * could not have placed there either (not replaceable); else not known.
     */
    private int placedState(BlockRecord b, long flags, int world, long ackedSequence, long tickNanos) {
        if ((flags & PLACED) == 0 && b.placeState > 0 && ClickEffects.airLike(world >>> 4)
                && (flags & SENT_MIXED) == 0 && ((flags & SENT_SOLID) == 0 || b.sentState == world)
                && ((flags & SENT_AIR) == 0 || world == 0)) {
            // Not placed (refused, or not handled yet) where the client could place: the world's state before the
            // first click and once the client has handled the echo of the last one, the placed block or that between.
            if (tickNanos - b.firstDig < 0 || b.echoSeq >= 0 && ackedSequence > b.echoSeq + held) {
                return world;
            }
            return b.placeState | BlockSync.OR_AIR;
        }
        if (world == 0 || (flags & SENT_MIXED) != 0 || (flags & SENT_AIR) != 0
                || (flags & SENT_SOLID) != 0 && b.sentState != world) {
            return -1;
        }
        if ((flags & PLACED) != 0) {
            if ((flags & SENT_SOLID) != 0 && ackedSequence > b.seq) {
                // The client has handled the echo.
                return world;
            }
            if ((flags & PRIOR_AIR) == 0) {
                return -1;
            }
            return tickNanos - b.firstDig >= 0 ? world | BlockSync.OR_AIR : 0;
        }
        if ((flags & SENT_SOLID) == 0 || ClickEffects.replaceable(world >>> 4)) {
            // No echo yet (the server has not handled the click) or a block the click could place into.
            return -1;
        }
        return world;
    }

    /** See {@link BlockSync#otherChange(int, int, int, int, int, long, long, long)}. */
    int otherChange(BlockRecord b, int world, int prior, long changeNanos, long ackedSequence) {
        long flags = b.flags;
        if (b.nanos - changeNanos < 0) {
            // Only clicks that set nothing or their echoes before the change: the client held the old state.
            if ((flags & ~(CLICK_ONLY | CLICKED | ACT_ONLY | UNANSWERED | DOOR_HALF | SNOW_LAYER | SENT_AIR
                    | SENT_SOLID)) != 0) {
                return -1;
            }
            if (b.actHere == 0 && b.actAbove == 0) {
                return 0;
            }
            return (flags & ACT_ONLY) != 0 && prior >= 0
                    && activation(prior, b.actHere > 0, b.actAbove > 0) == ClickEffects.KEEPS ? 0 : -1;
        }
        if ((flags & ~(SENT_AIR | SENT_SOLID)) != 0 || (flags & SENT_AIR) != 0 && (flags & SENT_SOLID) != 0
                || (flags & SENT_AIR) != 0 && world != 0
                || (flags & SENT_SOLID) != 0 && b.sentState != world) {
            return -1;
        }
        return ackedSequence > b.seq ? 1 : 0;
    }
}
