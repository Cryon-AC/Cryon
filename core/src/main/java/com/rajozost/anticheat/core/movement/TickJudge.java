package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** Whether the distance of the closest input to the client proves anything, and how large a legit one may be. */
final class TickJudge {

    private final DigView dig;
    private final PistonHypotheses pistons;
    private final Choice chosen;
    private final ClientState client;
    private final InputSearch search;
    private final Verdict verdict;
    private final TickStart from;
    private final ShiftedStart shifts;

    /** The caller, or a teleport from a state not exactly known, leaves too much open: no verdict. */
    private boolean unjudged;
    /** The moves of a piston could not be modelled exactly, or not followed in this tick. */
    boolean pistonUnknown;
    /** Explained without the knockback on its way, but also with it from another start: it may have been taken. */
    boolean maybeTaken;

    TickJudge(DigView dig, PistonHypotheses pistons, Choice chosen, ClientState client, InputSearch search,
            Verdict verdict, TickStart from, ShiftedStart shifts) {
        this.dig = dig;
        this.pistons = pistons;
        this.chosen = chosen;
        this.client = client;
        this.search = search;
        this.verdict = verdict;
        this.from = from;
        this.shifts = shifts;
    }

    /** Before the client is followed: the tolerance, and whether the tick can be judged at all. */
    void open(BlockStates w, ClientTick t) {
        PlayerPhysics end = chosen.end;
        verdict.score = search.bestScore;
        verdict.spread = search.ties.spread;
        verdict.shifted = false;
        verdict.strict = client.settle >= Margins.SETTLED;
        // From every state the last tick may have left (pinned): judged as strictly as from a settled one.
        verdict.tolerance = verdict.strict || from.pinned ? Margins.EPSILON
                : Margins.EPSILON + Margins.LOOSE + (client.posSlack + client.motionSlack);
        if (t.velocity != 0 && from.fuzzy) {
            // From a start known to within the slack, every choice that ends within it may be the client's (two
            // knockbacks in a cobweb, which keeps a quarter of either). From a motion not known at all, any.
            boolean any = client.motionSlack >= Margins.MAX_SLACK;
            for (int v = 0; v <= 1 + t.velAlts; v++) {
                if (any || search.velScores[v] <= verdict.tolerance) {
                    chosen.tieMask |= 1 << v;
                }
            }
        }
        // After a teleport from a state not exactly known the on-ground and the cobweb are guessed.
        unjudged = t.noJudge || client.resetUnsure;
        // The chosen variant's moves could not be modelled exactly (a moved block with its own shared bounds near the
        // player, more moving blocks than the capacity), or the moves could not be followed in this tick.
        pistonUnknown = from.pistons < 0 || from.pistons > 0 && chosen.variant >= 0
                && pistons.uncertain(chosen.variant);
        boolean known = !unjudged && !end.uncertain && client.motionSlack < Margins.MAX_SLACK;
        verdict.judged = !unjudged && !end.uncertain && !pistonUnknown && !landedUnseen(t)
                && (from.pinned || client.motionSlack < Margins.MAX_SLACK && (verdict.strict || !end.bumped))
                // Only the floor stopped the fall, on flat open ground: every start within the slack lands on the same
                // floor, which only clips (a step, a wall or an edge would turn a small difference into a large one).
                || !verdict.strict && end.floorOnly && known && shifts.openFloor(w);
        maybeTaken = false;
        if (!verdict.strict && !from.pinned && !unjudged && client.motionSlack < Margins.MAX_SLACK
                && (verdict.score > verdict.tolerance || t.exact && t.velocity == 1 && !chosen.usedVelocity
                        && verdict.score > Margins.LANDED)
                && (!shifts.alike(w, t) || dig.touched > 0)) {
            shift(w, t);
        }
    }

    /**
     * A tick without a position ended on the ground where one does not get there (or the other way round), and the
     * client may have run another one before it without a packet: two may, where the closest tick is one the client
     * leaves out (a knockback's is not).
     */
    private boolean landedUnseen(ClientTick t) {
        if (t.exact || t.ghosts == 0 || chosen.end.onGround == t.onGround) {
            return false;
        }
        // After a teleport the first of them may have sent its position, taken for the answer: it is the start's.
        return search.reach.leastFrom(chosen.end, client.sentX, client.sentY, client.sentZ, WallProbe.ALL_FACES)
                <= client.omit
                || t.reset
                        && search.reach.leastFrom(chosen.end, search.start.x, search.start.y, search.start.z,
                        WallProbe.ALL_FACES) <= client.omit;
    }

    /**
     * The start or its motion is only known to within the slack, and from the other side of a block's edge there the
     * client's move may be a legit one (a wall, a ceiling or a step it met, or did not).
     */
    private void shift(BlockStates w, ClientTick t) {
        boolean explained = verdict.score <= verdict.tolerance;
        int cap = search.runs.readCap;
        boolean capped = search.runs.capped;
        if (explained) {
            // Explained without the knockback on its way, but maybe also with it from there: not owed any more. The
            // tick is no miss either way, so the search has a small part of the reads only.
            t.velocity = 2;
            search.runs.readCap = Math.min(cap, dig.reads + InputRun.MAX_READS / 4);
        }
        verdict.shifted = shifts.find(w, t);
        if (verdict.shifted) {
            verdict.spread = 0.0D;
            verdict.score = t.exact ? verdict.score : shifts.gap(t, chosen.end);
        }
        if (explained) {
            t.velocity = 1;
            maybeTaken = verdict.shifted;
            search.runs.readCap = cap;
            search.runs.capped = capped;
        } else {
            // Out of runs (not every start was tried), or a block that is not known in the way of one: a miss is no
            // proof.
            verdict.shifted |= shifts.runs <= 0 || search.runs.capped || shifts.metUnknown;
        }
        verdict.judged &= !verdict.shifted;
    }

    /** Once the client is followed, which gives {@link Verdict#offset}: what may still explain a miss. */
    void close(BlockStates w, ClientTick t) {
        if (!verdict.judged && !verdict.shifted && t.exact && !unjudged && !chosen.end.uncertain && !search.anyUncertain
                && !pistonUnknown && from.motionSlack < Margins.MAX_SLACK) {
            beyondReach(w, t);
        }
        if (missed() && doubted(w, t)) {
            verdict.judged = false;
        }
        if (from.pistons != 0) {
            closePistons();
        }
        if (search.uncertainScore <= verdict.tolerance && !chosen.end.uncertain && verdict.offset > Margins.LANDED
                && (search.unsureInput || search.faces != WallProbe.FACE_FEET || !chosen.end.onGround
                        || verdict.offset > verdict.tolerance)) {
            // The closest input missed (or only came near, from a start not exactly known), but another touched a
            // block not known (taken as air) that may have stopped it on the sent position (a wall the server just
            // resent after a click on it). No proof, and the followed motion may be the wrong input's, as may the
            // states of the inputs that ended with it.
            verdict.judged &= verdict.offset <= verdict.tolerance;
            client.loseMotion();
        }
        if (!verdict.judged && t.exact && verdict.offset > verdict.tolerance) {
            // A miss that proves nothing: the client did what was not tried, so its motion is not the followed one's.
            client.loseMotion();
        }
    }

    private boolean missed() {
        return verdict.judged && verdict.offset > verdict.tolerance;
    }

    /**
     * Not judged because a block clipped a tick whose start is only known to within the slack (a step or an edge turns
     * a small difference into a large one). Blocks only shorten a move along the ground, so no start within the slack
     * ends farther from it than the longest move any input wanted plus the slack: a move past that went through the
     * blocks (a Phase after a stop against a wall), or is plain speed.
     */
    private void beyondReach(BlockStates w, ClientTick t) {
        double hx = t.x - search.start.x;
        double hz = t.z - search.start.z;
        double beyond = Math.sqrt(hx * hx + hz * hz) - search.maxFreeH - from.posSlack - from.motionSlack;
        if (beyond > Margins.EPSILON + Margins.LOOSE
                && !(search.cutAny && search.reach.meetsUnknown(w, t, Double.MAX_VALUE, from.options))) {
            verdict.judged = true;
            verdict.tolerance = Margins.EPSILON + Margins.LOOSE;
            verdict.offset = beyond;
        }
    }

    /** What makes a miss no proof. */
    private boolean doubted(BlockStates w, ClientTick t) {
        boolean loose = !verdict.strict && !from.pinned;
        if (loose && t.exact && search.start.walls.ceilingEdge(w, Math.max(t.y, chosen.end.y) - search.start.y,
                from.posSlack + Margins.LANDED)) {
            // The start is only known to within the slack, and a ceiling ends inside it: the client's head may have
            // missed the ceiling the closest tick hit, or hit the one it missed (a jump of 0.42 against 0.2). Only a
            // hit on the way down or against a wall counts as bumped above.
            return true;
        }
        if (from.mixedBlocks) {
            // One of two dug blocks broken and the other not: not tried.
            return true;
        }
        if (t.exact && search.anyUncertain
                && search.reach.meetsUnknown(w, t, verdict.tolerance + Margins.LANDED, from.options)) {
            // An input that ends no nearer met a block that is not known, which may be what stopped the client there or
            // what it stepped up from.
            return true;
        }
        // 1.9+: the start is only known within the slack (a position left out), and a block's side lies within it of
        // the start box's: from another start the move is clipped there or not (1.14+ also moves the longer horizontal
        // axis first), so a miss may be the start's.
        return loose && from.posSlack > 0.0D && Protocols.newerThan18(w.protocol())
                && shifts.edgeWithinSlack(w, from.posSlack);
    }

    /** Beside a moving piston, or one that could not be followed. */
    private void closePistons() {
        if (from.pistons < 0) {
            verdict.judged = false;
        } else {
            if (verdict.offset > verdict.tolerance && pistons.headSensitive()) {
                // A moving head's box depended on its shared bounds, which the client may hold otherwise.
                verdict.judged = false;
            }
            // The variants that explain the client's position stay hypotheses for the next tick.
            pistons.end(Math.max(verdict.tolerance, verdict.score) + Margins.LANDED, chosen.variant);
        }
        if (pistonUnknown) {
            client.settle = 0;
            client.motionSlack = Margins.MAX_SLACK;
        }
    }
}
