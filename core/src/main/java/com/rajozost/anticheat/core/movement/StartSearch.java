package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.self.SelfWord;

/**
 * Searches a tick from everything it may start from: every state the last tick may have left, beside a moving piston in
 * each of its places, after idle ticks the client may have skipped, and what else about a start is not certain, tried
 * while nothing lands.
 */
final class StartSearch {

    private final DigView dig;
    private final PistonHypotheses pistons;
    private final Choice chosen;
    private final ClientState client;
    private final InputSearch search;
    private final EitherBlocks blocks;
    private final WebHold webs;
    private final IdleTicks idle;
    /** Null until a push may have come in a tick that the client says nothing of. */
    private IdlePushes pushes;
    private final TickStart from;

    /** Another start's inputs may end farther from its own by the motion under 0.005 a tick begins with zeroing. */
    private static final double OTHER_REACH = 0.01D;
    /** {@link #turn}: the key of the last tick, the one of this tick, and a pose that is the server's word. */
    private static final int LAST = 1;
    private static final int NOW = 2;
    private static final int KEEPS_POSE = 4;
    /** An input landed, from any start so far. */
    private boolean landed;
    /** {@link #turn}: what each start had. */
    private final int[] bodies = new int[KnockbackStates.MAX];
    /** Chests and anvils of two kinds touched and no variant landed: not every mix was tried. */
    private boolean mixedShared;

    StartSearch(DigView dig, PistonHypotheses pistons, Choice chosen, ClientState client, InputSearch search,
            EitherBlocks blocks, WebHold webs, IdleTicks idle, TickStart from) {
        this.dig = dig;
        this.pistons = pistons;
        this.chosen = chosen;
        this.client = client;
        this.search = search;
        this.blocks = blocks;
        this.webs = webs;
        this.idle = idle;
        this.from = from;
    }

    /**
     * Searches the tick. The closest input is then in {@link Choice}, with its start in {@link InputSearch#start} and
     * what that leaves open in {@link TickStart#options}. False if no input was played to its end.
     */
    boolean run(BlockStates world, BlockStates w, ClientTick t) {
        begin(world, t);
        search.begin(t, from);
        search.leftOut.begin(t, from, blocks.learning());
        if (t.sneakEither) {
            search.leftOut.fail();
        }
        dig.touched = 0;
        dig.groups = 0;
        dig.shared = 0;
        int shared = dig.pack();
        chosen.air = false;
        chosen.effects = 0;
        chosen.shared = shared;
        chosen.startIndex = 0;
        chosen.variant = -1;
        chosen.tieMask = 0;
        landed = false;
        mixedShared = false;
        starts(w, t, shared);
        if (t.sneakEither) {
            boolean all = tellsLater(w, t);
            int ways = SelfWord.poses(t.word) ? LAST | NOW | KEEPS_POSE : LAST | NOW;
            for (int other = LAST; other <= ways && (all || search.bestScore > search.looseSlack); other++) {
                if ((other & (LAST | KEEPS_POSE)) != KEEPS_POSE) {
                    turn(w, t, other, false);
                    starts(w, t, shared);
                    turn(w, t, other, true);
                }
            }
        }
        idleTicks(w, t);
        search.ties.edged &= t.sneakEither;
        if (t.sneakEither && search.runs.found) {
            t.sneaking = chosen.startSneaking;
        }
        returnToChosen(w, t);
        compareFlight(w, t);
        from.mixedBlocks = dig.touched > 1 || mixedShared;
        if (!search.runs.found) {
            return false;
        }
        // The runs that follow (the input rules, knockback, the chosen tick) use the chosen blocks and effects, and
        // search no variant (their scores are not the variants').
        dig.air = chosen.air;
        search.runs.effCombo = chosen.effects;
        search.curVariant = -1;
        chosen.restoreStart(search.start);
        return true;
    }

    /** Every input from each start, beside a moving piston in each of its places. */
    private void starts(BlockStates w, ClientTick t, int shared) {
        for (int si = 0; si <= from.others; si++) {
            if ((from.fuzzy && search.bestScore <= search.looseSlack || t.noJudge && si > 0 && search.runs.found)
                    && t.putBack(client.start(si))) {
                // Its motion is not known, and it fits a client that was not put back.
                continue;
            }
            for (int vi = 0; vi < Math.max(1, from.pistons); vi++) {
                search.curStart = si;
                search.prepareStart(client.start(si), t);
                if (from.pistons > 0) {
                    search.curVariant = vi;
                    dig.world = pistons.apply(vi, search.start);
                    if (from.pistons > 1 && pistons.aliasOf(vi, search.start) >= 0) {
                        // The same world and the same pushed start as an earlier variant: it ends where that one does.
                        continue;
                    }
                }
                dig.air = false;
                dig.unpack(shared);
                from.options.fill(search.start, client, w, t, blocks.nearLiquid(search.start), from.groundOpen);
                searchStart(w, t);
            }
            if (from.pistons > 1) {
                pistons.resolveAliases();
            }
        }
    }

    /**
     * Whether a client that sneaks and one that does not may end alike and go on apart: held at an edge, with the eyes
     * in the water or over it, or under a low roof (thrown by its trident, or within the slack of what is not known).
     */
    private boolean tellsLater(BlockStates w, ClientTick t) {
        for (int i = 0; i <= from.others; i++) {
            if (client.start(i).inWater) {
                return true;
            }
        }
        if (t.riptide > 0 || t.otherRiptide > 0) {
            return true;
        }
        search.prepareStart(client.start(0), t);
        search.start.sneaking = true;
        return search.reach.edgeMayHold(w, t) || search.bestScore > Margins.LANDED && !search.start.walls.sweepFree(w, t.x,
                Math.max(t.y, search.start.y + search.start.motionY), t.z, 0.0D);
    }

    /**
     * Makes the client one that sneaked in the last tick ({@link #LAST}), in this one ({@link #NOW}) or in both where
     * the server is told that it did not, or the other way round ({@link ClientTick#sneakEither}). {@code back}: undoes
     * that.
     */
    private void turn(BlockStates w, ClientTick t, int other, boolean back) {
        t.sneaking ^= (other & NOW) != 0;
        for (int i = 0; i <= from.others && (other & LAST) != 0; i++) {
            PlayerPhysics p = client.start(i);
            p.sneaking = !p.sneaking;
            if (back) {
                p.body = bodies[i];
                continue;
            }
            bodies[i] = p.body;
            if ((other & KEEPS_POSE) == 0 && (p.body & Body.POSE) <= Body.CROUCHING) {
                // The key gave it that pose. What the server says that it does came after, and has no pose yet.
                int does = p.body & (Body.SWIMS | Body.GLIDES | Body.SPINS);
                p.body ^= does;
                p.poses.endPose(w);
                p.body |= does;
            }
        }
    }

    /** What the last tick left: the starts, and how well they are known. */
    private void begin(BlockStates world, ClientTick t) {
        from.keys = client.lastKeys;
        from.wallMotions = client.otherStart;
        from.liftedY = client.liftedY;
        client.otherStart = 0;
        from.webUnsure = client.webUnsure;
        client.webUnsure = false;
        // Piston moves the client may be playing: each variant is searched as a world of its own (from each start).
        from.pistons = pistons.begin(world, client.state.x, client.state.y, client.state.z);
        if (t.depthStrider < 0 && client.altStartCount > 0 && InputRun.slowdowns(t) > 1) {
            // Each start with each level and each number of slowdowns: more time than a client that sends attacks by
            // the dozen may take. It is followed from one of them, within the slack.
            client.dropStarts();
            client.altLearning = false;
            client.settle = 0;
            client.motionSlack = Math.max(client.motionSlack, Margins.STRIDER_SLACK);
        }
        // After a tick that ended alike with inputs that leave different states, each of them is a start (all exact).
        from.others = client.altStartCount;
        from.eitherBody = client.eitherBody();
        from.eitherSwim = false;
        from.swimShown = false;
        from.pinned = client.altStartCount > 0 && !client.altLearning;
        client.altStartCount = 0;
        client.altLearning = false;
        from.fuzzy = client.settle < Margins.SETTLED && !from.pinned;
        from.groundOpen = from.fuzzy || client.groundUnsure;
        client.groundUnsure = false;
        from.afterIdle = false;
        from.idleTried = false;
        from.idleSeen = false;
        idle.ghostSeen = false;
    }

    /**
     * The hit that ends the spin of a Riptide throw ends a sprint too, after the tick's move. Of one that began in the
     * same tick the client says nothing.
     */
    private void sprintsUntilHit(BlockStates w, ClientTick t) {
        t.sprinting = true;
        search.start.sprinting = true;
        searchFlights(w, t);
        search.start.sprinting = landed;
        t.sprinting = false;
    }

    /** Every input from {@link InputSearch#start}, and from what else it may be while none lands. */
    private void searchStart(BlockStates w, ClientTick t) {
        if (search.leftOut.open() && search.start.box.slips() != 0) {
            search.leftOut.fail();
        }
        for (int f = 0; f < (t.eitherFlight() ? 2 : 1); f++) {
            search.start.flying = search.flyFirst == (f == 0);
            search.trigFrom = 0;
            search.trigTo = search.leftOut.open() ? 2 : 1;
            boolean here = search.search(w, t, from.options);
            landed |= here;
            if (!here && search.bestScore > Margins.EPSILON
                    && (!from.fuzzy || search.bestScore < Margins.TRIG_GAP)) {
                // The least likely sine table only when the two likeliest explain nothing, and only as near as the
                // tables differ.
                search.trigFrom = 2;
                search.trigTo = 2;
                landed |= search.search(w, t, from.options);
                search.trigFrom = 0;
            }
        }
        if (dig.touched > 0) {
            // A block the client may have broken itself (its own dig, maybe refused): the same inputs with it gone.
            dig.air = true;
            searchFlights(w, t);
            dig.air = chosen.air;
        }
        if (!landed && (from.fuzzy && client.resetUnsure || client.sprintUnsure)) {
            // The first tick of a new player entity: the sprint its air speed comes from is not the last one's.
            landed = search.searchAfter(!search.start.airSprinting, search.start.crouched, w, t, from.options);
            // With one of them it swam on (1.14+), and nearness alone does not tell which box it has now.
            from.eitherSwim |= !landed && ((search.start.body | chosen.end.body) & (Body.SWIMS | Body.EYES_WET)) != 0;
        }
        if (!landed && t.passed && search.start.spin > 0 && !t.sprinting) {
            sprintsUntilHit(w, t);
        }
        if (!landed && t.reset && t.ghosts > 0) {
            // An idle tick between two teleport answers: the last one cleared its move, not the sprint or the pose.
            landed = idle.afterHiddenTick(w, t, from.options);
        }
        boolean eitherWeb = !landed && (from.webUnsure && !chosen.end.uncertain || from.fuzzy && (client.resetUnsure
                || client.posSlack > 0.0D && !webs.held()
                        && search.start.inside.webNear(w, client.posSlack + Margins.LANDED)));
        if (eitherWeb) {
            // The start is only known to within the slack and a cobweb is that near: the client's own position may
            // have been in it or out of it (Entity.isInWeb comes from where the last move ended). A teleport keeps
            // the cobweb of the move before it, wherever that ended. The last move may also have ended in a cobweb
            // the client may not have had: no use where the closest input met an unknown block, which proves nothing.
            boolean web = search.start.inWeb;
            search.start.inWeb = !web;
            searchFlights(w, t);
            search.start.inWeb = web;
        }
        otherBodies(w, t);
        if (from.wallMotions != 0 && search.curStart == 0 && search.bestScore > search.looseSlack) {
            wallMotions(w, t);
            if (eitherWeb && !landed) {
                search.start.inWeb = !search.start.inWeb;
                wallMotions(w, t);
                search.start.inWeb = !search.start.inWeb;
            }
        }
        if (search.bestScore > Margins.LANDED) {
            pastFaces(w, t);
        }
        if (dig.shared != 0 && (search.bestScore > Margins.LANDED || heldAtEdge(t))) {
            sharedBounds(w, t);
        }
    }

    /** {@link Body#other}, and a swim that begins in this tick: the box is that of its pose until the next one. */
    private void otherBodies(BlockStates w, ClientTick t) {
        int body = search.start.body;
        int other = Body.other(body);
        if (!landed && other != body) {
            otherBody(w, t, other);
        }
        if (!landed && (other & ~body & Body.SWIMS) != 0) {
            otherBody(w, t, other & ~Body.POSE | body & Body.POSE);
        }
        if (!landed && (other & ~body & Body.SWIMS) != 0 && search.start.airSprinting
                && (search.start.start == null || !search.start.start.inWater)) {
            otherBody(w, t, other & ~(Body.POSE | Body.SWIMS) | body & Body.POSE); // its eyes were in the water, it left it
        }
        search.start.body = body;
    }

    private void otherBody(BlockStates w, ClientTick t, int body) {
        search.start.body = body;
        // A position left out is near where either of them ends.
        boolean shows = t.exact || search.bestScore > search.looseSlack;
        boolean here = search.search(w, t, from.options);
        from.swimShown |= here && shows;
        landed |= here;
    }

    /** Every input from {@link InputSearch#start}, walking and flying if the client may have done either. */
    private void searchFlights(BlockStates w, ClientTick t) {
        for (int f = 0; f < (t.eitherFlight() ? 2 : 1); f++) {
            search.start.flying = search.flyFirst == (f == 0);
            landed |= search.search(w, t, from.options);
        }
    }

    /** From the other motions a tick against a wall may have left ({@link ClientState#otherStart}). */
    private void wallMotions(BlockStates w, ClientTick t) {
        double mx = search.start.motionX;
        double my = search.start.motionY;
        double mz = search.start.motionZ;
        for (int o = 1; o <= from.wallMotions && !landed; o++) {
            if ((o & ~from.wallMotions) != 0) {
                continue;
            }
            double cx = (o & 1) != 0 ? mx : 0.0D;
            double cy = (o & ClientState.OTHER_LIFT) != 0 ? my - from.liftedY : 0.0D;
            double cz = (o & 2) != 0 ? mz : 0.0D;
            if (search.bestScore > Math.sqrt(cx * cx + cy * cy + cz * cz) + search.looseSlack + OTHER_REACH) {
                // Farther than the same input ends from the other start.
                continue;
            }
            search.start.motionX = mx - cx;
            search.start.motionY = (o & ClientState.OTHER_LIFT) != 0 ? from.liftedY : my;
            search.start.motionZ = mz - cz;
            searchFlights(w, t);
        }
        search.start.motionX = mx;
        search.start.motionY = my;
        search.start.motionZ = mz;
    }

    /**
     * The last move's clip may have rounded an ulp past the face it ended on ({@link PlayerBox#slips}), and the
     * client goes through a face it is past.
     */
    private void pastFaces(BlockStates w, ClientTick t) {
        int slips = search.start.box.slips();
        for (int past = 1; past <= slips; past++) {
            if ((past & ~slips) != 0) {
                continue;
            }
            search.start.box.pastX = (past & 1) != 0;
            search.start.box.pastZ = (past & 2) != 0;
            searchFlights(w, t);
        }
        search.start.box.pastX = false;
        search.start.box.pastZ = false;
    }

    /**
     * 1.8 chests and anvils collide with the bounds of the last one the client ray-traced or rendered ({@link
     * BlockStates#sharedBounds}): the other variants, one block kind at a time, while nothing landed exactly. Each
     * with a block that is changing there and gone, as the client may have either. All of them for a client that may be
     * held at the edge of one ({@link #heldAtEdge}).
     */
    private void sharedBounds(BlockStates w, ClientTick t) {
        int touched = dig.shared;
        double enough = heldAtEdge(t) ? -1.0D : Margins.LANDED;
        for (int g = 0; g < DigView.KINDS && search.bestScore > enough; g++) {
            if ((touched & 1 << g) == 0) {
                continue;
            }
            int keep = dig.bounds[g];
            boolean air = dig.air;
            for (int v = 0; v < DigView.VARIANTS[g] && search.bestScore > enough; v++) {
                if (v != keep) {
                    dig.bounds[g] = v;
                    searchFlights(w, t);
                    if (dig.touched > 0 && search.bestScore > enough) {
                        dig.air = !air;
                        searchFlights(w, t);
                        dig.air = air;
                    }
                }
            }
            dig.bounds[g] = keep;
        }
        if (Integer.bitCount(touched) > 1) {
            // Two kinds each with another variant: only one kind at a time was tried.
            mixedShared = search.bestScore > Margins.LANDED;
        }
        dig.unpack(chosen.shared);
        dig.air = chosen.air;
    }

    /**
     * True if it sneaked on the ground and went nowhere along an axis: over the edge of one variant any key ends there
     * and keeps its motion, over that of another none does.
     */
    private boolean heldAtEdge(ClientTick t) {
        return t.exact && t.sneaking && search.start.onGround
                && (Math.abs(t.x - search.start.x) <= Margins.LANDED || Math.abs(t.z - search.start.z) <= Margins.LANDED);
    }

    /** The tick after idle ticks the client may have run since its last packet ({@link ClientTick#ghosts}). */
    private void idleTicks(BlockStates w, ClientTick t) {
        if (t.ghosts <= 0 || from.pistons != 0 || t.mayFly()) {
            return;
        }
        // From a start only known to within the slack, an idle run that ends a little nearer proves nothing, unless it
        // passed the wall this one met. Behind a push it always ends elsewhere, and nearer only by chance.
        double enough = from.fuzzy && !chosen.end.collidedHorizontally
                ? Math.min(search.looseSlack, t.pushSlack > 0.0D ? Margins.MAX_SLACK : client.omit) : Margins.LANDED;
        boolean air = dig.air;
        if (search.bestScore > enough) {
            // The tick from each idle run that stays as the client would have to (ghostSearch), from each start (after
            // a tie, each state it left). Without one the tick is judged as it is. Also before a tick that sent only a
            // look: within 0.0002 of the last position (1.18.2+) it is judged nearly as exactly.
            afterIdle(w, t, air);
            for (int other = 1; t.sneakEither && other <= 3 && search.bestScore > enough; other++) {
                turn(w, t, other, false);
                afterIdle(w, t, air);
                turn(w, t, other, true);
            }
        } else if (t.exact) {
            // Landed without idle ticks; one may still have run unseen (held at an edge, or at rest with a motion
            // too small to move it past the threshold), leaving another motion than the one followed.
            // From a start only known to within the slack: the motion that lands may be one the skipped ticks left. A
            // tick that ends right there with another on-ground than the client says is known all the same.
            idle.ghostSeen = from.fuzzy && search.bestScore
                    - (chosen.end.onGround == t.onGround ? 0.0D : search.groundTie) > Margins.LANDED;
            for (int a = 0; a < (dig.touched > 0 ? 2 : 1); a++) {
                // With a block the client may have broken itself there, and gone.
                dig.air = air != (a == 1);
                for (int si = 0; si <= from.others && !idle.ghostSeen; si++) {
                    idle.ghostSeen = idle.ghostPossible(client.start(si), w, t);
                }
            }
        } else {
            return;
        }
        dig.air = chosen.air;
        from.idleTried = true;
        from.idleSeen = idle.ghostSeen;
    }

    /** With a block the client may have broken itself before them ({@code air}: as the closest input has it), and gone. */
    private void afterIdle(BlockStates w, ClientTick t, boolean air) {
        for (int a = 0; a < (dig.touched > 0 ? 2 : 1) && search.bestScore > Margins.LANDED; a++) {
            dig.air = air != (a == 1);
            from.afterIdle |= idle.idleSearch(w, t, from.others, from.keys);
            if (t.velocity != 0 && search.bestScore > Margins.LANDED) {
                if (pushes == null) {
                    pushes = new IdlePushes(chosen, client, search, idle);
                }
                from.afterIdle |= pushes.idlePush(w, t, from.others);
            }
        }
    }

    /** Back to the start and the piston places the chosen tick came from, if others were tried after them. */
    private void returnToChosen(BlockStates w, ClientTick t) {
        if (from.afterIdle) {
            search.curStart = InputSearch.GHOST_START;
            search.prepareStart(search.idleRun, t);
        } else if (search.curStart != chosen.startIndex || search.curVariant != chosen.variant) {
            search.curStart = chosen.startIndex;
            search.prepareStart(client.start(chosen.startIndex), t);
            if (chosen.variant >= 0) {
                search.curVariant = chosen.variant;
                dig.world = pistons.apply(chosen.variant, search.start);
            }
        } else {
            return;
        }
        // As in its search: a block of its own dig is there. Of several starts, the chosen one's on-ground is the one
        // that led here.
        dig.air = false;
        from.options.fill(search.start, client, w, t, blocks.nearLiquid(search.start),
                from.groundOpen && (from.afterIdle || from.others == 0));
        dig.unpack(chosen.shared);
        dig.air = chosen.air;
    }

    /**
     * Flying or not, both possible: the closest of each, if both end as near the client, leave different motions (a
     * flight keeps 0.6 of it, a fall adds gravity), and either may be what the client did.
     */
    private void compareFlight(BlockStates w, ClientTick t) {
        double other = search.flights.farther();
        double near = Margins.EPSILON + (from.fuzzy ? Margins.LOOSE + client.posSlack + client.motionSlack : 0.0D);
        if (search.flights.open && other < Double.MAX_VALUE && other <= search.bestScore + near) {
            double d = search.flights.divergence();
            if (other > Margins.LANDED) {
                // Not kept as starts (only the closest of each was), and the correction that follows the client moves
                // them apart: a flight keeps 0.6 of it, a fall 0.98.
                search.ties.overflow |= d > 0.0D;
                d = Math.max(d, search.flights.correctedGap(w, t));
            }
            search.ties.spread = Math.max(search.ties.spread, d);
        }
        search.flights.open = false;
    }
}
