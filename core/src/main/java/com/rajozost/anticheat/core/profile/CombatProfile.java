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
        t.sessions = 1;
        return t;
    }
}
