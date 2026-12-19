package com.rajozost.anticheat.core.profile;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;


/**
 * Long-term combat profile of one player (staff information, never a check): how far the hits reach and how many
 * left clicks hit. A closet cheat that stays under every limit (reach 3.0 on every hit, an aura that never misses)
 * still moves these shares far from the server's other players, which {@link ProfileStore} compares across sessions.
 * See {@code docs/checks/profile.md}.
 *
 * <p>Outcome (F7, from 2026-12-17): what the fights gave, whatever the method. Left clicks in fights against a player
 * and the attacks among them, sorted by the opponent's distance, speed and the angle off the crosshair (a reach cheat
 * hits far, an aura hits fast targets and wide angles about as well as close ones). Built for FFA: a click without an
 * attack is put on the player nearest the crosshair within 6 blocks (the one it was aimed at, whoever was hit last),
 * and nothing depends on who hit whom first (knockback does not say from whom). Compared with the
 * player's own close-range accuracy and the server's players at the same ping by {@link OutcomeScore}.
 *
 * <p>One instance per session counts on the network thread; {@link #snapshot()} copies the counters (another thread
 * may read a count one hit behind, which a profile over thousands of hits does not notice). O(1) per packet, no
 * allocation.
 */
public final class CombatProfile implements AttackListener, PlayerContext.TickListener {

    /** Upper bounds of the reach buckets (blocks, the shortest legitimate ray); the last bucket is everything beyond. */
    public static final double[] REACH_EDGES = {2.0D, 2.5D, 2.8D, 2.9D, 3.0D};
    public static final int BUCKETS = REACH_EDGES.length + 1;
    /** Index of the 2.9-3.0 bucket: hits at the very end of vanilla reach. */
    public static final int EDGE_BUCKET = 4;
    /**
     * Upper bounds of the aim buckets (degrees between the yaw of a hit and the direction to the target's centre); the
     * last bucket is everything beyond. An aura aims at the centre; a hand rarely does.
     */
    public static final double[] AIM_EDGES = {1.0D, 3.0D, 10.0D};
    public static final int AIM_BUCKETS = AIM_EDGES.length + 1;
    /** Horizontal distances to the target that the aim is measured at (closer, a small turn sweeps many degrees). */
    static final double AIM_MIN_DISTANCE = 1.5D;
    static final double AIM_MAX_DISTANCE = 6.0D;
    /** Ticks after an attack that still count their left clicks as combat clicks. */
    static final int COMBAT_TICKS = 40;

    private final long[] reach = new long[BUCKETS];
    private long hits;
    private long combatClicks;
    private long combatAttacks;
    private long combatTicks;
    private final long[] aim = new long[AIM_BUCKETS];
    private int ticksSinceAttack = Integer.MAX_VALUE;
    /** Upper bounds of the outcome distance buckets (blocks, eye to the opponent's centre, horizontal). */
    public static final double[] OUT_DISTANCE = {2.5D, 3.2D};
    public static final int DISTANCES = OUT_DISTANCE.length + 1;
    /** Opponent speed (blocks per tick, horizontal) from which it counts as fast (sprinting or strafing). */
    public static final double FAST = 0.15D;
    /** Angle off the crosshair (degrees) from which a click counts as wide; measured at 1.5-6 blocks. */
    public static final double WIDE = 10.0D;
    /** Clicks farther than this from the opponent do not count for the outcome (not aimed at it). */
    static final double OUT_MAX = 6.0D;

    // Outcome counters: index [bucket][0 = clicks, 1 = attacks].
    private final long[][] byDistance = new long[DISTANCES][2];
    private final long[][] bySpeed = new long[2][2];
    private final long[][] byAngle = new long[2][2];
    private int opponent = Integer.MIN_VALUE;
    private double opponentX = Double.NaN;
    private double opponentZ;
    private double opponentSpeed;
    private int ticksSincePvp = Integer.MAX_VALUE;
    // The player nearest the crosshair on a click tick without an attack (FFA), found by forEach without allocation.
    private double pickSelfX;
    private double pickSelfZ;
    private double pickYaw;
    private double pickBest;
    private TrackedPlayer picked;
    private final java.util.function.Consumer<TrackedPlayer> pick = this::consider;

    // /ac margins: the longest shortest-ray and nearest point of hits that stayed within reach.
    private volatile double maxRayWithin;
    private volatile double maxPointWithin;

    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        if (a.status != AttackResult.Status.OK || a.spectatorPossible
                || a.reachLimit != AttackResult.SURVIVAL_REACH) {
            return;
        }
        ticksSinceAttack = 0;
        if (!a.mob) {
            ticksSincePvp = 0;
            if (a.targetId != opponent) {
                opponent = a.targetId;
                opponentX = Double.NaN;
                opponentSpeed = 0.0D;
            }
        }
        if (a.minRayDistance == Double.POSITIVE_INFINITY) {
            return;
        }
        aim(player, a);
        hits++;
        reach[bucket(a.minRayDistance)]++;
        if (a.minRayDistance <= a.reachLimit && a.minRayDistance > maxRayWithin) {
            maxRayWithin = a.minRayDistance;
        }
        if (a.minPointDistance <= a.reachLimit && a.minPointDistance > maxPointWithin) {
            maxPointWithin = a.minPointDistance;
        }
    }

    private void aim(PlayerContext player, AttackResult a) {
        TrackedPlayer t = player.entities().get(a.targetId);
        if (t == null || t.branchCount() == 0 || t.degraded() || !player.self().hasPosition()) {
            return;
        }
        double dx = t.branchX(0) - player.self().x();
        double dz = t.branchZ(0) - player.self().z();
        double d = Math.sqrt(dx * dx + dz * dz);
        if (d < AIM_MIN_DISTANCE || d > AIM_MAX_DISTANCE) {
            return;
        }
        double want = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
        aim[aimBucket(Math.abs(Math.IEEEremainder(a.curYaw - want, 360.0D)))]++;
    }

    /**
     * One fight tick's clicks, sorted by the distance, speed and angle of the player they were aimed at: the attacked
     * one when the tick has an attack, otherwise the player nearest the crosshair within {@link #OUT_MAX} blocks.
     */
    private void outcome(PlayerContext player, int clicks, int attacks) {
        if (!player.self().hasPosition()) {
            return;
        }
        TrackedPlayer t = player.entities().get(opponent);
        boolean known = t != null && t.branchCount() > 0 && !t.degraded();
        if (known) {
            double x = t.branchX(0);
            double z = t.branchZ(0);
            if (opponentX == opponentX) {
                double mx = x - opponentX;
                double mz = z - opponentZ;
                opponentSpeed = Math.sqrt(mx * mx + mz * mz);
            }
            opponentX = x;
            opponentZ = z;
        } else {
            opponentX = Double.NaN;
        }
        if (clicks == 0) {
            return;
        }
        if (attacks == 0) {
            pickSelfX = player.self().x();
            pickSelfZ = player.self().z();
            pickYaw = player.self().yaw();
            pickBest = Double.MAX_VALUE;
            picked = null;
            player.entities().forEach(pick);
            t = picked;
            picked = null;
            if (t == null) {
                return;
            }
        } else if (!known) {
            return;
        }
        double dx = t.branchX(0) - player.self().x();
        double dz = t.branchZ(0) - player.self().z();
        double d = Math.sqrt(dx * dx + dz * dz);
        if (d > OUT_MAX) {
            return;
        }
        count(byDistance[d < OUT_DISTANCE[0] ? 0 : d < OUT_DISTANCE[1] ? 1 : 2], clicks, attacks);
        if (t.entityId() == opponent && opponentX == opponentX) {
            count(bySpeed[opponentSpeed >= FAST ? 1 : 0], clicks, attacks);
        }
        if (d >= AIM_MIN_DISTANCE) {
            count(byAngle[off(dx, dz, player.self().yaw()) >= WIDE ? 1 : 0], clicks, attacks);
        }
    }

    private static double off(double dx, double dz, double yaw) {
        double want = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
        return Math.abs(Math.IEEEremainder(yaw - want, 360.0D));
    }

    /** {@link #pick}: keeps the player within {@link #OUT_MAX} blocks nearest the crosshair. */
    private void consider(TrackedPlayer t) {
        if (t.mobType() >= 0 || t.branchCount() == 0 || t.degraded()) {
            return;
        }
        double dx = t.branchX(0) - pickSelfX;
        double dz = t.branchZ(0) - pickSelfZ;
        if (dx * dx + dz * dz > OUT_MAX * OUT_MAX) {
            return;
        }
        double off = off(dx, dz, pickYaw);
        if (off < pickBest) {
            pickBest = off;
            picked = t;
        }
    }

    private static void count(long[] bucket, int clicks, int attacks) {
        bucket[0] += clicks;
        bucket[1] += Math.min(clicks, attacks);
    }

    static int aimBucket(double degrees) {
        for (int i = 0; i < AIM_EDGES.length; i++) {
            if (degrees < AIM_EDGES[i]) {
                return i;
            }
        }
        return AIM_EDGES.length;
    }

    static int bucket(double distance) {
        for (int i = 0; i < REACH_EDGES.length; i++) {
            if (distance < REACH_EDGES[i]) {
                return i;
            }
        }
        return REACH_EDGES.length;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (ticksSinceAttack <= COMBAT_TICKS) {
            // Clicks without digging or placing, and attack packets, while fighting: an aura's hit share is ~100%.
            // An attack without its swing (a held packet burst) still took a click.
            combatClicks += Math.max(player.clicksThisTick(), player.attacksThisTick());
            combatAttacks += player.attacksThisTick();
            combatTicks++;
        }
        if (ticksSinceAttack < Integer.MAX_VALUE) {
            ticksSinceAttack++;
        }
        if (ticksSincePvp <= COMBAT_TICKS) {
            outcome(player, Math.max(player.clicksThisTick(), player.attacksThisTick()), player.attacksThisTick());
        }
        if (ticksSincePvp < Integer.MAX_VALUE) {
            ticksSincePvp++;
        }
    }

    /** {@code /ac margins}: the longest shortest ray of a hit within reach (0 before one). */
    public double maxRayWithin() {
        return maxRayWithin;
    }

    /** {@code /ac margins}: the farthest nearest point of a hit within reach (0 before one). */
    public double maxPointWithin() {
        return maxPointWithin;
    }

    /** The counters so far, for the store or a command. */
    public ProfileTotals snapshot() {
        ProfileTotals t = new ProfileTotals();
        t.hits = hits;
        System.arraycopy(reach, 0, t.reach, 0, BUCKETS);
        t.combatClicks = combatClicks;
        t.combatAttacks = combatAttacks;
        t.combatTicks = combatTicks;
        System.arraycopy(aim, 0, t.aim, 0, AIM_BUCKETS);
        for (int i = 0; i < DISTANCES; i++) {
            t.distanceClicks[i] = byDistance[i][0];
            t.distanceHits[i] = byDistance[i][1];
        }
        for (int i = 0; i < 2; i++) {
            t.speedClicks[i] = bySpeed[i][0];
            t.speedHits[i] = bySpeed[i][1];
            t.angleClicks[i] = byAngle[i][0];
            t.angleHits[i] = byAngle[i][1];
        }
        t.sessions = 1;
        return t;
    }
}
