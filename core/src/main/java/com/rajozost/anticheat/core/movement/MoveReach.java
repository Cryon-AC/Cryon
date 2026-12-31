package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * How far the inputs of {@link InputSearch} get from {@link InputSearch#start}: whether an edge, a corner or a block
 * not known may take part, and whether the floor alone decides.
 */
final class MoveReach {
    /** Four in the air above an edge and four on the ground: under a tenth of the motion is left. */
    private static final int HIDDEN_TICKS = 8;
    /** How far a motion of which nothing is known may move it: too far to look at every block. */
    private static final double UNKNOWN_REACH = 2.0D;

    private final DigView dig;
    private final ClientState client;
    private final InputSearch search;
    private final PlayerPhysics start;

    MoveReach(DigView dig, ClientState client, InputSearch search) {
        this.dig = dig;
        this.client = client;
        this.search = search;
        start = search.start;
    }

    /**
     * How far {@code p}, run from {@link InputSearch#start}, ends at least from a position, for a proof that no such
     * input ends there. One that touched a block not known (taken as air) may have been stopped by it anywhere on its
     * way, or have stepped onto it: the distance to the box around the whole move and a step (none if it was held at a
     * sneak edge, where such a block may have let it go on, or such a block decides its motion). Along an axis on
     * which no block could have stopped it on that position ({@code faces}) it is the end of the move.
     */
    double leastFrom(PlayerPhysics p, double x, double y, double z, int faces) {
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
                    dy = Math.min(dy, outside(y, start.y, p.y, start.y + (double) start.own.stepHeight));
                }
            }
        }
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** {@link #leastFrom} of the nearest position the client may have reported last. */
    double leastFromSent(PlayerPhysics p, int faces) {
        double d = leastFrom(p, client.sentX, client.sentY, client.sentZ, faces);
        return client.answerGap > 0.0D
                ? Math.min(d, leastFrom(p, client.answerX, client.answerY, client.answerZ, faces)) : d;
    }

    /** {@link #leastFromSent} of an input whose position was left out, where walls may be known to be out of reach. */
    double leastLeftOut(PlayerPhysics p) {
        double least = leastFromSent(p, WallProbe.ALL_FACES);
        if (!search.leftOut.openSides()) {
            return least;
        }
        double dx = start.x + p.wantedX - client.sentX;
        double dz = start.z + p.wantedZ - client.sentZ;
        return Math.max(least, Math.sqrt(dx * dx + dz * dz));
    }

    /** How far {@code v} is outside the span of {@code a}, {@code b} and {@code c}. */
    private static double outside(double v, double a, double b, double c) {
        double low = Math.min(a, Math.min(b, c));
        double high = Math.max(a, Math.max(b, c));
        return v < low ? low - v : v > high ? v - high : 0.0D;
    }

    /**
     * Whether sneaking may hold a move of this tick back at an edge from {@link InputSearch#start} ({@code
     * Entity.moveEntity}: on the ground and sneaking; 1.16.2+ also in the air above ground, {@code
     * Player.isAboveGround}). Not if every cell the box stands over, grown by the farthest any input moves it, has a
     * full cube where the edge test looks: each moved box then meets one. In the air, not if nothing is under the box
     * within the step height.
     */
    boolean edgeMayHold(BlockStates w, ClientTick t) {
        return edgeMayHold(w, t, start.onGround, 0.0D);
    }

    /**
     * {@code ground}: it may have begun on the ground. {@code slack}: how much farther than the start says its motion may
     * move it.
     */
    private boolean edgeMayHold(BlockStates w, ClientTick t, boolean ground, double slack) {
        if (!start.sneaking || !(ground || Protocols.sneakEdgeInAir(t.protocol))) {
            return false;
        }
        double drop = ground && !Protocols.sneakEdgeInAir(t.protocol) ? Protocols.sneakEdgeDrop(t.protocol)
                : (double) 0.6F;
        int x0 = PlayerPhysics.floor(start.x - PlayerPhysics.HALF_WIDTH);
        int x1 = PlayerPhysics.floor(start.x + PlayerPhysics.HALF_WIDTH);
        int z0 = PlayerPhysics.floor(start.z - PlayerPhysics.HALF_WIDTH);
        int z1 = PlayerPhysics.floor(start.z + PlayerPhysics.HALF_WIDTH);
        int y = PlayerPhysics.floor(start.y - drop);
        if (!ground) {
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
        reach += inputReach(t) + Margins.LANDED + slack;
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
                if (!BlockEffects.one(s) || !BlockEffects.fullCube(w, s)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * On a modern server: whether a sneaking tick from a motion not known may have been held at an edge where it ended,
     * though the closest prediction was not.
     */
    boolean edgeHides(BlockStates w, ClientTick t, TickStart from) {
        double slack = from.motionSlack < Margins.MAX_SLACK ? from.motionSlack : UNKNOWN_REACH;
        return from.fuzzy && w.table() != null && edgeMayHold(w, t, start.onGround || client.lastReportedGround, slack)
                && start.modernMove.mayBeHeld(w, t.x - start.x, t.z - start.z);
    }

    /**
     * On a modern server, after a sneaking tick that an edge may have held: nothing was known of its motion, as after
     * the pull of a rod, and the tick shows nothing of it either. The client goes on with all of it once there is
     * ground below: for as many ticks as the friction takes to leave no more than {@link Margins#MAX_SLACK} of it.
     */
    boolean edgeHidesAll(BlockStates w, ClientTick t, TickStart from) {
        return w.table() != null && from.motionSlack >= Margins.MAX_SLACK && client.hiddenTicks++ < HIDDEN_TICKS
                && start.modernMove.mayBeHeld(w, t.x - start.x, t.z - start.z);
    }

    /**
     * 1.14-1.18.1: whether a tick from a motion not known, as after the pull of a rod, ended in a corner, which keeps
     * the x motion ({@link Protocols#cornerKeepsX}): the client goes on with it once it is past the wall.
     */
    boolean cornerHides(ClientTick t, TickStart from) {
        return from.motionSlack >= Margins.MAX_SLACK && Protocols.cornerKeepsX(t.protocol)
                && (~start.walls.faces(t.x, t.y, t.z) & (WallProbe.FACE_X | WallProbe.FACE_Z)) == 0;
    }

    /**
     * 1.14-1.18.1: whether {@link InputSearch#start} stands against a wall, where a corner may keep the x motion of
     * the keys.
     */
    boolean cornerMayKeep(BlockStates w, ClientTick t) {
        return Protocols.cornerKeepsX(t.protocol) && !start.walls.sweepFree(w, start.x, start.y, start.z, 1.0E-6D);
    }

    /**
     * {@link InputSearch#trial} moved level from the ground without a {@code jump}, which only slime lets it (it has
     * just bounced there: elsewhere the floor takes a fall). A jump that a step under a low ceiling brings back down
     * ends there as well, and slime leaves it its lift.
     */
    boolean jumpStaysLevel(int jump) {
        return start.onGround && jump == InputRun.NO_JUMP && search.trial.y == start.y && !search.trial.bumped;
    }

    /**
     * True if no other input can end where {@link InputSearch#trial} just landed and leave another state: a known
     * start on open flat ground ({@link Surroundings#PLAIN_FLOOR}), its floor under every cell any input reaches and
     * nothing at body height there. The floor then only takes the fall, the same for every input without a jump; a
     * jump leaves the floor by 0.2 at least (one a Jump Boost over 127 turns down stays on it and leaves no motion
     * either); and no wall, step or edge hides a difference between two horizontal moves. Not with a velocity that may
     * have been taken (whether it was is asked for too), a dug block or a piston.
     */
    boolean floorDecides(BlockStates w, ClientTick t) {
        if (search.everyInput || !search.trial.floorOnly || search.trial.flying || !start.onGround || start.inWeb
                || start.y != search.trial.y || t.velocity != 0 || t.setbackGround != 0
                || search.curVariant >= 0 || search.curStart < 0
                || client.settle < Margins.SETTLED && search.startsKept == 0 || client.posSlack != 0.0D) {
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
     * Whether an input touches something not known on its way, the ones {@link InputSearch#search} cut before their
     * move included: what they would have met is only looked up when a verdict hangs on it. Only those whose move, cut
     * short or up a step, may end within {@code reach} of the client's position.
     */
    boolean meetsUnknown(BlockStates w, ClientTick t, double reach, StartOptions open) {
        boolean ground = start.onGround;
        int strider = start.depthStrider;
        int eff = search.runs.effCombo;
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
        search.runs.effCombo = eff;
        search.runs.velCand = 0;
        return uncertain;
    }

    private boolean anyMeetsUnknown(BlockStates w, ClientTick t, double reach, StartOptions open) {
        for (int v = t.velocity == 2 ? 1 : 0; v <= (t.velocity == 0 ? 0 : 1 + t.velAlts); v++) {
            search.runs.velCand = Math.max(0, v - 1);
            for (int k = 0; k <= InputRun.slowdowns(t); k++) {
                for (int s = 0; s <= (t.speedEither ? 1 : 0); s++) {
                    for (int e = 0; e < t.effects(); e++) {
                        search.runs.effCombo = e;
                        for (int u = 0; u <= (t.itemUse == 2 ? 1 : 0); u++) {
                            boolean item = t.itemUse == 2 ? u == 0 : t.itemUse == 1;
                            for (int j = 0; j <= open.jumpKeys(); j++) {
                                for (int keys = 0; keys < 9; keys++) {
                                    search.aim(search.trial, t, reach);
                                    search.runs.run(w, t, search.trial, v > 0, k, client.preferTrig,
                                            (s == 0) == t.sprinting, item, j, keys);
                                    search.trial.limit.aimReach = Double.MAX_VALUE;
                                    if (search.trial.uncertain && !search.trial.limit.cut) {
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

    /** Whether a move is at most {@code max} blocks long (not if it is not a number). */
    static boolean within(double dx, double dy, double dz, double max) {
        return dx * dx + dy * dy + dz * dz <= max * max;
    }
}
