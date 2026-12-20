package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.MobSizes;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * ReachA, ReachB, ReachC, HitboxA, HitboxB and BacktrackE for one player. Runs on the player's network thread as an {@link AttackListener}.
 *
 * <p>All four use {@link AttackResult}, which already holds the most favourable legitimate interpretation of the
 * attack, so a legitimate client fails none of them; any legitimate failure is a model bug, not a threshold to raise.
 * Attacks that could not be evaluated (status other than OK) and attacks while the client may be in spectator mode
 * are skipped without changing buffers; a degraded target (lost updates) only fails ReachB, when even the box of every
 * position the client can show is beyond reach (since 2026-12-20).
 *
 * <h2>Reach or hitbox</h2>
 * A hit whose look ray enters the vanilla box only beyond reach, while the box's nearest point is within reach, is
 * explained equally well by longer reach and by a grown box (Hitboxes): the client ray-traces the grown box against the
 * unchanged 3.0. Only two kinds of hit tell them apart: a nearest point beyond reach needs longer reach (a box grown
 * around the target is never nearer than reach when it is hit within reach), and a ray that misses the box needs a
 * grown box. Such an ambiguous hit therefore goes to ReachA only if the player made a hit that only reach explains
 * within the last {@link #REACH_EVIDENCE_ATTACKS} evaluated attacks, and to HitboxB otherwise. The check it does not
 * go to leaves its buffer unchanged.
 *
 * <h2>Edge hits (HitboxC)</h2>
 * HitboxA/B judge each hit on the union of every legitimate interpretation and forgive growth up to their margin. A
 * Hitboxes cheat with a small value lands most of its outside hits in exactly that slack. HitboxC counts, over time, two
 * kinds of edge hit: growth above its own margin but within the HitboxA/B margin, and a hit within reach only through a
 * look interpretation (yaw source x trig implementation, {@link AttackResult#reachInterpretations}) that the player's
 * own hits in this and the previous {@link #INTERPRETATION_BLOCK} hits have ruled out. A client aims with one fixed
 * interpretation, so a legitimate player's hits always share one; the block lets a client that switches (OptiFine fast
 * math toggled) settle again. All legit traces: 0 edge hits of either kind.
 */
public final class CombatChecks implements AttackListener, PlayerContext.InteractListener {

    /** Magnitude at which a failed attack gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT = 0.25D;
    /**
     * How many evaluated attacks a hit that only longer reach explains keeps ambiguous hits attributed to ReachA. Reach
     * cheats in the corpus make such hits about as often as ambiguous ones; a Hitboxes cheat never makes them.
     */
    static final int REACH_EVIDENCE_ATTACKS = 20;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private static final CheckType[] TYPES = {CheckType.REACH_A, CheckType.REACH_B, CheckType.HITBOX_A,
            CheckType.HITBOX_B, CheckType.HITBOX_C, CheckType.BACKTRACK_E, CheckType.REACH_C, CheckType.MISPLACE_A,
            CheckType.MISPLACE_B, CheckType.HITBOX_D};
    /** Index into {@link #checks} by {@link CheckType#ordinal()}; -1 for a check this class does not judge. */
    private static final int[] INDEX = new int[CheckType.values().length];

    static {
        Arrays.fill(INDEX, -1);
        for (int i = 0; i < TYPES.length; i++) {
            INDEX[TYPES[i].ordinal()] = i;
        }
    }

    private final SubCheck[] checks = SubCheck.of(TYPES);
    private long evaluatedAttacks;
    /** {@link #evaluatedAttacks} at the latest hit whose nearest point was beyond reach; far in the past if none. */
    private long lastReachOnlyAttack = Long.MIN_VALUE / 2;

    /** Hits within reach per interpretation block of HitboxC (see class comment). */
    static final int INTERPRETATION_BLOCK = 64;
    private static final int ALL_INTERPRETATIONS = (1 << AttackGeometry.INTERPRETATIONS) - 1;
    /** Interpretations every hit within reach of the previous / current block allowed. */
    private int previousInterpretations = ALL_INTERPRETATIONS;
    private int currentInterpretations = ALL_INTERPRETATIONS;
    private int blockHits;

    /** False for Via-translated clients: their aim interpretations are not the 1.8.9 ones HitboxC relies on. */
    private final boolean judgeEdges;

    public CombatChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, true);
    }

    public CombatChecks(Supplier<CheckConfig> config, ViolationSink sink, boolean judgeEdges) {
        this.config = config;
        this.sink = sink;
        this.judgeEdges = judgeEdges;
    }

    /** ReachA/B and HitboxA/B judge hits on mobs too (their 1.8.9 box, {@code MobSizes}); HitboxC only players. */
    @Override
    public boolean acceptsMobs() {
        return true;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        if (a.status == AttackResult.Status.HELD && !a.spectatorPossible) {
            // Acknowledgements held back beyond the window (a spawn or a teleport): only the fresh view says what the
            // client can have shown, so only BacktrackE judges.
            double held = HitValidator.backtrackExcess(a);
            if (held == held) {
                judge(player, config.get(), CheckType.BACKTRACK_E, held, a, held > 0 ? String.format(
                        "hit with its answers held %.0fms over the %.0fms floor (window +%.0fms, %s not answered): "
                                + "%s on the target's positions within the window",
                        a.heldNanos / 1e6, a.floorNanos / 1e6, a.windowNanos / 1e6,
                        a.mob ? "a mob's spawn or a teleport" : "a spawn or a teleport",
                        a.freshRayDistance == Double.POSITIVE_INFINITY ? "misses"
                                : String.format("ray %.3f", a.freshRayDistance)) : null);
            }
            return;
        }
        if (a.status == AttackResult.Status.DEGRADED && !a.spectatorPossible) {
            // Lost updates: only ReachB, on the box of every position the client can show. A coarse bound, so a hit
            // within it says nothing and leaves the buffer as it is.
            double excess = a.minPointDistance - a.reachLimit;
            CheckConfig cfg = config.get();
            if (excess > cfg.get(CheckType.REACH_B).margin) {
                judge(player, cfg, CheckType.REACH_B, excess, a, String.format(
                        "nearest point %.3f > %.1f on every position the client can show (its view lost updates)",
                        a.minPointDistance, a.reachLimit));
            }
            return;
        }
        if (a.status != AttackResult.Status.OK || a.spectatorPossible) {
            return;
        }
        evaluatedAttacks++;
        CheckConfig cfg = config.get();

        double pointExcess = a.minPointDistance - a.reachLimit;
        if (pointExcess > 0) {
            lastReachOnlyAttack = evaluatedAttacks;
        }
        boolean rayHits = a.minRayDistance != Double.POSITIVE_INFINITY;
        // Ray hits only beyond reach, nearest point within: longer reach or a grown box (see class comment).
        boolean ambiguous = rayHits && a.minRayDistance > a.reachLimit && pointExcess <= 0;
        boolean reachShown = evaluatedAttacks - lastReachOnlyAttack <= REACH_EVIDENCE_ATTACKS;
        boolean interpretations = judgeEdges && !a.mob;

        // ReachA: only defined when some legitimate ray hits the box; a miss is HitboxA's evidence.
        if (rayHits && !(ambiguous && !reachShown)) {
            double excess = a.minRayDistance - a.reachLimit;
            judge(player, cfg, CheckType.REACH_A, excess, a, excess > 0 ? String.format(
                    "ray %.3f > %.1f (vanilla rotation %.3f)", a.minRayDistance, a.reachLimit,
                    a.vanillaRayDistance) : null);
        }

        // HitboxB: judged on hits a ray reaches, unless they are ReachA's; a miss is HitboxA's.
        if (rayHits && !(ambiguous && reachShown)) {
            double grow = ambiguous ? a.reachExpansion : 0.0D;
            judge(player, cfg, CheckType.HITBOX_B, grow, a, grow > 0 ? String.format(
                    "hitbox must grow %.3f to be hit within %.1f (ray %.3f, nearest point %.3f)", grow,
                    a.reachLimit, a.minRayDistance, a.minPointDistance) : null);
        }

        judge(player, cfg, CheckType.REACH_B, pointExcess, a, pointExcess > 0 ? String.format(
                "nearest point %.3f > %.1f", a.minPointDistance, a.reachLimit) : null);

        judge(player, cfg, CheckType.HITBOX_A, a.requiredExpansion, a, a.requiredExpansion > 0 ? String.format(
                "hitbox must grow %.3f to be hit (ray %s)", a.requiredExpansion,
                a.minRayDistance == Double.POSITIVE_INFINITY ? "misses" : String.format("%.3f", a.minRayDistance))
                : null);

        // MisplaceB: beyond reach under the player's own aim interpretation (HitboxC's), before this hit narrows it.
        double ownRay = interpretations ? a.rayDistanceWithin(previousInterpretations & currentInterpretations)
                : a.minRayDistance;
        double beyond = rayHits ? Math.max(pointExcess, ownRay - a.reachLimit) : pointExcess;
        if (judgeEdges) {
            // Not Via 1.9+: their aim code is not 1.8.9's, and a long memory would add up its small differences.
            judgeMisplace(player, cfg, a, beyond, ownRay, rayHits);
        }

        if (interpretations) {
            judgeEdge(player, cfg, a, rayHits, ambiguous, reachShown);
        }

        // BacktrackE: a hit that connects only on the client's held-back view of the target.
        double held = HitValidator.backtrackExcess(a);
        if (held == held && a.minRayDistance <= a.reachLimit) {
            judge(player, cfg, CheckType.BACKTRACK_E, held, a, held > 0 ? String.format(
                    "hit where the target was %.0fms+ ago: view held %.0fms over the %.0fms floor (window +%.0fms), "
                            + "ray %.3f on the held view, %s on its positions within the window",
                    (a.windowNanos + a.floorNanos) / 1e6, a.heldNanos / 1e6, a.floorNanos / 1e6, a.windowNanos / 1e6,
                    a.minRayDistance, a.freshRayDistance == Double.POSITIVE_INFINITY ? "misses"
                            : String.format("%.3f", a.freshRayDistance)) : null);
        }
    }

    /**
     * HitboxC: one edge hit adds 1 to the buffer, any other hit takes {@code decay} off. The buffer, not a fixed
     * window, keeps rare edge hits from adding up over a long session.
     */
    private void judgeEdge(PlayerContext player, CheckConfig cfg, AttackResult a, boolean rayHits, boolean ambiguous,
                           boolean reachShown) {
        String detail = null;
        double magnitude = 0.0D;
        int mask = a.reachInterpretations;
        if (mask != 0) {
            int allowed = previousInterpretations & currentInterpretations;
            if ((mask & allowed) == 0) {
                detail = String.format("hit within reach only by an aim interpretation the player's hits ruled out "
                        + "(hit %s, player %s)", Integer.toHexString(mask), Integer.toHexString(allowed));
            }
            if ((mask & currentInterpretations) != 0) {
                currentInterpretations &= mask;
            }
            if (++blockHits >= INTERPRETATION_BLOCK) {
                previousInterpretations = currentInterpretations;
                currentInterpretations = ALL_INTERPRETATIONS;
                blockHits = 0;
            }
        } else {
            // Growth HitboxA/B forgive: the miss (HitboxA) or the ambiguous long ray they give to HitboxB.
            CheckType owner = !rayHits ? CheckType.HITBOX_A : ambiguous && !reachShown ? CheckType.HITBOX_B : null;
            double grow = owner == CheckType.HITBOX_A ? a.requiredExpansion
                    : owner == CheckType.HITBOX_B ? a.reachExpansion : 0.0D;
            CheckSettings edge = cfg.get(CheckType.HITBOX_C);
            if (owner != null && grow > edge.margin && !(grow > cfg.get(owner).margin)) {
                magnitude = grow;
                detail = String.format("hitbox must grow %.4f to be hit%s, within the %s margin", grow,
                        owner == CheckType.HITBOX_B ? String.format(" within %.1f", a.reachLimit) : "",
                        owner.id());
            }
        }
        CheckSettings s = cfg.get(CheckType.HITBOX_C);
        if (!s.enabled) {
            return;
        }
        SubCheck c = checks[INDEX[CheckType.HITBOX_C.ordinal()]];
        if (detail == null) {
            c.pass(s);
            return;
        }
        c.failWeighted(player, s, sink, 1.0D, magnitude, detail);
    }

    /**
     * MisplaceB: every hit beyond reach under the player's own aim interpretation adds 1, any other hit takes
     * {@code decay} (0.002: three within about 500 hits are confirmed). ReachA, HitboxB and HitboxC each see only their
     * share of these hits and forget them within about 100; a Misplace of a few hundredths of a block makes one only
     * now and then, when the target was really between 3.0 and 3.0 + its shift away.
     */
    private void judgeMisplace(PlayerContext player, CheckConfig cfg, AttackResult a, double beyond, double ownRay,
                               boolean rayHits) {
        CheckSettings s = cfg.get(CheckType.MISPLACE_B);
        if (!s.enabled) {
            return;
        }
        SubCheck c = checks[INDEX[CheckType.MISPLACE_B.ordinal()]];
        if (!(beyond > s.margin)) {
            c.pass(s);
            return;
        }
        String detail = String.format("%.3f beyond %.1f%s (ray %s under the player's own aim, nearest point %.3f)",
                beyond, a.reachLimit, a.mob ? " on a mob" : "",
                rayHits ? String.format("%.3f", ownRay) : "misses", a.minPointDistance);
        c.failWeighted(player, s, sink, 1.0D, beyond, detail);
    }

    /**
     * MisplaceA and HitboxD: a right click's hit point is the client's own ray-trace result, relative to where it
     * showed the target. It lies on the vanilla box (grown by the border) around that position and on the click's
     * look ray, both exactly (float precision). Off every legitimate ray from every legitimate view of the target:
     * the client showed the target elsewhere. Outside the vanilla box: the client ray-traced a grown one. Native 1.8
     * clients only (the 1.7 protocol has no hit point; 1.9+ clients aim with other code).
     */
    @Override
    public void onHitPoint(PlayerContext player, com.rajozost.anticheat.core.combat.HitPointResult r) {
        if (!judgeEdges || r.status != AttackResult.Status.OK || r.spectatorPossible) {
            return;
        }
        judgedHitPoints++;
        CheckConfig cfg = config.get();
        judgeHitPoint(player, cfg, CheckType.HITBOX_D, r.outsideBox, r, String.format(
                "block-hit point %.4f outside the vanilla hitbox (%.4f, %.4f, %.4f)", r.outsideBox, r.hitX, r.hitY,
                r.hitZ));
        judgeHitPoint(player, cfg, CheckType.MISPLACE_A, r.rayResidual, r, String.format(
                "block-hit point %.4f off every look ray to the target%s", r.rayResidual,
                r.attackerPositionApproximate ? " (eye within 0.03)" : ""));
    }

    private void judgeHitPoint(PlayerContext player, CheckConfig cfg, CheckType type, double magnitude,
                               com.rajozost.anticheat.core.combat.HitPointResult r, String detail) {
        CheckSettings s = cfg.get(type);
        if (!s.enabled) {
            return;
        }
        SubCheck c = checks[INDEX[type.ordinal()]];
        if (!(magnitude > s.margin)) {
            c.pass(s);
            return;
        }
        c.failWeighted(player, s, sink, 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT), magnitude, detail);
    }

    private long judgedHitPoints;

    /** Right clicks on players with a hit point that MisplaceA and HitboxD judged. */
    public long judgedHitPoints() {
        return judgedHitPoints;
    }

    /** Entity of the latest INTERACT_AT and its packet number, so the INTERACT of the same click is not judged twice. */
    private int lastAtEntity = -1;
    private long judgedRightClicks;
    private long lastAtPacket = Long.MIN_VALUE;

    /**
     * ReachC: a right click on an entity (aura AutoBlock "interact") beyond the entity reach. The client's mouse-over
     * finds the entity only within 3.0 (6.0 in creative) of the eye, and INTERACT_AT carries the hit point on its ray,
     * so the distance is exact; the server itself accepts right clicks up to 6 blocks.
     */
    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        long packet = player.clientPackets();
        boolean pairedInteract = !at && entityId == lastAtEntity && packet == lastAtPacket + 1;
        lastAtEntity = at ? entityId : -1;
        lastAtPacket = packet;
        double excess = player.lastInteractExcess();
        if (pairedInteract || excess != excess) {
            return; // the second packet of a judged click, or not judgeable
        }
        CheckSettings s = config.get().get(CheckType.REACH_C);
        if (!s.enabled) {
            return;
        }
        SubCheck c = checks[INDEX[CheckType.REACH_C.ordinal()]];
        judgedRightClicks++;
        if (!(excess > s.margin)) {
            c.pass(s);
            return;
        }
        com.rajozost.anticheat.core.tracking.TrackedPlayer mob = player.mobs().get(entityId);
        String detail = String.format("right click %.3f beyond reach (%s)%s", excess,
                at ? "hit point" : "INTERACT without hit point",
                mob == null ? "" : " on a " + MobSizes.name(mob.mobType()));
        c.failWeighted(player, s, sink, 1.0D + Math.min(1.0D, excess / FULL_WEIGHT_AT), excess, detail);
    }

    /** A Reach or Hitbox alert names Backtrack too when the client's view was held back at least this long. */
    static final long HELD_NOTE_NANOS = 50_000_000L;

    private void judge(PlayerContext player, CheckConfig cfg, CheckType type, double magnitude, AttackResult a,
                       String detail) {
        CheckSettings s = cfg.get(type);
        if (!s.enabled) {
            return;
        }
        SubCheck c = checks[INDEX[type.ordinal()]];
        if (!(magnitude > s.margin)) {
            c.pass(s);
            return;
        }
        if (detail != null && type != CheckType.BACKTRACK_E && a.heldNanos >= HELD_NOTE_NANOS) {
            // Reach with Backtrack: the client's view of the target was held back when it hit (the owner 2026-11-18).
            detail += a.freshRayDistance == a.freshRayDistance
                    ? String.format(" + Backtrack: view held %.0fms, ray %s on the target's fresh position",
                    a.heldNanos / 1e6, a.freshRayDistance == Double.POSITIVE_INFINITY ? "misses"
                            : String.format("%.3f", a.freshRayDistance))
                    : String.format(" + Backtrack: view held %.0fms", a.heldNanos / 1e6);
        }
        if (detail != null && a.mob) {
            com.rajozost.anticheat.core.tracking.TrackedPlayer mob = player.mobs().get(a.targetId);
            detail += " on a " + MobSizes.name(mob == null ? -1 : mob.mobType());
        }
        double weight = 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT);
        // Every failed attack is reported (owner requirement: each reach hit is shown); only confirmed ones count
        // as violations for punishment.
        c.failWeighted(player, s, sink, weight, magnitude, detail);
    }

    public double buffer(CheckType type) {
        int i = INDEX[type.ordinal()];
        return i < 0 ? 0.0D : checks[i].buffer();
    }

    /** Failed attacks that left the buffer at or above the threshold (confirmed violations). */
    public int violations(CheckType type) {
        int i = INDEX[type.ordinal()];
        return i < 0 ? 0 : checks[i].violations();
    }

    /** Attacks that failed this check, whether or not they raised a violation. */
    public long failedAttacks(CheckType type) {
        int i = INDEX[type.ordinal()];
        return i < 0 ? 0L : checks[i].failures();
    }

    /** Right clicks on entities ReachC judged. */
    public long judgedRightClicks() {
        return judgedRightClicks;
    }

    public long evaluatedAttacks() {
        return evaluatedAttacks;
    }
}
