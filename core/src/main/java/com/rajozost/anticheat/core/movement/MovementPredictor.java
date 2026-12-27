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
public final class MovementPredictor {

    /** The world the inputs are played in, with every two-state block as one of its states. */
    final DigView dig = new DigView();
    /** Piston moves the client may be playing ({@link PistonHypotheses}). */
    final PistonHypotheses pistons = new PistonHypotheses();
    private final Verdict verdict = new Verdict();
    private final Choice chosen = new Choice();
    private final ClientState client = new ClientState(dig);
    private final TickStart from = new TickStart();
    final InputSearch search = new InputSearch(dig, pistons, chosen, client);
    private final EitherBlocks blocks = new EitherBlocks(dig, search);
    private final WebHold webs = new WebHold(dig, blocks);
    private final IdleTicks idle = new IdleTicks(dig, chosen, client, search);
    private final StartSearch starts = new StartSearch(dig, pistons, chosen, client, search, blocks, webs, idle, from);
    private final TeleportStart teleports = new TeleportStart(chosen, client, search, verdict);
    private final ShiftedStart shifts = new ShiftedStart(dig, chosen, client, search, verdict, from.options);
    private final TickJudge judge = new TickJudge(dig, pistons, chosen, client, search, verdict, from, shifts);
    private final InputJudge inputs = new InputJudge(dig, blocks, chosen, client, search, verdict, from);
    private final KnockbackShare knockback = new KnockbackShare(chosen, client, search, verdict, from.options);
    private final TickFollower follower =
            new TickFollower(dig, blocks, webs, chosen, client, search, shifts, verdict, from);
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

    /** The height of a tick alone, for a start known only to within a slack. */
    private final OpenHeight height = new OpenHeight();

    /** {@link EitherBlocks#unsure} in this tick. */
    private boolean blocksUnsure;

    /** Forgets the player (world change, respawn): the next exact position starts a new prediction. */
    public void forget() {
        client.known = false;
        client.lost = false;
        height.forget();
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
        if (t.unknown || t.reset || t.maybeAnswer) {
            height.forget();
        }
        shifts.runs = Math.min(ShiftedStart.SHIFT_RUNS, shifts.runs + ShiftedStart.SHIFT_RUNS_PER_TICK);
        search.capped = false;
        dig.reads = 0;
        search.ranBefore = search.simulations;
        int inside = client.state.box.overlaps();
        run(world, t);
        if (!blocks.follow(blocksUnsure, verdict, t)) {
            blocksUnsure = false;
        } else if (!blocksUnsure && !blocks.missed(verdict)) {
            unjudge();
        }
        // A miss in both worlds is one, unless the client may have a mix of them.
        boolean missed = dig.groups < 2 && verdict.judged && verdict.offset > verdict.tolerance;
        // A boat that may have been there was: what the client kept of its motion is not known.
        boolean stopped = t.besideVehicle && verdict.offset > Margins.LANDED;
        if (search.capped || blocksUnsure && !missed || stopped) {
            double slack = search.capped || stopped ? Margins.MAX_SLACK : Math.max(client.motionSlack, blocks.wrongBy());
            giveUp(t);
            client.motionSlack = slack;
        }
        if (client.known && (client.state.uncertain || blocks.learning())) {
            client.webUnsure |= blocks.mayEndInWeb(client.state);
        }
        dig.world = world;
        dig.solids = t.solids;
        boolean ladder = client.known && (client.state.onLadder || blocks.endsOnLadder(client.state));
        if (blocks.learning()) {
            // Not this height nor the one that follows from it.
            height.calm(2);
        }
        dig.either = true;
        heightAlone(world, t, inside | client.state.box.overlaps());
        // The move out of a cobweb leaves no motion, whatever its height was.
        height.next(dig, t, client.state.onGround, client.known && (chosen.startWeb || client.mayBeHeld()), ladder);
        dig.either = false;
    }

    /**
     * After a {@link InputSearch#capped} tick: nothing was proved, any of its knockbacks may have been taken, and
     * the client's motion is learned from its next moves.
     */
    private void giveUp(ClientTick t) {
        unjudge();
        follower.groundJump = false;
        knockback.found = false;
        client.altStartCount = 0;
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

    /**
     * A tick no input was proved to miss, because its start is only known to within the slack of the positions the
     * client left out: its height alone may still be one no client in the air reaches ({@link OpenHeight}).
     */
    private void heightAlone(BlockStates world, ClientTick t, int inside) {
        if (t.unknown || t.velocity != 0 || t.setbackGround != 0 || t.fly != ClientFlight.WALKING
                || world instanceof PredictionWorld && ((PredictionWorld) world).pistonMoves() > 0) {
            height.calm(OpenHeight.CALM_TICKS);
        } else if (t.noJudge) {
            height.calm(2);
        }
        double miss = height.miss(dig, t, Margins.EPSILON);
        if (miss == 0.0D) {
            miss = height.climbed(dig, t, Margins.EPSILON, inside);
        }
        if (miss == 0.0D) {
            miss = height.cut(dig, t, Margins.EPSILON, inside);
        }
        if (miss == 0.0D || verdict.judged && verdict.offset > verdict.tolerance) {
            return;
        }
        if (!verdict.judged) {
            verdict.judged = true;
            verdict.judgedTicks++;
        }
        verdict.tolerance = Margins.EPSILON;
        verdict.offset = Math.abs(miss);
        verdict.predictedY = t.y - miss;
    }

    private void run(BlockStates world, ClientTick t) {
        blocksUnsure = false;
        dig.world = world;
        dig.solids = t.solids;
        dig.air = false;
        begin(t);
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
        webs.begin(client, t);
        if (!starts.run(world, dig, t)) {
            client.known = false;
            pistons.lose(world);
            client.altStartCount = 0;
            return;
        }
        choose(t);
        boolean kept = search.leftOut.open() && search.leftOut.complete(search.capped);
        blocksUnsure = !kept && blocks.unsure(t, from.fuzzy);
        judge.open(dig, t);
        inputs.judgeInput(dig, t);
        if (t.exact) {
            pushed.find(dig, t, dig.touched);
            follower.follow(dig, t);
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
        from.posSlack = client.posSlack;
        from.motionSlack = client.motionSlack;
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
            boolean before = search.capped;
            search.trial.around.recall();
            knockback.find(w, t);
            search.trial.around.forget();
            search.capped = before;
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
        if (t.ghosts > 0 && (chosen.end.onLadder || blocks.endsOnLadder(chosen.end))) {
            // On a ladder or vine after ticks that may have been skipped: the lift after the move (0.2) depends on a
            // wall or the jump key in each of them, so runs that end alike may leave a climb or a slide.
            client.settle = 0;
            client.motionSlack = Math.max(client.motionSlack, Margins.CLIMB_SLACK);
        }
        for (int i = client.altStartCount; i >= 0; i--) {
            client.endPose(w, client.start(i));
        }
        if (client.altLearning && client.settle == 0) {
            client.altLearning = false;
            client.altStartCount = 0;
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

    // ---- result of the last tick ------------------------------------------------------------------------------------

    /** Tests: the piston hypotheses after the last tick. */
    String pistonDebug() {
        return "hyps " + pistons.hypotheses() + (pistons.lost() ? " lost " + pistons.lostWhy : "")
                + (verdict.judged ? " judged" : "")
                + (judge.pistonUnknown ? " piston-uncertain" : "")
                + (from.pistons > 0 && pistons.headSensitive() ? " head" : "")
                + (chosen.end.uncertain ? " uncertain" : "") + (verdict.strict ? " strict" : " loose");
    }

    public boolean judged() {
        return verdict.judged;
    }

    /** Distance (blocks) between the sent position and the closest legit prediction. */
    public double offset() {
        return verdict.offset;
    }

    /** The offset a legit tick can have here: rounding plus the slack of positions the client did not send. */
    public double tolerance() {
        return verdict.tolerance;
    }

    /**
     * The velocity choices of the last tick that ended where the chosen one did, the chosen one's included
     * ({@code 1 << v}: v 0 none, 1 the newest, from 2 {@code ClientTick.alt*[v - 2]}): the client may have taken any of
     * them. 0 if no tick was found.
     */
    public int velocityTies() {
        return search.found ? chosen.tieMask : 0;
    }

    /**
     * True if the chosen prediction, or an idle tick before it, applied one of the tick's velocities (the caller drops
     * it from its queue).
     */
    public boolean usedVelocity() {
        return chosen.usedVelocity || chosen.idleTook;
    }

    /** States kept for the next tick besides the followed one (a tie that left different states), for tests. */
    int keptStarts() {
        return client.altStartCount;
    }

    /**
     * With {@link Choice#usedVelocity}: which one, 0 the newest ({@code ClientTick.vel*}), from 1 {@code
     * ClientTick.alt*[k - 1]}.
     */
    public int usedCandidate() {
        return chosen.usedCand;
    }

    /**
     * The last tick failed strictly, and the same inputs with only a share of the knockback explain it
     * (see {@link KnockbackShare#find}).
     */
    public boolean knockbackFound() {
        return knockback.found;
    }

    /** The share found was of an explosion's push ({@code S27}, added to the motion), not of an S12. */
    public boolean knockbackExplosion() {
        return knockback.explosion;
    }

    /** The found tick ignored the velocity altogether (shares 0). */
    public boolean knockbackIgnored() {
        return knockback.ignored;
    }

    /** Horizontal share of the knockback the found tick kept (1 if its move does not tell). */
    public double knockbackH() {
        return knockback.horizontal;
    }

    /** Vertical share of the knockback the found tick kept (1 if its move does not tell, as with a jump). */
    public double knockbackV() {
        return knockback.vertical;
    }

    /** 0 if the found tick is the one the velocity arrived in, else how many ticks after it the motion was cut. */
    public int knockbackTick() {
        return knockback.tick;
    }

    /** The client's on-ground differs from the closest prediction's (NoFall, or a ground spoof). */
    public boolean groundMismatch() {
        return verdict.groundMismatch;
    }

    /**
     * For a sent position: how far from it the closest tried tick ends that has the client's on-ground
     * ({@link Double#MAX_VALUE} if none). Every input is tried when the closest one's on-ground differs (a tick with
     * the other on-ground never ends the search), so this is the whole search's answer.
     */
    public double groundOffset() {
        return search.groundOffset;
    }

    public double predictedX() {
        return verdict.predictedX;
    }

    /** True if the last tick was predicted (the state is followed); the predicted values below are this tick's. */
    public boolean followed() {
        return client.known;
    }

    /** The closest prediction ends in water, lava, cobweb or on a ladder: 1.8.9 clears (or caps) the fall there. */
    public boolean predictedFallReset() {
        return chosen.end.inWater || chosen.end.inLava || chosen.end.inWeb || chosen.end.onLadder;
    }

    /** Vertical motion after the closest prediction's move. */
    public double predictedMotionY() {
        return chosen.end.motionY;
    }

    /** Motion along x after the closest prediction's move (what the client holds going into the next tick). */
    public double predictedMotionX() {
        return chosen.end.motionX;
    }

    /** Motion along z after the closest prediction's move. */
    public double predictedMotionZ() {
        return chosen.end.motionZ;
    }

    public double predictedY() {
        return verdict.predictedY;
    }

    public double predictedZ() {
        return verdict.predictedZ;
    }

    /**
     * The rule the last tick broke, null if none: strictly judged and within the tolerance, but no input that keeps
     * the rules it was held to ends there. {@link InputRule#WALL}: reported sprinting after a tick against a wall.
     */
    public InputRule broken() {
        return inputs.broken;
    }

    /**
     * With {@link InputJudge#broken}: how far the closest input that keeps every rule ends from the sent position, at
     * most 1 (also if there is none); for {@link InputRule#WALL} how much of the wanted move the wall took.
     */
    public double brokenBy() {
        return inputs.brokenBy;
    }

    /** Whether the last tick was held to {@code rule} (one that is judged by where the tick ends). */
    public boolean heldTo(InputRule rule) {
        return (inputs.rules & rule.bit()) != 0;
    }

    /**
     * With {@link InputJudge#broken}: copies the closest tick that keeps every rule into {@code out} (a setback
     * target).
     */
    public void copyAllowed(PlayerPhysics out) {
        out.copyFrom(inputs.allowed);
    }

    /** {@link InputRule#STOP}: the last tick was asked for ({@link ClientTick#nextStop}) and certainly hit no wall. */
    public boolean wallFree() {
        return inputs.wallFree;
    }

    /** The chosen keys: forward (-1..1). */
    /**
     * KillAuraH: the index of the last tick's keys when only they explain it (strict, landed, no block touched, no
     * tie, not in a liquid or on a ladder), else -1.
     */
    public int certainKeys() {
        return inputs.keysCertain ? chosen.keys : -1;
    }

    public int forward() {
        return InputSearch.FORWARD[chosen.keys];
    }

    /** The chosen keys: strafe (-1..1). */
    public int strafe() {
        return InputSearch.STRAFE[chosen.keys];
    }

    /**
     * The last tick was a jump off the ground that ended exactly on the sent position ({@link Margins#JUMP_LANDED}),
     * with no block it could not know: no input without the jump key ends there.
     */
    public boolean groundJump() {
        return follower.groundJump;
    }

    /**
     * What the last tick's miss looks like, for staff (PredictionA's alert names it; the verdict is the same): in a
     * web, in a liquid, on a ladder, against a wall, up, down, faster or slower than every legit move. Only for a
     * tick with an exact position; computed on demand, no allocation.
     */
    public String missKind(ClientTick t) {
        double dy = t.y - verdict.predictedY;
        double sentH = Math.hypot(t.x - search.start.x, t.z - search.start.z);
        double predH = Math.hypot(verdict.predictedX - search.start.x, verdict.predictedZ - search.start.z);
        double dh = sentH - predH;
        boolean up = dy > 0.0D && dy >= Math.abs(dh);
        if (search.start.inWeb || chosen.end.inWeb) {
            return "NoWeb";
        }
        if (chosen.end.flying) {
            // Allowed flight (/fly, double jump) moved faster or higher than its fly speed lets it.
            return up ? "FlyUp" : dh > 0.0D ? "FlySpeed" : "FlyMove";
        }
        if (search.start.inWater || search.start.inLava || chosen.end.inWater || chosen.end.inLava) {
            return up ? "Jesus" : dh > 0.0D ? "WaterSpeed" : "Liquid";
        }
        if ((search.start.onLadder || chosen.end.onLadder) && dy > 0.0D) {
            return "FastLadder";
        }
        if ((search.start.collidedHorizontally || chosen.end.collidedHorizontally) && up && !t.onGround) {
            return "Spider";
        }
        boolean arc = follower.jumpArc >= 0 && follower.jumpArc <= TickFollower.JUMP_ARC_TICKS;
        if (up) {
            return t.onGround ? "Step" : arc && follower.jumpArc == 0 ? "HighJump" : "Fly";
        }
        if (dy < 0.0D && -dy >= Math.abs(dh)) {
            // Within a jump: a lower or shorter hop than vanilla (LowHop, Y-port speed).
            return arc ? "LowHop" : "FastFall";
        }
        if (dh > 0.0D) {
            // Faster than the jump allows while hopping: Bhop/Strafe speed (holding space alone is vanilla).
            return arc || chosen.jump ? "Bhop" : "Speed";
        }
        return chosen.usedVelocity ? "Velocity" : "Slow";
    }

    public boolean jumped() {
        return chosen.jump;
    }

    /** The sine table the client uses as far as its ticks tell: a {@code PlayerPhysics.TRIG_*} value. */
    public int trig() {
        return client.preferTrig;
    }

    /** The predicted on-ground state after the last tick. */
    public boolean predictedOnGround() {
        return chosen.end.onGround;
    }

    /** Copies the closest prediction's whole state after the last tick into {@code out} (a setback target run on). */
    public void copyPredicted(PlayerPhysics out) {
        out.copyFrom(chosen.end);
    }

    /** The followed client state (tests). */
    PlayerPhysics state() {
        return client.state;
    }

    public long judgedTicks() {
        return verdict.judgedTicks;
    }

    /** Judged ticks with the state fully known (tolerance {@link Margins#EPSILON}). */
    public long strictTicks() {
        return verdict.strictTicks;
    }

    /** True if the last tick was judged with the state fully known. */
    public boolean strict() {
        return verdict.strict;
    }

    /** One-tick simulations run so far (cost). */
    public long simulations() {
        return search.simulations;
    }
}
