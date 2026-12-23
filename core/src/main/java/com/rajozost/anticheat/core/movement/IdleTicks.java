package com.rajozost.anticheat.core.movement;

/** Ticks the client may have run without a packet: from which state they left it the tick starts. */
final class IdleTicks {

    private final DigView dig;
    private final Choice chosen;
    private final ClientState client;
    private final InputSearch search;

    /**
     * Most idle ticks played after a hit: a sprinting player's motion, cut by the hit, stays under the threshold only
     * against the opposite key, which moves the player past it in the second or third tick.
     */
    private static final int MAX_HIT_GHOSTS = 2;
    private final PlayerPhysics ghostPrev = new PlayerPhysics();
    private final PlayerPhysics ghostOther = new PlayerPhysics();
    private final PlayerPhysics idleFirst = new PlayerPhysics();
    private final PlayerPhysics idleBefore = new PlayerPhysics();
    /**
     * Farther off than this many movement thresholds no change of keys between idle ticks explains a tick: each moves
     * less than one, and so does the motion it leaves.
     */
    private static final double IDLE_GAP = 5.0D;
    /**
     * As far apart as two sine tables leave idle ticks: they turn a push by up to a 4,096th of a circle, and the ticks
     * move the client less than twice the largest threshold.
     */
    private static final double IDLE_TRIG_GAP = 1.0E-4D;
    /** This tick, an idle tick may have run before it ({@link #ghostPossible}, or a run {@link #ghostSearch} tried). */
    boolean ghostSeen;

    IdleTicks(DigView dig, Choice chosen, ClientState client, InputSearch search) {
        this.dig = dig;
        this.chosen = chosen;
        this.client = client;
        this.search = search;
    }

    /**
     * {@link #ghostSearch} from {@link ClientState#state} and the {@code starts} others: which keys, in the order they
     * are likely.
     */
    boolean idleSearch(BlockStates w, ClientTick t, int starts, int keysBefore, boolean flyFirst,
            boolean groundSetback, boolean mayFly) {
        boolean used = false;
        for (int si = 0; si <= starts && search.bestScore > Margins.LANDED; si++) {
            used |= ghostSearch(si == 0 ? client.state : client.altStarts[si - 1], w, t, flyFirst, client.preferTrig,
                    groundSetback, mayFly, -1);
        }
        for (int trig = 0; trig < 3 && search.bestScore > search.looseSlack && search.bestScore < IDLE_TRIG_GAP;
                trig++) {
            // As near as the sine tables differ: the idle ticks with the other ones, as in the tick itself.
            for (int si = 0; si <= starts && trig != client.preferTrig && search.bestScore > Margins.LANDED; si++) {
                used |= ghostSearch(si == 0 ? client.state : client.altStarts[si - 1], w, t, flyFirst, trig,
                        groundSetback, mayFly, -1);
            }
        }
        if (t.ghosts > 1) {
            // The keys changed between the idle ticks: none or the last tick's before the ones held to the end.
            for (int si = 0; si <= starts && search.bestScore > search.looseSlack
                    && search.bestScore < IDLE_GAP * client.omit; si++) {
                PlayerPhysics from = si == 0 ? client.state : client.altStarts[si - 1];
                used |= ghostSearch(from, w, t, flyFirst, client.preferTrig, groundSetback, mayFly, 0);
                if (keysBefore != 0 && search.bestScore > Margins.LANDED) {
                    used |= ghostSearch(from, w, t, flyFirst, client.preferTrig, groundSetback, mayFly, keysBefore);
                }
            }
            // Or a key pressed in the first of them only (walked back, tapped forward and let go).
            for (int first = 1; first < 9 && search.bestScore > search.looseSlack
                    && search.bestScore < IDLE_GAP * client.omit; first++) {
                for (int si = 0; si <= starts && first != keysBefore && search.bestScore > Margins.LANDED; si++) {
                    used |= ghostSearch(si == 0 ? client.state : client.altStarts[si - 1], w, t, flyFirst,
                            client.preferTrig, groundSetback,
                            mayFly, first);
                }
            }
            // The same with a sprint or a sneak that began and ended between the packets.
            int tapped = (t.ghostSprintEither ? 1 : 0) | (t.ghostSneakEither ? 2 : 0);
            for (int tap = 1; tap <= tapped; tap++) {
                for (int first = 1; first < 9 && search.bestScore > search.looseSlack
                        && search.bestScore < IDLE_GAP * client.omit; first++) {
                    for (int si = 0; si <= starts && (tap & ~tapped) == 0 && search.bestScore > Margins.LANDED; si++) {
                        used |= ghostSearch(si == 0 ? client.state : client.altStarts[si - 1], w, t, flyFirst,
                                client.preferTrig,
                                groundSetback, mayFly, first, tap);
                    }
                }
            }
        }
        return used;
    }

    /**
     * {@link #ghostSearch} with a velocity taken in an idle tick: a push smaller than the movement threshold (an
     * explosion far away), one that stops a fall, or one up against a ceiling. The idle ticks before it had no key; the
     * ones after it go on without a velocity, or the next push comes with the tick itself.
     */
    boolean idlePush(BlockStates w, ClientTick t, int starts, boolean flyFirst, boolean groundSetback) {
        boolean used = false;
        int most = Math.min(t.ghosts, ClientTick.MAX_GHOSTS);
        for (int si = 0; si <= starts && search.bestScore > Margins.LANDED; si++) {
            idleBefore.copyFrom(si == 0 ? client.state : client.altStarts[si - 1]);
            boolean sprint = client.lastSprinting;
            for (int n = most; n > 0 && search.bestScore > Margins.LANDED; n--) {
                used |= idlePushNow(idleBefore, w, t, flyFirst, groundSetback, n, sprint);
                ghostPrev.copyFrom(idleBefore);
                search.prepareIdle(idleBefore, t, false, client.lastSneaking, client.preferTrig);
                idleBefore.airSprinting = sprint;
                idleBefore.crouched = ghostPrev.sneaking;
                idleBefore.tick(w, 0, 0, false, false);
                idleBefore.endPose(w);
                search.simulations++;
                sprint = false;
                if (!client.idles(idleBefore) || sameState(idleBefore, ghostPrev)) {
                    break;
                }
            }
        }
        return used;
    }

    /** {@link #idlePush} in the first of {@code most} idle ticks from {@code from}. */
    private boolean idlePushNow(PlayerPhysics from, BlockStates w, ClientTick t, boolean flyFirst,
            boolean groundSetback,
                                int most, boolean sprintBefore) {
        int pending = t.velocity;
        boolean used = false;
        int last = t.velAlts + t.idleAlts;
        PlayerPhysics p = idleFirst;
        for (int c = 0; c <= last && search.bestScore > Margins.LANDED; c++) {
            p.copyFrom(from);
            InputSearch.push(p, t, c, 1.0D, 1.0D);
            // Less than 0.003 is no motion (LivingEntity.aiStep).
            double hidden = Math.max(client.omit, 0.003D);
            if (p.motionY > hidden && !p.touchesCeiling(w) || p.motionY < -hidden && !p.onGround) {
                continue;
            }
            if (c <= t.velAlts) {
                t.velocity = 0;
                boolean here = idleRuns(p, w, t, flyFirst, client.preferTrig, groundSetback, most, -1, sprintBefore);
                t.velocity = pending;
                if (here) {
                    used = true;
                    chosen.idleTook = true;
                    chosen.usedCand = c;
                    chosen.tieMask = 1 << (c + 1);
                }
            }
            if (c > 0 && search.bestScore > Margins.LANDED) {
                p.copyFrom(from);
                InputSearch.push(p, t, c, 1.0D, 1.0D);
                int alts = t.velAlts;
                after(t, c);
                used |= idleRuns(p, w, t, flyFirst, client.preferTrig, groundSetback, most, -1, sprintBefore);
                if (search.bestScore <= Margins.LANDED) {
                    // The tick's velocities are the ones left from here on.
                    return true;
                }
                t.velocity = pending;
                restore(t, alts);
            }
        }
        return used;
    }

    private final double[] pushes = new double[3 * (ClientTick.MAX_VELOCITY_ALTS + 1)];

    /** Leaves {@code t} the velocities that came after its choice {@code c}: the longer prefixes, without its own. */
    private void after(ClientTick t, int c) {
        t.velocity = 2;
        double x = t.altX[c - 1];
        double y = t.altY[c - 1];
        double z = t.altZ[c - 1];
        int left = Math.min(c - 1, t.velAlts);
        for (int d = 0; d <= left; d++) {
            pushes[3 * d] = d == 0 ? t.velX : t.altX[d - 1];
            pushes[3 * d + 1] = d == 0 ? t.velY : t.altY[d - 1];
            pushes[3 * d + 2] = d == 0 ? t.velZ : t.altZ[d - 1];
            if (t.altAdds[c - 1] && (d == 0 ? t.velocityAdds : t.altAdds[d - 1])) {
                velocity(t, d, pushes[3 * d] - x, pushes[3 * d + 1] - y, pushes[3 * d + 2] - z);
            }
        }
        t.velAlts = left;
    }

    private void restore(ClientTick t, int alts) {
        for (int d = 0; d <= t.velAlts; d++) {
            velocity(t, d, pushes[3 * d], pushes[3 * d + 1], pushes[3 * d + 2]);
        }
        t.velAlts = alts;
    }

    private static void velocity(ClientTick t, int d, double x, double y, double z) {
        if (d == 0) {
            t.velX = x;
            t.velY = y;
            t.velZ = z;
        } else {
            t.altX[d - 1] = x;
            t.altY[d - 1] = y;
            t.altZ[d - 1] = z;
        }
    }

    /**
     * Idle ticks before a tick ({@link ClientTick#ghosts}): from {@link ClientState#state}, runs of one input held for
     * 1 to {@code ghosts} ticks (the last tick's rotation, no jump: no packet means no rotation and the same on-ground;
     * the sneak, sprint and item of the last tick or this one), each tick staying within the movement threshold of the
     * last sent position with the last sent on-ground. From the end of every such run the tick's inputs are searched as
     * from {@link ClientState#state}; true if one of them is closer than everything before ({@link InputSearch#idleRun}
     * its start). A run stops at a fixed point (longer runs end there too). A velocity comes with the tick itself here:
     * a knockback moves the client farther than the threshold in the tick it takes it, which then sends a position (the
     * few that do not: {@link #idlePush}). A hit may have come with the first idle tick: S-tapping a sprint hit moves
     * about 0.02 (found by the live test's bots). With {@code first} (keys, not -1) the runs start after each number of
     * idle ticks with those keys.
     */
    private boolean ghostSearch(PlayerPhysics from, BlockStates w, ClientTick t, boolean flyFirst, int trig,
                                boolean groundSetback, boolean mayFly, int first) {
        return ghostSearch(from, w, t, flyFirst, trig, groundSetback, mayFly, first, 0);
    }

    /** With the other sprint (1), sneak (2) or both (3) than the last tick's in those first ticks. */
    private boolean ghostSearch(PlayerPhysics from, BlockStates w, ClientTick t, boolean flyFirst, int trig,
                                boolean groundSetback, boolean mayFly, int first, int tap) {
        if (mayFly) {
            return false;
        }
        int most = Math.min(t.ghosts, ClientTick.MAX_GHOSTS);
        if (first < 0) {
            return idleRuns(from, w, t, flyFirst, trig, groundSetback, most, -1, client.lastSprinting);
        }
        boolean improved = false;
        idleFirst.copyFrom(from);
        for (int n = 1; n < most && search.bestScore > Margins.LANDED; n++) {
            ghostPrev.copyFrom(idleFirst);
            boolean sprint = client.lastSprinting != ((tap & 1) != 0) && InputSearch.FORWARD[first] == 1;
            search.prepareIdle(idleFirst, t, sprint, client.lastSneaking != ((tap & 2) != 0), trig);
            idleFirst.airSprinting = n == 1 ? client.lastSprinting : sprint;
            idleFirst.crouched = ghostPrev.sneaking;
            idleFirst.tick(w, InputSearch.FORWARD[first], InputSearch.STRAFE[first], false, t.itemUse == 1);
            idleFirst.endPose(w);
            search.simulations++;
            if (!client.idles(idleFirst) || sameState(idleFirst, ghostPrev)) {
                break;
            }
            improved |= idleRuns(idleFirst, w, t, flyFirst, trig, groundSetback, most - n, tap == 0 ? first : -1,
                    sprint);
        }
        return improved;
    }

    /**
     * {@link InputSearch#search} from the same start after an idle tick that ran with this tick's sprint or sneak key,
     * or passed through the other one ({@link ClientTick#ghosts}): air speed and pose come from the tick before.
     */
    boolean afterHiddenTick(BlockStates w, ClientTick t, boolean flyEither, int striderFrom, int striderTo,
                                    boolean otherGround, boolean stateGround, boolean mayJump) {
        boolean sprinted = search.start.airSprinting;
        boolean crouched = search.start.crouched;
        int other = (sprinted != t.sprinting || t.ghostSprintEither ? 1 : 0)
                | (crouched != t.sneaking || t.ghostSneakEither ? 2 : 0);
        boolean landed = false;
        for (int o = 1; o <= other && !landed; o++) {
            if ((o & ~other) != 0) {
                continue;
            }
            landed = search.searchAfter(sprinted ^ (o & 1) != 0, crouched ^ (o & 2) != 0, w, t, striderFrom, striderTo,
                    otherGround, stateGround, mayJump, flyEither);
        }
        return landed;
    }

    private static boolean sameState(PlayerPhysics a, PlayerPhysics b) {
        return a.x == b.x && a.y == b.y && a.z == b.z && a.motionX == b.motionX && a.motionY == b.motionY
                && a.motionZ == b.motionZ && a.onGround == b.onGround;
    }

    /**
     * The runs of {@link #ghostSearch} from {@code from}, at most {@code most} idle ticks; {@code before}: the keys
     * that led there (-1 none), of which the same ones on are a run tried already, and {@code sprintBefore} their
     * sprint.
     */
    private boolean idleRuns(PlayerPhysics from, BlockStates w, ClientTick t, boolean flyFirst, int trig,
                             boolean groundSetback, int most, int before, boolean sprintBefore) {
        boolean improved = false;
        boolean itemEither = t.itemUse == 2;
        boolean wet = from.inWater || from.inLava || Surroundings.nearLiquid(w, from);
        boolean climbs = Surroundings.climbJump(w, from, t);
        // A swimmer on the bottom (or with the shift key) keeps its sprint without the forward key.
        boolean swims = (from.body & PlayerPhysics.SWIMS) != 0;
        for (int sn = 0; sn <= (client.lastSneaking != t.sneaking || t.ghostSneakEither ? 1 : 0); sn++) {
            boolean sneak = sn == 0 ? client.lastSneaking : !client.lastSneaking;
            for (int sp = 0; sp <= (client.lastSprinting != t.sprinting || t.ghostSprintEither ? 1 : 0); sp++) {
                boolean sprint = sp == 0 ? client.lastSprinting : !client.lastSprinting;
                for (int u = 0; u <= (itemEither ? 1 : 0); u++) {
                    boolean item = itemEither ? u == 1 : t.itemUse == 1;
                    // A hit since the last packet may have cut the motion in the idle tick already; it ended the
                    // sprint. In a liquid the jump key may be held too: it lifts by less than the threshold. 1.14+: by
                    // a ladder it climbs after the move, which only the next tick shows.
                    int inputs = wet || climbs ? 18 : 9;
                    int runs = sprint ? inputs : inputs * (1 + Math.min(t.attacks, InputSearch.MAX_SLOWDOWNS));
                    for (int run = 0; run < runs; run++) {
                        int in = run % inputs;
                        int keys = in % 9;
                        boolean jump = in >= 9;
                        if (sprint && InputSearch.FORWARD[keys] != 1 && !swims) {
                            // A sprint without the forward key stops before the move; the stop shows in this tick.
                            continue;
                        }
                        if (u == 1 && InputSearch.FORWARD[keys] == 0 && InputSearch.STRAFE[keys] == 0) {
                            // An item in use only scales the keys: without keys the run is the one without the item.
                            continue;
                        }
                        if (run == before && sn == 0 && sp == 0 && u == 0) {
                            continue;
                        }
                        search.idleNow.copyFrom(from);
                        for (int k = run / inputs; k > 0; k--) {
                            search.idleNow.motionX *= KnockbackShare.HIT_SLOWDOWN;
                            search.idleNow.motionZ *= KnockbackShare.HIT_SLOWDOWN;
                        }
                        search.prepareIdle(search.idleNow, t, sprint, sneak, trig);
                        // The run with a block of its own dig the other way too, until one ends elsewhere.
                        boolean either = dig.touched > 0 && before < 0;
                        boolean apart = false;
                        for (int n = 1; n <= (run < inputs ? most : Math.min(most, MAX_HIT_GHOSTS)); n++) {
                            if (search.spent()) {
                                return improved;
                            }
                            ghostPrev.copyFrom(search.idleNow);
                            // The key of the tick before the run counts in its first tick: that one is not slowed yet.
                            search.idleNow.crouched = n == 1 ? from.sneaking : sneak;
                            search.idleNow.airSprinting = n == 1 ? sprintBefore : sprint;
                            search.idleNow.dry = !wet;
                            if (jump && !wet) {
                                // A jump off the ground sends a position: only a key held on since the last one does
                                // not.
                                search.idleNow.jumpTicks = 2;
                            }
                            if (either && !apart) {
                                ghostOther.copyFrom(search.idleNow);
                                dig.air = !dig.air;
                                ghostOther.tick(w, InputSearch.FORWARD[keys], InputSearch.STRAFE[keys], jump, item);
                                dig.air = !dig.air;
                                search.simulations++;
                            }
                            search.idleNow.tick(w, InputSearch.FORWARD[keys], InputSearch.STRAFE[keys], jump, item);
                            apart |= either && !apart && !sameState(search.idleNow, ghostOther);
                            search.idleNow.endPose(w);
                            search.simulations++;
                            if (search.idleNow.uncertain) {
                                if (search.reachSent(search.idleNow, PlayerPhysics.ALL_FACES) <= client.omit) {
                                    // An idle tick that may have been: what it left is not known.
                                    search.uncertainScore = 0.0D;
                                }
                                break;
                            }
                            if (!client.idles(search.idleNow)) {
                                break;
                            }
                            ghostSeen = true;
                            double closest = search.bestScore;
                            search.curStart = InputSearch.GHOST_START;
                            search.idleNowSprint = sprint;
                            search.prepareStart(search.idleNow, t, flyFirst);
                            boolean liquid = search.start.inWater || search.start.inLava || wet;
                            search.start.dry = !wet;
                            boolean mayJump = search.start.onGround || liquid || groundSetback
                                    || Surroundings.climbJump(w, search.start, t);
                            search.jumpHeld = search.heldClimbs(w);
                            int striderLow = wet ? Math.max(0, t.depthStrider) : 0;
                            int striderHigh = wet ? t.depthStrider < 0 ? 3 : t.depthStrider : 0;
                            searchIdle(w, t, striderLow, striderHigh, groundSetback, search.start.onGround, mayJump);
                            if (apart && search.bestScore > Margins.LANDED) {
                                // The block it dug came back after the idle ticks, or it dug it only then.
                                dig.air = !dig.air;
                                searchIdle(w, t, striderLow, striderHigh, groundSetback, search.start.onGround,
                                        mayJump);
                                dig.air = !dig.air;
                            }
                            if (search.bestScore < closest) {
                                search.idleRun.copyFrom(search.idleNow);
                                search.idleRunSprint = sprint;
                                improved = true;
                                if (search.bestScore <= Margins.LANDED) {
                                    return true;
                                }
                            }
                            if (sameState(search.idleNow, ghostPrev)) {
                                break;
                            }
                        }
                    }
                }
            }
        }
        return improved;
    }

    /**
     * {@link InputSearch#search} from the end of an idle run: with the likeliest sine table, and with the others only
     * if that one ends as near as the tables differ (most runs end nowhere near, and a miss would pay for each table).
     */
    private void searchIdle(BlockStates w, ClientTick t, int striderFrom, int striderTo, boolean otherGround,
                            boolean stateGround, boolean mayJump) {
        int last = search.trigTo;
        double free = search.maxFreeH;
        search.trigTo = 0;
        search.searchScore = Double.MAX_VALUE;
        boolean landed = search.search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
        search.trigTo = last;
        if (landed) {
            return;
        }
        if (search.searchScore < Margins.TRIG_GAP) {
            search.trigFrom = 1;
            search.search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
            search.trigFrom = 0;
        } else if (search.maxFreeH > free) {
            search.maxFreeH += Margins.TRIG_GAP;
        }
    }

    /**
     * True if one idle tick from {@link ClientState#state} (any keys, the sneak, sprint and item of the last tick or
     * this one, no jump) stays within the movement threshold of the last sent position with the last sent on-ground:
     * the client may have run it without a packet. One tick per input, no search.
     */
    boolean ghostPossible(PlayerPhysics from, BlockStates w, ClientTick t, boolean mayFly) {
        if (mayFly) {
            return false;
        }
        boolean itemEither = t.itemUse == 2;
        boolean wet = from.inWater || from.inLava || Surroundings.nearLiquid(w, from);
        // A swimmer on the bottom (or with the shift key) keeps its sprint without the forward key.
        boolean swims = (from.body & PlayerPhysics.SWIMS) != 0;
        for (int sn = 0; sn <= (client.lastSneaking != t.sneaking || t.ghostSneakEither ? 1 : 0); sn++) {
            boolean sneak = sn == 0 ? client.lastSneaking : !client.lastSneaking;
            for (int sp = 0; sp <= (client.lastSprinting != t.sprinting || t.ghostSprintEither ? 1 : 0); sp++) {
                boolean sprint = sp == 0 ? client.lastSprinting : !client.lastSprinting;
                for (int u = 0; u <= (itemEither ? 1 : 0); u++) {
                    boolean item = itemEither ? u == 1 : t.itemUse == 1;
                    // A hit since the last packet may have cut the motion in the idle tick already; it ended the
                    // sprint. In a liquid the jump key may be held too: it lifts by less than the threshold.
                    int inputs = wet ? 18 : 9;
                    int runs = sprint ? inputs : inputs * (1 + Math.min(t.attacks, InputSearch.MAX_SLOWDOWNS));
                    for (int run = 0; run < runs; run++) {
                        int in = run % inputs;
                        int keys = in % 9;
                        boolean jump = in >= 9;
                        if (sprint && InputSearch.FORWARD[keys] != 1 && !swims || u == 1
                                && InputSearch.FORWARD[keys] == 0 && InputSearch.STRAFE[keys] == 0) {
                            continue;
                        }
                        if (search.spent()) {
                            return true;
                        }
                        search.idleNow.copyFrom(from);
                        for (int k = run / inputs; k > 0; k--) {
                            search.idleNow.motionX *= KnockbackShare.HIT_SLOWDOWN;
                            search.idleNow.motionZ *= KnockbackShare.HIT_SLOWDOWN;
                        }
                        search.prepareIdle(search.idleNow, t, sprint, sneak, client.preferTrig);
                        search.idleNow.crouched = from.sneaking;
                        search.idleNow.dry = !wet;
                        search.idleNow.tick(w, InputSearch.FORWARD[keys], InputSearch.STRAFE[keys], jump, item);
                        search.idleNow.endPose(w);
                        search.simulations++;
                        if (search.idleNow.uncertain || client.idles(search.idleNow)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }
}
