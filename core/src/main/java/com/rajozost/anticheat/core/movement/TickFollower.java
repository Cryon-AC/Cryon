package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** After a tick: the engine's state becomes the client's, with what is known of its motion. */
final class TickFollower {

    private final DigView dig;
    private final EitherBlocks blocks;
    private final WebHold webs;
    private final Choice chosen;
    private final ClientState client;
    private final InputSearch search;
    private final ShiftedStart shifts;
    private final Verdict verdict;
    private final TickStart from;
    private final VerticalRetry retry;

    /** The most of a move that is left as motion after it: the drag up and down, more than any friction. */
    static final double DRAG = 0.98D;
    /** The friction on a floor of plain blocks, 0.6 x 0.91. */
    static final double PLAIN_FRICTION = 0.6D * 0.91D;
    /** 0.91 - 0.6 x 0.91: how much a wrong on-ground changes the friction of a move. */
    private static final double GROUND_FRICTION_GAP = 0.91D - 0.6D * 0.91D;
    /**
     * Longest move the prediction follows the client through, in blocks: the server sends a player back that moves this
     * far beyond its own motion ({@code NetHandlerPlayServer.processPlayer}, "moved too quickly"). A longer one is
     * judged like any other, but the next tick starts from the motion predicted without it: a followed motion is tried
     * with every input through every block on its way, so the client would decide what a tick costs.
     */
    static final double MAX_FOLLOW = 10.0D;
    /** The last tick was the client's own: the on-ground it told is the one this tick starts with. */
    private boolean groundShown;
    /** {@link #groundShown} for the next tick. */
    boolean ownTick;
    /** Exact ticks since the last jump from the ground, -1 once landed or before any (names Bhop misses). */
    int jumpArc = -1;
    /** Ticks after a jump that a miss is named for the jump (a 1.8.9 sprint jump lands after 11-12). */
    static final int JUMP_ARC_TICKS = 12;
    boolean groundJump;

    // The tick being followed.
    /** The client told where it started. */
    private boolean exactStart;
    /** The corrected tick ends where the client did, and nothing hides what motion it has behind that. */
    private boolean plainLanded;
    /** The client is followed at all ({@link #MAX_FOLLOW}). */
    private boolean followed;
    /** From the corrected tick's end to the client. */
    private double ex;
    private double ey;
    private double ez;
    /** What a block took of the closest tick's move. */
    private double clipX;
    private double clipY;
    private double clipZ;

    TickFollower(DigView dig, EitherBlocks blocks, WebHold webs, Choice chosen, ClientState client, InputSearch search,
            ShiftedStart shifts, Verdict verdict, TickStart from) {
        this.dig = dig;
        this.blocks = blocks;
        this.webs = webs;
        this.chosen = chosen;
        this.client = client;
        this.search = search;
        this.shifts = shifts;
        this.verdict = verdict;
        this.from = from;
        retry = new VerticalRetry(chosen, search);
    }

    void begin() {
        groundJump = false;
        groundShown = ownTick;
        ownTick = false;
    }

    /**
     * After a tick with a position: {@link ClientState#state} becomes the chosen tick, corrected to end where the
     * client did, with what is known of its motion ({@link ClientState#settle}, {@link ClientState#motionSlack}, {@link
     * ClientState#altStarts}).
     */
    void follow(BlockStates w, ClientTick t) {
        measure(t);
        // Follow the client: the same tick with the difference added to the motion before the move.
        double slack = client.posSlack + client.motionSlack;
        exactStart = client.posSlack == 0.0D;
        plainLanded = false;
        boolean landed = correct(w, t);
        // A sneaking tick the prediction missed may have been held at an edge the corrected tick no longer reaches (the
        // correction aims at the held position), 1.16.2+ also in the air: the motion behind it is not known either.
        boolean maybeEdged = search.trial.edged || t.sneaking && verdict.offset > Margins.LANDED
                && (search.start.onGround || search.reach.edgeMayHold(w, t));
        if (landed) {
            goOn(w, t, maybeEdged);
        } else {
            missed(w, t);
        }
        if (plainLanded && !chosen.end.uncertain && chosen.end.onGround != t.onGround
                && search.uncertainScore <= Margins.LANDED + slack) {
            client.groundUnsure = true;
        }
        besideWalls(w, t, slack);
        keepTies(t);
        webs.settle(w, client, t, search.start, chosen.end);
        boots(w, t);
        if (chosen.end.uncertain || search.otherUncertain || search.tieUncertain
                && Protocols.cornerKeepsX(t.protocol)) {
            // Something the model does not reproduce touched the tick (a moving piston, a block not known): it may
            // have moved the player without its motion, which the correction would then learn as motion.
            client.settle = 0;
            client.motionSlack = Margins.MAX_SLACK;
        }
        client.state.x = t.x;
        client.state.y = t.y;
        client.state.z = t.z;
        endIn(w, t, landed);
        client.posSlack = 0.0D;
        client.sentX = t.x;
        client.sentY = t.y;
        client.sentZ = t.z;
    }

    /** The corrected tick ends where the client did. {@code maybeEdged}: it may have been held at an edge. */
    private void goOn(BlockStates w, ClientTick t, boolean maybeEdged) {
        if (search.trial.ceilingHeld || search.trial.flying
                && (search.trial.walls.touchesCeiling(w) || search.start.walls.touchesCeiling(w))) {
            // Flying against a ceiling (at the start: the vertical move comes first; or at the end): the vertical
            // motion goes on behind a position that does not show it.
            client.state.copyFrom(search.trial);
            client.settle = 0;
            client.motionSlack =
                    Math.max(client.motionSlack * Margins.SLACK_DECAY, Math.max(Margins.EDGE_SLACK, 6.0D * t.flySpeed));
        } else if (maybeEdged) {
            heldAtEdge(w, t);
        } else {
            plainLanded = true;
            landed(w, t);
        }
    }

    /** The cobweb and the block under the feet where the client ended, which its next tick starts with. */
    private void endIn(BlockStates w, ClientTick t, boolean landed) {
        if (!landed) {
            // The client's own move ended at the sent position, which decides its cobweb for the next tick.
            int web = client.state.inside.webAt(w);
            if (web >= 0) {
                client.state.inWeb = web == 1;
            }
        }
        if (dig.touched > 0 && client.altStartCount == 0) {
            dig.air = !chosen.air;
            int other = client.state.inside.webAt(w);
            dig.air = chosen.air;
            client.webUnsure = other >= 0 && (other == 1) != client.state.inWeb;
        }
        if (dig.touched > 0 && t.protocol >= Protocols.V1_20 && client.state.onGround) {
            client.state.footing.splitSupport(w, dig);
            for (int i = 0; i < client.altStartCount; i++) {
                client.altStart(i).footing.splitSupport(w, dig);
            }
        }
        if (t.eitherFlight()) {
            // A cobweb does not catch a flying player (EntityPlayer.setInWeb), and whether it flew is not known.
            client.state.flying = false;
            client.webUnsure |= client.state.inside.webAt(w) != 0;
            client.state.flying = chosen.end.flying;
        }
    }

    /** How far the closest tick ended from the client, and whether it jumped. */
    private void measure(ClientTick t) {
        double dx = t.x - chosen.end.x;
        double dy = t.y - chosen.end.y;
        double dz = t.z - chosen.end.z;
        verdict.offset = Math.sqrt(dx * dx + dy * dy + dz * dz);
        verdict.groundMismatch = chosen.end.onGround != t.onGround;
        groundJump = chosen.jump && chosen.startGround && !chosen.end.uncertain && !chosen.end.inWater
                && !chosen.end.inLava
                && verdict.offset <= Margins.JUMP_LANDED;
        if (chosen.jump && chosen.startGround) {
            jumpArc = 0;
        } else if (t.onGround) {
            jumpArc = -1;
        } else if (jumpArc >= 0) {
            jumpArc++;
        }
    }

    /**
     * Runs the chosen tick again ({@link InputSearch#trial}) with its motion corrected so that it ends where the client
     * did. False if it does not: a block is in the way, or it is too far ({@link #MAX_FOLLOW}).
     */
    private boolean correct(BlockStates w, ClientTick t) {
        double dx = t.x - chosen.end.x;
        double dy = t.y - chosen.end.y;
        double dz = t.z - chosen.end.z;
        // Flying in a cobweb the move is the motion x 0.25 / x 0.05 (Entity.moveEntity), and the vertical motion
        // outlives the web (moveEntityWithHeading keeps 0.6 of it): the correction is aimed through the web.
        boolean webFlight = chosen.end.flying && search.start.inWeb;
        double fh = webFlight ? 1.0D / 0.25D : 1.0D;
        double fv = webFlight ? 1.0D / 0.05000000074505806D : 1.0D;
        // An axis that landed to within LANDED needs no correction: the rest is rounding (the client derives its
        // position from its bounding box, an ulp from ours), and an ulp of motion into a wall the box touches
        // would hit it (isCollidedHorizontally: a ladder climb, a sprint stop) where the client's did not.
        search.trial.copyFrom(search.start);
        search.trial.corrX = Math.abs(dx) <= Margins.LANDED ? 0.0D : dx * fh;
        search.trial.corrY = Math.abs(dy) <= Margins.LANDED ? 0.0D : dy * fv;
        search.trial.corrZ = Math.abs(dz) <= Margins.LANDED ? 0.0D : dz * fh;
        // In a web flight the motion behind the move counts, which is the longer one.
        followed = InputSearch.within((t.x - search.start.x) * fh, (t.y - search.start.y) * fv,
                (t.z - search.start.z) * fh, MAX_FOLLOW);
        if (followed) {
            search.runChosen(w, t, search.trial);
        } else {
            search.trial.copyFrom(chosen.end);
        }
        ex = t.x - search.trial.x;
        ey = t.y - search.trial.y;
        ez = t.z - search.trial.z;
        clipX = chosen.end.x - search.start.x - chosen.end.wantedX;
        clipY = chosen.end.y - search.start.y - chosen.end.wantedY;
        clipZ = chosen.end.z - search.start.z - chosen.end.wantedZ;
        if (followed && Math.sqrt(ex * ex + ey * ey + ez * ez) > Margins.LANDED
                && (clipX != 0.0D || clipY != 0.0D || clipZ != 0.0D)) {
            // A block clipped the closest tick, but the client did not end against it: the difference to the client
            // is the clipped end's, not the motion's. Aimed at the client's move from the unclipped one instead (a
            // ladder touched or not decides a climb; a flight keeps a wrong vertical motion for good). An axis that
            // landed keeps its block: without the floor under it the tick would end in the air.
            search.trial.copyFrom(search.start);
            search.trial.corrX = Math.abs(dx) <= Margins.LANDED ? 0.0D : (dx + clipX) * fh;
            search.trial.corrY = Math.abs(dy) <= Margins.LANDED ? 0.0D : (dy + clipY) * fv;
            search.trial.corrZ = Math.abs(dz) <= Margins.LANDED ? 0.0D : (dz + clipZ) * fh;
            search.runChosen(w, t, search.trial);
            ex = t.x - search.trial.x;
            ey = t.y - search.trial.y;
            ez = t.z - search.trial.z;
        }
        return Math.sqrt(ex * ex + ey * ey + ez * ez) <= Margins.LANDED;
    }

    /** Held at an edge by sneaking: the motion keeps growing behind a position that does not move. */
    private void heldAtEdge(BlockStates w, ClientTick t) {
        boolean pinned = from.pinned;
        boolean mayFly = t.mayFly();
        boolean mayJump = from.options.mayJump;
        client.state.copyFrom(search.trial);
        client.settle = 0;
        client.motionSlack =
                Math.max(client.motionSlack * Margins.SLACK_DECAY, search.start.inWater
                && Protocols.swims(t.protocol)
                ? Margins.SWIM_EDGE_SLACK * Math.max(1.0D, t.sprintSpeed / 0.13D) : Margins.EDGE_SLACK);
        if (verdict.offset > Margins.LANDED) {
            // The closest tick stayed clear of the edge: its motion may go on behind it, a knockback's too. An edge
            // only holds back: nothing is hidden where the client went farther than that tick.
            double hiddenX = heldBack(t.x - search.start.x, chosen.end.x - search.start.x) ? chosen.end.motionX
                    - search.trial.motionX : 0.0D;
            double hiddenZ = heldBack(t.z - search.start.z, chosen.end.z - search.start.z) ? chosen.end.motionZ
                    - search.trial.motionZ : 0.0D;
            client.motionSlack = Math.min(Margins.MAX_SLACK,
                    Math.max(client.motionSlack, Math.sqrt(hiddenX * hiddenX + hiddenZ * hiddenZ)
                            + Margins.EDGE_SLACK));
        }
        if ((!exactStart || verdict.groundMismatch && !verdict.strict && !pinned) && mayJump
                && verdict.offset > Margins.LANDED && jumpHidden(t, search.trial, mayFly)) {
            // From a start the client left out: a jump the slack hid leaves up to 0.42 more (as below). So does the jump
            // that came nearest where the client stepped up instead: it stands.
            client.motionSlack = Margins.MAX_SLACK;
        }
        if (verdict.offset > Margins.LANDED && !verdict.strict && !pinned) {
            wallUnsure(w);
        }
    }

    /** The corrected tick ends where the client did: its motion is the client's, as well as the start was known. */
    private void landed(BlockStates w, ClientTick t) {
        boolean pinned = from.pinned;
        boolean mayFly = t.mayFly();
        double dy = t.y - chosen.end.y;
        if (client.settle < Margins.SETTLED && !pinned && !chosen.end.flying) {
            retry(w, t);
        }
        // Slime turns a fall around with its whole speed, of which the sent position hides what the floor took
        // (and slows the walk by the speed): not known unless the tick before was followed as well, and hid no jump.
        boolean bounce = search.trial.bounced && !pinned
                && (client.settle <= 1 || from.motionSlack >= Margins.MAX_SLACK);
        client.state.copyFrom(search.trial);
        client.state.box.stayed(search.start, t);
        if (!verdict.strict && !pinned && client.stood(w, t)) {
            client.state.motionX = 0.0D;
            client.state.motionZ = 0.0D;
            client.state.box.clear();
            client.settle = Margins.SETTLED;
            client.motionSlack = 0.0D;
            if (dig.touched == 0) {
                blocks.known();
            }
            return;
        }
        boolean shown = client.settle < Margins.SETTLED && verdict.offset <= verdict.tolerance && !mayFly
                && !from.mixedBlocks && dig.touched == 0
                && movedFreely(w, t);
        // From one of the states the last tick may have left, exactly: as known as before that tick.
        client.settle = bounce ? 0 : exactStart && (pinned || shown) ? Margins.SETTLED : exactStart ? client.settle
                + 1 : 1;
        if (client.settle >= Margins.SETTLED) {
            client.motionSlack = 0.0D;
        } else if (shown) {
            // Where it started is known to within the slack, so the move is, and the friction takes some of that.
            client.motionSlack = client.posSlack;
        } else {
            client.motionSlack = loose(w, t, dy);
            if (bounce) {
                client.motionSlack = Math.min(Margins.MAX_SLACK, client.motionSlack + from.motionSlack);
            }
        }
        if ((verdict.offset > Margins.LANDED || verdict.shifted || from.wallMotions != 0) && !verdict.strict
                && !pinned) {
            wallUnsure(w);
            ceilingUnsure(w, t);
        }
        if (search.trial.liftEither) {
            client.otherStart |= ClientState.OTHER_LIFT;
            client.liftedY = search.trial.otherMotionY;
        }
    }

    /**
     * Still learning: the corrected tick ends with the other on-ground than the client's, or under a ceiling, so its
     * vertical motion may be the wrong one of two that end alike (on slime the client is on the ground every other
     * tick, after a bounce of 0.0784 or after none).
     */
    private void retry(BlockStates w, ClientTick t) {
        if (search.trial.onGround != t.onGround) {
            retry.standing(w, t);
            if (t.onGround && !search.trial.onGround) {
                if (t.y < search.start.y) {
                    retry.landing(w, t);
                } else if (t.y > search.start.y) {
                    retry.stepUp(w, t);
                }
            }
        }
        if (search.trial.corrY > 0.0D && t.y > search.start.y) {
            retry.underCeiling(w, t);
        }
    }

    /**
     * How far the corrected tick's motion may be from the client's, from a start not exactly known. {@code dy}: how
     * much higher the client ended than the closest tick.
     */
    private double loose(BlockStates w, ClientTick t, double dy) {
        boolean mayFly = t.mayFly();
        // The start's on-ground (friction, a jump) may still be wrong: the post-move motion is the move
        // times 0.546 or 0.91, and a ground flip changes the vertical motion by up to 0.08.
        double mx = t.x - search.start.x;
        double mz = t.z - search.start.z;
        // A jump the slack hid (a jump onto a slab ends where the step does) leaves up to 0.42 more. A client
        // that stands where it last sent (a reminder) hid none: a jump that ends there hit a ceiling at once,
        // which cleared it (not in flight). The jump key of a flight only adds to the motion followed.
        boolean leaps = !mayFly || client.lastReportedGround || search.start.onGround || search.start.inWater
                || search.start.inLava
                || Surroundings.climbJump(w, search.start, t);
        double vertical = from.options.mayJump && jumpHidden(t, search.trial, mayFly)
                && (client.posSlack > 0.0D && (mayFly || Math.abs(t.x - client.sentX) > Margins.LANDED
                || Math.abs(t.y - client.sentY) > Margins.LANDED
                        || Math.abs(t.z - client.sentZ) > Margins.LANDED)
                || !verdict.strict && leaps && Math.abs(dy) > Margins.LANDED
                        && verdict.offset <= verdict.tolerance) ? Margins.MAX_SLACK : 0.08D;
        if (verdict.offset > Margins.LANDED && Protocols.newerThan18(w.protocol())
                && (search.trial.onLadder || blocks.endsOnLadder(search.trial))) {
            // 1.9+ on a ladder or vine (idle ticks before made the start loose): the lift after the move
            // replaced the corrected vertical motion, so it is still not known.
            vertical = Math.max(vertical, Margins.CLIMB_SLACK);
        }
        if (verdict.offset > Margins.LANDED && Protocols.modernCollision(t.protocol)
                && (search.start.inWater || search.start.inLava)) {
            // The same in a liquid, where the closest input against a wall climbs out (0.3 up after the
            // move) and the client's own may have stayed clear, or the other way round.
            vertical = Math.max(vertical, 0.30000001192092896D + 0.08D);
        }
        return Math.max(client.posSlack, GROUND_FRICTION_GAP * Math.sqrt(mx * mx + mz * mz) + vertical);
    }

    /** The corrected tick ends elsewhere: the client goes on with the closest input's motion. */
    private void missed(BlockStates w, ClientTick t) {
        boolean pinned = from.pinned;
        boolean mayFly = t.mayFly();
        boolean mayJump = from.options.mayJump;
        client.state.copyFrom(chosen.end);
        client.settle = 0;
        // Judged and not followed: the motion is the predicted one, known well enough to judge the next tick
        // loosely, so a client that moves on like that fails every tick.
        client.motionSlack = Math.max(client.motionSlack * Margins.SLACK_DECAY,
                !followed && verdict.judged ? Margins.MAX_SLACK * Margins.SLACK_DECAY : verdict.offset
                        + client.posSlack);
        if (followed && !verdict.strict && !pinned && verdict.offset <= verdict.tolerance) {
            // A block stopped the closest tick, but the client got past it, from beside it in the slack: with the
            // motion the block took.
            double lostX = clipX != 0.0D && Math.abs(ex) > Margins.LANDED ? chosen.end.wantedX : 0.0D;
            double lostY = clipY != 0.0D && Math.abs(ey) > Margins.LANDED ? chosen.end.wantedY : 0.0D;
            double lostZ = clipZ != 0.0D && Math.abs(ez) > Margins.LANDED ? chosen.end.wantedZ : 0.0D;
            client.motionSlack = Math.min(Margins.MAX_SLACK, client.motionSlack
                    + Math.sqrt(lostX * lostX + lostY * lostY + lostZ * lostZ));
        }
        if (followed && !exactStart && mayJump && jumpHidden(t, chosen.end, mayFly)) {
            // From a start the client left out, against a step: a jump and a step end alike, and the one
            // followed may be the wrong one (as when the correction lands, see above).
            client.motionSlack = Margins.MAX_SLACK;
        }
        if (!verdict.strict && !pinned
                && (chosen.end.movedInLiquid() || chosen.end.onLadder || blocks.endsOnLadder(chosen.end))
                && (from.posSlack > 0.0D && verdict.offset > Margins.LANDED
                        || chosen.end.walls.touchedWall(w, search.start))) {
            // The closest input was lifted at a wall, or was not: the client may have done the other, also at a wall
            // that one stayed clear of from a start whose position was not sent.
            client.otherStart = ClientState.OTHER_LIFT;
            client.liftedY = chosen.end.otherMotionY;
        } else if (!verdict.strict && !pinned) {
            ceilingUnsure(w, t);
        }
    }

    /** Another input may have ended here too, stopped or grazed by a wall this one met: it left another motion. */
    private void besideWalls(BlockStates w, ClientTick t, double slack) {
        int sides = search.faces & (WallProbe.FACE_X | WallProbe.FACE_Z);
        if (!plainLanded || chosen.end.uncertain || sides == 0) {
            return;
        }
        if (search.uncertainScore <= Margins.LANDED + slack) {
            // Another input may have been stopped here by a block not known: without its motion that way, and
            // lifted by it in a liquid or on a ladder.
            client.otherStart = sides;
            if (search.start.inWater || search.start.inLava || chosen.end.movedInLiquid() || chosen.end.onLadder
                    || blocks.endsOnLadder(chosen.end)) {
                client.otherStart |= ClientState.OTHER_LIFT;
                client.liftedY = chosen.end.otherMotionY;
            }
        }
        int graze = chosen.end.walls.grazes(w, search.start.x, search.start.z) & sides;
        for (int g = 1; g <= graze; g++) {
            if ((g & ~graze) != 0) {
                continue;
            }
            search.phase.corrX = 0.0D;
            search.phase.corrY = 0.0D;
            search.phase.corrZ = 0.0D;
            search.start.grazed = g;
            search.runChosen(w, t, search.phase);
            search.start.grazed = 0;
            double d = InputSearch.divergence(chosen.end, search.phase);
            if (d > 0.0D && InputSearch.distance(t, search.phase) <= Margins.LANDED) {
                verdict.spread = Math.max(verdict.spread, d);
                search.keepTie(search.phase);
            }
        }
    }

    /** Inputs that end alike and leave different motions: each a start of the next tick, or not known. */
    private void keepTies(ClientTick t) {
        boolean pinned = from.pinned;
        if (verdict.spread > 0.0D) {
            if (plainLanded && (verdict.strict || pinned) && exactStart && search.tieEndCount > 0 && !search.tieOverflow
                    && !chosen.end.uncertain && !from.mixedBlocks) {
                // Inputs that end alike and leave different states (a jump and a step onto a slab, keys against
                // a wall in water): all of them were tried and kept, so the next tick starts from each of them
                // and is judged at once (before 2026-12-20 it learned the motion again over three ticks).
                for (int i = 0; i < search.tieEndCount; i++) {
                    client.setStart(i, search.tieEnds[i], t);
                }
                client.altStartCount = search.tieEndCount;
            }
            client.settle = 0;
            client.motionSlack = Math.max(client.motionSlack, Math.min(verdict.spread, Margins.MAX_SLACK));
        }
    }

    /** Boots the server is not sure of, in water. */
    private void boots(BlockStates w, ClientTick t) {
        boolean pinned = from.pinned;
        if (from.options.anyStrider() && chosen.end.inWater && !chosen.end.flying) {
            // Boots not known in water: each Depth Strider level has its own friction. From an exact start the levels
            // that land are the ones the client may have (kept above if they differ). A correction ends in the same
            // place with every level: each leaves its own motion, all of them starts of the next tick.
            boolean landed = plainLanded && exactStart && verdict.offset <= Margins.LANDED;
            client.poseLost = landed ? verdict.spread > 0.0D
                    && (client.poseLost || search.tieOverflow && verdict.spread >= Margins.MAX_SLACK) : client.poseLost;
            if (landed ? verdict.spread > 0.0D && (search.tieOverflow || !verdict.strict && !pinned)
                    : client.poseLost || !plainLanded || !exactStart || verdict.spread > 0.0D || client.settle == 0
                            || client.otherStart != 0
                    || !striderStarts(w, t)) {
                client.altStartCount = 0;
                client.settle = 0;
                client.motionSlack = Math.max(client.motionSlack, Margins.STRIDER_SLACK);
            } else if (!landed && client.altStartCount > 0) {
                client.altLearning = client.settle < Margins.SETTLED;
                if (!client.altLearning) {
                    client.settle = 0;
                    client.motionSlack = Margins.STRIDER_SLACK;
                }
            }
        } else {
            client.poseLost = false;
        }
    }

    /**
     * The followed tick again with each other Depth Strider level the client may have, corrected to the same place: a
     * start of the next tick where it leaves another motion. False if one ends elsewhere, or there are too many.
     */
    private boolean striderStarts(BlockStates w, ClientTick t) {
        int level = search.start.depthStrider;
        client.altStartCount = 0;
        boolean all = true;
        for (int ds = 0; ds <= 3 && all; ds++) {
            if (ds == level || InputSearch.otherStrider(t, ds)) {
                continue;
            }
            search.start.depthStrider = ds;
            search.phase.corrX = 0.0D;
            search.phase.corrY = 0.0D;
            search.phase.corrZ = 0.0D;
            search.runChosen(w, t, search.phase);
            double dx = t.x - search.phase.x;
            double dy = t.y - search.phase.y;
            double dz = t.z - search.phase.z;
            search.phase.corrX = Math.abs(dx) <= Margins.LANDED ? 0.0D : dx;
            search.phase.corrY = Math.abs(dy) <= Margins.LANDED ? 0.0D : dy;
            search.phase.corrZ = Math.abs(dz) <= Margins.LANDED ? 0.0D : dz;
            search.runChosen(w, t, search.phase);
            all = InputSearch.distance(t, search.phase) <= Margins.LANDED;
            if (all && InputSearch.divergence(client.state, search.phase) > 0.0D) {
                all = client.altStartCount < search.mostStarts;
                if (all) {
                    client.setStart(client.altStartCount++, search.phase, t);
                }
            }
        }
        search.start.depthStrider = level;
        return all;
    }

    /**
     * Whether the tick that ended as {@code end} may have been a jump that ended as another input: never on the ground,
     * which only a move down ends on ({@code Entity.moveEntity}).
     */
    private static boolean jumpHidden(ClientTick t, PlayerPhysics end, boolean mayFly) {
        return mayFly || !t.onGround || !end.onGround || end.bounced;
    }

    /**
     * Followed by a correction to a place against a wall, or against one it passed on the way: the client may have run
     * into it there (its motion that way is then 0), which the closest input, from a wrong motion, did not reach. In a
     * liquid or on a ladder the wall also lifts it after the move, or did not. Two starts can also both land on the
     * position, one lifted and one not.
     */
    private void wallUnsure(BlockStates w) {
        client.otherStart = search.trial.walls.wallsAhead(w, search.start);
        if ((search.start.inWater || search.start.inLava || search.trial.movedInLiquid() || search.trial.onLadder
                || blocks.endsOnLadder(search.trial))
                && search.trial.walls.touchedWall(w, search.start)) {
            client.otherStart |= ClientState.OTHER_LIFT;
            client.liftedY = search.trial.otherMotionY;
        }
    }

    /**
     * The same for a ceiling whose edge lies within the slack of the start: the client's head met it, which ended the
     * rise, or passed beside it, and a knockback of 0.36 ends within 0.01 of a 1.65 high sneaker's ceiling either way.
     */
    private void ceilingUnsure(BlockStates w, ClientTick t) {
        double beside = t.ghosts > 0 ? Math.max(client.posSlack, client.omit) : client.posSlack;
        double rise = chosen.end.wantedY;
        if (rise <= 0.0D || beside == 0.0D || chosen.end.flying || search.start.flying || search.start.inWeb
                || chosen.end.inWeb || search.start.inWater
                || search.start.inLava || chosen.end.inWater || chosen.end.inLava || chosen.end.onLadder
                        || blocks.endsOnLadder(chosen.end)
                || !search.start.walls.ceilingEdge(w, rise, beside + Margins.LANDED)) {
            return;
        }
        client.otherStart |= ClientState.OTHER_LIFT;
        client.liftedY = client.state.motionY > 0.0D ? -0.08D * DRAG : (rise - 0.08D) * DRAG;
    }

    /**
     * True if the move of a tick with a position shows the motion behind it, whatever it was before: the move times the
     * friction of its start, which is known ({@link #groundShown}). {@link InputSearch#trial} ends there, and nothing
     * but the floor stopped it or may have stopped the client on its way from within {@link ClientState#posSlack} of
     * its start.
     */
    private boolean movedFreely(BlockStates w, ClientTick t) {
        if (!groundShown || t.ghosts != 0 || search.start.onGround != client.lastReportedGround
                || search.trial.onGround != t.onGround
                || search.trial.uncertain || search.trial.bounced || search.trial.bumped && !search.trial.floorOnly
                        || search.trial.flying || search.start.flying
                || search.start.inWeb || search.trial.inWeb || search.start.inWater || search.start.inLava
                        || search.trial.inWater || search.trial.inLava
                || search.trial.onLadder || blocks.endsOnLadder(search.trial)
                        || Surroundings.liquidWithin(w, search.start, client.posSlack)
                || client.liftsNear(w, client.posSlack) || search.trial.walls.wallsAhead(w, search.start) != 0
                || search.start.sneaking
                        && (search.reach.edgeMayHold(w, t) || client.posSlack > 0.0D && !shifts.openFloor(w))) {
            return false;
        }
        return (search.trial.wantedY <= 0.0D || !search.trial.walls.touchesCeiling(w))
                && search.start.walls.sweepFree(w, search.trial.x, search.trial.y, search.trial.z, client.posSlack);
    }

    /** Whether a move of {@code by} along one axis is one of {@code wanted} that an edge stopped short. */
    private static boolean heldBack(double by, double wanted) {
        return wanted > 0.0D ? by < wanted : by > wanted;
    }
}
