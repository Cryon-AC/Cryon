package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Predicts one player's movement tick by tick with {@link PlayerPhysics} and compares it with the position the client
 * sent. Every input the client could have had is tried (the keys, jump, an item in use, a sprinting hit's slowdown, a
 * velocity it may have applied, OptiFine's Fast Math); the closest prediction is the client's tick, and its distance to
 * the sent position is the offset. A legit client is reproduced to rounding (about 1e-12), so the offset of any
 * movement cheat that changes the position is visible from the first tick.
 *
 * <h2>Following the client</h2> After each tick the prediction is corrected to the sent position: the chosen tick is
 * run again with the difference added to the motion before the move, which reproduces the client's own post-move motion
 * whatever input it had (the motion after a free move is the move times the friction). So each tick is judged on its
 * own, starting where the client really was, and a cheat in one tick does not spill into the next.
 *
 * <h2>Uncertainty</h2> A position the client did not send (it moved less than 0.03 since the last one it sent) is only
 * known to within 0.03 of that one: the prediction carries a slack ({@link ClientState#posSlack}, {@link
 * ClientState#motionSlack}) that is added to the tolerance until a correction from an exactly known start removes it,
 * and a tick whose move touched a block while the slack is not zero is not judged (a step or an edge turns a small
 * difference into a large one). Ticks the model does not reproduce (unknown blocks, a push out of a block, flight,
 * pushes from entities) are not judged; the prediction still follows the client through them.
 *
 * <p>No allocation per tick. Not thread-safe: one predictor per player, used by one thread at a time.
 */
public final class MovementPredictor extends PredictedTick {

    private final IdleTicks idle = new IdleTicks(dig, client, search);
    private final StartSearch starts = new StartSearch(dig, pistons, chosen, client, search, blocks, webs, idle, from);
    private final TeleportStart teleports = new TeleportStart(chosen, client, search, verdict);
    private final WordStarts words = new WordStarts(client);
    private final FlightStarts flights = new FlightStarts(client);
    private final TickJudge judge = new TickJudge(dig, pistons, chosen, client, search, verdict, from, shifts);
    private final KnockbackStates pushed = new KnockbackStates(chosen, client, search, verdict, from);
    private final LeftOutFollower leftOut =
            new LeftOutFollower(dig, blocks, webs, chosen, client, search, teleports, verdict, from);

    /** Ticks after an applied velocity in which a cut motion is still traced back to the knockback. */
    public static final int KNOCKBACK_TICKS = 10;
    private long ghostTicks;
    /**
     * Idle ticks the client may have run without a packet before the last tick ({@link ClientTick#ghosts}), or 0 when
     * the search proved none could have: the tick was tried from the last one's end and no idle tick stays within the
     * threshold of the sent position with the reported ground ({@link IdleTicks#ghostPossible}, {@link
     * IdleTicks#ghostSearch}).
     */
    private int idleBound;

    /** The height and the way sideways, each alone, for a start known only to within a slack. */
    private final OpenJudge open = new OpenJudge(dig, chosen, client, verdict);

    /** {@link EitherBlocks#unsure} in this tick. */
    private boolean blocksUnsure;

    /** What tells when the eyes of the client it follows were in water. */
    public EyesInWater eyes() {
        return new EyesInWater(client);
    }

    /** Forgets the player (world change, respawn): the next exact position starts a new prediction. */
    public void forget() {
        client.known = false;
        client.lost = false;
        open.forget();
        pistons.forget();
        client.altStartCount = 0;
        client.otherStart = 0;
        client.sinceVelocity = Integer.MAX_VALUE;
    }

    /**
     * Runs one client tick. Afterwards {@link #judged()} tells whether it was compared, {@link #offset()} by how
     * much the sent position differs from the closest legit prediction.
     */
    public void tick(BlockStates world, ClientTick t) {
        open.begin(t);
        shifts.runs = Math.min(ShiftedStart.SHIFT_RUNS, shifts.runs + ShiftedStart.SHIFT_RUNS_PER_TICK);
        search.runs.capped = false;
        dig.reads = 0;
        from.blocksChanged = dig.touched > 0 || client.webUnsure;
        search.runs.ranBefore = search.runs.simulations;
        int inside = client.state.box.overlaps();
        run(world, t);
        if (!blocks.follow(blocksUnsure, verdict, t)) {
            blocksUnsure = false;
        } else if (!blocksUnsure && !blocks.missed(verdict)) {
            unjudge();
        }
        // A miss in both worlds is one, unless the client may have a mix of them.
        boolean missed = dig.groups < 2 && verdict.judged && verdict.offset > verdict.tolerance;
        // A boat that may have been there was, or an effect may have come: what the client kept of its motion is not known.
        boolean stopped = t.besideVehicle && verdict.offset > Margins.LANDED || t.own.changing;
        if (search.runs.capped || blocksUnsure && !missed || stopped) {
            double slack = search.runs.capped || stopped ? Margins.MAX_SLACK
                    : Math.max(client.motionSlack, blocks.wrongBy());
            giveUp(t);
            client.motionSlack = slack;
        }
        if (t.besideVehicle && stopped && !t.onGround) {
            client.state.fallDistance = Double.NaN; // it may have landed on the boat
        }
        if (t.besideVehicle && Protocols.modernCollision(world.protocol())) {
            client.state.body |= Body.UNSURE; // the boat may have held it in its pose, or put it in another
        }
        if (client.known && (client.state.uncertain || blocks.learning() || search.runs.capped && dig.touched > 0)) {
            client.webUnsure |= blocks.mayEndInWeb(client.state);
        }
        dig.enter(world);
        dig.solids = t.solids;
        open.judge(world, t, blocks, inside | client.state.box.overlaps());
    }

    /**
     * After a {@link InputRun#capped} tick: nothing was proved, any of its knockbacks may have been taken, and
     * the client's motion is learned from its next moves.
     */
    private void giveUp(ClientTick t) {
        unjudge();
        follower.groundJump = false;
        knockback.found = false;
        client.dropStarts();
        client.settle = 0;
        client.motionSlack = Margins.MAX_SLACK;
        chosen.tieMask = t.velocity == 2 ? 0 : 1;
        for (int v = 1; v <= 1 + t.velAlts && t.velocity != 0; v++) {
            chosen.tieMask |= 1 << v;
        }
    }

    /** The last tick proved nothing. */
    private void unjudge() {
        if (verdict.judged) {
            verdict.judged = false;
            verdict.judgedTicks--;
            verdict.strictTicks -= verdict.strict ? 1 : 0;
        }
        inputs.giveUp();
    }

    private void run(BlockStates world, ClientTick t) {
        blocksUnsure = false;
        dig.enter(world);
        dig.solids = t.solids;
        dig.air = false;
        begin(t);
        if (t.unknown || !client.known && !t.reset) {
            words.skipped(t);
        }
        if (t.unknown) {
            lose(world, t);
            return;
        }
        client.resetUnsure = false;
        client.sprintUnsure = false;
        if (t.reset) {
            teleports.teleport(dig, t);
        }
        if (!client.known) {
            if (t.exact) {
                client.begin(dig, t);
                pistons.lose(world);
            }
            return;
        }
        if (t.back && !t.reset) {
            teleports.putBack(t);
        }
        words.begin(t);
        if (t.riptide > 0 || t.otherRiptide > 0) {
            flights.thrown(dig, t);
        }
        webs.begin(client, t);
        if (!starts.run(world, dig, t)) {
            client.known = false;
            pistons.lose(world);
            client.altStartCount = 0;
            return;
        }
        choose(t);
        boolean kept = search.leftOut.open() && search.leftOut.complete(search.runs.capped);
        blocksUnsure = !kept && blocks.unsure(t, from.fuzzy);
        judge.open(dig, t);
        inputs.judgeInput(dig, t);
        if (t.exact) {
            pushed.find(dig, t, dig.touched);
            follower.follow(dig, t);
            blocks.eitherMotion(t, client, verdict, from);
            webs.maybeKept(client, t, search);
            pushed.follow(t);
            if (judge.maybeTaken) {
                // Followed as taken, which it may not be.
                client.motionSlack = Margins.MAX_SLACK;
            }
            besideIce(dig, t);
        } else {
            leftOut.follow(dig, t);
        }
        if (kept) {
            search.leftOut.follow();
        } else if (!t.exact) {
            // The client may have ended in a cobweb this near, which can be gone before its next tick, or out of it.
            double near = client.posSlack + Margins.LANDED;
            client.webUnsure |= client.state.inside.webNear(dig, near)
                    && !(client.state.inWeb && webs.sure(client.state, near));
        }
        judge.close(dig, t);
        inputs.close(dig, t);
        if (verdict.judged) {
            verdict.judgedTicks++;
            verdict.strictTicks += verdict.strict ? 1 : 0;
        }
        followKnockback(dig, t);
        leave(dig, t);
    }

    /** Before a tick: nothing came out of it yet. */
    private void begin(ClientTick t) {
        flights.next(t);
        verdict.judged = false;
        verdict.offset = 0.0D;
        chosen.usedVelocity = false;
        chosen.idleTook = false;
        chosen.usedCand = 0;
        chosen.tieMask = 0;
        knockback.found = false;
        follower.begin();
        inputs.begin();
        idleBound = t.ghosts;
        client.answerGap = 0.0D;
        client.omit = Protocols.movementThreshold(t.protocol);
        if (client.leftOutMove >= 0.0D) {
            if (t.exact && client.known && !t.unknown && !t.reset && client.plainFloorUnder(dig)) {
                client.motionSlack = Math.min(client.motionSlack, TickFollower.PLAIN_FRICTION * client.leftOutMove);
            }
            client.leftOutMove = -1.0D;
        }
        if (t.pushSlack > 0.0D) {
            client.pushed(t);
        }
        from.posSlack = client.posSlack;
        from.motionSlack = client.motionSlack;
        client.hiddenTicks = client.motionSlack < Margins.MAX_SLACK ? 0 : client.hiddenTicks;
        if (client.sinceVelocity <= KNOCKBACK_TICKS) {
            client.sinceVelocity++;
        }
    }

    /** A tick the engine does not play ({@link ClientTick#unknown}): the next known one starts anew. */
    private void lose(BlockStates world, ClientTick t) {
        if (t.exact) {
            client.state.x = t.x;
            client.state.y = t.y;
            client.state.z = t.z;
        }
        client.lastReportedGround = t.onGround;
        client.known = false;
        client.lost = true;
        pistons.lose(world);
        client.altStartCount = 0;
        client.sinceVelocity = Integer.MAX_VALUE;
        if (Protocols.newerThan18(t.protocol)) {
            // What the client takes from this tick into the next: a teleport keeps its on-ground, keys, pose and
            // the cobweb or lava it touched.
            client.lastSprinting = t.sprinting;
            client.lastSneaking = t.sneaking;
            client.state.poses.skipped(dig, t.x, t.y, t.z, t.sneaking, t.sprinting);
        }
    }

    /** Takes the closest input for the client's: what it tells of the next tick. */
    private void choose(ClientTick t) {
        client.lastFlying = chosen.end.flying;
        client.lastKeys = chosen.keys;
        client.lastItem = chosen.item && chosen.keys != 0 || client.lastItem && chosen.keys == 0;
        knockback.trigBefore = client.preferTrig;
        if (t.exact && search.bestScore <= (from.fuzzy ? Margins.LANDED : Margins.EPSILON)) {
            // Only a tick that lands shows the sine table: within a slack, and in a cheat's move no input explains,
            // the closest input may be any table's.
            client.preferTrig = chosen.end.trig;
        }
        verdict.predictedX = chosen.end.x;
        verdict.predictedY = chosen.end.y;
        verdict.predictedZ = chosen.end.z;
    }

    /**
     * From a start known to within the slack (or idle ticks) at the edge of ice: which of the two it slid on is not
     * known, nor how much of its move it keeps.
     */
    private void besideIce(BlockStates w, ClientTick t) {
        double beside = t.ghosts > 0 ? Math.max(from.posSlack, client.omit) : from.posSlack;
        if (beside <= 0.0D || !chosen.startGround || verdict.strict || from.pinned) {
            return;
        }
        double keeps = search.start.footing.frictionBeside(w, beside);
        if (keeps > 0.0D) {
            double mx = t.x - search.start.x;
            double mz = t.z - search.start.z;
            client.motionSlack = Math.max(client.motionSlack, keeps * (Math.sqrt(mx * mx + mz * mz) + beside));
            client.settle = Math.min(client.settle, Margins.SETTLED - 1);
        }
    }

    /** What became of a knockback: a share of it, if that explains a miss, and how long a cut is traced back to it. */
    private void followKnockback(BlockStates w, ClientTick t) {
        boolean missed = verdict.offset > verdict.tolerance;
        if (verdict.judged && verdict.strict && t.exact && missed
                && (t.velocity != 0 || client.sinceVelocity <= KNOCKBACK_TICKS)) {
            // Only what became of the knockback: the tick is a miss already, also if the cap ends the search.
            boolean before = search.runs.capped;
            search.trial.around.recall();
            knockback.find(w, t);
            search.trial.around.forget();
            search.runs.capped = before;
        }
        if (chosen.usedVelocity) {
            // The ticks after are traced back to it only if it was taken in full: after a miss the followed motion
            // is the correction's, not the client's (a speed cheat's position moved without its motion).
            boolean adds = chosen.usedCand == 0 ? t.velocityAdds : t.altAdds[chosen.usedCand - 1];
            client.sinceVelocity = adds || missed ? Integer.MAX_VALUE : 0;
        } else if (t.exact && missed && !knockback.found) {
            client.sinceVelocity = Integer.MAX_VALUE;
        }
    }

    /** What the tick leaves for the next one, besides the followed state. */
    private void leave(BlockStates w, ClientTick t) {
        client.state.corrX = 0.0D;
        client.state.corrY = 0.0D;
        client.state.corrZ = 0.0D;
        for (int i = client.altStartCount; i >= 0; i--) {
            client.start(i).falls.sent(search.start, t.onGround, client.posSlack);
        }
        if (from.afterIdle) {
            ghostTicks++;
        }
        if (from.idleTried && !from.idleSeen) {
            idleBound = 0;
        }
        if (from.idleSeen) {
            client.addFallSlack(client.omit);
            // Idle ticks may have run before it (one run of several that end alike, or none): the motion is not
            // certain, and states tied from this start are not all it may have left.
            client.altStartCount = 0;
            client.settle = 0;
            client.motionSlack = Math.max(client.motionSlack, Math.min(Margins.MAX_SLACK, 2.0D * client.omit));
        }
        // On a modern server a tick that lands with no idle one possible before it: the ties hold what it may leave.
        boolean noneIdle = w.table() != null && from.idleTried && !from.idleSeen && verdict.offset <= Margins.LANDED;
        if (t.ghosts > 0 && !noneIdle && (chosen.end.onLadder || blocks.endsOnLadder(chosen.end))) {
            // On a ladder or vine after ticks that may have been skipped: the lift after the move (0.2) depends on a
            // wall or the jump key in each of them, so runs that end alike may leave a climb or a slide.
            client.settle = 0;
            client.motionSlack = Math.max(client.motionSlack, Margins.CLIMB_SLACK);
        }
        if (t.sneakEither && t.onGround && client.state.footing.bounce(w) != 0) {
            // Slime and beds throw back, and slime slows, who does not sneak: the move shows it in the next tick.
            client.settle = 0;
            client.motionSlack = Margins.MAX_SLACK;
        }
        // It began in one of several poses and did not show which: known again where one fits (endPose).
        if (from.eitherBody && client.altStartCount == 0 && !(verdict.strict && t.exact
                && verdict.offset <= Margins.LANDED && verdict.spread == 0.0D)) {
            client.state.body |= Body.UNSURE;
        }
        for (int i = client.altStartCount; i >= 0; i--) {
            client.endPose(w, client.start(i));
        }
        client.state.body |= from.eitherSwim && client.altStartCount == 0 ? Body.UNSURE : 0;
        eitherSwim(w, t);
        flights.end(t);
        if (client.altLearning && client.settle == 0) {
            client.altLearning = false;
            client.dropStarts();
        }
        if (t.maybeAnswer && t.exact) {
            teleports.maybeAnswered(t);
        }
        follower.ownTick = !t.reset && !t.maybeAnswer && !chosen.end.uncertain;
        client.lastReportedGround = t.onGround;
        client.lastSprinting = t.sprinting;
        client.lastSneaking = t.sneaking;
    }

    /**
     * After a tick not known well enough, of which some that end near swim, or have the eyes in the water a swim begins
     * from, and others do not: that stays open ({@link Body#SWIM_UNSEEN}) until a tick shows it, which none does before
     * the client jumps or looks down.
     */
    private void eitherSwim(BlockStates w, ClientTick t) {
        PlayerPhysics p = client.state;
        if (from.swimShown) {
            p.body &= ~Body.SWIM_UNSEEN;
            return;
        }
        int differ = search.ties.any & ~search.ties.all;
        boolean open = from.fuzzy && t.sprinting && p.inWater && verdict.offset > Margins.LANDED
                && Protocols.modernCollision(t.protocol);
        if (open && ((p.body & Body.SWIMS) != 0
                // One that swam before the tick swims on.
                ? (differ & ~chosen.startBody & Body.SWIMS) != 0
                : (differ & Body.SWIMS) != 0 || (differ & Body.EYES_WET) != 0 && p.fluids.maySwim(w))) {
            p.body |= Body.SWIM_UNSEEN;
        }
        p.body = (differ & Body.EYES_WET) != 0 ? Body.dry(p.body) : p.body;
    }

    /**
     * The most idle ticks the client may have run without a packet before the last tick: {@link ClientTick#ghosts}, or
     * 0 when the search proved none could have (1.8 always 0).
     */
    public int idleBound() {
        return idleBound;
    }

    /** Ticks that started after idle ticks the client may have skipped ({@link IdleTicks#ghostSearch}). */
    public long ghostTicks() {
        return ghostTicks;
    }

    /** Tests: the piston hypotheses after the last tick. */
    String pistonDebug() {
        return "hyps " + pistons.hypotheses() + (pistons.lost() ? " lost " + pistons.lostWhy : "")
                + (verdict.judged ? " judged" : "")
                + (judge.pistonUnknown ? " piston-uncertain" : "")
                + (from.pistons > 0 && pistons.headSensitive() ? " head" : "")
                + (chosen.end.uncertain ? " uncertain" : "") + (verdict.strict ? " strict" : " loose");
    }
}
