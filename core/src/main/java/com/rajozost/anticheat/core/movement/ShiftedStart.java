package com.rajozost.anticheat.core.movement;

/**
 * A start the client left out is only known to within a slack: looks for one in it that explains the tick, where a
 * block makes the two sides of the slack unlike.
 */
final class ShiftedStart {

    private final DigView dig;
    private final Choice chosen;
    private final ClientState client;
    private final InputSearch search;
    private final Verdict verdict;
    private final TickStart from;
    private final StartOptions options;

    /** The tick from the middle of the starts {@link #find} tries. */
    private final PlayerPhysics middle = new PlayerPhysics();

    private final StartsAround around;

    private final BoxList edgeBoxes = new BoxList();

    ShiftedStart(DigView dig, Choice chosen, ClientState client, InputSearch search, Verdict verdict,
            TickStart from) {
        this.dig = dig;
        this.chosen = chosen;
        this.client = client;
        this.search = search;
        this.verdict = verdict;
        this.from = from;
        options = from.options;
        around = new StartsAround(search.start, client);
    }

    /**
     * True if a block's box at body height has a side within {@code slack} of a side of {@link InputSearch#start}'s box
     * (or a block there is not known): moves from starts within the slack may be clipped by it differently.
     */
    boolean edgeWithinSlack(BlockStates w, double slack) {
        double minX = search.start.x - PlayerPhysics.HALF_WIDTH;
        double maxX = search.start.x + PlayerPhysics.HALF_WIDTH;
        double minY = search.start.y;
        double maxY = search.start.y + PlayerPhysics.HEIGHT;
        double minZ = search.start.z - PlayerPhysics.HALF_WIDTH;
        double maxZ = search.start.z + PlayerPhysics.HALF_WIDTH;
        int x0 = PlayerPhysics.floor(minX - slack);
        int x1 = PlayerPhysics.floor(maxX + slack);
        int y0 = PlayerPhysics.floor(minY - slack) - 1;
        int y1 = PlayerPhysics.floor(maxY + slack);
        int z0 = PlayerPhysics.floor(minZ - slack);
        int z1 = PlayerPhysics.floor(maxZ + slack);
        if ((x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 64) {
            return true;
        }
        BoxList boxes = edgeBoxes;
        boxes.clear();
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    BlockShapes.collect(w, x, y, z, minX - slack, minY - slack, minZ - slack, maxX + slack,
                            maxY + slack, maxZ + slack, boxes);
                }
            }
        }
        if (boxes.uncertain()) {
            return true;
        }
        boxes.addMeeting(w.solids(), minX - slack, minY - slack, minZ - slack, maxX + slack, maxY + slack, maxZ + slack);
        for (int i = 0; i < boxes.size(); i++) {
            // Per axis: the gap between the boxes (negative: how deep they overlap).
            double gx = Math.max(boxes.minX(i) - maxX, minX - boxes.maxX(i));
            double gy = Math.max(boxes.minY(i) - maxY, minY - boxes.maxY(i));
            double gz = Math.max(boxes.minZ(i) - maxZ, minZ - boxes.maxZ(i));
            // At body height (not the floor stood on, not a ceiling), and a side within the slack: whether a move
            // along the other axis meets it depends on where in the slack the start is.
            if (gy < 0.0D && Math.max(gx, gz) <= slack && (Math.abs(gx) <= slack || Math.abs(gz) <= slack)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True if every start within the slack meets the same blocks on its way to {@link Choice#end} or to the client's
     * position: each layer of cells there is either open or plain full cubes throughout, and the client is in none of the
     * cubes, which push it out. The usual place, looked at in one pass.
     */
    boolean alike(BlockStates w, ClientTick t) {
        double m = client.posSlack + client.motionSlack + Margins.LANDED;
        double side = PlayerPhysics.HALF_WIDTH + m;
        double tx = t.exact ? t.x : client.sentX;
        double ty = t.exact ? t.y : client.sentY;
        double tz = t.exact ? t.z : client.sentZ;
        int x0 = PlayerPhysics.floor(Math.min(search.start.x, Math.min(chosen.end.x, tx)) - side);
        int x1 = PlayerPhysics.floor(Math.max(search.start.x, Math.max(chosen.end.x, tx)) + side);
        int z0 = PlayerPhysics.floor(Math.min(search.start.z, Math.min(chosen.end.z, tz)) - side);
        int z1 = PlayerPhysics.floor(Math.max(search.start.z, Math.max(chosen.end.z, tz)) + side);
        int y0 = PlayerPhysics.floor(Math.min(search.start.y, Math.min(chosen.end.y, ty)) - m) - 1;
        int y1 = PlayerPhysics.floor(Math.max(search.start.y + Math.max(chosen.end.wantedY, 0.0D),
                Math.max(chosen.end.y, ty)) + m
                + PlayerPhysics.HEIGHT);
        if (w.solids() != null || x1 - x0 > 7 || z1 - z0 > 7 || y1 - y0 > 7 || (x1 - x0 + 1) * (z1 - z0 + 1) > 16) {
            return false;
        }
        for (int y = y0; y <= y1; y++) {
            int layer = -1;
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    int s = w.state(x, y, z);
                    if (!BlockEffects.one(s) || y == y0 && w.borderWall(x, z) != 0) {
                        return false;
                    }
                    int kind = BlockEffects.open(w, s) ? 0 : BlockEffects.plainFloor(w, s) ? 1 : 2;
                    boolean inside = kind == 1 && y + 1 > search.start.y + Margins.LANDED
                            && y < search.start.y + PlayerPhysics.HEIGHT - Margins.LANDED;
                    if (kind == 2 || inside || layer >= 0 && kind != layer) {
                        return false;
                    }
                    layer = kind;
                }
            }
        }
        return true;
    }

    /** How many moves {@link #find} may play at once, and how many more it gets each tick. */
    static final int SHIFT_RUNS = 4_000;
    static final int SHIFT_RUNS_PER_TICK = 40;
    /**
     * What is left of them. A client chooses when its ticks need the search (it stands still, then moves too far beside
     * a block): one that does so all the time costs this much, and such ticks are not judged once they are used up.
     */
    int runs = SHIFT_RUNS;

    /** How much longer than its own a move can be from a start beside it: off ice, or pushed out of a block. */
    private static final double SHIFT_LONGER = 0.25D;
    /** How much higher: up a step (0.6, and what the player's own step height has more), or out of a liquid (0.3). */
    private static final double SHIFT_HIGHER = 0.65D;

    /**
     * True if some start within {@link ClientState#posSlack} of {@link InputSearch#start}, with a motion within {@link
     * ClientState#motionSlack} of {@code (mx, my, mz)}, explains the client's position with any input {@link
     * InputSearch#search} tries: {@link InputSearch#start}, {@link Choice#end} and the chosen input then become that
     * one. In open space that is what the tolerance allows, and this finds nothing more: position, motion and miss
     * share it. It matters where the two sides of the slack are not alike (a wall, a step, a floor edge under a sneak,
     * ice, a ladder, a cobweb, a block that pushes the player out): from each of ten starts around the edge of the
     * slack, without and with the motion that way, the input is played, and where it moves otherwise than from the
     * middle, played again from the start that its miss asks for. No start inside a block the closest one is outside
     * of: the client was never there, and a move out of a block meets nothing; the one against its side stands for it
     * (a client that stopped just short of a step). Beside such a block the starts halfway up and down count too: over
     * its edge, or under it. So do those that move to a floor or a ceiling: the one straight below may fall past its
     * edge.
     */
    boolean find(BlockStates w, ClientTick t) {
        boolean moved = search.start.motionX != client.state.motionX || search.start.motionY != client.state.motionY
                || search.start.motionZ != client.state.motionZ;
        boolean found = false;
        metUnknown = false;
        for (int a = 0; a < (dig.touched > 0 ? 2 : 1) && !found; a++) {
            // A block the client may have broken itself: with it there, and gone.
            dig.air = chosen.air != (a == 1);
            // The cobwebs there now, and then the other way: they came or went since the last move ended.
            around.otherWeb = false;
            found = find(w, t, moved);
            if (!found && around.websDiffer()) {
                around.otherWeb = true;
                found = find(w, t, moved);
            }
        }
        dig.air = chosen.air;
        if (found) {
            // Followed from there.
            search.ties.count = 0;
            search.ties.overflow = false;
            client.lastKeys = chosen.keys;
            client.lastItem = chosen.item;
            verdict.predictedX = chosen.end.x;
            verdict.predictedY = chosen.end.y;
            verdict.predictedZ = chosen.end.z;
        }
        return found;
    }

    /** {@link #find} with the motion of the closest tick's start, and with the last tick's own. */
    private boolean find(BlockStates w, ClientTick t, boolean moved) {
        return find(w, t, search.start.motionX, search.start.motionY, search.start.motionZ)
                || moved && find(w, t, client.state.motionX, client.state.motionY, client.state.motionZ);
    }

    /** {@link #find} around one motion. */
    private boolean find(BlockStates w, ClientTick t, double mx, double my, double mz) {
        int eff = search.runs.effCombo;
        middle.around.recall();
        around.begin(w, from, mx, my, mz);
        for (int ds = options.striderFrom; ds <= options.striderTo; ds++) {
            if (t.otherStrider(ds)) {
                continue;
            }
            search.start.depthStrider = ds;
            for (int g = 0; g <= (options.eitherGround ? 1 : 0); g++) {
                search.start.onGround = options.ground == (g == 0);
                if (explained(w, t)) {
                    search.runs.velCand = 0;
                    return true;
                }
            }
        }
        around.end();
        search.runs.effCombo = eff;
        search.runs.velCand = 0;
        return false;
    }

    /** A start that reaches the client met a block that is not known. */
    boolean metUnknown;

    /** The start and input that explained the tick ({@link #find}) become the chosen ones. */
    private boolean adopt(ClientTick t, boolean vel, int slowdowns, boolean sprintSpeed, boolean item, int jump,
            int keys) {
        chosen.end.copyFrom(search.trial);
        chosen.usedVelocity = vel;
        chosen.idleTook = false;
        chosen.usedCand = search.runs.velCand;
        chosen.tieMask |= 1 << (vel ? search.runs.velCand + 1 : 0);
        chosen.keys = keys;
        chosen.jump = jump == InputRun.JUMP;
        chosen.jumpKey = jump;
        chosen.item = item || t.itemUse == 2 && keys == 0;
        chosen.playedItem = chosen.item;
        chosen.slowdowns = slowdowns;
        chosen.sprintSpeed = sprintSpeed;
        chosen.effects = search.runs.effCombo;
        chosen.startGround = search.start.onGround;
        chosen.startWeb = search.start.inWeb;
        chosen.air = dig.air;
        return true;
    }

    /** {@link #find} with the on-ground and the Depth Strider level of {@link InputSearch#start}: every input. */
    private boolean explained(BlockStates w, ClientTick t) {
        for (int v = 0; v <= 1 + t.velAlts; v++) {
            boolean vel = v >= 1;
            if (vel ? t.velocity == 0 : t.velocity == 2) {
                continue;
            }
            search.runs.velCand = vel ? v - 1 : 0;
            for (int k = 0; k <= Math.min(t.attacks, InputRun.MAX_SLOWDOWNS); k++) {
                for (int sp = 0; sp <= (t.speedEither ? 1 : 0); sp++) {
                    boolean sprintSpeed = sp == 0 ? t.sprinting : !t.sprinting;
                    for (int e = 0; e < t.effects(); e++) {
                        search.runs.effCombo = e;
                        for (int u = 0; u <= (t.itemUse == 2 ? 1 : 0); u++) {
                            boolean item = t.itemUse == 2 ? u == 0 : t.itemUse == 1;
                            for (int j = 0; j <= options.jumpKeys(); j++) {
                                if (j == 0 && e != 0 && t.jumpOnly(e)) {
                                    continue;
                                }
                                for (int keys = 0; keys < 9; keys++) {
                                    if (explained(w, t, vel, k, sprintSpeed, item, j, keys)) {
                                        return adopt(t, vel, k, sprintSpeed, item, j, keys);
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

    // The way from where a tick ends to the nearest place the client may be in ({@link #gap}).
    private double gapX;
    private double gapY;
    private double gapZ;

    /**
     * How far {@code p} ends from the client's position, or from the 0.03 around the last one of a tick without any.
     */
    double gap(ClientTick t, PlayerPhysics p) {
        boolean answer = !t.exact && client.answerGap > 0.0D
                && client.toAnswer(p.x, p.y, p.z) < client.fromSent(p.x, p.y, p.z) + Margins.LANDED;
        gapX = (t.exact ? t.x : answer ? client.answerX : client.sentX) - p.x;
        gapY = (t.exact ? t.y : answer ? client.answerY : client.sentY) - p.y;
        gapZ = (t.exact ? t.z : answer ? client.answerZ : client.sentZ) - p.z;
        double d = Math.sqrt(gapX * gapX + gapY * gapY + gapZ * gapZ);
        if (t.exact) {
            return d;
        }
        double beyond = Math.max(0.0D, d - client.omit);
        double part = beyond == 0.0D ? 0.0D : beyond / d;
        gapX *= part;
        gapY *= part;
        gapZ *= part;
        return beyond;
    }

    /**
     * {@link #find} with one input; {@link InputSearch#start} and {@link InputSearch#trial} are then the start and the
     * tick.
     */
    private boolean explained(BlockStates w, ClientTick t, boolean vel, int k, boolean sprintSpeed, boolean item, int j,
            int keys) {
        if (runs <= 0 || search.runs.spent()) {
            return false;
        }
        runs--;
        around.place(w, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D);
        // A cobweb or a push out of a block turns the move in the middle, maybe not beside it; so does a ladder.
        search.aim(middle, t, search.cutsMoves && !around.nearWeb && !around.inBlock
                ? 2.0D * (client.posSlack + client.motionSlack) + verdict.tolerance + SHIFT_LONGER : Double.MAX_VALUE);
        search.runs.run(w, t, middle, vel, k, client.preferTrig, sprintSpeed, item, j, keys);
        middle.limit.aimReach = Double.MAX_VALUE;
        if (middle.limit.cut) {
            if (!middle.onLadder) {
                return false;
            }
            search.runs.run(w, t, middle, vel, k, client.preferTrig, sprintSpeed, item, j, keys);
        }
        around.place(w, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D);
        gap(t, search.start);
        double wayX = gapX;
        double wayY = gapY;
        double wayZ = gapZ;
        double longest = middle.freeH;
        double highest = Math.abs(middle.wantedY);
        if (around.nearWeb || middle.onLadder) {
            // Caught or held in the middle, maybe not beside it.
            longest += Math.sqrt(around.motionX * around.motionX + around.motionZ * around.motionZ);
            highest += Math.abs(around.motionY);
            if (vel) {
                double vx = search.runs.velCand == 0 ? t.velX : t.altX[search.runs.velCand - 1];
                double vy = search.runs.velCand == 0 ? t.velY : t.altY[search.runs.velCand - 1];
                double vz = search.runs.velCand == 0 ? t.velZ : t.altZ[search.runs.velCand - 1];
                longest += Math.sqrt(vx * vx + vz * vz);
                highest += Math.abs(vy);
            }
        }
        if (Math.sqrt(wayX * wayX + wayZ * wayZ) > longest + verdict.tolerance + SHIFT_LONGER
                || Math.abs(wayY) > highest + verdict.tolerance + SHIFT_HIGHER
                        + Math.max(0.0D, (double) middle.own.stepHeight - PlayerPhysics.STEP_HEIGHT)) {
            return false;
        }
        double moveX = middle.x - around.x;
        double moveY = middle.y - around.y;
        double moveZ = middle.z - around.z;
        for (int d = client.posSlack > 0.0D ? 0 : StartsAround.AROUND_X.length; d < 2 * StartsAround.AROUND_X.length; d++) {
            int a = d % StartsAround.AROUND_X.length;
            if (!around.tries(a)) {
                continue;
            }
            if (search.runs.spent()) {
                return false;
            }
            // The second time around with the motion the client can have had that way as well.
            double hidden = d < StartsAround.AROUND_X.length ? 0.0D : around.unknown(a) ? client.posSlack + client.motionSlack
                    : client.motionSlack;
            double sx = around.shiftX[a];
            double sy = around.shiftY[a];
            double sz = around.shiftZ[a];
            double ax = hidden * StartsAround.AROUND_X[a];
            double ay = hidden * StartsAround.AROUND_Y[a];
            double az = hidden * StartsAround.AROUND_Z[a];
            runs--;
            around.place(w, sx, sy, sz, ax, ay, az);
            search.aim(search.trial, t, search.cutsMoves ? client.posSlack + hidden + verdict.tolerance + Margins.LANDED
                    : Double.MAX_VALUE);
            search.runs.run(w, t, search.trial, vel, k, client.preferTrig, sprintSpeed, item, j, keys);
            if (search.trial.uncertain && !search.cutsMoves) {
                // Only a start that may reach the client.
                search.aim(search.trial, t, client.posSlack + hidden + verdict.tolerance + Margins.LANDED);
                search.runs.run(w, t, search.trial, vel, k, client.preferTrig, sprintSpeed, item, j, keys);
            }
            search.trial.limit.aimReach = Double.MAX_VALUE;
            if (search.trial.limit.cut) {
                continue;
            }
            metUnknown |= search.trial.uncertain;
            if (MoveReach.within(search.trial.x - search.start.x - moveX - ax, search.trial.y - search.start.y - moveY
                    - ay, search.trial.z - search.start.z - moveZ - az,
                    Margins.JUMP_LANDED)) {
                continue;
            }
            double miss = gap(t, search.trial);
            if (client.posSlack + hidden + miss <= verdict.tolerance) {
                return true;
            }
            if (miss > client.posSlack + hidden + verdict.tolerance) {
                continue;
            }
            // The same start, with the motion that lands.
            ax += gapX;
            ay += gapY;
            az += gapZ;
            double used = client.posSlack + Math.sqrt(ax * ax + ay * ay + az * az);
            if (used <= verdict.tolerance) {
                runs--;
                around.place(w, sx, sy, sz, ax, ay, az);
                search.runs.run(w, t, search.trial, vel, k, client.preferTrig, sprintSpeed, item, j, keys);
                if (used + gap(t, search.trial) <= verdict.tolerance) {
                    return true;
                }
            }
            // The nearest start that lands, with a motion only for what lies beyond the slack.
            ax += sx;
            ay += sy;
            az += sz;
            used = Math.sqrt(ax * ax + ay * ay + az * az);
            if (used <= verdict.tolerance) {
                double near = used <= client.posSlack ? 1.0D : client.posSlack / used;
                double rest = 1.0D - near;
                runs--;
                around.place(w, ax * near, ay * near, az * near, ax * rest, ay * rest, az * rest);
                search.runs.run(w, t, search.trial, vel, k, client.preferTrig, sprintSpeed, item, j, keys);
                if (used + gap(t, search.trial) <= verdict.tolerance && (around.inBlock || around.free(w))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * True if the move from {@link InputSearch#start} to {@link Choice#end} ran over flat open ground for every start
     * within the slack: the floor under the swept box, grown by the slack on each side, is plain full cubes (see {@link
     * Surroundings#PLAIN_FLOOR}) whose top is where the player stands, and every cell above it up to the head is air or
     * a plant without a box or an effect.
     */
    boolean openFloor(BlockStates w) {
        double m = client.posSlack + client.motionSlack + Margins.LANDED;
        int floorY = PlayerPhysics.floor(chosen.end.y) - 1;
        if (chosen.end.y != floorY + 1) {
            return false;
        }
        int x0 = PlayerPhysics.floor(Math.min(search.start.x, chosen.end.x) - PlayerPhysics.HALF_WIDTH - m);
        int x1 = PlayerPhysics.floor(Math.max(search.start.x, chosen.end.x) + PlayerPhysics.HALF_WIDTH + m);
        int z0 = PlayerPhysics.floor(Math.min(search.start.z, chosen.end.z) - PlayerPhysics.HALF_WIDTH - m);
        int z1 = PlayerPhysics.floor(Math.max(search.start.z, chosen.end.z) + PlayerPhysics.HALF_WIDTH + m);
        int y1 = PlayerPhysics.floor(Math.max(search.start.y, chosen.end.y) + client.posSlack + PlayerPhysics.HEIGHT);
        return (x1 - x0 + 1) * (z1 - z0 + 1) <= 16 && Surroundings.openGround(w, floorY, x0, x1, z0, z1, y1);
    }
}
