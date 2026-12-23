package com.rajozost.anticheat.core.movement;

import java.util.Arrays;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Plays every input a client may have made in a tick from {@link #start}, and keeps the one that ends closest to where
 * it says it is.
 */
final class InputSearch {

    private final DigView dig;
    private final PistonHypotheses pistons;
    private final Choice chosen;
    private final ClientState client;

    /**
     * Hits in one tick that may each have cut the motion: every hit with knockback (sprint or a Knockback sword) runs
     * {@code motion *= 0.6}, and the client handles all clicks counted since the last tick before it moves.
     */
    static final int MAX_SLOWDOWNS = 8;

    static final int[] FORWARD = {0, 1, 1, 1, 0, 0, -1, -1, -1};
    static final int[] STRAFE = {0, 0, 1, -1, 1, -1, 0, 1, -1};
    /** {@link #curStart} of a start after idle ticks ({@link IdleTicks#ghostSearch}). */
    static final int GHOST_START = -1;
    final PlayerPhysics idleNow = new PlayerPhysics();
    final PlayerPhysics idleRun = new PlayerPhysics();
    /** The sprint of the idle run in {@link #idleNow} and of the one kept in {@link #idleRun}. */
    boolean idleNowSprint;
    boolean idleRunSprint;
    final PlayerPhysics start = new PlayerPhysics();
    final PlayerPhysics trial = new PlayerPhysics();
    final PlayerPhysics phase = new PlayerPhysics();
    // Flying or not both possible: the closest tick of each (see tick()).
    final PlayerPhysics flyBest = new PlayerPhysics();
    final PlayerPhysics walkBest = new PlayerPhysics();
    boolean trackFlight;
    double flyScore;
    double walkScore;
    /** The sine tables {@link #search} tries: positions in the order preferred first, then the others. */
    int trigFrom;
    int trigTo;
    /** The closest score of each velocity choice ({@link Choice#tieMask}'s) of this tick. */
    final double[] velScores = new double[2 + ClientTick.MAX_VELOCITY_ALTS];
    /**
     * How far a possible end of this tick may be from the sent position: {@link Margins#LANDED}, or the start's slack.
     */
    double looseSlack;
    /** The velocity the trial being run applies, as {@link Choice#usedCand}. */
    int velCand;
    /** The most of this tick. */
    int mostStarts;
    /** This tick's tried ticks that ended where the chosen one did with another state (search). */
    final PlayerPhysics[] tieEnds = new PlayerPhysics[ClientState.MAX_LEVEL_STARTS];
    int tieEndCount;
    /** More such states than {@link #tieEnds} holds: not every one is kept. */
    boolean tieOverflow;
    /** {@link ClientState#altStartCount} before this tick: its start is one of them. */
    int startsKept;
    /** Of flying and walking, the one the client more likely did: tried first. */
    boolean flyFirst;
    /** Tests: tries every input on the floor too ({@link #floorDecides} never stops the search). */
    boolean everyInput;
    /**
     * The start being searched (0 {@link ClientState#state}, k {@code altStarts[k - 1]}) and the one the chosen tick
     * came from.
     */
    int curStart;
    /** The places of the moving pistons being tried ({@link PistonHypotheses#apply}), -1 without one. */
    int curVariant;
    /** Set whenever an input becomes the chosen one. */
    boolean chose;
    /** Distance to the sent position of the closest tried tick that ends with the client's on-ground (exact ticks). */
    double groundOffset;
    double groundTie = Margins.GROUND_TIE;
    static final int NO_JUMP = 0;
    static final int JUMP = 1;
    /** The jump key down within 10 ticks of the last jump: no jump, but 1.14+ still climbs with it. */
    static final int HELD = 2;
    /** The combination of attribute and Jump Boost the trial being run uses ({@link #effects}, 0 the certain ones). */
    int effCombo;
    long simulations;
    // search() state
    double bestScore;
    double spread;
    boolean found;
    /** An input tried for this tick touched a block not known ({@link PlayerPhysics#uncertain}). */
    boolean anyUncertain;
    /** An input was left out as too far off ({@link MoveLimit#cut}): what it would have touched is not known. */
    boolean cutAny;
    /** Tests play every input to its end with false. */
    boolean cutsMoves = true;
    /** What {@link #search} adds to the largest tolerance of a tick before it leaves an input out. */
    private static final double CUT_MARGIN = 0.03D;
    /** An input that ends as close as {@link Choice#end} was uncertain. */
    boolean tieUncertain;
    /**
     * With a two-state block as its other one the tick ends here too, with a motion not known ({@link #otherBlock}).
     */
    boolean otherUncertain;
    /** The closest such an input may have ended to the sent position ({@link #reach}). */
    double uncertainScore;
    /** An input's motion depends on a block not known ({@link PlayerPhysics#unsureMotion}). */
    boolean unsureInput;
    /**
     * Where a block, whatever it is, may have stopped the client on the sent position ({@link WallProbe#faces}).
     */
    int faces;
    /** The closest any input came since {@link IdleTicks#searchIdle} began ({@link #uncertainScore} counts as well). */
    double searchScore;
    /** The longest horizontal move any input tried this tick wanted before blocks shortened it. */
    double maxFreeH;
    // Knockback share: run() scales the applied velocity, or with scaleStart the start's motion.
    double scaleH = 1.0D;
    double scaleV = 1.0D;
    boolean scaleStart;
    // Closest any input that did not hit a wall ended this tick (InputRule.WALL's "certainly").
    double minFreeScore;

    InputSearch(DigView dig, PistonHypotheses pistons, Choice chosen, ClientState client) {
        this.dig = dig;
        this.pistons = pistons;
        this.chosen = chosen;
        this.client = client;
    }

    /** Nothing tried yet, for a tick that starts as {@code from} tells. */
    void begin(ClientTick t, TickStart from) {
        startsKept = from.others;
        mostStarts = t.depthStrider < 0 ? ClientState.MAX_LEVEL_STARTS : ClientState.MAX_TIE_STARTS;
        flyFirst = t.mayFly() && (!t.eitherFlight() || client.lastFlying);
        // Flying or not (a C13 that stops the flight, an S39 maybe processed): both are tried, so that two that end in
        // the same place with different motions (a stop in the air with the jump and sneak keys) leave the spread.
        trackFlight = t.eitherFlight() && (t.fly & ClientFlight.FLYING) != 0;
        flyScore = Double.MAX_VALUE;
        walkScore = Double.MAX_VALUE;
        looseSlack = from.fuzzy ? Margins.EPSILON + Margins.LOOSE + client.posSlack + client.motionSlack
                : Margins.LANDED;
        // While the start is only known to within the slack, the client's on-ground decides between ticks that end
        // within that slack of each other (a step and a jump onto the same slab).
        groundTie = from.fuzzy ? Math.max(Margins.GROUND_TIE, client.posSlack) : Margins.GROUND_TIE;
        faces = t.exact ? start.walls.faces(t.x, t.y, t.z) : WallProbe.ALL_FACES;
        Arrays.fill(velScores, Double.MAX_VALUE);
        curVariant = -1;
        velCand = 0;
        effCombo = 0;
        found = false;
        bestScore = Double.MAX_VALUE;
        minFreeScore = Double.MAX_VALUE;
        groundOffset = Double.MAX_VALUE;
        uncertainScore = Double.MAX_VALUE;
        maxFreeH = 0.0D;
        spread = 0.0D;
        tieEndCount = 0;
        tieOverflow = false;
        tieUncertain = false;
        otherUncertain = false;
        anyUncertain = false;
        unsureInput = false;
        cutAny = false;
    }

    /** {@link #reach} of the nearest position the client may have reported last. */
    double reachSent(PlayerPhysics p, int faces) {
        double d = reach(p, client.sentX, client.sentY, client.sentZ, faces);
        return client.answerGap > 0.0D ? Math.min(d, reach(p, client.answerX, client.answerY, client.answerZ, faces))
                : d;
    }

    /**
     * Most blocks the inputs of one tick may read (about 2 ms): each input is a move among the blocks around the
     * player, and every start, pending knockback, unsure item and unsure speed multiplies them. An ordinary tick reads
     * some hundreds; a crowd's knockbacks beside stairs, or a client that asks for it, tens of thousands.
     */
    static final int MAX_READS = 40_000;
    /** {@link #MAX_READS}; tests play every input with more. */
    int readCap = MAX_READS;
    /**
     * Most inputs one tick may play (about 2 ms), where they read hardly a block: in open water, after ticks the client
     * may have left out, each of them with every Depth Strider level and every one of eight hits. A legit fight there
     * plays some thousands.
     */
    static final int MAX_RUNS = 20_000;
    /** {@link #MAX_RUNS}; tests play every input with more. */
    int runCap = MAX_RUNS;
    /** {@link #simulations} before this tick. */
    long ranBefore;
    /** The tick reached {@link #MAX_READS} or {@link #MAX_RUNS}: the likeliest inputs were tried, not all. */
    boolean capped;

    /** Whether no more inputs are played in this tick; the first one always is, and the chosen one's follow-up. */
    boolean spent() {
        if (dig.reads < readCap && simulations - ranBefore < runCap || !found) {
            return false;
        }
        capped = true;
        return true;
    }

    void prepareIdle(PlayerPhysics p, ClientTick t, boolean sprint, boolean sneak, int trig) {
        p.sprinting = sprint;
        p.airSprinting = client.lastSprinting;
        p.sneaking = sneak;
        p.flying = false;
        p.moveSpeed = sprint ? t.sprintSpeed : t.walkSpeed;
        p.jumpBoost = t.jumpBoost;
        p.trig = trig;
        p.toldGround = client.lastReportedGround ? 1 : -1;
        p.corrX = 0.0D;
        p.corrY = 0.0D;
        p.corrZ = 0.0D;
    }

    /** Keeps {@code p} among {@link #tieEnds} unless an equal state is kept already (or there is no room). */
    void keepTie(PlayerPhysics p) {
        for (int i = 0; i < tieEndCount; i++) {
            if (divergence(tieEnds[i], p) == 0.0D) {
                return;
            }
        }
        if (tieEndCount == mostStarts) {
            tieOverflow = true;
            return;
        }
        if (tieEnds[tieEndCount] == null) {
            tieEnds[tieEndCount] = new PlayerPhysics();
        }
        tieEnds[tieEndCount++].copyFrom(p);
    }

    /**
     * {@link #search} from {@link #start} after a tick with {@code sprint} and the shift key {@code crouched}, if it
     * had others.
     */
    boolean searchAfter(boolean sprint, boolean crouched, BlockStates w, ClientTick t, StartOptions open) {
        boolean sprintBefore = start.airSprinting;
        boolean crouchedBefore = start.crouched;
        if (sprintBefore == sprint && crouchedBefore == crouched) {
            return false;
        }
        boolean flying = start.flying;
        boolean landed = false;
        start.airSprinting = sprint;
        start.crouched = crouched;
        start.start = null;
        for (int f = 0; f < (t.eitherFlight() ? 2 : 1); f++) {
            start.flying = f == 0 ? flying : !flying;
            landed |= search(w, t, open);
        }
        start.flying = flying;
        start.airSprinting = sprintBefore;
        start.crouched = crouchedBefore;
        start.start = null;
        return landed;
    }

    /** {@link #start} from {@code from} with this tick's look, keys, effects and flight; no correction. */
    void prepareStart(PlayerPhysics from, ClientTick t) {
        start.copyFrom(from);
        // 1.14+: the pose comes from the end of the last tick (its shift key, standing while flying).
        start.crouched = from.sneaking;
        start.start = null;
        start.dry = false;
        start.yaw = t.yaw;
        start.pitch = t.pitch;
        // The sprint of the tick before: after idle ticks, the run's.
        start.airSprinting = from == idleNow ? idleNowSprint : from == idleRun ? idleRunSprint : client.lastSprinting;
        start.sprinting = t.sprinting;
        start.sneaking = t.sneaking;
        start.jumpBoost = t.jumpBoost;
        start.flySpeed = t.flySpeed;
        start.flying = flyFirst;
        start.flyToggle = t.flyToggle;
        start.jumpTicks = 0;
        start.box.pastX = false;
        start.box.pastZ = false;
        start.corrX = 0.0D;
        start.corrY = 0.0D;
        start.corrZ = 0.0D;
    }

    /**
     * What {@link #start} leaves open. {@code nearLiquid}: it, or the start of the idle ticks that led there, has a
     * liquid that near ({@link Surroundings#nearLiquid}); {@code groundOpen}: {@link TickStart#groundOpen}.
     */
    void options(BlockStates w, ClientTick t, boolean nearLiquid, boolean groundOpen, StartOptions open) {
        // The jump key only matters on the ground or in a liquid, which this tick's start decides (the water test
        // runs at its beginning): tried unless the player is clearly in the air. Flying, it lifts the player anywhere.
        boolean liquid = start.inWater || start.inLava || nearLiquid;
        start.dry = !liquid;
        boolean groundSetback = t.setbackGround == ClientTick.SETBACK_GROUND;
        boolean airSetback = t.setbackGround == ClientTick.SETBACK_AIR;
        open.mayJump = start.onGround || liquid || groundOpen && client.lastReportedGround && !airSetback
                || groundSetback || t.mayFly() || Surroundings.climbJump(w, start, t);
        open.jumpHeld = heldClimbs(w);
        // While not settled the start's on-ground may be wrong: the client's report is tried as well.
        open.ground = start.onGround;
        open.eitherGround = (groundOpen || airSetback) && client.lastReportedGround != start.onGround || groundSetback;
        boolean anyStrider = t.depthStrider < 0 && liquid;
        open.striderFrom = anyStrider ? 0 : Math.max(0, t.depthStrider);
        open.striderTo = anyStrider ? 3 : open.striderFrom;
    }

    /**
     * Attribute and Jump Boost combinations a tick tries: 1 (the certain ones), 2 (and the other of each, one of them
     * unsure) or 4 ({@link ClientTick#effectMix}: bit 0 the other attribute, bit 1 the other Jump Boost).
     */
    static int effects(ClientTick t) {
        return !t.effectAlt ? 1 : t.effectMix ? 4 : 2;
    }

    /**
     * Combination {@code e} differs from an earlier one only in the Jump Boost, which only a jump reads
     * ({@code EntityLivingBase.jump}): without the jump it is that one again.
     */
    static boolean jumpOnly(ClientTick t, int e) {
        if (t.effectMix) {
            return (e & 2) != 0;
        }
        return e == 1 && t.altWalkSpeed == t.walkSpeed && t.altSprintSpeed == t.sprintSpeed;
    }

    /** A Depth Strider level the client cannot have ({@link ClientTick#striders}). */
    static boolean otherStrider(ClientTick t, int level) {
        return t.depthStrider < 0 && (t.striders >> level & 1) == 0;
    }

    /** Whether a move is at most {@code max} blocks long (not if it is not a number). */
    static boolean within(double dx, double dy, double dz, double max) {
        return dx * dx + dy * dy + dz * dz <= max * max;
    }

    /** How different two ticks that ended in the same place leave the player: motion, or everything if on-ground. */
    static double divergence(PlayerPhysics a, PlayerPhysics b) {
        if (a.onGround != b.onGround || a.inWeb != b.inWeb || !Body.same(a.body, b.body)) {
            return Margins.MAX_SLACK;
        }
        double dx = a.motionX - b.motionX;
        double dy = a.motionY - b.motionY;
        double dz = a.motionZ - b.motionZ;
        double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return d <= Margins.LANDED ? 0.0D : d;
    }

    /** How far apart {@link #flyBest} and {@link #walkBest} leave the motion once both are corrected to the client. */
    double correctedFlightGap(BlockStates w, ClientTick t) {
        // Sinking in a chunk the client does not have yet replaces the motion: none of a correction is left.
        double kept = walkBest.inWater ? 0.800000011920929D : walkBest.inLava ? 0.5D
                : w.columnLoaded((int) walkBest.x, (int) walkBest.z) ? 0.9800000190734863D : 0.0D;
        double dx = flyBest.motionX - walkBest.motionX;
        double dy = flyBest.motionY + 0.6D * (t.y - flyBest.y) - walkBest.motionY - kept * (t.y - walkBest.y);
        double dz = flyBest.motionZ - walkBest.motionZ;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * Tries every input on {@link #start} and keeps the closest in {@link Choice#end} (only if closer than what an
     * earlier call kept). True if a tick that lands exactly was found.
     */
    boolean search(BlockStates w, ClientTick t, StartOptions open) {
        if (cutsMoves) {
            trial.around.recall();
        }
        boolean landed = searchAll(w, t, open);
        trial.around.forget();
        return landed;
    }

    private boolean searchAll(BlockStates w, ClientTick t, StartOptions open) {
        start.start = null;
        // An input that ends farther off than the closest one, than any tolerance the tick may get (looseSlack, and
        // the caller's margin) and than two sine tables differ changes nothing below but how far a move could go.
        boolean cuts = cutsMoves && !start.flying && !trackFlight;
        double told = Math.max(looseSlack, Margins.TRIG_GAP) + CUT_MARGIN;
        double left = t.exact ? 0.0D : client.omit + client.answerGap;
        trial.limit.aimX = t.exact ? t.x : client.sentX;
        trial.limit.aimY = t.exact ? t.y : client.sentY;
        trial.limit.aimZ = t.exact ? t.z : client.sentZ;
        for (int ds = open.striderFrom; ds <= open.striderTo; ds++) {
        if (otherStrider(t, ds)) {
            continue;
        }
        start.depthStrider = ds;
        for (int g = 0; g <= (open.eitherGround ? 1 : 0); g++) {
        start.onGround = open.ground == (g == 0);
        for (int v = 0; v <= 1 + t.velAlts; v++) {
            boolean vel = v >= 1;
            if (vel ? t.velocity == 0 : t.velocity == 2) {
                continue;
            }
            velCand = vel ? v - 1 : 0;
            for (int k = 0; k <= Math.min(t.attacks, MAX_SLOWDOWNS); k++) {
                for (int m = trigFrom; m <= trigTo; m++) {
                    int trig = m == 0 ? client.preferTrig : (m <= client.preferTrig ? m - 1 : m);
                    for (int s = 0; s <= (t.speedEither ? 1 : 0); s++) {
                        boolean sprintSpeed = s == 0 ? t.sprinting : !t.sprinting;
                        for (int e = 0; e < effects(t); e++) {
                        effCombo = e;
                        for (int u = 0; u <= (t.itemUse == 2 ? 1 : 0); u++) {
                            // Either: as in the last tick first.
                            boolean item = t.itemUse == 2 ? u == 0 == client.lastItem : t.itemUse == 1;
                            for (int j = 0; j <= open.jumpKeys(); j++) {
                                boolean jump = j == JUMP;
                                if (!jump && e != 0 && jumpOnly(t, e)) {
                                    continue;
                                }
                                for (int n = 0; n < 9; n++) {
                                    int keys = n == 0 ? client.lastKeys : (n <= client.lastKeys ? n - 1 : n);
                                    if (spent()) {
                                        velCand = 0;
                                        return false;
                                    }
                                    trial.limit.aimReach = cuts ? Math.max(bestScore + 2.0D * Margins.LANDED, told)
                                            + left
                                            : Double.MAX_VALUE;
                                    run(w, t, trial, vel, k, trig, sprintSpeed, item, j, keys);
                                    trial.limit.aimReach = Double.MAX_VALUE;
                                    if (trial.limit.cut) {
                                        cutAny = true;
                                        maxFreeH = Math.max(maxFreeH, trial.freeH);
                                        continue;
                                    }
                                    if (trial.flying && !trial.onGround && (t.fly & ClientFlight.FLYING) == 0) {
                                        // A C13 stop: a flying move must have landed (the stop is sent after it).
                                        continue;
                                    }
                                    double score = score(t, trial);
                                    if (curVariant >= 0) {
                                        pistons.score(curVariant, score);
                                    }
                                    if (score < velScores[v]) {
                                        velScores[v] = score;
                                    }
                                    if (score < searchScore) {
                                        searchScore = score;
                                    }
                                    anyUncertain |= trial.uncertain;
                                    if (trial.freeH > maxFreeH) {
                                        maxFreeH = trial.freeH;
                                    }
                                    if (trackFlight) {
                                        if (trial.flying ? score < flyScore : score < walkScore) {
                                            (trial.flying ? flyBest : walkBest).copyFrom(trial);
                                            if (trial.flying) {
                                                flyScore = score;
                                            } else {
                                                walkScore = score;
                                            }
                                        }
                                    }
                                    if (trial.uncertain && (faces != 0 || trial.unsureMotion || trial.edged)) {
                                        unsureInput |= trial.unsureMotion;
                                        // It may have ended there, free of walls or with the other on-ground (a jump
                                        // under a ceiling steps back down).
                                        double may = t.exact ? reach(trial, t.x, t.y, t.z, faces)
                                                : Math.max(0.0D, reachSent(trial, faces) - client.omit);
                                        uncertainScore = Math.min(uncertainScore, may);
                                        searchScore = Math.min(searchScore, may);
                                        minFreeScore = Math.min(minFreeScore, may);
                                        groundOffset = Math.min(groundOffset, may);
                                    } else if (!trial.collidedHorizontally && score < minFreeScore) {
                                        minFreeScore = score;
                                    }
                                    if (t.exact && trial.onGround == t.onGround && score < groundOffset) {
                                        groundOffset = score;
                                    }
                                    if (trial.uncertain && score <= bestScore + Margins.LANDED) {
                                        tieUncertain = true;
                                    } else if (score < bestScore - Margins.LANDED) {
                                        tieUncertain = false;
                                    }
                                    // With its own dig still there the player would stand inside the block; without
                                    // it nothing is in doubt.
                                    boolean surer = found && dig.air && !chosen.air && chosen.end.uncertain
                                            && !trial.uncertain
                                            && score <= bestScore + Margins.LANDED;
                                    if (found && t.exact && Math.abs(score - bestScore) <= Margins.LANDED) {
                                        // Same place, maybe not the same state (keys against a wall decide a
                                        // climb out of water; a jump and a step can end alike).
                                        double d = divergence(chosen.end, trial);
                                        spread = Math.max(spread, d);
                                        if (d > 0.0D) {
                                            // Kept as a start for the next tick (the one that is not chosen).
                                            keepTie(score < bestScore || surer ? chosen.end : trial);
                                        }
                                        if (score >= bestScore) {
                                            otherBlock(w, t, trial, vel, k, trig, sprintSpeed, item, j, keys);
                                        }
                                        // With a knockback and without it (or with another) alike (walls took its
                                        // push, a jump its lift): the client may have taken either in this tick.
                                        chosen.tieMask |= 1 << v;
                                    } else if (found && !t.exact && score == bestScore) {
                                        chosen.tieMask |= 1 << v;
                                    } else if (score < bestScore) {
                                        spread = 0.0D;
                                        chosen.tieMask = 0;
                                        tieEndCount = 0;
                                        tieOverflow = false;
                                    }
                                    if (score < bestScore || surer) {
                                        bestScore = score;
                                        chosen.end.copyFrom(trial);
                                        found = true;
                                        chose = true;
                                        chosen.usedVelocity = vel;
                                        chosen.idleTook = false;
                                        chosen.usedCand = velCand;
                                        chosen.tieMask |= 1 << v;
                                        chosen.startIndex = curStart;
                                        chosen.variant = curVariant;
                                        chosen.keys = keys;
                                        chosen.jump = jump;
                                        chosen.jumpKey = j;
                                        // Without keys an item changes nothing: it may have been in use.
                                        chosen.item = item || t.itemUse == 2 && keys == 0;
                                        chosen.playedItem = chosen.item;
                                        chosen.slowdowns = k;
                                        chosen.sprintSpeed = sprintSpeed;
                                        chosen.effects = effCombo;
                                        chosen.startGround = start.onGround;
                                        chosen.startWeb = start.inWeb;
                                        chosen.startBody = start.body;
                                        chosen.startSprint = start.airSprinting;
                                        chosen.startCrouched = start.crouched;
                                        chosen.startMotionX = start.motionX;
                                        chosen.startMotionY = start.motionY;
                                        chosen.startMotionZ = start.motionZ;
                                        chosen.startPastX = start.box.pastX;
                                        chosen.startPastZ = start.box.pastZ;
                                        chosen.strider = start.depthStrider;
                                        chosen.air = dig.air;
                                        chosen.shared = dig.pack();
                                        // In a liquid or on a ladder (at the start, or where the move ends: the
                                        // lift tests it after the move), keys against a wall lift the player only
                                        // after the move: the rest of the inputs are tried for a tie. Sneaking where
                                        // the edge holds a move back, another input may be held back to this very
                                        // place with another motion (one that never reached the edge stops alike).
                                        // Nor in a corner that keeps the x motion of keys that press into it.
                                        // As well while a knockback may have come in it that ends there too.
                                        if ((t.exact ? score <= Margins.LANDED
                                                && (!trial.bumped || !open.eitherGround && floorDecides(w, t))
                                                && !trial.inWater
                                                && !trial.inLava && !trial.onLadder && !trial.around.endsOnLadder(w)
                                                && !edgeMayHold(w, t)
                                                && !cornerMayKeep(w, t)
                                                : score == 0.0D)
                                                && !knockbackMayTie(w, t, v, k, trig, sprintSpeed, item, j, keys)) {
                                            // The rest is not tried: ties kept so far may not be all of them.
                                            tieOverflow |= tieEndCount > 0;
                                            if (t.exact) {
                                                otherBlock(w, t, chosen.end, vel, k, trig, sprintSpeed, item, j, keys);
                                            }
                                            velCand = 0;
                                            return true;
                                        }
                                        if (t.exact) {
                                            otherBlock(w, t, chosen.end, vel, k, trig, sprintSpeed, item, j, keys);
                                        }
                                    } else if (item && score == bestScore && keys == chosen.keys && j == chosen.jumpKey
                                            && divergence(chosen.end, trial) == 0.0D) {
                                        // The same with the item in use (a wall took the difference): maybe it was.
                                        chosen.item = true;
                                    }
                                }
                            }
                        }
                        }
                    }
                }
            }
        }
        }
        }
        velCand = 0;
        return false;
    }

    /** 1.14-1.18.1: whether {@link #start} stands against a wall, where a corner may keep the x motion of the keys. */
    private boolean cornerMayKeep(BlockStates w, ClientTick t) {
        return Protocols.cornerKeepsX(t.protocol) && !start.walls.sweepFree(w, start.x, start.y, start.z, 1.0E-6D);
    }

    /**
     * Whether a tick with one of the velocity choices after {@code v} may end where {@link #trial} (the choice {@code
     * v}) did: a wall or a jump took its push, or it is no larger than two inputs apart. The rest of the inputs is then
     * tried for it ({@link MovementPredictor#velocityTies}: the client may have had the knockback in this tick
     * already).
     */
    private boolean knockbackMayTie(BlockStates w, ClientTick t, int v, int slowdowns, int trig, boolean sprintSpeed,
            boolean item, int jump, int keys) {
        if (t.velocity == 0) {
            return false;
        }
        boolean fast = start.onGround || start.inWater || start.inLava || start.flying;
        double input = 2.0D * (fast ? Math.max(0.13D, Math.max(t.sprintSpeed, t.altSprintSpeed)) : 0.026D)
                + (start.onGround && t.sprinting ? 0.2D : 0.0D) + looseSlack + (t.exact ? 0.0D : 2.0D * client.omit);
        boolean may = false;
        for (int c = v; c <= t.velAlts && !may; c++) {
            velCand = c;
            run(w, t, phase, true, slowdowns, trig, sprintSpeed, item, jump, keys);
            double dx = phase.x - trial.x;
            double dz = phase.z - trial.z;
            may = phase.bumped || phase.collidedHorizontally || dx * dx + dz * dz <= input * input;
        }
        velCand = v == 0 ? 0 : v - 1;
        return may;
    }

    /**
     * The input of {@code landed}, which landed with every two-state block as its first state, once more with them as
     * their other one: a block the tick ends in or on (a cobweb another player placed at the feet, ice a dig left)
     * may not hold the move back and still leave another state, so the client's may be either
     * ({@link ClientTick#exact} only: a start known to within a slack tries the cobweb both ways).
     */
    private void otherBlock(BlockStates w, ClientTick t, PlayerPhysics landed, boolean vel, int slowdowns, int trig,
            boolean sprintSpeed, boolean item, int jump, int keys) {
        if (dig.touched == 0 || dig.air || score(t, landed) > Margins.LANDED) {
            return;
        }
        dig.air = true;
        run(w, t, phase, vel, slowdowns, trig, sprintSpeed, item, jump, keys);
        // Which block under the box held it up is not known, and the one it dug may have left another friction: both.
        int picks = phase.uncertain ? 2 : 0;
        for (int pick = Math.min(picks, 1); pick <= picks; pick++) {
            if (pick > 0) {
                start.footing.frictionPick = pick;
                run(w, t, phase, vel, slowdowns, trig, sprintSpeed, item, jump, keys);
                phase.footing.frictionPick = 0;
            }
            if (Math.abs(score(t, phase) - bestScore) <= Margins.LANDED) {
                otherUncertain |= phase.uncertain;
                double d = divergence(landed, phase);
                spread = Math.max(spread, d);
                if (d > 0.0D) {
                    keepTie(phase);
                }
            }
        }
        start.footing.frictionPick = 0;
        dig.air = false;
    }

    /**
     * Whether the client sneaks over a block it may have broken: with it gone the edge holds any key back to where it
     * stood, with it there no key ends there too, and each leaves its own motion.
     */
    boolean heldWithoutIt(BlockStates w, ClientTick t) {
        if (!t.exact || !start.sneaking) {
            return false;
        }
        dig.air = true;
        boolean held = edgeMayHold(w, t);
        dig.air = false;
        return held;
    }

    /**
     * Whether sneaking may hold a move of this tick back at an edge from {@link #start} ({@code Entity.moveEntity}: on
     * the ground and sneaking; 1.16.2+ also in the air above ground, {@code Player.isAboveGround}). Not if every cell
     * the box stands over, grown by the farthest any input moves it, has a full cube where the edge test looks: each
     * moved box then meets one. In the air, not if nothing is under the box within the step height.
     */
    boolean edgeMayHold(BlockStates w, ClientTick t) {
        if (!start.sneaking || !(start.onGround || Protocols.sneakEdgeInAir(t.protocol))) {
            return false;
        }
        double drop = start.onGround && !Protocols.sneakEdgeInAir(t.protocol) ? Protocols.sneakEdgeDrop(t.protocol)
                : (double) 0.6F;
        int x0 = PlayerPhysics.floor(start.x - PlayerPhysics.HALF_WIDTH);
        int x1 = PlayerPhysics.floor(start.x + PlayerPhysics.HALF_WIDTH);
        int z0 = PlayerPhysics.floor(start.z - PlayerPhysics.HALF_WIDTH);
        int z1 = PlayerPhysics.floor(start.z + PlayerPhysics.HALF_WIDTH);
        int y = PlayerPhysics.floor(start.y - drop);
        if (!start.onGround) {
            // Player.isAboveGround: no ground within the step height under the box, no edge.
            boolean any = false;
            for (int x = x0; x <= x1 && !any; x++) {
                for (int z = z0; z <= z1 && !any; z++) {
                    for (int k = y; k < PlayerPhysics.floor(start.y) + 1 && !any; k++) {
                        any = w.state(x, k, z) != 0;
                    }
                }
            }
            if (!any) {
                return false;
            }
        }
        // The farthest any input moves the box: the motion (or a velocity, or both), the input, a sprint jump's push.
        double base = Math.sqrt(start.motionX * start.motionX + start.motionZ * start.motionZ);
        double reach = base;
        if (t.velocity != 0) {
            for (int c = 0; c <= t.velAlts; c++) {
                double vx = c == 0 ? t.velX : t.altX[c - 1];
                double vz = c == 0 ? t.velZ : t.altZ[c - 1];
                double v = Math.sqrt(vx * vx + vz * vz) + ((c == 0 ? t.velocityAdds : t.altAdds[c - 1]) ? base : 0.0D);
                reach = Math.max(reach, v);
            }
        }
        reach += inputReach(t) + Margins.LANDED;
        x0 = PlayerPhysics.floor(start.x - PlayerPhysics.HALF_WIDTH - reach);
        x1 = PlayerPhysics.floor(start.x + PlayerPhysics.HALF_WIDTH + reach);
        z0 = PlayerPhysics.floor(start.z - PlayerPhysics.HALF_WIDTH - reach);
        z1 = PlayerPhysics.floor(start.z + PlayerPhysics.HALF_WIDTH + reach);
        if ((x1 - x0 + 1) * (z1 - z0 + 1) > 16) {
            return true;
        }
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                int s = w.state(x, y, z);
                if (s < 0 || !BlockShapes.fullCube(s >>> 4, w.protocol())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * How far {@code p}, run from {@link #start}, ends at least from a position, for a proof that no such input ends
     * there. One that touched a block not known (taken as air) may have been stopped by it anywhere on its way, or have
     * stepped onto it: the distance to the box around the whole move and a step (none if it was held at a sneak edge,
     * where such a block may have let it go on, or such a block decides its motion). Along an axis on which no block
     * could have stopped it on that position ({@code faces}) it is the end of the move.
     */
    double reach(PlayerPhysics p, double x, double y, double z, int faces) {
        double dx = Math.abs(x - p.x);
        double dy = Math.abs(y - p.y);
        double dz = Math.abs(z - p.z);
        if (p.uncertain) {
            if (p.edged || p.unsureMotion) {
                return 0.0D;
            }
            double toX = start.x + p.wantedX;
            double toY = start.y + p.wantedY;
            double toZ = start.z + p.wantedZ;
            dx = (faces & WallProbe.FACE_X) != 0 ? outside(x, start.x, p.x, toX) : Math.min(dx, Math.abs(x - toX));
            dz = (faces & WallProbe.FACE_Z) != 0 ? outside(z, start.z, p.z, toZ) : Math.min(dz, Math.abs(z - toZ));
            if ((faces & (WallProbe.FACE_FEET | WallProbe.FACE_HEAD)) == 0) {
                dy = Math.min(dy, Math.abs(y - toY));
            } else {
                dy = outside(y, start.y, p.y, toY);
                if ((faces & WallProbe.FACE_FEET) != 0) {
                    dy = Math.min(dy, outside(y, start.y, p.y, start.y + PlayerPhysics.STEP_HEIGHT));
                }
            }
        }
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** How far {@code v} is outside the span of {@code a}, {@code b} and {@code c}. */
    private static double outside(double v, double a, double b, double c) {
        double low = Math.min(a, Math.min(b, c));
        double high = Math.max(a, Math.max(b, c));
        return v < low ? low - v : v > high ? v - high : 0.0D;
    }

    /**
     * Whether an input touches something not known on its way, the ones {@link #search} cut before their move included:
     * what they would have met is only looked up when a verdict hangs on it. Only those whose move, cut short or up a
     * step, may end within {@code reach} of the client's position.
     */
    boolean meetsUnknown(BlockStates w, ClientTick t, double reach, StartOptions open) {
        boolean ground = start.onGround;
        int strider = start.depthStrider;
        int eff = effCombo;
        boolean uncertain = false;
        for (int ds = open.striderFrom; ds <= open.striderTo && !uncertain; ds++) {
            start.depthStrider = ds;
            for (int g = 0; g <= (open.eitherGround ? 1 : 0) && !uncertain; g++) {
                start.onGround = open.ground == (g == 0);
                uncertain = anyMeetsUnknown(w, t, reach, open);
            }
        }
        start.onGround = ground;
        start.depthStrider = strider;
        effCombo = eff;
        velCand = 0;
        return uncertain;
    }

    private boolean anyMeetsUnknown(BlockStates w, ClientTick t, double reach, StartOptions open) {
        for (int v = t.velocity == 2 ? 1 : 0; v <= (t.velocity == 0 ? 0 : 1 + t.velAlts); v++) {
            velCand = Math.max(0, v - 1);
            for (int k = 0; k <= Math.min(t.attacks, MAX_SLOWDOWNS); k++) {
                for (int s = 0; s <= (t.speedEither ? 1 : 0); s++) {
                    for (int e = 0; e < effects(t); e++) {
                        effCombo = e;
                        for (int u = 0; u <= (t.itemUse == 2 ? 1 : 0); u++) {
                            boolean item = t.itemUse == 2 ? u == 0 : t.itemUse == 1;
                            for (int j = 0; j <= open.jumpKeys(); j++) {
                                for (int keys = 0; keys < 9; keys++) {
                                    aim(trial, t, reach);
                                    run(w, t, trial, v > 0, k, client.preferTrig, (s == 0) == t.sprinting, item, j,
                                            keys);
                                    trial.limit.aimReach = Double.MAX_VALUE;
                                    if (trial.uncertain && !trial.limit.cut) {
                                        return true;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * 1.14+ on the ground beside or on a ladder or vine: the jump key held within 10 ticks of the last jump (a low
     * ceiling) does not jump, but climbs. In the air the jump key never jumps, so there it is the same as {@link
     * #JUMP}.
     */
    private boolean heldClimbs(BlockStates w) {
        return w.protocol() >= Protocols.V1_14 && (start.onGround || client.lastReportedGround)
                && Surroundings.climbNear(w, start.x, start.y, start.z);
    }

    /**
     * True if no other input can end where {@link #trial} just landed and leave another state: a known start on open
     * flat ground ({@link Surroundings#PLAIN_FLOOR}), its floor under every cell any input reaches and nothing at body
     * height there. The floor then only takes the fall, the same for every input without a jump; a jump leaves the
     * floor by 0.2 at least; and no wall, step or edge hides a difference between two horizontal moves. Not with a
     * velocity that may have been taken (whether it was is asked for too), a dug block or a piston.
     */
    private boolean floorDecides(BlockStates w, ClientTick t) {
        if (everyInput || !trial.floorOnly || trial.flying || !start.onGround || start.inWeb || start.y != trial.y
                || t.velocity != 0 || t.setbackGround != 0 || curVariant >= 0 || curStart < 0
                || client.settle < Margins.SETTLED && startsKept == 0 || client.posSlack != 0.0D) {
            return false;
        }
        int floorY = PlayerPhysics.floor(start.y) - 1;
        if (start.y != floorY + 1) {
            return false;
        }
        double reach = Math.sqrt(start.motionX * start.motionX + start.motionZ * start.motionZ)
                + inputReach(t) + Margins.LANDED;
        int x0 = PlayerPhysics.floor(start.x - PlayerPhysics.HALF_WIDTH - reach);
        int x1 = PlayerPhysics.floor(start.x + PlayerPhysics.HALF_WIDTH + reach);
        int z0 = PlayerPhysics.floor(start.z - PlayerPhysics.HALF_WIDTH - reach);
        int z1 = PlayerPhysics.floor(start.z + PlayerPhysics.HALF_WIDTH + reach);
        return (x1 - x0 + 1) * (z1 - z0 + 1) <= 16
                && Surroundings.openGround(w, floorY, x0, x1, z0, z1, floorY + 2) && dig.touched == 0
                        && dig.shared == 0;
    }

    /** The farthest an input moves the player beyond its motion: the acceleration and a sprint jump's push. */
    private static double inputReach(ClientTick t) {
        float speed = Math.max(Math.max(t.walkSpeed, t.sprintSpeed), Math.max(t.altWalkSpeed, t.altSprintSpeed));
        // Ground acceleration is at most 1.0000001 x the speed (slipperiness 0.6 is the lowest); a flight's is 2 x its.
        return Math.max(speed * 1.0001D, 2.0D * t.flySpeed) + 0.2D;
    }

    /**
     * Distance to the sent position, or for an omitted one how far beyond the 0.03 sphere the prediction ends. Plus
     * {@link Margins#GROUND_TIE} if the prediction's on-ground differs from the client's: of two ticks that end in the
     * same place (a jump into a step lands where the step does, but in the air) the one the client reports is followed.
     */
    double score(ClientTick t, PlayerPhysics p) {
        double tie = p.onGround == t.onGround ? 0.0D : groundTie;
        if (t.exact) {
            double dx = t.x - p.x;
            double dy = t.y - p.y;
            double dz = t.z - p.z;
            return Math.sqrt(dx * dx + dy * dy + dz * dz) + tie;
        }
        double d = client.fromSent(p.x, p.y, p.z);
        if (client.answerGap > 0.0D && d <= client.omit * client.omit
                && !within(p.x - client.sentX, p.y - client.sentY, p.z - client.sentZ, client.omit)) {
            // Only near the teleport's place: after one that ends near the last sent position.
            return ClientState.ANSWER_TIE + tie;
        }
        return (d <= client.omit * client.omit ? 0.0D : Math.sqrt(d) - client.omit) + tie;
    }

    /** The next tick of {@code p} matters only if it ends within {@code reach} of where the client may be. */
    void aim(PlayerPhysics p, ClientTick t, double reach) {
        p.limit.aimX = t.exact ? t.x : client.sentX;
        p.limit.aimY = t.exact ? t.y : client.sentY;
        p.limit.aimZ = t.exact ? t.z : client.sentZ;
        p.limit.aimReach = t.exact ? reach : reach + client.omit + client.answerGap;
    }

    static double distance(ClientTick t, PlayerPhysics p) {
        double dx = t.x - p.x;
        double dy = t.y - p.y;
        double dz = t.z - p.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Where an input ends that was not played ({@link #spent}): outside of every world. */
    private static final double FAR = 1.0E9D;

    void runChosen(BlockStates w, ClientTick t, PlayerPhysics p) {
        velCand = chosen.usedCand;
        effCombo = chosen.effects;
        run(w, t, p, chosen.usedVelocity, chosen.slowdowns, chosen.end.trig, chosen.sprintSpeed, chosen.playedItem,
                chosen.jumpKey, chosen.keys,
                p.corrX, p.corrY, p.corrZ);
        velCand = 0;
    }

    /** NetHandlerPlayClient runs before the tick: S12 sets the motion, S27 adds to it. */
    static void push(PlayerPhysics p, ClientTick t, int cand, double scaleH, double scaleV) {
        double vx = scaleH * (cand == 0 ? t.velX : t.altX[cand - 1]);
        double vy = scaleV * (cand == 0 ? t.velY : t.altY[cand - 1]);
        double vz = scaleH * (cand == 0 ? t.velZ : t.altZ[cand - 1]);
        // A knockback share scales an explosion's push the same way: motion before + share x push.
        boolean adds = cand == 0 ? t.velocityAdds : t.altAdds[cand - 1];
        p.motionX = adds ? p.motionX + vx : vx;
        p.motionY = adds ? p.motionY + vy : vy;
        p.motionZ = adds ? p.motionZ + vz : vz;
    }

    void run(BlockStates w, ClientTick t, PlayerPhysics p, boolean vel, int slowdowns, int trig,
                     boolean sprintSpeed, boolean item, int jump, int keys) {
        if (spent()) {
            // Ends nowhere near the client: no input is closer by it, and none lands.
            p.copyFrom(start);
            p.x = FAR;
            p.uncertain = false;
            p.limit.cut = false;
            return;
        }
        run(w, t, p, vel, slowdowns, trig, sprintSpeed, item, jump, keys, 0.0D, 0.0D, 0.0D);
    }

    void run(BlockStates w, ClientTick t, PlayerPhysics p, boolean vel, int slowdowns, int trig,
                     boolean sprintSpeed, boolean item, int jump, int keys, double cx, double cy, double cz) {
        if (start.start == null && Protocols.modernCollision(t.protocol)) {
            start.fluids.begin(w);
        }
        p.copyFrom(start);
        p.trig = trig;
        p.toldGround = t.onGround ? 1 : -1;
        int e = effCombo;
        if (e != 0 && (!t.effectMix || (e & 1) != 0)) {
            p.moveSpeed = sprintSpeed ? t.altSprintSpeed : t.altWalkSpeed;
        } else {
            p.moveSpeed = sprintSpeed ? t.sprintSpeed : t.walkSpeed;
        }
        if (e != 0 && (!t.effectMix || (e & 2) != 0)) {
            p.jumpBoost = t.altJumpBoost;
        }
        p.corrX = cx;
        p.corrY = cy;
        p.corrZ = cz;
        if (vel) {
            push(p, t, velCand, scaleH, scaleV);
        } else if (scaleStart) {
            p.motionX *= scaleH;
            p.motionY *= scaleV;
            p.motionZ *= scaleH;
        }
        for (int i = 0; i < slowdowns; i++) {
            p.motionX *= KnockbackShare.HIT_SLOWDOWN;
            p.motionZ *= KnockbackShare.HIT_SLOWDOWN;
        }
        if (jump == HELD) {
            p.jumpTicks = 2;
        }
        p.tick(w, FORWARD[keys], STRAFE[keys], jump != NO_JUMP, item);
        simulations++;
    }
}
