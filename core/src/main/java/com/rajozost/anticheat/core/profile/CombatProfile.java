package com.rajozost.anticheat.core.profile;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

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
    /** Ticks after an attack that still count their left clicks as combat clicks. */
    static final int COMBAT_TICKS = 40;

    private final long[] reach = new long[BUCKETS];
    private long hits;
    private long combatClicks;
    private long combatAttacks;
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
        hits++;
        reach[bucket(a.minRayDistance)]++;
        if (a.minRayDistance <= a.reachLimit && a.minRayDistance > maxRayWithin) {
            maxRayWithin = a.minRayDistance;
        }
        if (a.minPointDistance <= a.reachLimit && a.minPointDistance > maxPointWithin) {
            maxPointWithin = a.minPointDistance;
        }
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
        t.sessions = 1;
        return t;
    }
}
