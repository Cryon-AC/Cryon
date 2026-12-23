package com.rajozost.anticheat.core.movement;

import java.util.Arrays;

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
    final InputSearch search = new InputSearch(dig, pistons, chosen, client);
    private final IdleTicks idle = new IdleTicks(dig, chosen, client, search);
    private final TeleportStart teleports = new TeleportStart(chosen, client, search, verdict);
    private final ShiftedStart shifts = new ShiftedStart(dig, chosen, client, search, verdict);
    private final KnockbackShare knockback = new KnockbackShare(chosen, client, search, verdict);
    private final InputJudge judge = new InputJudge(chosen, client, search, verdict);
    private final TickFollower follower = new TickFollower(dig, chosen, client, search, shifts, teleports, verdict);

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
    /** Another start's inputs may end farther from its own by the motion under 0.005 a tick begins with zeroing. */
    private static final double OTHER_REACH = 0.01D;
    private boolean lastPistonUnknown;
    private boolean lastHeadSensitive;
    private boolean lastUncertain;
    /** Chests and anvils of two kinds touched and no variant landed: not every mix was tried. */
    private boolean mixedShared;

    /** The height of a tick alone, for a start known only to within a slack. */
    private final OpenHeight height = new OpenHeight();

    /** Forgets the player (world change, respawn): the next exact position starts a new prediction. */
    public void forget() {
        client.known = false;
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
        int inside = client.state.inside();
        run(world, t);
        if (search.capped) {
            giveUp(t);
        }
        dig.world = world;
        dig.either = true;
        heightAlone(world, t, inside | client.state.inside());
        // The move out of a cobweb leaves no motion, whatever its height was.
        height.next(dig, t, client.state.onGround, client.known
                && (client.state.inWeb || chosen.startWeb || client.state.bounced || client.state.inWater
                || client.state.inLava), client.known && client.state.onLadder);
        dig.either = false;
    }

    /**
     * After a {@link InputSearch#capped} tick: nothing was proved, any of its knockbacks may have been taken, and
     * the client's motion is learned from its next moves.
     */
    private void giveUp(ClientTick t) {
        if (verdict.judged) {
            verdict.judged = false;
            verdict.judgedTicks--;
            verdict.strictTicks -= verdict.strict ? 1 : 0;
        }
        judge.broken = null;
        judge.rules = 0;
        judge.wallCertain = false;
        judge.keysCertain = false;
        judge.wallFree = false;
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

    /** Whether the last tick reached {@link InputSearch#MAX_READS} or {@link InputSearch#MAX_RUNS}. */
    public boolean capped() {
        return search.capped;
    }

    /** Blocks the last tick's inputs read. */
    int reads() {
        return dig.reads;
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
        dig.world = world;
        dig.air = false;
        BlockStates w = dig;
        verdict.judged = false;
        client.answerGap = 0.0D;
        chosen.usedVelocity = false;
        chosen.idleTook = false;
        chosen.usedCand = 0;
        search.velCand = 0;
        chosen.tieMask = 0;
        follower.groundJump = false;
        idleBound = t.ghosts;
        follower.groundShown = follower.ownTick;
        follower.ownTick = false;
        boolean wallBefore = judge.wallCertain;
        double clipBefore = judge.wallCertainClip;
        judge.wallCertain = false;
        judge.rules = 0;
        judge.broken = null;
        judge.brokenBy = 0.0D;
        judge.keysCertain = false;
        boolean freeBefore = judge.wallFree;
        judge.wallFree = false;
        if (client.leftOutMove >= 0.0D) {
            if (t.exact && client.known && !t.unknown && !t.reset && client.plainFloorUnder(w)) {
                client.motionSlack = Math.min(client.motionSlack, TickFollower.PLAIN_FRICTION * client.leftOutMove);
            }
            client.leftOutMove = -1.0D;
        }
        double startSlack = client.posSlack;
        double motionSlackBefore = client.motionSlack;
        knockback.found = false;
        verdict.offset = 0.0D;
        if (client.sinceVelocity <= KNOCKBACK_TICKS) {
            client.sinceVelocity++;
        }
        client.omit = Protocols.movementThreshold(t.protocol);
        search.curVariant = -1;
        chosen.variant = -1;
        if (t.unknown) {
            if (t.exact) {
                client.state.x = t.x;
                client.state.y = t.y;
                client.state.z = t.z;
            }
            client.lastReportedGround = t.onGround;
            client.known = false;
            pistons.lose(world);
            client.altStartCount = 0;
            client.sinceVelocity = Integer.MAX_VALUE;
            if (Protocols.newerThan18(t.protocol)) {
                // What the client takes from this tick into the next: a teleport keeps its on-ground, keys, pose and
                // the cobweb or lava it touched.
                client.lastReportedGround = t.onGround;
                client.lastSprinting = t.sprinting;
                client.lastSneaking = t.sneaking;
                client.state.skipped(w, t.x, t.y, t.z, t.sneaking, t.sprinting);
            }
            return;
        }
        client.resetUnsure = false;
        if (t.reset) {
            teleports.teleport(w, t);
        }
        if (!client.known) {
            if (!t.exact) {
                return;
            }
            client.begin(w, t);
            pistons.lose(world);
            return;
        }

        if (t.back && !t.reset) {
            teleports.putBack(t);
        }

        int keysBefore = client.lastKeys;
        int others = client.otherStart;
        follower.startOthers = others;
        double otherY = client.liftedY;
        client.otherStart = 0;
        // Piston moves the client may be playing: each variant is searched as a world of its own (from each start).
        boolean webUnsure = client.webUnsure;
        client.webUnsure = false;
        int pistonVariants = pistons.begin(world, client.state.x, client.state.y, client.state.z);
        boolean pistonsLost = pistonVariants < 0;
        int variantCount = Math.max(1, pistonVariants);

        if (t.depthStrider < 0 && client.altStartCount > 0 && Math.min(t.attacks, InputSearch.MAX_SLOWDOWNS) > 1) {
            // Each start with each level and each number of slowdowns: more time than a client that sends attacks by
            // the dozen may take. It is followed from one of them, within the slack.
            client.altStartCount = 0;
            client.altLearning = false;
            client.settle = 0;
            client.motionSlack = Math.max(client.motionSlack, Margins.STRIDER_SLACK);
        }
        // After a tick that ended alike with inputs that leave different states, each of them is a start (all exact).
        boolean pinned = client.altStartCount > 0 && !client.altLearning;
        client.altLearning = false;
        int starts = client.altStartCount;
        search.startsKept = starts;
        search.mostStarts = t.depthStrider < 0 ? ClientState.MAX_LEVEL_STARTS : ClientState.MAX_TIE_STARTS;
        client.altStartCount = 0;
        boolean mayFly = (t.fly & (ClientFlight.FLYING | ClientFlight.LANDING)) != 0;
        boolean mayWalk = (t.fly & ClientFlight.WALKING) != 0;
        boolean flyFirst = mayFly && (!mayWalk || client.lastFlying);
        boolean fuzzy = client.settle < Margins.SETTLED && !pinned;
        // The last tick's on-ground is not certain: the reported one is tried as well.
        boolean groundOpen = fuzzy || client.groundUnsure;
        client.groundUnsure = false;
        search.looseSlack = fuzzy ? Margins.EPSILON + Margins.LOOSE + client.posSlack + client.motionSlack
                : Margins.LANDED;
        Arrays.fill(search.velScores, Double.MAX_VALUE);
        boolean airSetback = t.setbackGround == ClientTick.SETBACK_AIR;
        boolean groundSetback = t.setbackGround == ClientTick.SETBACK_GROUND;
        // While the start is only known to within the slack, the client's on-ground decides between ticks that end
        // within that slack of each other (a step and a jump onto the same slab).
        search.groundTie = fuzzy ? Math.max(Margins.GROUND_TIE, client.posSlack) : Margins.GROUND_TIE;
        search.bestScore = Double.MAX_VALUE;
        search.minFreeScore = Double.MAX_VALUE;
        search.groundOffset = Double.MAX_VALUE;
        search.spread = 0.0D;
        search.found = false;
        chosen.tieMask = 0;
        search.tieEndCount = 0;
        search.tieOverflow = false;
        search.anyUncertain = false;
        search.cutAny = false;
        search.tieUncertain = false;
        search.otherUncertain = false;
        search.uncertainScore = Double.MAX_VALUE;
        search.unsureInput = false;
        search.faces = t.exact ? search.start.faces(t.x, t.y, t.z) : PlayerPhysics.ALL_FACES;
        search.maxFreeH = 0.0D;
        chosen.air = false;
        chosen.effects = 0;
        search.effCombo = 0;
        dig.air = false;
        dig.touched = 0;
        dig.shared = 0;
        chosen.shared = dig.pack();
        int sharedDefault = chosen.shared;
        mixedShared = false;
        // Flying or not (a C13 that stops the flight, an S39 maybe processed): both are tried, so that two that end in
        // the same place with different motions (a stop in the air with the jump and sneak keys) leave the spread.
        boolean landed = false;
        search.trackFlight = mayFly && mayWalk && (t.fly & ClientFlight.FLYING) != 0;
        search.flyScore = Double.MAX_VALUE;
        search.walkScore = Double.MAX_VALUE;
        chosen.startIndex = 0;
        boolean mayJump = false;
        boolean stateGround = false;
        boolean otherGround = false;
        boolean anyStrider = false;
        int striderFrom = 0;
        int striderTo = 0;
        for (int si = 0; si <= starts; si++) {
        for (int vi = 0; vi < variantCount; vi++) {
        search.curStart = si;
        search.prepareStart(si == 0 ? client.state : client.altStarts[si - 1], t, flyFirst);
        if (pistonVariants > 0) {
            search.curVariant = vi;
            dig.world = pistons.apply(vi, search.start);
            if (pistonVariants > 1 && pistons.aliasOf(vi, search.start) >= 0) {
                // The same world and the same pushed start as an earlier variant: it ends where that one does.
                continue;
            }
        }
        dig.air = false;
        dig.unpack(sharedDefault);
        // The jump key only matters on the ground or in a liquid, which this tick's start decides (the water test
        // runs at its beginning): tried unless the player is clearly in the air.
        boolean liquid = search.start.inWater || search.start.inLava || Surroundings.nearLiquid(w, search.start);
        search.start.dry = !liquid;
        // Flying, the jump key lifts the player anywhere.
        mayJump = search.start.onGround || liquid || (groundOpen && client.lastReportedGround && !airSetback)
                || groundSetback
                || mayFly || Surroundings.climbJump(w, search.start, t);
        search.jumpHeld = search.heldClimbs(w);
        // While not settled the start's on-ground may be wrong: the client's report is tried as well.
        stateGround = search.start.onGround;
        otherGround = (groundOpen || airSetback) && client.lastReportedGround != stateGround || groundSetback;
        // Depth Strider only matters in water; not knowing the boots, every level is tried there.
        anyStrider = t.depthStrider < 0 && liquid;
        striderFrom = anyStrider ? 0 : Math.max(0, t.depthStrider);
        striderTo = anyStrider ? 3 : striderFrom;
        for (int f = 0; f < (mayFly && mayWalk ? 2 : 1); f++) {
            search.start.flying = f == 0 ? flyFirst : !flyFirst;
            search.trigFrom = 0;
            search.trigTo = 1;
            boolean here = search.search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
            landed |= here;
            if (!here && search.bestScore > Margins.EPSILON && (!fuzzy || search.bestScore < Margins.TRIG_GAP)) {
                // The least likely sine table only when the two likeliest explain nothing, and only as near as the
                // tables differ.
                search.trigFrom = 2;
                search.trigTo = 2;
                landed |= search.search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
                search.trigFrom = 0;
            }
        }
        if (dig.touched > 0 && (!landed || search.heldWithoutIt(w, t))) {
            // A block the client may have broken itself (its own dig, maybe refused): the same inputs with it gone.
            dig.air = true;
            for (int f = 0; f < (mayFly && mayWalk ? 2 : 1); f++) {
                search.start.flying = f == 0 ? flyFirst : !flyFirst;
                landed |= search.search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
            }
            dig.air = chosen.air;
        }
        if (!landed && fuzzy && client.resetUnsure) {
            // The first tick of a new player entity: the sprint its air speed comes from is not the last one's.
            landed = search.searchAfter(!search.start.airSprinting, search.start.crouched, w, t, striderFrom, striderTo,
                    otherGround, stateGround,
                    mayJump, mayFly && mayWalk);
        }
        if (!landed && t.reset && t.ghosts > 0) {
            // An idle tick between two teleport answers: the last one cleared its move, not the sprint or the pose.
            landed = idle.afterHiddenTick(w, t, mayFly && mayWalk, striderFrom, striderTo, otherGround, stateGround,
                    mayJump);
        }
        if (!landed && (webUnsure || fuzzy && (client.resetUnsure
                || client.posSlack > 0.0D && search.start.webNear(w, client.posSlack + Margins.LANDED)))) {
            // The start is only known to within the slack and a cobweb is that near: the client's own position may
            // have been in it or out of it (Entity.isInWeb comes from where the last move ended). A teleport keeps
            // the cobweb of the move before it, wherever that ended. The last move may also have ended in a cobweb
            // the client may not have had.
            boolean web = search.start.inWeb;
            search.start.inWeb = !web;
            for (int f = 0; f < (mayFly && mayWalk ? 2 : 1); f++) {
                search.start.flying = f == 0 ? flyFirst : !flyFirst;
                landed |= search.search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
            }
            search.start.inWeb = web;
        }
        if (!landed && PlayerPhysics.otherBody(search.start.body) != search.start.body) {
            int body = search.start.body;
            search.start.body = PlayerPhysics.otherBody(body);
            landed |= search.search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
            search.start.body = body;
        }
        if (others != 0 && si == 0 && search.bestScore > search.looseSlack) {
            double mx = search.start.motionX;
            double my = search.start.motionY;
            double mz = search.start.motionZ;
            for (int o = 1; o <= others && !landed; o++) {
                if ((o & ~others) != 0) {
                    continue;
                }
                double cx = (o & 1) != 0 ? mx : 0.0D;
                double cy = (o & ClientState.OTHER_LIFT) != 0 ? my - otherY : 0.0D;
                double cz = (o & 2) != 0 ? mz : 0.0D;
                if (search.bestScore > Math.sqrt(cx * cx + cy * cy + cz * cz) + search.looseSlack + OTHER_REACH) {
                    // Farther than the same input ends from the other start.
                    continue;
                }
                search.start.motionX = mx - cx;
                search.start.motionY = (o & ClientState.OTHER_LIFT) != 0 ? otherY : my;
                search.start.motionZ = mz - cz;
                for (int f = 0; f < (mayFly && mayWalk ? 2 : 1); f++) {
                    search.start.flying = f == 0 ? flyFirst : !flyFirst;
                    landed |= search.search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
                }
            }
            search.start.motionX = mx;
            search.start.motionY = my;
            search.start.motionZ = mz;
        }
        int slips = search.start.slips();
        if (slips != 0 && search.bestScore > Margins.LANDED) {
            // The last move's clip may have rounded an ulp past the face it ended on (PlayerPhysics#slips), and the
            // client goes through a face it is past.
            for (int past = 1; past <= slips; past++) {
                if ((past & ~slips) != 0) {
                    continue;
                }
                search.start.pastX = (past & 1) != 0;
                search.start.pastZ = (past & 2) != 0;
                for (int f = 0; f < (mayFly && mayWalk ? 2 : 1); f++) {
                    search.start.flying = f == 0 ? flyFirst : !flyFirst;
                    landed |= search.search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
                }
            }
            search.start.pastX = false;
            search.start.pastZ = false;
        }
        if (dig.shared != 0 && search.bestScore > Margins.LANDED) {
            // 1.8 chests and anvils collide with the bounds of the last one the client ray-traced or rendered
            // (BlockStates#sharedBounds): the other variants, one block kind at a time, while nothing landed exactly.
            int touched = dig.shared;
            for (int g = 0; g < DigView.KINDS && search.bestScore > Margins.LANDED; g++) {
                if ((touched & 1 << g) == 0) {
                    continue;
                }
                int keep = dig.bounds[g];
                for (int v = 0; v < DigView.VARIANTS[g] && search.bestScore > Margins.LANDED; v++) {
                    if (v == keep) {
                        continue;
                    }
                    dig.bounds[g] = v;
                    for (int f = 0; f < (mayFly && mayWalk ? 2 : 1); f++) {
                        search.start.flying = f == 0 ? flyFirst : !flyFirst;
                        landed |= search.search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
                    }
                }
                dig.bounds[g] = keep;
            }
            if (Integer.bitCount(touched) > 1) {
                // Two kinds each with another variant: only one kind at a time was tried.
                mixedShared = search.bestScore > Margins.LANDED;
            }
            dig.unpack(chosen.shared);
        }
        }
        if (pistonVariants > 1) {
            pistons.resolveAliases();
        }
        }
        boolean ghostUsed = false;
        idle.ghostSeen = false;
        boolean ghostTried = false;
        // From a start only known to within the slack, an idle run that ends a little nearer proves nothing, unless it
        // passed the wall this one met.
        double enough = fuzzy && !chosen.end.collidedHorizontally ? Math.min(search.looseSlack, client.omit)
                : Margins.LANDED;
        if (t.ghosts > 0 && t.exact && pistonVariants == 0 && search.bestScore <= enough) {
            // Landed without idle ticks; one may still have run unseen (held at an edge, or at rest with a motion
            // too small to move it past the threshold), leaving another motion than the one followed.
            // From a start only known to within the slack: the motion that lands may be one the skipped ticks left.
            idle.ghostSeen = fuzzy && search.bestScore > Margins.LANDED && !mayFly;
            boolean air = dig.air;
            for (int a = 0; a < (dig.touched > 0 ? 2 : 1); a++) {
                // With a block the client may have broken itself there, and gone.
                dig.air = air != (a == 1);
                for (int si = 0; si <= starts && !idle.ghostSeen; si++) {
                    idle.ghostSeen =
                            idle.ghostPossible(si == 0 ? client.state : client.altStarts[si - 1], w, t, mayFly);
                }
            }
            dig.air = chosen.air;
            ghostTried = !mayFly;
        }
        if (t.ghosts > 0 && pistonVariants == 0 && search.bestScore > enough) {
            // A client that skips idle ticks may have run some since its last flying packet: the tick from each idle
            // run that stays as the client would have to (ghostSearch), from each start (after a tie, each state it
            // left). Without one the tick is judged as it is. Also before a tick that sent only a look: within 0.0002
            // of the last position (1.18.2+) it is judged nearly as exactly.
            boolean air = dig.air;
            for (int a = 0; a < (dig.touched > 0 ? 2 : 1) && search.bestScore > Margins.LANDED; a++) {
                // A block the client may have broken itself before them: with it there, and gone.
                dig.air = air != (a == 1);
                ghostUsed |= idle.idleSearch(w, t, starts, keysBefore, flyFirst, groundSetback, mayFly);
                if (t.velocity != 0 && !mayFly && search.bestScore > Margins.LANDED) {
                    ghostUsed |= idle.idlePush(w, t, starts, flyFirst, groundSetback);
                }
            }
            dig.air = chosen.air;
            ghostTried = !mayFly;
            if (ghostUsed) {
                search.curStart = InputSearch.GHOST_START;
                search.prepareStart(search.idleRun, t, flyFirst);
                boolean liquid = search.start.inWater || search.start.inLava
                        || Surroundings.nearLiquid(w, search.start);
                search.start.dry = !liquid;
                mayJump = search.start.onGround || liquid || groundOpen && client.lastReportedGround && !airSetback
                        || groundSetback
                        || mayFly || Surroundings.climbJump(w, search.start, t);
                search.jumpHeld = search.heldClimbs(w);
                stateGround = search.start.onGround;
                otherGround = (groundOpen || airSetback) && client.lastReportedGround != stateGround || groundSetback;
                anyStrider = t.depthStrider < 0 && liquid;
                striderFrom = anyStrider ? 0 : Math.max(0, t.depthStrider);
                striderTo = anyStrider ? 3 : striderFrom;
                dig.unpack(chosen.shared);
            } else {
                search.curStart = 0;
                search.prepareStart(client.state, t, flyFirst);
                dig.unpack(chosen.shared);
            }
        }
        if (pistonVariants > 1 && starts == 0 && chosen.variant >= 0) {
            // The chosen variant's pushes and world (the loop left the last one's).
            search.curStart = 0;
            search.curVariant = chosen.variant;
            search.prepareStart(client.state, t, flyFirst);
            dig.world = pistons.apply(chosen.variant, search.start);
            boolean liquid = search.start.inWater || search.start.inLava || Surroundings.nearLiquid(w, search.start);
            search.start.dry = !liquid;
            mayJump = search.start.onGround || liquid || (groundOpen && client.lastReportedGround && !airSetback)
                    || groundSetback
                    || mayFly || Surroundings.climbJump(w, search.start, t);
            search.jumpHeld = search.heldClimbs(w);
            stateGround = search.start.onGround;
            otherGround = (groundOpen || airSetback) && client.lastReportedGround != stateGround || groundSetback;
            anyStrider = t.depthStrider < 0 && liquid;
            striderFrom = anyStrider ? 0 : Math.max(0, t.depthStrider);
            striderTo = anyStrider ? 3 : striderFrom;
            dig.unpack(chosen.shared);
        }
        if (starts > 0 && !ghostUsed) {
            // Continue from the start the chosen tick came from.
            search.curStart = chosen.startIndex;
            search.prepareStart(chosen.startIndex == 0 ? client.state : client.altStarts[chosen.startIndex - 1], t,
                    flyFirst);
            if (pistonVariants > 0 && chosen.variant >= 0) {
                search.curVariant = chosen.variant;
                dig.world = pistons.apply(chosen.variant, search.start);
            }
            boolean liquid = search.start.inWater || search.start.inLava || Surroundings.nearLiquid(w, search.start);
            search.start.dry = !liquid;
            mayJump = search.start.onGround || liquid || groundSetback || mayFly
                    || Surroundings.climbJump(w, search.start, t);
            search.jumpHeld = search.heldClimbs(w);
            stateGround = search.start.onGround;
            otherGround = airSetback && client.lastReportedGround != stateGround || groundSetback;
            anyStrider = t.depthStrider < 0 && liquid;
            striderFrom = anyStrider ? 0 : Math.max(0, t.depthStrider);
            striderTo = anyStrider ? 3 : striderFrom;
            dig.unpack(chosen.shared);
        }
        if (search.trackFlight && search.flyScore < Double.MAX_VALUE && search.walkScore < Double.MAX_VALUE) {
            // Flying or not, both possible: the closest of each, if both end as near the client, leave different
            // motions (a flight keeps 0.6 of it, a fall adds gravity), and either may be what the client did.
            double near = Margins.EPSILON + (fuzzy ? Margins.LOOSE + client.posSlack + client.motionSlack : 0.0D);
            if (Math.max(search.flyScore, search.walkScore) <= search.bestScore + near) {
                double d = InputSearch.divergence(search.flyBest, search.walkBest);
                if (Math.max(search.flyScore, search.walkScore) > Margins.LANDED) {
                    // Not kept as starts (only the closest of each was), and the correction that follows the client
                    // moves them apart: a flight keeps 0.6 of it, a fall 0.98.
                    search.tieOverflow |= d > 0.0D;
                    d = Math.max(d, search.correctedFlightGap(w, t));
                }
                search.spread = Math.max(search.spread, d);
            }
        }
        search.trackFlight = false;
        // Two such blocks may each be either: only the all-or-nothing pairs were tried.
        boolean mixedDigs = dig.touched > 1 || mixedShared;
        dig.air = chosen.air;
        // The follow-up runs (the input rules, knockback, the chosen tick) use the chosen attribute and Jump Boost.
        search.effCombo = chosen.effects;
        double bestScore = search.bestScore;
        double spread = search.spread;
        boolean found = search.found;
        if (!found) {
            client.known = false;
            pistons.lose(world);
            client.altStartCount = 0;
            return;
        }
        // The follow-up runs below search no variant (their scores are not the variants').
        search.curVariant = -1;
        search.start.onGround = chosen.startGround;
        search.start.inWeb = chosen.startWeb;
        search.start.body = chosen.startBody;
        search.start.start = null;
        search.start.airSprinting = chosen.startSprint;
        search.start.crouched = chosen.startCrouched;
        search.start.motionX = chosen.startMotionX;
        search.start.motionY = chosen.startMotionY;
        search.start.motionZ = chosen.startMotionZ;
        search.start.pastX = chosen.startPastX;
        search.start.pastZ = chosen.startPastZ;
        search.start.depthStrider = chosen.strider;
        search.start.flying = chosen.end.flying;
        client.lastFlying = chosen.end.flying;
        client.lastKeys = chosen.keys;
        client.lastItem = chosen.item && chosen.keys != 0 || client.lastItem && chosen.keys == 0;
        knockback.trigBefore = client.preferTrig;
        if (t.exact && search.bestScore <= (fuzzy ? Margins.LANDED : Margins.EPSILON)) {
            // Only a tick that lands shows the sine table: within a slack, and in a cheat's move no input explains,
            // the closest input may be any table's.
            client.preferTrig = chosen.end.trig;
        }
        verdict.predictedX = chosen.end.x;
        verdict.predictedY = chosen.end.y;
        verdict.predictedZ = chosen.end.z;

        verdict.strict = client.settle >= Margins.SETTLED;
        double slack = client.posSlack + client.motionSlack;
        // After a teleport from a state not exactly known the on-ground and the cobweb are guessed.
        boolean unjudged = t.noJudge || client.resetUnsure;
        // From every state the last tick may have left (pinned): judged as strictly as from a settled one.
        verdict.tolerance = verdict.strict || pinned ? Margins.EPSILON : Margins.EPSILON + Margins.LOOSE + slack;
        if (t.velocity != 0 && fuzzy) {
            // From a start known to within the slack, every choice that ends within it may be the client's (two
            // knockbacks in a cobweb, which keeps a quarter of either).
            for (int v = 0; v <= 1 + t.velAlts; v++) {
                if (search.velScores[v] <= verdict.tolerance) {
                    chosen.tieMask |= 1 << v;
                }
            }
        }
        // The chosen variant's moves could not be modelled exactly (a moved block with its own shared bounds near the
        // player, more moving blocks than the capacity), or the moves could not be followed in this tick.
        boolean pistonUnknown = pistonsLost || pistonVariants > 0 && chosen.variant >= 0
                && pistons.uncertain(chosen.variant);
        verdict.judged = !unjudged && !chosen.end.uncertain && !pistonUnknown && !follower.landedUnseen(t)
                && (pinned || client.motionSlack < Margins.MAX_SLACK && (verdict.strict || !chosen.end.bumped));
        if (!verdict.judged && !verdict.strict && chosen.end.floorOnly && !unjudged && !chosen.end.uncertain
                && client.motionSlack < Margins.MAX_SLACK
                && shifts.openFloor(w)) {
            // Only the floor stopped the fall, on flat open ground: every start within the slack lands on the same
            // floor, which only clips (a step, a wall or an edge would turn a small difference into a large one).
            verdict.judged = true;
        }
        verdict.shifted = false;
        boolean maybeTaken = false;
        if (!verdict.strict && !pinned && !unjudged && client.motionSlack < Margins.MAX_SLACK
                && (bestScore > verdict.tolerance || t.exact && t.velocity == 1 && !chosen.usedVelocity
                        && bestScore > Margins.LANDED)
                && (!shifts.alike(w, t) || dig.touched > 0)) {
            // The start or its motion is only known to within the slack, and from the other side of a block's edge
            // there the client's move may be a legit one (a wall, a ceiling or a step it met, or did not).
            maybeTaken = bestScore <= verdict.tolerance;
            int cap = search.readCap;
            boolean cappedBefore = search.capped;
            if (maybeTaken) {
                // Explained without the knockback on its way, but maybe also with it from there: not owed any more. The
                // tick is no miss either way, so the search has a small part of the reads only.
                t.velocity = 2;
                search.readCap = Math.min(cap, dig.reads + InputSearch.MAX_READS / 4);
            }
            verdict.shifted = shifts.find(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
            if (verdict.shifted) {
                spread = 0.0D;
                bestScore = t.exact ? bestScore : shifts.gap(t, chosen.end);
            }
            if (maybeTaken) {
                t.velocity = 1;
                maybeTaken = verdict.shifted;
                search.readCap = cap;
                search.capped = cappedBefore;
            } else {
                // Out of runs (not every start was tried), or a block that is not known in the way of one: a miss is no
                // proof.
                verdict.shifted |= shifts.runs <= 0 || search.capped || shifts.metUnknown;
            }
            verdict.judged &= !verdict.shifted;
        }
        // 1.13+ in water the sprint follows other rules (a swim keeps it without the forward key, and against a wall),
        // and so it does in the tick that leaves it (the client goes by the eyes of the tick before).
        judge.swimRules = Protocols.modernCollision(t.protocol)
                && (chosen.end.inWater || (chosen.startBody & (PlayerPhysics.SWIMS | PlayerPhysics.EYES_WET)) != 0);
        if (!ghostUsed && !idle.ghostSeen && pistonVariants == 0) {
            // After idle ticks that may have run, their unknown keys and this tick's can make up for each other. Beside
            // a moving piston only the chosen of its places would be tried again.
            judge.judgeInput(w, t, bestScore, striderFrom, striderTo, otherGround, stateGround, mayJump, mayFly,
                    mixedDigs,
                    freeBefore, starts, flyFirst, groundSetback);
        }
        if (t.exact) {
            spread = follower.follow(w, t, spread, slack, motionSlackBefore, pinned, mayJump, mayFly, mayFly && mayWalk,
                    mixedDigs,
                    anyStrider);
            if (maybeTaken) {
                // Followed as taken, which it may not be.
                client.motionSlack = Margins.MAX_SLACK;
            }
            double beside = t.ghosts > 0 ? Math.max(startSlack, client.omit) : startSlack;
            if (beside > 0.0D && chosen.startGround && !verdict.strict && !pinned) {
                // From a start known to within the slack (or idle ticks) at the edge of ice: which of the two it slid
                // on is not known, nor how much of its move it keeps.
                double keeps = search.start.frictionBeside(w, beside);
                if (keeps > 0.0D) {
                    double mx = t.x - search.start.x;
                    double mz = t.z - search.start.z;
                    client.motionSlack = Math.max(client.motionSlack, keeps * (Math.sqrt(mx * mx + mz * mz) + beside));
                    client.settle = Math.min(client.settle, Margins.SETTLED - 1);
                }
            }
        } else {
            follower.followLeftOut(w, t, bestScore, startSlack, pistonVariants != 0);
            // The client may have ended in a cobweb this near, which can be gone before its next tick, or out of it.
            client.webUnsure |= client.state.webNear(w, client.posSlack + Margins.LANDED);
        }
        if (!verdict.judged && !verdict.shifted && t.exact && !unjudged && !chosen.end.uncertain && !search.anyUncertain
                && !pistonUnknown
                && motionSlackBefore < Margins.MAX_SLACK) {
            // Not judged because a block clipped a tick whose start is only known to within the slack (a step or an
            // edge turns a small difference into a large one). Blocks only shorten a move along the ground, so no
            // start within the slack ends farther from it than the longest move any input wanted plus the slack: a
            // move past that went through the blocks (a Phase after a stop against a wall), or is plain speed.
            double hx = t.x - search.start.x;
            double hz = t.z - search.start.z;
            double beyond = Math.sqrt(hx * hx + hz * hz) - search.maxFreeH - startSlack - motionSlackBefore;
            if (beyond > Margins.EPSILON + Margins.LOOSE
                    && !(search.cutAny && search.meetsUnknown(w, t, Double.MAX_VALUE, striderFrom, striderTo,
                    otherGround, stateGround, mayJump))) {
                verdict.judged = true;
                verdict.tolerance = Margins.EPSILON + Margins.LOOSE;
                verdict.offset = beyond;
            }
        }
        if (verdict.judged && !verdict.strict && !pinned && t.exact && verdict.offset > verdict.tolerance
                && search.start.ceilingEdge(w, Math.max(t.y, chosen.end.y) - search.start.y, startSlack
                        + Margins.LANDED)) {
            // The start is only known to within the slack, and a ceiling ends inside it: the client's head may have
            // missed the ceiling the closest tick hit, or hit the one it missed (a jump of 0.42 against 0.2). Only a
            // hit on the way down or against a wall counts as bumped above.
            verdict.judged = false;
        }
        if (mixedDigs && verdict.offset > verdict.tolerance) {
            // One of two dug blocks broken and the other not: not tried, so a miss is no proof.
            verdict.judged = false;
        }
        if (verdict.judged && verdict.offset > verdict.tolerance && t.exact && search.anyUncertain
                && search.meetsUnknown(w, t, verdict.tolerance + Margins.LANDED, striderFrom, striderTo, otherGround,
                        stateGround, mayJump)) {
            // An input that ends no nearer met a block that is not known, which may be what stopped the client there or
            // what it stepped up from.
            verdict.judged = false;
        }
        if (verdict.judged && verdict.offset > verdict.tolerance && !verdict.strict && !pinned && startSlack > 0.0D
                && Protocols.newerThan18(w.protocol()) && shifts.edgeWithinSlack(w, startSlack)) {
            // 1.9+: the start is only known within the slack (a position left out), and a block's side lies within it
            // of the start box's: from another start the move is clipped there or not (1.14+ also moves the longer
            // horizontal axis first), so a miss may be the start's.
            verdict.judged = false;
        }
        lastPistonUnknown = pistonUnknown;
        lastUncertain = chosen.end.uncertain;
        lastHeadSensitive = pistonVariants > 0 && pistons.headSensitive();
        if (pistonVariants > 0) {
            if (verdict.offset > verdict.tolerance && pistons.headSensitive()) {
                // A moving head's box depended on its shared bounds, which the client may hold otherwise.
                verdict.judged = false;
            }
            if (pistonUnknown) {
                client.settle = 0;
                client.motionSlack = Margins.MAX_SLACK;
            }
            // The variants that explain the client's position stay hypotheses for the next tick.
            pistons.end(Math.max(verdict.tolerance, bestScore) + Margins.LANDED, chosen.variant);
        } else if (pistonsLost) {
            verdict.judged = false;
            client.settle = 0;
            client.motionSlack = Margins.MAX_SLACK;
        }
        if (search.uncertainScore <= verdict.tolerance && !chosen.end.uncertain && verdict.offset > Margins.LANDED
                && (search.unsureInput || search.faces != PlayerPhysics.FACE_FEET || !chosen.end.onGround
                        || verdict.offset > verdict.tolerance)) {
            // The closest input missed (or only came near, from a start not exactly known), but another touched a
            // block not known (taken as air) that may have stopped it on the sent position (a wall the server just
            // resent after a click on it). No proof, and the followed motion may be the wrong input's, as may the
            // states of the inputs that ended with it.
            verdict.judged &= verdict.offset <= verdict.tolerance;
            client.settle = 0;
            client.motionSlack = Margins.MAX_SLACK;
            client.altStartCount = 0;
        }
        if (!verdict.judged && t.exact && verdict.offset > verdict.tolerance) {
            // A miss that proves nothing: the client did what was not tried, so its motion is not the followed one's.
            client.settle = 0;
            client.motionSlack = Margins.MAX_SLACK;
            client.altStartCount = 0;
        }
        // InputRule.WALL: EntityPlayerSP.onLivingUpdate stops the sprint before the move when the last move hit a wall
        // (isCollidedHorizontally), after any start, so a tick reported sprinting had no wall clip the tick before.
        // "Hit a wall" only when the last tick was strict, landed exactly, and no input that missed every wall ends
        // there (pressing into a wall and walking along it can end in the same place). 1.9+: not after idle ticks the
        // client may have run without a packet (the last of them sets the collision the stop reads).
        judge.keysCertain = verdict.judged && verdict.strict && t.exact && verdict.offset <= verdict.tolerance
                && !chosen.end.bumped && spread == 0.0D
                && !chosen.end.inWater && !chosen.end.inLava && !chosen.end.onLadder && !mixedDigs;
        if (wallBefore && judge.broken == null && t.ghosts == 0 && verdict.judged && verdict.strict && t.exact
                && t.sprinting
                && verdict.offset <= verdict.tolerance) {
            judge.broken = InputRule.WALL;
            judge.brokenBy = clipBefore;
        }
        if (verdict.judged && verdict.strict && t.exact && verdict.offset <= verdict.tolerance && spread == 0.0D
                && !chosen.end.uncertain && !mixedDigs
                && !judge.swimRules && client.state.collidedHorizontally && client.state.clipH > InputJudge.WALL_CLIP
                        && search.minFreeScore > verdict.tolerance
                && !(Protocols.minorWallKeepsSprint(t.protocol) && judge.minorWallPossible(w, t))) {
            judge.wallCertain = true;
            judge.wallCertainClip = client.state.clipH;
        }
        if (verdict.judged) {
            verdict.judgedTicks++;
            if (verdict.strict) {
                verdict.strictTicks++;
            }
            if (verdict.strict && t.exact && verdict.offset > verdict.tolerance
                    && (t.velocity != 0 || client.sinceVelocity <= KNOCKBACK_TICKS)) {
                // Only what became of the knockback: the tick is a miss already, also if the cap ends the search.
                boolean before = search.capped;
                search.trial.recall();
                knockback.find(w, t, mayJump);
                search.trial.forget();
                search.capped = before;
            }
        }
        if (chosen.usedVelocity) {
            // The ticks after are traced back to it only if it was taken in full: after a miss the followed motion
            // is the correction's, not the client's (a speed cheat's position moved without its motion).
            boolean adds = chosen.usedCand == 0 ? t.velocityAdds : t.altAdds[chosen.usedCand - 1];
            client.sinceVelocity = adds || verdict.offset > verdict.tolerance ? Integer.MAX_VALUE : 0;
        } else if (t.exact && verdict.offset > verdict.tolerance && !knockback.found) {
            client.sinceVelocity = Integer.MAX_VALUE;
        }
        client.state.corrX = 0.0D;
        client.state.corrY = 0.0D;
        client.state.corrZ = 0.0D;
        if (t.nextStop && verdict.judged && verdict.strict && t.exact && verdict.offset <= verdict.tolerance
                && !chosen.end.uncertain && !mixedDigs) {
            // InputRule.STOP: isCollidedHorizontally for the next tick's stop test comes from this move. A clipped
            // input ends flush against a block inside the box swept from the start to where it ends (y, then x, then
            // z, each monotone; a step is only tried after a clip), so with no block there no input that ends here hit
            // one.
            judge.wallFree =
                    search.start.sweepFree(w, t.x, t.y, t.z, InputJudge.WALL_MARGIN + startSlack + verdict.tolerance);
        }
        if (ghostUsed) {
            ghostTicks++;
        }
        if (ghostTried && !ghostUsed && !idle.ghostSeen) {
            idleBound = 0;
        }
        if (ghostUsed || idle.ghostSeen) {
            client.addFallSlack(client.omit);
            // Idle ticks may have run before it (one run of several that end alike, or none): the motion is not
            // certain, and states tied from this start are not all it may have left.
            client.altStartCount = 0;
            client.settle = 0;
            client.motionSlack = Math.max(client.motionSlack, Math.min(Margins.MAX_SLACK, 2.0D * client.omit));
        }
        if (t.ghosts > 0 && (chosen.end.onLadder || chosen.end.endsOnLadder(w))) {
            // On a ladder or vine after ticks that may have been skipped: the lift after the move (0.2) depends on a
            // wall or the jump key in each of them, so runs that end alike may leave a climb or a slide.
            client.settle = 0;
            client.motionSlack = Math.max(client.motionSlack, Margins.CLIMB_SLACK);
        }
        for (int i = client.altStartCount; i >= 0; i--) {
            client.endPose(w, i == 0 ? client.state : client.altStarts[i - 1]);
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
                + (lastPistonUnknown ? " piston-uncertain" : "") + (lastHeadSensitive ? " head" : "")
                + (lastUncertain ? " uncertain" : "") + (verdict.strict ? " strict" : " loose");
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
        return judge.broken;
    }

    /**
     * With {@link InputJudge#broken}: how far the closest input that keeps every rule ends from the sent position, at
     * most 1 (also if there is none); for {@link InputRule#WALL} how much of the wanted move the wall took.
     */
    public double brokenBy() {
        return judge.brokenBy;
    }

    /** Whether the last tick was held to {@code rule} (one that is judged by where the tick ends). */
    public boolean heldTo(InputRule rule) {
        return (judge.rules & rule.bit()) != 0;
    }

    /**
     * With {@link InputJudge#broken}: copies the closest tick that keeps every rule into {@code out} (a setback
     * target).
     */
    public void copyAllowed(PlayerPhysics out) {
        out.copyFrom(judge.allowed);
    }

    /** {@link InputRule#STOP}: the last tick was asked for ({@link ClientTick#nextStop}) and certainly hit no wall. */
    public boolean wallFree() {
        return judge.wallFree;
    }

    /** The chosen keys: forward (-1..1). */
    /**
     * KillAuraH: the index of the last tick's keys when only they explain it (strict, landed, no block touched, no
     * tie, not in a liquid or on a ladder), else -1.
     */
    public int certainKeys() {
        return judge.keysCertain ? chosen.keys : -1;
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
