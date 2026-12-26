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
    /** How far the inputs get from {@link #start}, and what that rules out. */
    final MoveReach reach;
    /** What a tick without a position may have left. */
    final LeftOutStates leftOut;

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
    /** Tests: tries every input on the floor too ({@link MoveReach#floorDecides} never stops the search). */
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
    /** The closest such an input may have ended to the sent position ({@link MoveReach#leastFrom}). */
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
    /** The input being played. */
    private final Input now = new Input();
    // The most a move may end off to matter (see searchAll).
    private boolean cuts;
    private double told;
    private double left;
    /** {@link #searchAll} ended at the tick's cap. */
    private boolean gaveUp;
    // Closest any input that did not hit a wall ended this tick (InputRule.WALL's "certainly").
    double minFreeScore;

    InputSearch(DigView dig, PistonHypotheses pistons, Choice chosen, ClientState client) {
        this.dig = dig;
        this.pistons = pistons;
        this.chosen = chosen;
        this.client = client;
        reach = new MoveReach(dig, client, this);
        leftOut = new LeftOutStates(dig, client);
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
        cuts = cutsMoves && !start.flying && !trackFlight;
        told = Math.max(looseSlack, Margins.TRIG_GAP) + CUT_MARGIN;
        left = t.exact ? 0.0D : client.omit + client.answerGap;
        aim(trial, t, Double.MAX_VALUE);
        leftOut.from();
        boolean over = false;
        for (int ds = open.striderFrom; ds <= open.striderTo && !over; ds++) {
            if (otherStrider(t, ds)) {
                continue;
            }
            start.depthStrider = ds;
            for (int g = 0; g <= (open.eitherGround ? 1 : 0) && !over; g++) {
                start.onGround = open.ground == (g == 0);
                for (int v = 0; v <= 1 + t.velAlts && !over; v++) {
                    now.choice = v;
                    now.velocity = v >= 1;
                    if (now.velocity ? t.velocity == 0 : t.velocity == 2) {
                        continue;
                    }
                    velCand = now.velocity ? v - 1 : 0;
                    for (int k = 0; k <= Math.min(t.attacks, MAX_SLOWDOWNS) && !over; k++) {
                        now.slowdowns = k;
                        over = searchKeys(w, t, open);
                    }
                }
            }
        }
        velCand = 0;
        return over && !gaveUp;
    }

    /** {@link #searchAll} for one start, velocity and number of hits. True if nothing more is to be tried. */
    private boolean searchKeys(BlockStates w, ClientTick t, StartOptions open) {
        leftOut.keyed = false;
        for (int m = trigFrom; m <= trigTo; m++) {
            if (m > trigFrom && leftOut.explained && !leftOut.keyed) {
                // No key keeps the client this near, and the sine tables differ in nothing else.
                break;
            }
            now.trig = m == 0 ? client.preferTrig : (m <= client.preferTrig ? m - 1 : m);
            for (int s = 0; s <= (t.speedEither ? 1 : 0); s++) {
                now.sprintSpeed = s == 0 ? t.sprinting : !t.sprinting;
                for (int e = 0; e < effects(t); e++) {
                    effCombo = e;
                    for (int u = 0; u <= (t.itemUse == 2 ? 1 : 0); u++) {
                        // Either: as in the last tick first.
                        now.item = t.itemUse == 2 ? u == 0 == client.lastItem : t.itemUse == 1;
                        for (int j = 0; j <= open.jumpKeys(); j++) {
                            now.jump = j;
                            if (j != JUMP && e != 0 && jumpOnly(t, e)) {
                                continue;
                            }
                            for (int n = 0; n < 9; n++) {
                                now.keys = n == 0 ? client.lastKeys : (n <= client.lastKeys ? n - 1 : n);
                                gaveUp = spent();
                                if (gaveUp || play(w, t, open)) {
                                    return true;
                                }
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    /** Plays {@link #now} and keeps it if it is the closest. True if no other input can matter any more. */
    private boolean play(BlockStates w, ClientTick t, StartOptions open) {
        if (leftOut.skips(w, start, t, now.jump)) {
            return false;
        }
        trial.limit.openSides = leftOut.openSides();
        trial.limit.aimReach = cuts ? Math.max(bestScore + 2.0D * Margins.LANDED, told) + left : Double.MAX_VALUE;
        run(w, t, trial, now.velocity, now.slowdowns, now.trig, now.sprintSpeed, now.item, now.jump, now.keys, 0.0D, 0.0D,
                0.0D);
        trial.limit.aimReach = Double.MAX_VALUE;
        if (trial.limit.cut) {
            cutAny = true;
            maxFreeH = Math.max(maxFreeH, trial.freeH);
            return false;
        }
        if (trial.flying && !trial.onGround && (t.fly & ClientFlight.FLYING) == 0) {
            // A C13 stop: a flying move must have landed (the stop is sent after it).
            return false;
        }
        if (leftOut.open()) {
            leftOut.note(trial, t, trial.uncertain ? reach.leastLeftOut(trial) : 0.0D);
            leftOut.keyed |= now.keys != 0;
            if (leftOut.explained) {
                // The rest is only played for the other states the tick may have left.
                return !leftOut.open();
            }
            leftOut.explained = score(t, trial) == 0.0D;
        }
        double score = score(t, trial);
        note(t, score);
        // With its own dig still there the player would stand inside the block; without it nothing is in doubt.
        boolean surer = found && dig.air && !chosen.air && chosen.end.uncertain && !trial.uncertain
                && score <= bestScore + Margins.LANDED;
        ties(w, t, score, surer);
        if (score < bestScore || surer) {
            bestScore = score;
            choose(t);
            boolean last = decides(w, t, open, score);
            // The rest is not tried: ties kept so far may not be all of them.
            tieOverflow |= last && tieEndCount > 0;
            if (t.exact) {
                otherBlock(w, t, chosen.end);
            }
            return last;
        }
        if (now.item && score == bestScore && now.keys == chosen.keys && now.jump == chosen.jumpKey
                && divergence(chosen.end, trial) == 0.0D) {
            // The same with the item in use (a wall took the difference): maybe it was.
            chosen.item = true;
        }
        return false;
    }

    /** What {@link #trial} tells about the tick, whether it is the closest or not. */
    private void note(ClientTick t, double score) {
        if (curVariant >= 0) {
            pistons.score(curVariant, score);
        }
        if (score < velScores[now.choice]) {
            velScores[now.choice] = score;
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
            // It may have ended there, free of walls or with the other on-ground (a jump under a ceiling steps back
            // down).
            double may = t.exact ? reach.leastFrom(trial, t.x, t.y, t.z, faces)
                    : Math.max(0.0D, reach.leastFromSent(trial, faces) - client.omit);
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
    }

    /** {@link #trial} against the closest input so far: the same place, maybe not the same state. */
    private void ties(BlockStates w, ClientTick t, double score, boolean surer) {
        if (trial.uncertain && score <= bestScore + Margins.LANDED) {
            tieUncertain = true;
        } else if (score < bestScore - Margins.LANDED) {
            tieUncertain = false;
        }
        if (found && t.exact && Math.abs(score - bestScore) <= Margins.LANDED) {
            // Keys against a wall decide a climb out of water; a jump and a step can end alike.
            double d = divergence(chosen.end, trial);
            spread = Math.max(spread, d);
            if (d > 0.0D) {
                // Kept as a start for the next tick (the one that is not chosen).
                keepTie(score < bestScore || surer ? chosen.end : trial);
            }
            if (score >= bestScore) {
                otherBlock(w, t, trial);
            }
            // With a knockback and without it (or with another) alike (walls took its push, a jump its lift): the
            // client may have taken either in this tick.
            chosen.tieMask |= 1 << now.choice;
        } else if (found && !t.exact && score == bestScore) {
            chosen.tieMask |= 1 << now.choice;
        } else if (score < bestScore) {
            spread = 0.0D;
            chosen.tieMask = 0;
            tieEndCount = 0;
            tieOverflow = false;
        }
    }

    /** {@link #trial} is the closest input. */
    private void choose(ClientTick t) {
        found = true;
        chose = true;
        chosen.end.copyFrom(trial);
        chosen.input(now, t);
        chosen.usedCand = velCand;
        chosen.effects = effCombo;
        chosen.startIndex = curStart;
        chosen.variant = curVariant;
        chosen.keepStart(start);
        chosen.air = dig.air;
        chosen.shared = dig.pack();
    }

    /**
     * Whether no other input can end where {@link #trial} did with another state, nor closer. In a liquid or on a
     * ladder (at the start, or where the move ends: the lift tests it after the move), keys against a wall lift the
     * player only after the move: the rest of the inputs are tried for a tie. Sneaking where the edge holds a move
     * back, another input may be held back to this very place with another motion (one that never reached the edge
     * stops alike). Nor in a corner that keeps the x motion of keys that press into it. As well while a knockback may
     * have come in it that ends there too.
     */
    private boolean decides(BlockStates w, ClientTick t, StartOptions open, double score) {
        return (t.exact ? score <= Margins.LANDED
                && (!trial.bumped || !open.eitherGround && reach.floorDecides(w, t))
                && !trial.inWater && !trial.inLava && !trial.onLadder && !trial.around.endsOnLadder(w)
                && !reach.edgeMayHold(w, t) && !reach.cornerMayKeep(w, t)
                : score == 0.0D && !leftOut.open())
                && !knockbackMayTie(w, t);
    }

    /**
     * Whether a tick with one of the velocity choices after {@link #now}'s may end where {@link #trial} (that choice)
     * did: a wall or a jump took its push, or it is no larger than two inputs apart. The rest of the inputs is then
     * tried for it ({@link MovementPredictor#velocityTies}: the client may have had the knockback in this tick
     * already).
     */
    private boolean knockbackMayTie(BlockStates w, ClientTick t) {
        if (t.velocity == 0) {
            return false;
        }
        boolean fast = start.onGround || start.inWater || start.inLava || start.flying;
        double input = 2.0D * (fast ? Math.max(0.13D, Math.max(t.sprintSpeed, t.altSprintSpeed)) : 0.026D)
                + (start.onGround && t.sprinting ? 0.2D : 0.0D) + looseSlack + (t.exact ? 0.0D : 2.0D * client.omit);
        boolean may = false;
        for (int c = now.choice; c <= t.velAlts && !may; c++) {
            velCand = c;
            run(w, t, phase, true, now.slowdowns, now.trig, now.sprintSpeed, now.item, now.jump, now.keys);
            double dx = phase.x - trial.x;
            double dz = phase.z - trial.z;
            may = phase.bumped || phase.collidedHorizontally || dx * dx + dz * dz <= input * input;
        }
        velCand = now.velocity ? now.choice - 1 : 0;
        return may;
    }

    /**
     * The input of {@code landed}, which landed with every two-state block as its first state, once more with them as
     * their other one: a block the tick ends in or on (a cobweb another player placed at the feet, ice a dig left)
     * may not hold the move back and still leave another state, so the client's may be either
     * ({@link ClientTick#exact} only: a start known to within a slack tries the cobweb both ways).
     */
    private void otherBlock(BlockStates w, ClientTick t, PlayerPhysics landed) {
        if (dig.touched == 0 || dig.air || score(t, landed) > Margins.LANDED) {
            return;
        }
        dig.air = true;
        run(w, t, phase, now);
        // Which block under the box held it up is not known, and the one it dug may have left another friction: both.
        int picks = phase.uncertain ? 2 : 0;
        for (int pick = Math.min(picks, 1); pick <= picks; pick++) {
            if (pick > 0) {
                start.footing.frictionPick = pick;
                run(w, t, phase, now);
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
     * 1.14+ on the ground beside or on a ladder or vine: the jump key held within 10 ticks of the last jump (a low
     * ceiling) does not jump, but climbs. In the air the jump key never jumps, so there it is the same as {@link
     * #JUMP}.
     */
    private boolean heldClimbs(BlockStates w) {
        return w.protocol() >= Protocols.V1_14 && (start.onGround || client.lastReportedGround)
                && Surroundings.climbNear(w, start.x, start.y, start.z);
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

    private void run(BlockStates w, ClientTick t, PlayerPhysics p, Input in) {
        run(w, t, p, in.velocity, in.slowdowns, in.trig, in.sprintSpeed, in.item, in.jump, in.keys);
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
