package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.movement.BlockShapes;

/** What happened to one block since it was last settled: the client's own clicks and digs, and what it was sent. */
final class BlockRecord {
    /** Every change since the block was last settled is the client's own digging or the server's answer to it. */
    static final long DIG_ONLY = 1;
    /** Air was sent for the block (the server let the dig through, or an explosion removed it). */
    static final long SENT_AIR = 2;
    /** A non-air state was sent ({@link #sentState}); with {@link #SENT_MIXED} more than one. */
    static final long SENT_SOLID = 4;
    static final long SENT_MIXED = 8;
    /** A dig finished ({@code C07} finish): the client broke the block, whatever it is. */
    static final long BROKE = 16;
    /** Every change since the block was last settled is a click by the client that sets no block, or the echo. */
    static final long CLICK_ONLY = 32;
    /** The client right-clicked the block ({@link ClickEffects#activatable} blocks may have changed). */
    static final long CLICKED = 64;
    /**
     * Every change since the block was last settled is a placing click by the client ({@link BlockSync#blockPlaced}),
     * the server's placement there ({@link BlockSync#placeConfirmed}) and the echo. {@link #firstDig} holds the first
     * click.
     */
    static final long PLACE_ONLY = 128;
    /** The server placed this player's block here ({@code BlockPlaceEvent}, not cancelled). */
    static final long PLACED = 256;
    /** ... over a block the client moves through as air ({@link ClickEffects#airLike}). */
    static final long PRIOR_AIR = 512;
    /** A moving piston block (id 36) was sent: without the client's own TileEntityPiston it has no box. */
    static final long SENT_MOVING = 1024;
    /**
     * Every change since the block was last settled is a click (of any kind, with any item) on it or near it, or the
     * echo: only {@code onBlockActivated} of the clicks counted in {@link #actHere}/{@link #actAbove} may have
     * changed it on the client, and only if it is a block that changes there ({@link ClickEffects#activation}).
     */
    static final long ACT_ONLY = 2048;
    /** A click on the block right above ({@link BlockSync#ACTIVATE_BELOW}) no block change was written for since. */
    static final long UNANSWERED = 4096;
    /**
     * {@link #UNANSWERED} on a wooden door's lower half ({@link BlockSync#reconcile}): the client flipped it, and a
     * server that does not handle the click (spawn protection, a teleport not answered yet) sends only the clicked
     * upper half back. The client keeps it flipped until a block change for it, however long that takes. Also with
     * {@link #SNOW_LAYER}.
     */
    static final long DOOR_HALF = 8192;
    /**
     * With {@link #DOOR_HALF}: the client may have put a snow layer here, two blocks from the one it clicked ({@link
     * #snowClicked}). A server that refuses it sends only the clicked block and the one next to it back.
     */
    static final long SNOW_LAYER = 16384;
    private static final long NO_CHANGE = Long.MIN_VALUE;

    /** The last touch: the sequence and time. */
    long seq;
    long nanos;
    long flags;
    /** The first dig, or for {@link #PLACE_ONLY} and {@link #SNOW_LAYER} the first click. */
    long firstDig;
    /** The first non-air state sent. */
    int sentState;
    long lastClick;
    int lastState;
    /** The state the server's placement replaced ({@link BlockSync#placeConfirmed}), -1 if not known. */
    int priorState;
    /** When the record started (created, or anew after it had settled). */
    long start;
    /**
     * The state every placing click since the record started places ({@link BlockSync#blockPlaced}), -1 if not one
     * known.
     */
    int placeState;
    /** The sequence of the first block change written after the last placing click (its echo), -1 if none yet. */
    long echoSeq;
    /**
     * The state the server's world held when it handled the first activating click ({@link BlockSync#activationSeen},
     * before it toggled anything), -1 if not seen.
     */
    int actPrior;
    /** Activating clicks on this block ({@link BlockSync#ACTIVATE_HERE}) since the record started. */
    int actHere;
    /** Activating clicks on the block right above ({@link BlockSync#ACTIVATE_BELOW}) since the record started. */
    int actAbove;
    /** When the first and the last of those clicks arrived. */
    long firstAct;
    long lastAct;
    /** The sequence of the first block change written after the first of those clicks, -1 if none yet. */
    long actEcho;
    /** When the first dig that finished ({@code C07} FINISH, {@link #BROKE}) arrived. */
    long firstBreak;
    /**
     * The state the server's world held at the block as each dig arrived (read before the main thread handled it),
     * -1 if not read, air, or two reads differ: the block the client dug at while it still held it.
     */
    int digState;
    /** The last change of the record was a block change written with {@link #lastState}. */
    boolean sentLast;
    /**
     * When the client last may have come to hold another block, for {@link BlockSync#held}: its own change, or a block
     * change that was not the answer to a touch. Clicks and digs that leave the block as it is do not count.
     */
    private long changeSeq;
    private long changeNanos;
    /**
     * The sequence of the first of the block changes written since then (all with {@link #lastState}), -1 if none yet.
     */
    long firstSent;

    /** A record made now or used before: nothing of its last block is left. */
    void clear(long sequence, long at) {
        firstDig = 0;
        sentState = 0;
        lastClick = 0;
        lastState = 0;
        start(sequence, at);
    }

    /** The block was settled until now. */
    void start(long sequence, long at) {
        seq = sequence;
        nanos = at;
        flags = 0;
        priorState = -1;
        start = at;
        placeState = -1;
        echoSeq = -1;
        changeSeq = NO_CHANGE;
        firstSent = -1;
        actPrior = -1;
        actHere = 0;
        actAbove = 0;
        firstAct = 0;
        lastAct = 0;
        actEcho = -1;
    }

    /** Another touch before the block settled. */
    void again(long sequence, long at) {
        seq = Math.max(seq, sequence);
        nanos = at;
    }

    /** A block change with {@code state} was written. */
    void sent(int state, long sequence, long ackedNow) {
        // The answer to a touch repeats what the client holds. Not so the record's first event, what follows a change,
        // and another state than the one sent before.
        if (start == nanos || (firstSent < 0 ? !quiet(ackedNow, nanos) : lastState != state)) {
            changed(sequence);
        }
        if (firstSent < 0) {
            firstSent = sequence;
        }
        flags &= ~(UNANSWERED | DOOR_HALF | SNOW_LAYER);
        lastState = state;
        sentLast = true;
        if (state >>> 4 == 36) {
            flags |= SENT_MOVING;
        }
        if ((flags & (CLICK_ONLY | PLACE_ONLY | ACT_ONLY)) != 0 && nanos - lastClick > BlockSync.ECHO_NANOS) {
            flags &= ~(CLICK_ONLY | PLACE_ONLY | ACT_ONLY);
        }
        if (echoSeq < 0 && nanos - lastClick >= 0) {
            echoSeq = sequence;
        }
        if (actEcho < 0 && (actHere != 0 || actAbove != 0)) {
            actEcho = sequence;
        }
        if (state == 0) {
            flags |= SENT_AIR;
        } else if ((flags & SENT_SOLID) == 0) {
            flags |= SENT_SOLID;
            sentState = state;
        } else if (sentState != state) {
            flags |= SENT_MIXED;
        }
    }

    /**
     * See {@link BlockSync#blockDug(int, int, int, boolean, boolean, int, long, long, long)}; {@code fresh}: it was
     * settled before.
     */
    void dug(boolean fresh, boolean finished, boolean mayBreak, int state, long sequence) {
        if (fresh) {
            flags = DIG_ONLY;
            firstDig = nanos;
            digState = state > 0 ? state : -1;
        } else if (state >= 0 && state != digState) {
            // A read that raced the main thread, or the block changed: not known.
            digState = -1;
        }
        // A click record knows only the world's state: the dig may have broken it.
        flags &= ~(CLICK_ONLY | PLACE_ONLY | ACT_ONLY);
        if (finished || mayBreak) {
            changed(sequence);
        }
        if (finished && (flags & BROKE) == 0) {
            flags |= BROKE;
            firstBreak = nanos;
        }
    }

    /** See {@link BlockSync#blockPlaced(int, int, int, int, int, long, long, long)}. */
    void placed(boolean fresh, int state, int activation, long sequence) {
        if (activation == BlockSync.ACTIVATE_NONE || activation == BlockSync.ACTIVATE_UNKNOWN) {
            flags &= ~ACT_ONLY;
        } else {
            clicked(fresh, activation);
        }
        if (fresh || (flags & CLICK_ONLY) != 0) {
            // An earlier click that set nothing changed nothing.
            flags = PLACE_ONLY | (flags & (CLICKED | ACT_ONLY | UNANSWERED | DOOR_HALF | SNOW_LAYER));
            firstDig = nanos;
            placeState = state;
        } else {
            flags &= ~DIG_ONLY;
            if (placeState != state) {
                placeState = -1;
            }
        }
        flags |= CLICKED;
        lastClick = nanos;
        echoSeq = -1;
        changed(sequence);
    }

    /** See {@link BlockSync#placeConfirmed(int, int, int, boolean, int)}. */
    void placeConfirmed(boolean priorAir, int state) {
        if ((flags & (PLACE_ONLY | PLACED)) == PLACE_ONLY) {
            priorState = state;
        }
        if ((flags & PLACE_ONLY) == 0) {
            flags &= ~CLICK_ONLY;
            changed(seq);
            return;
        }
        if ((flags & PLACED) != 0) {
            // Placed twice before settling: the block between is not known.
            flags &= ~PLACE_ONLY;
            return;
        }
        flags |= PLACED | (priorAir ? PRIOR_AIR : 0);
    }

    /** The client may hold another block from now on ({@link #changeSeq}). */
    void changed(long sequence) {
        changeSeq = sequence;
        changeNanos = nanos;
        firstSent = -1;
    }

    /** No change since the record started, or the last one has settled, whatever touched the block after it. */
    boolean quiet(long acked, long now) {
        return changeSeq == NO_CHANGE || changeSeq < acked && now - changeNanos >= BlockSync.WINDOW_NANOS;
    }

    /**
     * A click marked the block ({@code fresh}: it had settled before): keeps {@link #ACT_ONLY} and counts an
     * activating click ({@code activation}).
     */
    void clicked(boolean fresh, int activation) {
        if (activation == BlockSync.ACTIVATE_UNKNOWN) {
            flags &= ~ACT_ONLY;
            return;
        }
        if (fresh) {
            flags |= ACT_ONLY;
        }
        if (activation == BlockSync.ACTIVATE_NONE || (flags & ACT_ONLY) == 0) {
            return;
        }
        if (actHere == 0 && actAbove == 0) {
            firstAct = nanos;
        }
        if (activation == BlockSync.ACTIVATE_HERE) {
            actHere++;
        } else {
            actAbove++;
        }
        lastAct = nanos;
    }

    /**
     * The last touch was a block change carrying {@code world}, and the client had handled it by the tick that arrived
     * at {@code tickNanos}: it holds that, whatever it did before. Its own clicks and digs after it would have arrived
     * as later touches. {@code world} carries the data only where the movement reads it ({@link
     * BlockShapes#dataMatters}).
     */
    boolean answered(int world, long acked, long tickNanos) {
        return sentLast && acked > seq && tickNanos - nanos >= 0 && lastState >>> 4 == world >>> 4 && world >>> 4 != 36
                && (lastState == world || !BlockShapes.dataMatters(world >>> 4));
    }

    boolean settled(long acked, long now) {
        return elapsed(acked, now) && (flags & DOOR_HALF) == 0;
    }

    boolean elapsed(long acked, long now) {
        return seq < acked && now - nanos >= BlockSync.WINDOW_NANOS;
    }

    /**
     * Settled, or only held for a snow layer: too many of those must not fill the table ({@link BlockSync#MAX_BLOCKS}).
     */
    boolean prunable(long acked, long now) {
        return elapsed(acked, now) && (flags & (DOOR_HALF | SNOW_LAYER)) != DOOR_HALF;
    }
}
