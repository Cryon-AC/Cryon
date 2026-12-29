package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Every place and motion a 1.8 client that walks, falls or stands may have sideways, where {@link ClientState} only knows
 * them to within a slack: after positions it left out. Kept as ranges per axis, one per way it may have gone, each moved
 * by every input as the client moves. Blocks are taken to stop a move only where that explains it, so nothing the client
 * can do is ever outside; a tick no range explains is a miss. Its height: {@link OpenHeight}.
 */
final class OpenWay {

    /** Ranges kept; more become one. */
    static final int MAX = 12;
    /** Ranges times {@link #choices} played in a tick; with more, the ranges become one first. */
    private static final int MOST = 48;
    /** Of the acceleration: OptiFine's sine and cosine are each up to 1.5/652 off, both count in a move. */
    private static final double TRIG = 3.3E-3D;
    /** Below this a motion is taken as 0 before the tick ({@code EntityLivingBase.onLivingUpdate}). */
    private static final double ZERO = 0.005D;
    /** A motion not known. */
    private static final double ANY = 100.0D;
    private static final double RADIANS = Math.PI / 180.0D;
    private static final double HAIR = 1.0E-7D;
    /** {@code jumpMovementFactor}, without and with a sprint. */
    private static final double AIR = 0.02D;
    private static final double AIR_SPRINT = 0.02D * 1.3D;
    private static final double SOUL = 0.4D;

    private double[] now = new double[8 * MAX];
    private double[] next = new double[8 * MAX];
    private int count;
    private int nextCount;
    /** Where all of them are, and on the ground or in the air. */
    private final OpenRange from = new OpenRange();
    private final OpenRange to = new OpenRange();
    private boolean ground;
    /** The next tick starts in a cobweb: it may, it certainly does. */
    private boolean mayWeb;
    private boolean surelyWeb;
    /** A teleport came after the last position sent: from which place the client measures the next one is not known. */
    private boolean moved;
    private boolean lastSprint;
    private boolean lastSneak;
    private int lastItem;
    /** This tick's: the look, how far its sine may be off, and what hits leave of the motion. */
    private double sin;
    private double cos;
    private double unsure;
    private double hits;

    private final OpenSide sideX = new OpenSide();
    private final OpenSide sideZ = new OpenSide();
    private final OpenPlace place = new OpenPlace();
    /** The closest an input came in this tick. */
    private double least;

    void forget() {
        count = 0;
    }

    /** Whether the engine knows what the client left exactly. */
    private static boolean exact(ClientState client) {
        return client.known && client.posSlack == 0.0D && client.motionSlack == 0.0D && client.otherStart == 0
                && (client.settle >= Margins.SETTLED || client.altStartCount > 0) && !client.webUnsure
                && !client.resetUnsure && !client.state.uncertain && !client.altLearning && !client.groundUnsure;
    }

    /** Before a tick: where the engine knows what the client left, that is where it starts. */
    void remember(ClientState client) {
        if (moved || !exact(client) || client.altStartCount >= MAX) {
            return;
        }
        count = 0;
        PlayerPhysics p = client.state;
        if (p.onGround != client.lastReportedGround) {
            return;
        }
        ground = p.onGround;
        mayWeb = p.inWeb;
        surelyWeb = p.inWeb;
        from.y0 = p.y;
        from.y1 = p.y;
        point(p);
        for (int i = 0; i < client.altStartCount; i++) {
            PlayerPhysics a = client.altStart(i);
            if (a.onGround != ground) {
                count = 0;
                return;
            }
            mayWeb |= a.inWeb;
            surelyWeb &= a.inWeb;
            from.y0 = Math.min(from.y0, a.y);
            from.y1 = Math.max(from.y1, a.y);
            point(a);
        }
    }

    private void point(PlayerPhysics p) {
        int i = 8 * count++;
        now[i] = p.x;
        now[i + 1] = p.x;
        now[i + 2] = p.z;
        now[i + 3] = p.z;
        now[i + 4] = p.motionX;
        now[i + 5] = p.motionX;
        now[i + 6] = p.motionZ;
        now[i + 7] = p.motionZ;
    }

    /**
     * After the tick, which left {@code client}: how far it was from every one a client can make, 0 if it is one or
     * nothing is known. {@code calm}: only keys and blocks moved the client in it.
     */
    double miss(BlockStates w, ClientTick t, ClientState client, boolean calm) {
        double miss = 0.0D;
        boolean lost = client.known && calm && !exact(client) && !Protocols.newerThan18(t.protocol);
        if (lost) {
            to.around(t.exact ? t.x : client.sentX, t.exact ? t.y : client.sentY, t.exact ? t.z : client.sentZ,
                    t.exact ? 0.0D : Margins.OMIT_RADIUS);
            if (!t.exact && ground && t.onGround && from.y0 == from.y1) {
                // No floor is so near another in height.
                to.y0 = from.y0;
                to.y1 = from.y1;
            }
        }
        if (lost && t.velocity == 0 && count > 0 && !moved) {
            miss = walk(w, t);
        } else {
            count = 0;
        }
        if (lost && count == 0 && t.exact) {
            // Where it is, but no motion: the next position tells it.
            from.around(t.x, t.y, t.z, 0.0D);
            if (place.look(w, from, to, false)) {
                set(now, 0, t.x, t.x, t.z, t.z, -ANY, ANY, -ANY, ANY);
                count = 1;
                left();
            }
        }
        moved = !calm || moved && !t.exact;
        from.y0 = to.y0;
        from.y1 = to.y1;
        ground = t.onGround;
        lastSprint = t.sprinting;
        lastSneak = t.sneaking;
        lastItem = t.itemUse;
        return miss;
    }

    /** The cobwebs it ended in hold the next tick. */
    private void left() {
        mayWeb = place.websMost > 0;
        surelyWeb = place.websLeast > 0;
    }

    private double walk(BlockStates w, ClientTick t) {
        from.x0 = Double.MAX_VALUE;
        from.x1 = -Double.MAX_VALUE;
        from.z0 = Double.MAX_VALUE;
        from.z1 = -Double.MAX_VALUE;
        for (int i = 0; i < 8 * count; i += 8) {
            from.x0 = Math.min(from.x0, now[i]);
            from.x1 = Math.max(from.x1, now[i + 1]);
            from.z0 = Math.min(from.z0, now[i + 2]);
            from.z1 = Math.max(from.z1, now[i + 3]);
        }
        if (!place.look(w, from, to, ground)) {
            count = 0;
            return 0.0D;
        }
        nextCount = 0;
        least = Double.MAX_VALUE;
        sin = Math.sin((double) t.yaw * RADIANS);
        cos = Math.cos((double) t.yaw * RADIANS);
        // The client turns degrees into radians as a float.
        unsure = TRIG + 4.0D * RADIANS * (double) Math.ulp(t.yaw);
        hits = Math.max(0.05D, Math.pow(0.6D, t.attacks));
        if (count * choices(t) > MOST) {
            one();
        }
        for (int web = surelyWeb ? 1 : 0; web <= (mayWeb ? 1 : 0); web++) {
            speeds(t, web == 1);
        }
        double[] old = now;
        now = next;
        next = old;
        count = nextCount;
        left();
        return count > 0 ? 0.0D : least;
    }

    /** How many times {@link #speeds} tries every key from every range, at most. */
    private int choices(ClientTick t) {
        int n = mayWeb && !surelyWeb ? 2 : 1;
        n *= t.sprinting || lastSprint || t.speedEither ? ground ? 3 : 2 : 1;
        n *= t.effectAlt && ground ? 2 : 1;
        n *= t.itemUse == lastItem && t.itemUse != 2 ? 1 : 2;
        return t.sneaking == lastSneak && !t.sneakEither ? n : 2 * n;
    }

    /** All ranges become one: less exact, but a client that changes everything at once costs no more than another. */
    private void one() {
        for (int i = 8; i < 8 * count; i++) {
            now[i % 8] = (i & 1) == 0 ? Math.min(now[i % 8], now[i]) : Math.max(now[i % 8], now[i]);
        }
        count = 1;
    }

    /** Every speed the client may have had: sprinting, sneaking, using an item, with the other attribute. */
    private void speeds(ClientTick t, boolean web) {
        boolean sneaks = t.sneaking || lastSneak || t.sneakEither;
        double friction = ground ? (double) (place.slipperiness * 0.91F) : (double) 0.91F;
        double leaves = web ? 0.0D : friction;
        sideX.leavesMost = place.soulLeast == 0 ? leaves : leaves * Math.pow(SOUL, place.soulLeast);
        sideX.leavesLeast = place.soulMost == 0 ? leaves : leaves * Math.pow(SOUL, place.soulMost);
        sideZ.leavesMost = sideX.leavesMost;
        sideZ.leavesLeast = sideX.leavesLeast;
        double scale = web ? 0.25D : 1.0D;
        double grip = 0.16277136F / (friction * friction * friction);
        for (int s = 0; s < 4; s++) {
            boolean sprint = (s & 1) != 0;
            boolean alt = s > 1;
            if (sprint && !t.sprinting && !lastSprint && !t.speedEither || alt && (!t.effectAlt || !ground)) {
                continue;
            }
            float walk = alt ? sprint ? t.altSprintSpeed : t.altWalkSpeed : sprint ? t.sprintSpeed : t.walkSpeed;
            double speed = ground ? walk * grip : sprint ? AIR_SPRINT : AIR;
            // The leap is the sprint's, the speed its modifier's: a client may have the one without the other.
            boolean leaps = (sprint || t.speedEither && (t.sprinting || lastSprint)) && ground
                    && (!t.onGround || to.y0 != from.y0);
            for (int u = t.itemUse == 1 && lastItem == 1 ? 1 : 0; u <= (t.itemUse == 0 && lastItem == 0 ? 0 : 1); u++) {
                for (int n = t.sneaking && lastSneak && !t.sneakEither ? 1 : 0; n <= (sneaks ? 1 : 0); n++) {
                    double input = (u == 1 ? 0.2D : 1.0D) * (n == 1 ? 0.3D : 1.0D) * 0.98D;
                    keys(speed, input, 0.0D, scale, sneaks && place.edge);
                    if (leaps) {
                        keys(speed, input, (double) 0.2F, scale, sneaks && place.edge);
                    }
                }
            }
        }
    }

    /** Every key from every range, at one speed; {@code input}: how much of a key counts, {@code leap}: a jump's push. */
    private void keys(double speed, double input, double leap, double scale, boolean edge) {
        for (int k = 0; k < InputRun.FORWARD.length; k++) {
            double forward = InputRun.FORWARD[k] * input;
            double strafe = InputRun.STRAFE[k] * input;
            double by = speed / Math.max(1.0D, Math.sqrt(forward * forward + strafe * strafe));
            double ax = (strafe * cos - forward * sin) * by - leap * sin;
            double az = (forward * cos + strafe * sin) * by + leap * cos;
            double off = (k == 0 ? leap : by + leap) * unsure + HAIR;
            for (int i = 0; i < 8 * count; i += 8) {
                boolean restX = Math.max(-now[i + 4], now[i + 5]) < ZERO;
                sideX.move(now[i], now[i + 1], ((restX ? 0.0D : low(now[i + 4], hits)) + ax - off) * scale,
                        ((restX ? 0.0D : high(now[i + 5], hits)) + ax + off) * scale, to.x0, to.x1, place.westFace,
                        place.eastFace, edge);
                if (nextCount > 0 && !sideX.reaches()) {
                    continue;
                }
                boolean restZ = Math.max(-now[i + 6], now[i + 7]) < ZERO;
                sideZ.move(now[i + 2], now[i + 3], ((restZ ? 0.0D : low(now[i + 6], hits)) + az - off) * scale,
                        ((restZ ? 0.0D : high(now[i + 7], hits)) + az + off) * scale, to.z0, to.z1, place.northFace,
                        place.southFace, edge);
                keep();
            }
        }
    }

    /** The lowest motion the client starts the tick with: a small one is taken as 0, a hit slows it. */
    private static double low(double m, double hits) {
        double low = m > 0.0D ? m * hits : m;
        return low < ZERO && low > -ZERO ? Math.min(low, 0.0D) : low;
    }

    private static double high(double m, double hits) {
        return -low(-m, hits);
    }

    /** Each way of one axis with each of the other. */
    private void keep() {
        for (int a = 0; a < sideX.count; a++) {
            for (int b = 0; b < sideZ.count; b++) {
                double gap = Math.sqrt(sideX.gap[a] * sideX.gap[a] + sideZ.gap[b] * sideZ.gap[b]);
                least = Math.min(least, gap);
                if (gap == 0.0D) {
                    add(sideX.posLow[a], sideX.posHigh[a], sideZ.posLow[b], sideZ.posHigh[b], sideX.motionLow[a],
                            sideX.motionHigh[a], sideZ.motionLow[b], sideZ.motionHigh[b]);
                }
            }
        }
    }

    private void add(double x0, double x1, double z0, double z1, double mx0, double mx1, double mz0, double mz1) {
        int best = 0;
        for (int i = 0; i < 8 * nextCount; i += 8) {
            if (next[i] <= x0 && next[i + 1] >= x1 && next[i + 2] <= z0 && next[i + 3] >= z1 && next[i + 4] <= mx0
                    && next[i + 5] >= mx1 && next[i + 6] <= mz0 && next[i + 7] >= mz1) {
                return;
            }
            best = Math.abs(next[i + 4] - mx0) + Math.abs(next[i + 6] - mz0)
                    < Math.abs(next[best + 4] - mx0) + Math.abs(next[best + 6] - mz0) ? i : best;
        }
        if (nextCount < MAX) {
            set(next, 8 * nextCount++, x0, x1, z0, z1, mx0, mx1, mz0, mz1);
            return;
        }
        set(next, best, Math.min(next[best], x0), Math.max(next[best + 1], x1), Math.min(next[best + 2], z0),
                Math.max(next[best + 3], z1), Math.min(next[best + 4], mx0), Math.max(next[best + 5], mx1),
                Math.min(next[best + 6], mz0), Math.max(next[best + 7], mz1));
    }

    private static void set(double[] into, int i, double x0, double x1, double z0, double z1, double mx0, double mx1,
            double mz0, double mz1) {
        into[i] = x0;
        into[i + 1] = x1;
        into[i + 2] = z0;
        into[i + 3] = z1;
        into[i + 4] = mx0;
        into[i + 5] = mx1;
        into[i + 6] = mz0;
        into[i + 7] = mz1;
    }
}
