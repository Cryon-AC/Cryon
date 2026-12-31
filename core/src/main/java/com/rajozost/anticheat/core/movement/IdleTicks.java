package com.rajozost.anticheat.core.movement;

/** Ticks the client may have run without a packet: from which state they left it the tick starts. */
final class IdleTicks {

    private final DigView dig;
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
    /** {@link #ghostSearch}: the jump key is down in the first idle ticks. */
    private static final int FIRST_JUMPS = 4;
    /** This tick, an idle tick may have run before it ({@link #ghostPossible}, or a run {@link #ghostSearch} tried). */
    boolean ghostSeen;
    /** The server's word on the glide came after the idle ticks ({@link ClientState#glideTurns}). */
    private boolean turned;
    /** Null until it is needed. */
    private IdleWords words;
    /** Null until it is needed. */
    private PlayerPhysics beforeWord;
    /** What the end of the idle run being searched from leaves open. */
    private final StartOptions open = new StartOptions();

    IdleTicks(DigView dig, ClientState client, InputSearch search) {
        this.dig = dig;
        this.client = client;
        this.search = search;
    }

    /**
     * {@link #ghostSearch} from {@link ClientState#state} and the {@code starts} others: which keys, in the order they
     * are likely.
     */
    boolean idleSearch(BlockStates w, ClientTick t, int starts, int keysBefore) {
        boolean used = held(w, t, starts);
        if (t.word != 0L && search.bestScore > Margins.LANDED) {
            words = words == null ? new IdleWords(client, search, this) : words;
            used |= words.search(w, t, starts);
        }
        used |= changed(w, t, starts, keysBefore);
        if (client.glideTurns && search.bestScore > Margins.LANDED) {
            turned = true;
            used |= held(w, t, starts) | changed(w, t, starts, keysBefore);
            turned = false;
        }
        for (int s = ClientState.LAST_SPEED; s <= ClientState.OTHER_SPEED && search.bestScore > Margins.LANDED; s++) {
            client.idleSpeed = s;
            if (client.otherIdleSpeed(t)) {
                used |= held(w, t, starts) | changed(w, t, starts, keysBefore);
            }
        }
        client.idleSpeed = 0;
        return used;
    }

    /** One of the starts; with {@link #turned} the idle ticks glide as it did not. */
    private PlayerPhysics start(int si) {
        if (!turned) {
            return client.start(si);
        }
        if (beforeWord == null) {
            beforeWord = new PlayerPhysics();
        }
        beforeWord.copyFrom(client.start(si));
        beforeWord.body ^= Body.GLIDES;
        return beforeWord;
    }

    /** With the same keys in all of the idle ticks. */
    private boolean held(BlockStates w, ClientTick t, int starts) {
        boolean used = false;
        for (int si = 0; si <= starts && search.bestScore > Margins.LANDED; si++) {
            used |= ghostSearch(start(si), w, t, client.preferTrig, -1);
        }
        for (int trig = 0; trig < 3 && search.bestScore > search.looseSlack && search.bestScore < IDLE_TRIG_GAP;
                trig++) {
            // As near as the sine tables differ: the idle ticks with the other ones, as in the tick itself.
            for (int si = 0; si <= starts && trig != client.preferTrig && search.bestScore > Margins.LANDED; si++) {
                used |= ghostSearch(start(si), w, t, trig, -1);
            }
        }
        return used;
    }

    private boolean changed(BlockStates w, ClientTick t, int starts, int keysBefore) {
        boolean used = false;
        if (t.ghosts > 1) {
            // The keys changed between the idle ticks: none or the last tick's before the ones held to the end.
            for (int si = 0; si <= starts && search.bestScore > search.looseSlack
                    && search.bestScore < IDLE_GAP * client.omit; si++) {
                PlayerPhysics from = start(si);
                used |= ghostSearch(from, w, t, client.preferTrig, 0);
                if (keysBefore != 0 && search.bestScore > Margins.LANDED) {
                    used |= ghostSearch(from, w, t, client.preferTrig, keysBefore);
                }
                if (client.lastSneaking != t.sneaking && search.bestScore > Margins.LANDED) {
                    // It crouched where it stood and then set off: 1.14+ slows only the ticks after the key's first.
                    used |= ghostSearch(from, w, t, client.preferTrig, 0, 2);
                }
            }
            // Or a key pressed in the first of them only (walked back, tapped forward and let go).
            for (int first = 1; first < 9 && search.bestScore > search.looseSlack
                    && search.bestScore < IDLE_GAP * client.omit; first++) {
                for (int si = 0; si <= starts && first != keysBefore && search.bestScore > Margins.LANDED; si++) {
                    used |= ghostSearch(start(si), w, t, client.preferTrig, first);
                }
            }
            // Or it let go of the jump key in a liquid, which lifts it by less than the threshold too.
            boolean wet = client.state.inWater || client.state.inLava;
            for (int first = 0; wet && first < 9 && search.bestScore > search.looseSlack
                    && search.bestScore < IDLE_GAP * client.omit; first++) {
                for (int si = 0; si <= starts && search.bestScore > Margins.LANDED; si++) {
                    used |= ghostSearch(start(si), w, t, client.preferTrig, first, FIRST_JUMPS);
                }
            }
            // The same with a sprint or a sneak that began and ended between the packets.
            int tapped = (t.ghostSprintEither ? 1 : 0) | (t.ghostSneakEither ? 2 : 0);
            for (int tap = 1; tap <= tapped; tap++) {
                for (int first = 1; first < 9 && search.bestScore > search.looseSlack
                        && search.bestScore < IDLE_GAP * client.omit; first++) {
                    for (int si = 0; si <= starts && (tap & ~tapped) == 0 && search.bestScore > Margins.LANDED; si++) {
                        used |= ghostSearch(start(si), w, t, client.preferTrig, first, tap);
                    }
                }
            }
        }
        return used;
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
    private boolean ghostSearch(PlayerPhysics from, BlockStates w, ClientTick t, int trig, int first) {
        return ghostSearch(from, w, t, trig, first, 0);
    }

    /** With the other sprint (1), sneak (2) or both (3) than the last tick's in those first ticks, or a jump (4). */
    private boolean ghostSearch(PlayerPhysics from, BlockStates w, ClientTick t, int trig, int first, int tap) {
        if (first < 0) {
            return idleRuns(from, w, t, trig, Math.min(t.ghosts, ClientTick.MAX_GHOSTS), -1, client.lastSprinting);
        }
        boolean improved = firstRuns(from, w, t, trig, first, tap, t.itemUse == 1);
        if (t.itemUse == 2 && first != 0 && search.bestScore > Margins.LANDED) {
            improved |= firstRuns(from, w, t, trig, first, tap, true);
        }
        return improved;
    }

    private boolean firstRuns(PlayerPhysics from, BlockStates w, ClientTick t, int trig, int first, int tap,
            boolean item) {
        int most = Math.min(t.ghosts, ClientTick.MAX_GHOSTS);
        boolean improved = false;
        idleFirst.copyFrom(from);
        for (int n = 1; n < most && search.bestScore > Margins.LANDED; n++) {
            ghostPrev.copyFrom(idleFirst);
            boolean sprint = client.lastSprinting != ((tap & 1) != 0) && InputRun.FORWARD[first] == 1;
            search.prepareIdle(idleFirst, t, sprint, client.lastSneaking != ((tap & 2) != 0), trig);
            idleFirst.airSprinting = sprint;
            if (n == 1) {
                WordStarts.first(idleFirst, from, client.lastSprinting);
            }
            idleFirst.crouched = ghostPrev.sneaking;
            idleFirst.tick(w, InputRun.FORWARD[first], InputRun.STRAFE[first], tap == FIRST_JUMPS, item);
            idleFirst.poses.endPose(w);
            search.runs.simulations++;
            // At rest with another shift key than before, the next tick starts with another pose.
            if (!client.idles(idleFirst)
                    || sameState(idleFirst, ghostPrev) && idleFirst.sneaking == ghostPrev.sneaking) {
                break;
            }
            improved |= idleRuns(idleFirst, w, t, trig, most - n, tap != 0 || item && t.itemUse == 2 ? -1 : first,
                    sprint);
        }
        return improved;
    }

    /**
     * {@link InputSearch#search} from the same start after an idle tick that ran with this tick's sprint or sneak key,
     * or passed through the other one ({@link ClientTick#ghosts}): air speed and pose come from the tick before.
     */
    boolean afterHiddenTick(BlockStates w, ClientTick t, StartOptions options) {
        boolean sprinted = search.start.airSprinting;
        boolean crouched = search.start.crouched;
        int other = (sprinted != t.sprinting || t.ghostSprintEither ? 1 : 0)
                | (crouched != t.sneaking || t.ghostSneakEither ? 2 : 0);
        boolean landed = false;
        for (int o = 1; o <= other && !landed; o++) {
            if ((o & ~other) != 0) {
                continue;
            }
            landed = search.searchAfter(sprinted ^ (o & 1) != 0, crouched ^ (o & 2) != 0, w, t, options);
        }
        return landed;
    }

    static boolean sameState(PlayerPhysics a, PlayerPhysics b) {
        return a.x == b.x && a.y == b.y && a.z == b.z && a.motionX == b.motionX && a.motionY == b.motionY
                && a.motionZ == b.motionZ && a.onGround == b.onGround;
    }

    /**
     * The runs of {@link #ghostSearch} from {@code from}, at most {@code most} idle ticks; {@code before}: the keys
     * that led there (-1 none), of which the same ones on are a run tried already, and {@code sprintBefore} their
     * sprint.
     */
    boolean idleRuns(PlayerPhysics from, BlockStates w, ClientTick t, int trig, int most, int before,
            boolean sprintBefore) {
        boolean improved = false;
        boolean itemEither = t.itemUse == 2;
        boolean wet = from.inWater || from.inLava || Surroundings.nearLiquid(w, from);
        // The key may have opened the wings in the first of them too.
        boolean lifts = wet || t.startsGlide || Surroundings.climbJump(w, from, t);
        // A swimmer on the bottom (or with the shift key) keeps its sprint without the forward key.
        boolean swims = (from.body & Body.SWIMS) != 0;
        for (int sn = 0; sn <= (client.lastSneaking != t.sneaking || t.ghostSneakEither ? 1 : 0); sn++) {
            boolean sneak = sn == 0 ? client.lastSneaking : !client.lastSneaking;
            for (int sp = 0; sp <= (client.lastSprinting != t.sprinting || t.ghostSprintEither ? 1 : 0); sp++) {
                boolean sprint = sp == 0 ? client.lastSprinting : !client.lastSprinting;
                for (int u = 0; u <= (itemEither ? 1 : 0); u++) {
                    boolean item = itemEither ? u == 1 : t.itemUse == 1;
                    // A hit since the last packet may have cut the motion in the idle tick already; it ended the
                    // sprint. In a liquid the jump key may be held too: it lifts by less than the threshold. 1.14+: by
                    // a ladder it climbs after the move, which only the next tick shows.
                    int inputs = lifts ? 18 : 9;
                    int runs = sprint ? inputs : inputs * (1 + InputRun.slowdowns(t));
                    for (int run = 0; run < runs; run++) {
                        int in = run % inputs;
                        int keys = in % 9;
                        boolean jump = in >= 9;
                        if (sprint && InputRun.FORWARD[keys] != 1 && !swims) {
                            // A sprint without the forward key stops before the move; the stop shows in this tick.
                            continue;
                        }
                        if (u == 1 && InputRun.FORWARD[keys] == 0 && InputRun.STRAFE[keys] == 0) {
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
                            if (search.runs.spent()) {
                                return improved;
                            }
                            ghostPrev.copyFrom(search.idleNow);
                            // The key of the tick before the run counts in its first tick: that one is not slowed yet.
                            search.idleNow.crouched = n == 1 ? from.sneaking : sneak;
                            search.idleNow.airSprinting = sprint;
                            search.idleNow.turnedSprint = false;
                            if (n == 1) {
                                WordStarts.first(search.idleNow, from, sprintBefore);
                            }
                            search.idleNow.struck = n == 1 && run >= inputs;
                            search.idleNow.dry = !wet;
                            if (jump && !wet) {
                                // A jump off the ground sends a position: only a key held on since the last one does
                                // not.
                                search.idleNow.jumpTicks = 2;
                                search.idleNow.startsGlide = n == 1 && t.startsGlide;
                            }
                            if (either && !apart) {
                                ghostOther.copyFrom(search.idleNow);
                                dig.air = !dig.air;
                                ghostOther.tick(w, InputRun.FORWARD[keys], InputRun.STRAFE[keys], jump, item);
                                dig.air = !dig.air;
                                search.runs.simulations++;
                            }
                            search.idleNow.tick(w, InputRun.FORWARD[keys], InputRun.STRAFE[keys], jump, item);
                            apart |= either && !apart && !sameState(search.idleNow, ghostOther);
                            search.idleNow.poses.endPose(w);
                            search.runs.simulations++;
                            if (search.idleNow.uncertain) {
                                if (search.reach.leastFromSent(search.idleNow, WallProbe.ALL_FACES) <= client.omit) {
                                    // An idle tick that may have been: what it left is not known.
                                    search.uncertainScore = 0.0D;
                                }
                                break;
                            }
                            if (!client.idles(search.idleNow)) {
                                break;
                            }
                            ghostSeen = true;
                            search.curStart = InputSearch.GHOST_START;
                            search.idleNowSprint = sprint;
                            improved |= searchEnds(w, t, wet, apart);
                            if (improved && search.bestScore <= Margins.LANDED) {
                                return true;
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

    /** The end of an idle run, where the server's word may have turned the glide back ({@link #turned}). */
    private boolean searchEnds(BlockStates w, ClientTick t, boolean wet, boolean apart) {
        int body = search.idleNow.body;
        search.idleNow.body = turned ? body ^ Body.GLIDES : body;
        boolean closer = searchEnd(w, t, wet, apart);
        search.idleNow.body = body;
        return closer;
    }

    /** The tick's inputs from {@link InputSearch#idleNow}: whether one of them is closer than everything before. */
    boolean searchEnd(BlockStates w, ClientTick t, boolean wet, boolean apart) {
        search.chose = false;
        search.prepareStart(search.idleNow, t);
        open.fill(search.start, client, w, t, wet, false);
        searchIdle(w, t);
        if (apart && search.bestScore > Margins.LANDED) {
            // The block it dug came back after the idle ticks, or it dug it only then.
            dig.air = !dig.air;
            searchIdle(w, t);
            dig.air = !dig.air;
        }
        if (search.chose) {
            search.idleRun.copyFrom(search.idleNow);
            search.idleRunSprint = search.idleNowSprint;
        }
        return search.chose;
    }

    /**
     * {@link InputSearch#search} from the end of an idle run: with the likeliest sine table, and with the others only
     * if that one ends as near as the tables differ (most runs end nowhere near, and a miss would pay for each table).
     */
    private void searchIdle(BlockStates w, ClientTick t) {
        int last = search.trigTo;
        double free = search.maxFreeH;
        search.trigTo = 0;
        search.searchScore = Double.MAX_VALUE;
        boolean landed = search.search(w, t, open);
        search.trigTo = last;
        if (landed) {
            return;
        }
        if (search.searchScore < Margins.TRIG_GAP) {
            search.trigFrom = 1;
            search.search(w, t, open);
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
    boolean ghostPossible(PlayerPhysics from, BlockStates w, ClientTick t) {
        boolean itemEither = t.itemUse == 2;
        boolean wet = from.inWater || from.inLava || Surroundings.nearLiquid(w, from);
        // A swimmer on the bottom (or with the shift key) keeps its sprint without the forward key.
        boolean swims = (from.body & Body.SWIMS) != 0;
        for (int sn = 0; sn <= (client.lastSneaking != t.sneaking || t.ghostSneakEither ? 1 : 0); sn++) {
            boolean sneak = sn == 0 ? client.lastSneaking : !client.lastSneaking;
            for (int sp = 0; sp <= (client.lastSprinting != t.sprinting || t.ghostSprintEither ? 1 : 0); sp++) {
                boolean sprint = sp == 0 ? client.lastSprinting : !client.lastSprinting;
                for (int u = 0; u <= (itemEither ? 1 : 0); u++) {
                    boolean item = itemEither ? u == 1 : t.itemUse == 1;
                    // A hit since the last packet may have cut the motion in the idle tick already; it ended the
                    // sprint. In a liquid the jump key may be held too: it lifts by less than the threshold.
                    int inputs = wet ? 18 : 9;
                    int runs = sprint ? inputs : inputs * (1 + InputRun.slowdowns(t));
                    for (int run = 0; run < runs; run++) {
                        int in = run % inputs;
                        int keys = in % 9;
                        boolean jump = in >= 9;
                        if (sprint && InputRun.FORWARD[keys] != 1 && !swims || u == 1
                                && InputRun.FORWARD[keys] == 0 && InputRun.STRAFE[keys] == 0) {
                            continue;
                        }
                        if (search.runs.spent()) {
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
                        search.idleNow.tick(w, InputRun.FORWARD[keys], InputRun.STRAFE[keys], jump, item);
                        search.idleNow.poses.endPose(w);
                        search.runs.simulations++;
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
