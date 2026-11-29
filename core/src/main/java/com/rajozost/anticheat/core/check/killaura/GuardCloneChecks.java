package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.PlayerCovers;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.function.Supplier;

/**
 * <b>KillAuraL</b>, the guard clone: while this player fights a protected player (a prison guard), the platform shows
 * only this player a copy of that guard, placed {@code depth} blocks straight behind it on the line from this player's
 * eye, with a little less health. Every line of sight from the eye to the clone enters the guard first, so a 1.8.9
 * client's {@code getMouseOver} always picks the guard; an aura that picks its target from the entity list (lowest
 * health, inside its FOV, not a friend) attacks the clone.
 *
 * <p>The clone moves once per client tick of this player. Its moves go through a {@link TrackedPlayer} like every
 * real player's, so a hit on it is judged against every position the client may have shown it at. A hit fails when
 * {@link PlayerCovers} proves that another player (normally the guard) took every line of sight from every possible
 * eye point to every such position first: what WallB proves for real targets. A hit with an open line passes.
 *
 * <p>Optional mode {@link Mode#BEHIND_ATTACKER}: the clone stands behind this player instead, judged like KillAuraK
 * (never within 90 degrees of the look in the ticks before, at least 120 on the last).
 *
 * <p>Network thread only. O(1) per tick while a clone is shown, nothing otherwise; allocates only when it judges a hit.
 */
public final class GuardCloneChecks implements PlayerContext.TickListener {

    /** Writes the clone's moves to this client (silently). Called on the network thread. */
    public interface Writer {
        void move(int entityId, int dx, int dy, int dz, float yaw, float pitch, boolean onGround);

        void teleport(int entityId, int fixedX, int fixedY, int fixedZ, float yaw, float pitch, boolean onGround);
    }

    public enum Mode { BEHIND_GUARD, BEHIND_ATTACKER }

    /** Hits this long after the removal still count (the destroy travels with the ping). */
    static final long LATE_NANOS = 2_000_000_000L;
    /** Blocks behind this player's feet in {@link Mode#BEHIND_ATTACKER}. */
    static final double ATTACKER_DISTANCE = 2.2D;
    static final double HIDDEN_ANGLE = 90.0D;
    static final double LAST_ANGLE = 120.0D;
    /** Ticks of angles kept for {@link Mode#BEHIND_ATTACKER}. */
    static final int ANGLE_TICKS = 10;
    /** Closer than this (horizontally, eye to guard) the line is too steep to place the clone. */
    static final double MIN_DISTANCE = 0.6D;
    private static final double HALF_HEIGHT = 0.9D;
    private static final double BORDER = Aabb.COLLISION_BORDER;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final EntityWallChecks wallB;
    private final EntityWallChecks.Occluders occluders;
    private final SubCheck check = new SubCheck(CheckType.KILLAURA_L);
    private final PlayerCovers covers = new PlayerCovers();
    private final Aabb box = new Aabb();
    private final Vec3 look = new Vec3();
    private final double[] place = new double[3];
    private final double[] angles = new double[ANGLE_TICKS];

    private Writer writer;
    private Mode mode = Mode.BEHIND_GUARD;
    private double depth;
    private boolean active;
    private int cloneId = Integer.MIN_VALUE;
    private int guardId = -1;
    private TrackedPlayer model;
    private long removedAt = Long.MIN_VALUE;
    private float guardYaw;
    private float guardPitch;
    private boolean guardOnGround = true;
    private float sentYaw = Float.NaN;
    private float sentPitch = Float.NaN;
    private int angleCount;
    private int angleNext;
    private long wallBFailuresAtSpawn;
    private long hitsThisClone;
    /** A staff test: hits are judged and counted even with KillAuraL off, but never reported. */
    private boolean test;

    private volatile long clones;
    private volatile long hits;
    private volatile long judged;
    private volatile long openHits;
    private volatile long wallConfirmed;
    private volatile long wallGaps;
    private volatile long wallWithoutHit;
    private volatile long provenHidden;

    public GuardCloneChecks(Supplier<CheckConfig> config, ViolationSink sink, EntityWallChecks wallB,
                            EntityWallChecks.Occluders occluders) {
        this.config = config;
        this.sink = sink;
        this.wallB = wallB;
        this.occluders = occluders;
    }

    // ---- placement --------------------------------------------------------------------------------------------------

    /**
     * Where the clone stands now (feet), into {@code out}; false if unknown (no position or look, guard not tracked,
     * eye too close to the guard). Behind the guard: the guard's box scaled about the eye by
     * {@code s = (L + depth) / L} (L: horizontal eye-guard distance) contains a same-sized box at the scaled centre,
     * so every line from the eye to the clone passes through the guard first. With the eye inside the guard's
     * height the clone keeps the guard's feet height (still contained); otherwise it sits on the scaled centre line.
     */
    public boolean place(PlayerContext player, Mode mode, double depth, int guardId, double[] out) {
        SelfState self = player.self();
        if (!self.hasPosition() || !self.hasLook()) {
            return false;
        }
        double ex = self.x();
        double ey = self.y() + (self.sneaking() ? SelfState.EYE_HEIGHT_SNEAKING : SelfState.EYE_HEIGHT);
        double ez = self.z();
        if (mode == Mode.BEHIND_ATTACKER) {
            double yawRad = Math.toRadians(self.yaw());
            out[0] = ex + Math.sin(yawRad) * ATTACKER_DISTANCE;
            out[1] = self.y();
            out[2] = ez - Math.cos(yawRad) * ATTACKER_DISTANCE;
            return true;
        }
        TrackedPlayer guard = player.entities().get(guardId);
        if (guard == null) {
            return false;
        }
        return behindGuard(ex, ey, ez, guard.serverX(), guard.serverY(), guard.serverZ(), depth, out);
    }

    /** {@link #place} for {@link Mode#BEHIND_GUARD}, from the eye and the guard's feet. */
    static boolean behindGuard(double ex, double ey, double ez, double gx, double gy, double gz, double depth,
                               double[] out) {
        double hx = gx - ex;
        double hz = gz - ez;
        double l = Math.sqrt(hx * hx + hz * hz);
        if (l < MIN_DISTANCE) {
            return false;
        }
        out[0] = gx + hx / l * depth;
        out[2] = gz + hz / l * depth;
        if (ey >= gy - BORDER && ey <= gy + 2.0D * HALF_HEIGHT + BORDER) {
            out[1] = gy;
        } else {
            double s = (l + depth) / l;
            out[1] = ey + s * (gy + HALF_HEIGHT - ey) - HALF_HEIGHT;
        }
        return true;
    }

    // ---- lifecycle (platform, network thread) -----------------------------------------------------------------------

    /**
     * The platform wrote the clone's spawn at {@code fixed*} (1/32 block) with the guard's look. {@code seqBefore} is
     * the last own transaction written before the spawn.
     */
    public void spawned(PlayerContext player, int entityId, int guardId, Mode mode, double depth, int fixedX,
                        int fixedY, int fixedZ, float yaw, float pitch, Writer writer) {
        finish();
        this.writer = writer;
        this.mode = mode;
        this.depth = depth;
        this.cloneId = entityId;
        this.guardId = guardId;
        this.model = new TrackedPlayer(entityId, fixedX, fixedY, fixedZ, player.latency().sentSequence());
        this.active = true;
        this.removedAt = Long.MIN_VALUE;
        this.guardYaw = yaw;
        this.guardPitch = pitch;
        this.sentYaw = yaw;
        this.sentPitch = pitch;
        this.angleCount = 0;
        this.angleNext = 0;
        this.hitsThisClone = 0;
        this.test = false;
        this.wallBFailuresAtSpawn = wallB == null ? 0 : wallB.failures();
        clones++;
    }

    /** Marks the current clone as a staff test ({@link #provenHidden} counts its proofs; nothing is reported). */
    public void markTest() {
        test = true;
    }

    /** The guard's look and ground flag, from the server's packets about it to this client. */
    public void guardLook(float yaw, float pitch, boolean onGround) {
        guardYaw = yaw;
        guardPitch = pitch;
        guardOnGround = onGround;
    }

    public void guardGround(boolean onGround) {
        guardOnGround = onGround;
    }

    /** The platform wrote the destroy of clone {@code entityId} (ignored for an older clone than the current one). */
    public void removed(long nanos, int entityId) {
        if (active && entityId == cloneId) {
            finish();
            active = false;
            removedAt = nanos;
        }
    }

    private void finish() {
        if (active && hitsThisClone == 0 && wallB != null && wallB.failures() > wallBFailuresAtSpawn) {
            // WallB failed on real targets while a clone stood ready and the aura never took it: an aura that ray
            // traces (it hits what is in front), or a WallB false positive worth a look.
            wallWithoutHit++;
        }
        if (active && hitsThisClone == 0 && !test) {
            CheckSettings s = config.get().get(CheckType.KILLAURA_L);
            check.pass(s);
        }
    }

    public boolean active() {
        return active;
    }

    public int cloneId() {
        return cloneId;
    }

    public int guardId() {
        return active ? guardId : -1;
    }

    /** True for the clone's entity id while hits on it are still judged. */
    public boolean isClone(int entityId, long nanos) {
        return entityId == cloneId && (active || removedAt != Long.MIN_VALUE && nanos - removedAt <= LATE_NANOS);
    }

    // ---- ticks ------------------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (!active) {
            return;
        }
        model.tick(player.latency().ackedSequence());
        if (mode == Mode.BEHIND_ATTACKER) {
            recordAngle(player.self());
        }
        if (!place(player, mode, depth, guardId, place)) {
            return;
        }
        int fx = fixed(place[0]);
        int fy = fixed(place[1]);
        int fz = fixed(place[2]);
        int dx = fx - model.serverFixedX();
        int dy = fy - model.serverFixedY();
        int dz = fz - model.serverFixedZ();
        float yaw = mode == Mode.BEHIND_ATTACKER ? player.self().yaw() : guardYaw;
        float pitch = mode == Mode.BEHIND_ATTACKER ? 0.0F : guardPitch;
        boolean turned = rotationByte(yaw) != rotationByte(sentYaw) || rotationByte(pitch) != rotationByte(sentPitch);
        if (dx == 0 && dy == 0 && dz == 0 && !turned) {
            return;
        }
        long seq = player.latency().sentSequence();
        if (dx >= -128 && dx <= 127 && dy >= -128 && dy <= 127 && dz >= -128 && dz <= 127) {
            writer.move(cloneId, dx, dy, dz, yaw, pitch, guardOnGround);
            model.onRelativeMove(dx, dy, dz, seq);
        } else {
            writer.teleport(cloneId, fx, fy, fz, yaw, pitch, guardOnGround);
            model.onTeleport(fx, fy, fz, seq);
        }
        sentYaw = yaw;
        sentPitch = pitch;
    }

    /** 1/32-block fixed point as the 1.8 server encodes entity positions ({@code MathHelper.floor_double}). */
    public static int fixed(double blocks) {
        return (int) Math.floor(blocks * 32.0D);
    }

    private static int rotationByte(float degrees) {
        return Float.isNaN(degrees) ? Integer.MIN_VALUE : (byte) (int) (degrees * 256.0F / 360.0F);
    }

    private void recordAngle(SelfState self) {
        if (!self.hasPosition() || !self.hasLook()) {
            angleCount = 0;
            return;
        }
        double eye = self.y() + (self.sneaking() ? SelfState.EYE_HEIGHT_SNEAKING : SelfState.EYE_HEIGHT);
        double dx = model.serverX() - self.x();
        double dy = model.serverY() + HALF_HEIGHT - eye;
        double dz = model.serverZ() - self.z();
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double angle = 0.0D;
        if (len > 1.0E-6D) {
            LookVector.vanilla(self.yaw(), self.pitch(), look);
            double cos = (look.x * dx + look.y * dy + look.z * dz) / len;
            angle = Math.toDegrees(Math.acos(Math.max(-1.0D, Math.min(1.0D, cos))));
        }
        angles[angleNext] = angle;
        angleNext = (angleNext + 1) % ANGLE_TICKS;
        if (angleCount < ANGLE_TICKS) {
            angleCount++;
        }
    }

    // ---- hits -------------------------------------------------------------------------------------------------------

    /** This player attacked the clone ({@link #isClone} was true). */
    /**
     * This player attacked the clone ({@link #isClone} was true). True if the hit must be dropped: proven hidden
     * behind a player (no vanilla client sends it), behind-attacker mode, or no model. False if a vanilla client
     * could have had the clone under its crosshair (an open line, or not judged): the platform then gives the hit to
     * the guard, so a legit player who catches the clone peeking out never loses a hit.
     */
    public boolean cloneAttacked(PlayerContext player, long nanos) {
        hits++;
        hitsThisClone++;
        CheckSettings s = config.get().get(CheckType.KILLAURA_L);
        if (model == null) {
            return true;
        }
        if (mode == Mode.BEHIND_ATTACKER) {
            if (s.enabled || test) {
                judgeBehindAttacker(player, test ? s.withEnabled(false) : s);
            }
            return true;
        }
        if (!s.enabled && !test) {
            return false;
        }
        if (test) {
            s = s.withEnabled(false);
        }
        SelfState self = player.self();
        if (!self.hasPosition()) {
            return false;
        }
        double[] eye = WallChecks.eyeBox(self);
        double[][] targets = cloneBoxes();
        int outcome = hiddenBehindGuard(player, eye, targets);
        if (outcome == PlayerCovers.PASS) {
            // Not proven by the guard alone: another player, or WallB's plane proof, may still cover every line.
            outcome = covers.hiddenBehind(player, cloneId, eye, targets, occluders, true);
        }
        if (outcome == PlayerCovers.SKIP || outcome == PlayerCovers.EYE_INSIDE) {
            return false;
        }
        judged++;
        if (outcome == PlayerCovers.PASS) {
            openHits++;
            if (!test) {
                check.pass(s);
            }
            return false;
        }
        provenHidden++;
        if (test) {
            return true;
        }
        boolean wallToo = wallB != null && wallB.lastFailureNanos() != Long.MIN_VALUE
                && Math.abs(nanos - wallB.lastFailureNanos()) <= 1_000_000_000L;
        if (wallToo) {
            wallConfirmed++;
        } else {
            wallGaps++;
        }
        String cover = outcome == guardId ? "the guard" : "player #" + outcome;
        check.fail(player, s, sink, 1.0D, String.format("attacked a guard clone shown only to it, hidden behind %s"
                        + " on every line of sight (%s), %d clone hits", cover,
                wallToo ? "WallB also failed within 1 s" : "WallB did not fail: Wall gap", hitsThisClone));
        return true;
    }

    private void judgeBehindAttacker(PlayerContext player, CheckSettings s) {
        if (angleCount < 2) {
            return;
        }
        int last = (angleNext - 1 + ANGLE_TICKS) % ANGLE_TICKS;
        double minBefore = Double.MAX_VALUE;
        for (int i = 1; i < angleCount; i++) {
            minBefore = Math.min(minBefore, angles[(last - i + ANGLE_TICKS) % ANGLE_TICKS]);
        }
        double lastAngle = angles[last];
        judged++;
        if (minBefore < HIDDEN_ANGLE || lastAngle < LAST_ANGLE) {
            openHits++;
            if (!test) {
                check.pass(s);
            }
            return;
        }
        provenHidden++;
        if (test) {
            return;
        }
        check.fail(player, s, sink, 1.0D, String.format("attacked a guard clone shown only to it behind its back,"
                + " %.0f degrees off its look on the last tick and never in view", lastAngle));
    }

    /**
     * {@link #guardId} if the guard takes every line of sight from every point of {@code eye} to every point of every
     * box in {@code targets} first, {@link PlayerCovers#EYE_INSIDE} if the eye may be inside the guard, else
     * {@link PlayerCovers#PASS}. Exact for convex sets, so it also proves views at any angle (WallB's axis planes need
     * the cover between the eye and the target along an axis, which a clone overlapping the guard's box at an angle is
     * not): the cover C is the part of the guard's box (grown by the border) every candidate position shares, shrunk
     * by {@link com.rajozost.anticheat.core.combat.AttackGeometry#NUMERIC_SLACK}. For a fixed target point t the eyes
     * whose segment to t passes through C form the convex set {t + k (c - t) : c in C, k >= 1}, so the whole eye box
     * lies in it when its 8 corners do; then for every eye e all 8 corners of the target lie in e's (likewise convex)
     * shadow of C, so the whole target does. 64 segment tests per target box, no allocation.
     */
    private int hiddenBehindGuard(PlayerContext player, double[] eye, double[][] targets) {
        TrackedPlayer guard = player.entities().get(guardId);
        long acked = player.latency().ackedSequence();
        if (guard == null || guard.branchCount() == 0 || !guard.spawnedOnClient(acked) || guard.destroyWritten()
                || guard.degraded() || player.riding().possiblyRiding(guardId, acked)
                || occluders.unreliable(guardId)) {
            return PlayerCovers.PASS;
        }
        double c0 = Double.NEGATIVE_INFINITY;
        double c1 = Double.NEGATIVE_INFINITY;
        double c2 = Double.NEGATIVE_INFINITY;
        double c3 = Double.POSITIVE_INFINITY;
        double c4 = Double.POSITIVE_INFINITY;
        double c5 = Double.POSITIVE_INFINITY;
        double slack = com.rajozost.anticheat.core.combat.AttackGeometry.NUMERIC_SLACK;
        for (int b = 0; b < guard.branchCount(); b++) {
            double r = guard.branchRadius(b);
            guard.branchBox(b, box).expand(r + BORDER + slack);
            if (eye[0] <= box.maxX && eye[3] >= box.minX && eye[1] <= box.maxY && eye[4] >= box.minY
                    && eye[2] <= box.maxZ && eye[5] >= box.minZ) {
                return PlayerCovers.EYE_INSIDE;
            }
            guard.branchBox(b, box).expand(BORDER - r - slack);
            c0 = Math.max(c0, box.minX);
            c1 = Math.max(c1, box.minY);
            c2 = Math.max(c2, box.minZ);
            c3 = Math.min(c3, box.maxX);
            c4 = Math.min(c4, box.maxY);
            c5 = Math.min(c5, box.maxZ);
        }
        if (c0 >= c3 || c1 >= c4 || c2 >= c5) {
            return PlayerCovers.PASS;
        }
        for (double[] t : targets) {
            for (int i = 0; i < 8; i++) {
                double ex = eye[(i & 1) == 0 ? 0 : 3];
                double ey = eye[(i & 2) == 0 ? 1 : 4];
                double ez = eye[(i & 4) == 0 ? 2 : 5];
                for (int j = 0; j < 8; j++) {
                    double tx = t[(j & 1) == 0 ? 0 : 3];
                    double ty = t[(j & 2) == 0 ? 1 : 4];
                    double tz = t[(j & 4) == 0 ? 2 : 5];
                    if (!segmentHits(ex, ey, ez, tx - ex, ty - ey, tz - ez, c0, c1, c2, c3, c4, c5)) {
                        return PlayerCovers.PASS;
                    }
                }
            }
        }
        return guardId;
    }

    /** True if the segment from (x, y, z) to (x + dx, ...) meets the box. */
    static boolean segmentHits(double x, double y, double z, double dx, double dy, double dz, double minX,
                               double minY, double minZ, double maxX, double maxY, double maxZ) {
        double lo = 0.0D;
        double hi = 1.0D;
        if (Math.abs(dx) < 1.0E-12D) {
            if (x < minX || x > maxX) {
                return false;
            }
        } else {
            double a = (minX - x) / dx;
            double b = (maxX - x) / dx;
            lo = Math.max(lo, Math.min(a, b));
            hi = Math.min(hi, Math.max(a, b));
        }
        if (Math.abs(dy) < 1.0E-12D) {
            if (y < minY || y > maxY) {
                return false;
            }
        } else {
            double a = (minY - y) / dy;
            double b = (maxY - y) / dy;
            lo = Math.max(lo, Math.min(a, b));
            hi = Math.min(hi, Math.max(a, b));
        }
        if (Math.abs(dz) < 1.0E-12D) {
            if (z < minZ || z > maxZ) {
                return false;
            }
        } else {
            double a = (minZ - z) / dz;
            double b = (maxZ - z) / dz;
            lo = Math.max(lo, Math.min(a, b));
            hi = Math.min(hi, Math.max(a, b));
        }
        return lo <= hi;
    }

    /** Each candidate box at which the client may show the clone, grown by the collision border. */
    private double[][] cloneBoxes() {
        int n = model.branchCount();
        double[][] targets = new double[n][];
        for (int c = 0; c < n; c++) {
            model.branchBox(c, box).expand(model.branchRadius(c) + BORDER
                    + com.rajozost.anticheat.core.combat.AttackGeometry.NUMERIC_SLACK);
            targets[c] = new double[]{box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ};
        }
        return targets;
    }

    // ---- counters ---------------------------------------------------------------------------------------------------

    public long clones() {
        return clones;
    }

    public long hits() {
        return hits;
    }

    public long judged() {
        return judged;
    }

    /** Hits judged with a line of sight open (passes). */
    public long openHits() {
        return openHits;
    }

    /** Failures with a WallB failure within 1 s: two independent proofs. */
    public long wallConfirmed() {
        return wallConfirmed;
    }

    /** Failures without a WallB failure within 1 s: hits through players WallB has not caught. */
    public long wallGaps() {
        return wallGaps;
    }

    /** Clones never hit while WallB failed during their life (ray-tracing aura, or a WallB false positive). */
    public long wallWithoutHit() {
        return wallWithoutHit;
    }

    /** Hits proven impossible for a vanilla client (hidden behind the guard, or behind the back), tests included. */
    public long provenHidden() {
        return provenHidden;
    }

    public long failures() {
        return check.failures();
    }

    public int violations() {
        return check.violations();
    }

    public double buffer() {
        return check.buffer();
    }
}
