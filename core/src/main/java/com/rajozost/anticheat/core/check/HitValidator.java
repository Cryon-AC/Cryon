package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

import java.util.function.Supplier;

/**
 * Server-side hit validation: the verdict on every attack the moment its tick ends, so the platform can hold the
 * attack until then and let only hits that connect reach the server. Runs on the player's network thread as an
 * {@link AttackListener}, next to {@link CombatChecks}.
 *
 * <p>An attack is refused when no legitimate interpretation of it connects ({@link AttackResult} already holds the most
 * favourable one: every eye, rotation and target candidate): the nearest point of the target is beyond reach (ReachB),
 * every ray that enters the box enters it beyond reach (ReachA, or HitboxB's grown box), or no ray enters it at all
 * (HitboxA). Each rule uses its check's margin and is off while that check is disabled. One failed attack is enough:
 * no buffer, since a legitimate client never fails any of them (corpus: 0 legit failures). A target whose
 * reconstruction lost updates (DEGRADED) is refused by ReachB alone, on the box of every position the client can show
 * (since 2026-12-20), and so is an attack while the attacker or the target may ride (VEHICLE), on where the vehicles'
 * tracked positions put the riders (since 2026-12-21). Other attacks that cannot be evaluated (status other than OK, spectator mode) are allowed.
 */
public final class HitValidator implements AttackListener {

    /** The attack connects, or cannot be judged. */
    public static final int ALLOW = 0;
    /** The target was beyond reach (nearest point, or every ray entering the box). */
    public static final int REACH = 1;
    /** The look ray missed the box. */
    public static final int HITBOX = 2;
    /** Only positions the target left before the attacker's ping window explains connect (BacktrackE). */
    public static final int BACKTRACK = 3;
    /**
     * {@link #BACKTRACK} on a world over a second old: the client had left own transactions unanswered for that long beyond
     * its floor, or the attack cannot be judged otherwise (a teleport it never acknowledged leaves no attacker state, or no
     * floor is left for BacktrackE). A line that was dead for that long costs an honest player such a hit, too.
     */
    public static final int STALLED = 4;
    /** No verdict is known for this attack. */
    public static final int UNKNOWN = -1;

    /** Verdicts remembered; more than the attacks one held tick can carry. Power of two. */
    private static final int CAPACITY = 64;

    private final Supplier<CheckConfig> config;
    private final long[] serials = new long[CAPACITY];
    private final byte[] verdicts = new byte[CAPACITY];
    private long refusedReach;
    private long refusedHitbox;
    private long refusedBacktrack;
    private long refusedStalled;

    public HitValidator(Supplier<CheckConfig> config) {
        this.config = config;
        java.util.Arrays.fill(serials, -1L);
    }

    /** Hits on mobs are validated like hits on players (Reach/Hitbox rules, and BacktrackE since 2026-12-20). */
    @Override
    public boolean acceptsMobs() {
        return true;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        int v = verdict(config.get(), a);
        int slot = (int) (a.serial & (CAPACITY - 1));
        serials[slot] = a.serial;
        verdicts[slot] = (byte) v;
        if (v == REACH) {
            refusedReach++;
        } else if (v == HITBOX) {
            refusedHitbox++;
        } else if (v == BACKTRACK) {
            refusedBacktrack++;
        } else if (v == STALLED) {
            refusedStalled++;
        }
    }

    /** No verdict refuses {@code a}, and nothing that comes after it changes that; false for null. */
    public boolean passes(AttackResult a) {
        return a != null && verdict(config.get(), a) == ALLOW;
    }

    /**
     * The verdict on attack {@code serial} ({@link AttackResult#serial}), or {@link #UNKNOWN}. Read on the connection's
     * network thread (the platform's hit hold releases a tick's attacks right after its flying packet resolved them),
     * the thread that writes it: no publication needed. A hold carries at most 16 attacks, the table holds 64.
     */
    public int verdictFor(long serial) {
        int slot = (int) (serial & (CAPACITY - 1));
        return serials[slot] == serial ? verdicts[slot] : UNKNOWN;
    }

    /** {@link #REACH}, {@link #HITBOX}, {@link #BACKTRACK} or {@link #STALLED} if no legitimate interpretation of {@code a} connects, else {@link #ALLOW}. */
    public static int verdict(CheckConfig cfg, AttackResult a) {
        // Only attacks nothing else can judge: no attacker state (a teleport the stalled client never acknowledged), or
        // no BacktrackE window (no floor left). A judged attack keeps the verdict below, as for a legit frozen downlink; a
        // fresh view with nothing new to show is judged, too: the first hit after a freeze in the middle of a tick.
        double backtrack = backtrackExcess(a);
        if (a.answersStalled && cfg.get(CheckType.BACKTRACK_E).enabled
                && (a.status != AttackResult.Status.OK || a.spectatorPossible || a.floorNanos < 0)) {
            return STALLED;
        }
        if (a.status == AttackResult.Status.HELD && !a.spectatorPossible) {
            // Acknowledgements held back beyond the window: judged on the fresh view only (BacktrackE).
            return fails(cfg, CheckType.BACKTRACK_E, backtrack) ? held(a) : ALLOW;
        }
        if ((a.status == AttackResult.Status.DEGRADED || a.status == AttackResult.Status.UNAIMED
                || a.status == AttackResult.Status.VEHICLE) && !a.spectatorPossible) {
            // Every box the client can show is beyond reach (review 2026-12-20: degraded targets were always allowed;
            // review 2026-12-21: so was every attack while the attacker or the target rode); an unaimed attack is
            // judged in any direction. NaN: not boundable.
            return fails(cfg, CheckType.REACH_B, a.minPointDistance - a.reachLimit) ? REACH : ALLOW;
        }
        if (a.status != AttackResult.Status.OK || a.spectatorPossible) {
            return ALLOW;
        }
        if (fails(cfg, CheckType.REACH_B, a.minPointDistance - a.reachLimit)) {
            return REACH;
        }
        if (a.minRayDistance == Double.POSITIVE_INFINITY) {
            return fails(cfg, CheckType.HITBOX_A, a.requiredExpansion) ? HITBOX : ALLOW;
        }
        // Rays enter the box, but only beyond reach: longer reach or a grown box; either way no legit hit.
        if (fails(cfg, CheckType.REACH_A, a.minRayDistance - a.reachLimit)
                || fails(cfg, CheckType.HITBOX_B, a.reachExpansion)) {
            return a.reachExpansion > 0 && a.minPointDistance <= a.reachLimit ? HITBOX : REACH;
        }
        // A client that answered everything just before the hit may be one whose lost segment just came in: such hits
        // only count for BacktrackE, unless it holds its answers more often than a line does.
        return (a.answersHeld || a.heldOften) && fails(cfg, CheckType.BACKTRACK_E, backtrack) ? held(a) : ALLOW;
    }

    private static int held(AttackResult a) {
        return a.answersStalled ? STALLED : BACKTRACK;
    }

    /**
     * BacktrackE's magnitude: how far beyond reach the hit lands on the positions the target had within the attacker's
     * ping window ({@link AttackResult#freshRayDistance}; infinite if the look misses all of them), or NaN when the
     * client's view was not held back beyond that window (on a slow line also while its calm jitter is unknown, see
     * {@link FreshWindow#highFloorNanos}). Only meaningful for a hit that connects on the client's own view.
     */
    public static double backtrackExcess(AttackResult a) {
        if (a.freshRayDistance != a.freshRayDistance || a.floorNanos < 0) {
            return Double.NaN;
        }
        return a.freshRayDistance - a.freshReachLimit;
    }

    private static boolean fails(CheckConfig cfg, CheckType type, double magnitude) {
        CheckSettings s = cfg.get(type);
        return s.enabled && magnitude > s.margin;
    }

    public long refusedReach() {
        return refusedReach;
    }

    public long refusedHitbox() {
        return refusedHitbox;
    }

    public long refusedBacktrack() {
        return refusedBacktrack;
    }

    /** Attacks refused on a world over a second old ({@link #STALLED}). */
    public long refusedStalled() {
        return refusedStalled;
    }
}
