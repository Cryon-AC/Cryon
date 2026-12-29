package com.rajozost.anticheat.core.movement;

import java.util.Arrays;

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

    /** {@link #curStart} of a start after idle ticks ({@link IdleTicks#ghostSearch}). */
    static final int GHOST_START = -1;
    final PlayerPhysics idleNow = new PlayerPhysics();
    final PlayerPhysics idleRun = new PlayerPhysics();
    /** The sprint of the idle run in {@link #idleNow} and of the one kept in {@link #idleRun}. */
    boolean idleNowSprint;
    boolean idleRunSprint;
    /** Plays the inputs. */
    final InputRun runs;
    /** The start of this tick's inputs ({@link InputRun#start}). */
    final PlayerPhysics start;
    /** The ends that tie with {@link Choice#end}. */
    final TieEnds ties = new TieEnds();
    final PlayerPhysics trial = new PlayerPhysics();
    final PlayerPhysics phase = new PlayerPhysics();
    /** Flying or not both possible: the closest tick of each. */
    final FlightEnds flights = new FlightEnds();
    /** The sine tables {@link #search} tries: positions in the order preferred first, then the others. */
    int trigFrom;
    int trigTo;
    /** The closest score of each velocity choice ({@link Choice#tieMask}'s) of this tick. */
    final double[] velScores = new double[2 + ClientTick.MAX_VELOCITY_ALTS];
    /**
     * How far a possible end of this tick may be from the sent position: {@link Margins#LANDED}, or the start's slack.
     */
    double looseSlack;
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
    // search() state
    double bestScore;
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
        runs = new InputRun(dig);
        start = runs.start;
        reach = new MoveReach(dig, client, this);
        leftOut = new LeftOutStates(dig, client);
    }

    /** Nothing tried yet, for a tick that starts as {@code from} tells. */
    void begin(ClientTick t, TickStart from) {
        startsKept = from.others;
        ties.most = t.depthStrider < 0 ? ClientState.MAX_LEVEL_STARTS : ClientState.MAX_TIE_STARTS;
        flyFirst = t.mayFly() && (!t.eitherFlight() || client.lastFlying);
        flights.begin(t);
        looseSlack = from.fuzzy ? Margins.EPSILON + Margins.LOOSE + client.posSlack + client.motionSlack
                : Margins.LANDED;
        // While the start is only known to within the slack, the client's on-ground decides between ticks that end
        // within that slack of each other (a step and a jump onto the same slab).
        groundTie = from.fuzzy ? Math.max(Margins.GROUND_TIE, client.posSlack) : Margins.GROUND_TIE;
        faces = t.exact ? start.walls.faces(t.x, t.y, t.z) : WallProbe.ALL_FACES;
        Arrays.fill(velScores, Double.MAX_VALUE);
        curVariant = -1;
        runs.velCand = 0;
        runs.effCombo = 0;
        runs.found = false;
        bestScore = Double.MAX_VALUE;
        minFreeScore = Double.MAX_VALUE;
        groundOffset = Double.MAX_VALUE;
        uncertainScore = Double.MAX_VALUE;
        maxFreeH = 0.0D;
        ties.clear();
        tieUncertain = false;
        otherUncertain = false;
        anyUncertain = false;
        unsureInput = false;
        cutAny = false;
    }

    void prepareIdle(PlayerPhysics p, ClientTick t, boolean sprint, boolean sneak, int trig) {
        p.sprinting = sprint;
        p.airSprinting = client.lastSprinting;
        p.sneaking = sneak;
        p.flying = false;
        p.moveSpeed = sprint ? t.sprintSpeed : t.walkSpeed;
        p.jumpBoost = t.jumpBoost;
        p.own = t.own;
        p.trig = trig;
        p.startsGlide = false;
        p.toldGround = client.lastReportedGround ? 1 : -1;
        p.corrX = 0.0D;
        p.corrY = 0.0D;
        p.corrZ = 0.0D;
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
        start.airSprinting = WordStarts.sprints(start,
                from == idleNow ? idleNowSprint : from == idleRun ? idleRunSprint : client.lastSprinting);
        start.struck = false;
        start.sprinting = t.sprinting;
        start.sneaking = t.sneaking;
        start.jumpBoost = t.jumpBoost;
        start.own = t.own;
        start.startsGlide = t.startsGlide;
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
        cuts = cutsMoves && !start.flying && !flights.open;
        told = Math.max(looseSlack, Margins.TRIG_GAP) + CUT_MARGIN;
        left = t.exact ? 0.0D : client.omit + client.answerGap;
        aim(trial, t, Double.MAX_VALUE);
        leftOut.from();
        boolean over = false;
        for (int ds = open.striderFrom; ds <= open.striderTo && !over; ds++) {
            if (t.otherStrider(ds)) {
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
                    runs.velCand = now.velocity ? v - 1 : 0;
                    for (int k = 0; k <= Math.min(t.attacks, InputRun.MAX_SLOWDOWNS) && !over; k++) {
                        now.slowdowns = k;
                        over = searchKeys(w, t, open);
                    }
                }
            }
        }
        runs.velCand = 0;
        return over && !gaveUp;
    }

    /** {@link #searchAll} for one start, velocity and number of hits. True if nothing more is to be tried. */
    private boolean searchKeys(BlockStates w, ClientTick t, StartOptions open) {
        leftOut.keyed = false;
        int likely = t.keys >= 0 ? t.keys : client.lastKeys;
        for (int m = trigFrom; m <= trigTo; m++) {
            if (m > trigFrom && leftOut.explained && !leftOut.keyed) {
                // No key keeps the client this near, and the sine tables differ in nothing else.
                break;
            }
            now.trig = m == 0 ? client.preferTrig : (m <= client.preferTrig ? m - 1 : m);
            for (int s = 0; s <= (t.speedEither ? 1 : 0); s++) {
                now.sprintSpeed = s == 0 ? t.sprinting : !t.sprinting;
                for (int e = 0; e < t.effects(); e++) {
                    runs.effCombo = e;
                    for (int u = 0; u <= (t.itemUse == 2 ? 1 : 0); u++) {
                        // Either: as in the last tick first.
                        now.item = t.itemUse == 2 ? u == 0 == client.lastItem : t.itemUse == 1;
                        for (int j = 0; j <= open.jumpKeys(); j++) {
                            now.jump = j;
                            if (j != InputRun.JUMP && e != 0 && t.jumpOnly(e)) {
                                continue;
                            }
                            for (int n = 0; n < 9; n++) {
                                now.keys = n == 0 ? likely : (n <= likely ? n - 1 : n);
                                gaveUp = runs.spent();
                                if (gaveUp || play(w, t, open)) {
                                    return true;
                                }
                                if (trial.glided) {
                                    // Its look alone steers a glide.
                                    break;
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
        runs.play(w, t, trial, now);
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
        boolean surer = runs.found && dig.air && !chosen.air && chosen.end.uncertain && !trial.uncertain
                && score <= bestScore + Margins.LANDED;
        ties(w, t, score, surer);
        if (score < bestScore || surer) {
            bestScore = score;
            choose(t);
            boolean last = decides(w, t, open, score);
            // The rest is not tried: ties kept so far may not be all of them.
            ties.overflow |= last && ties.count > 0;
            if (t.exact) {
                otherBlock(w, t, chosen.end);
            }
            return last;
        }
        if (now.item && score == bestScore && now.keys == chosen.keys && now.jump == chosen.jumpKey
                && TieEnds.divergence(chosen.end, trial) == 0.0D) {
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
        flights.note(trial, score);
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
        if (runs.found && t.exact && Math.abs(score - bestScore) <= Margins.LANDED) {
            // Keys against a wall decide a climb out of water; a jump and a step can end alike.
            double d = TieEnds.divergence(chosen.end, trial);
            ties.spread = Math.max(ties.spread, d);
            if (d > 0.0D) {
                // Kept as a start for the next tick (the one that is not chosen).
                ties.keep(score < bestScore || surer ? chosen.end : trial);
            }
            if (score >= bestScore) {
                otherBlock(w, t, trial);
            }
            // With a knockback and without it (or with another) alike (walls took its push, a jump its lift): the
            // client may have taken either in this tick.
            chosen.tieMask |= 1 << now.choice;
        } else if (runs.found && !t.exact && score == bestScore) {
            chosen.tieMask |= 1 << now.choice;
        } else if (score < bestScore) {
            chosen.tieMask = 0;
            ties.clear();
        }
    }

    /** {@link #trial} is the closest input. */
    private void choose(ClientTick t) {
        runs.found = true;
        chose = true;
        chosen.end.copyFrom(trial);
        chosen.input(now, t);
        chosen.usedCand = runs.velCand;
        chosen.effects = runs.effCombo;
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
     * stops alike). Nor in a corner that keeps the x motion of keys that press into it, nor level on slime (it has
     * just bounced there: elsewhere the floor takes a fall), where a jump that a step under a low ceiling brings back
     * down keeps its lift. As well while a knockback may have come in it that ends there too.
     */
    private boolean decides(BlockStates w, ClientTick t, StartOptions open, double score) {
        return (t.exact ? score <= Margins.LANDED
                && (!trial.bumped || !open.eitherGround && reach.floorDecides(w, t))
                && !(start.onGround && now.jump == InputRun.NO_JUMP && trial.y == start.y && !trial.bumped)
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
            runs.velCand = c;
            runs.run(w, t, phase, true, now.slowdowns, now.trig, now.sprintSpeed, now.item, now.jump, now.keys);
            double dx = phase.x - trial.x;
            double dz = phase.z - trial.z;
            may = phase.bumped || phase.collidedHorizontally || dx * dx + dz * dz <= input * input;
        }
        runs.velCand = now.velocity ? now.choice - 1 : 0;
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
        runs.run(w, t, phase, now);
        // Which block under the box held it up is not known, and the one it dug may have left another friction: both.
        int picks = phase.uncertain ? 2 : 0;
        for (int pick = Math.min(picks, 1); pick <= picks; pick++) {
            if (pick > 0) {
                start.footing.frictionPick = pick;
                runs.run(w, t, phase, now);
                phase.footing.frictionPick = 0;
            }
            if (Math.abs(score(t, phase) - bestScore) <= Margins.LANDED) {
                otherUncertain |= phase.uncertain;
                double d = TieEnds.divergence(landed, phase);
                ties.spread = Math.max(ties.spread, d);
                if (d > 0.0D) {
                    ties.keep(phase);
                }
            }
        }
        start.footing.frictionPick = 0;
        dig.air = false;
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
                && !MoveReach.within(p.x - client.sentX, p.y - client.sentY, p.z - client.sentZ, client.omit)) {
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

    /** Plays the chosen input once more, with the correction {@code p} has. */
    void runChosen(BlockStates w, ClientTick t, PlayerPhysics p) {
        runs.runChosen(w, t, chosen, p);
    }
}
