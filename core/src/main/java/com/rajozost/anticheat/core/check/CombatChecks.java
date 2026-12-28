package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.HitPointResult;
import com.rajozost.anticheat.core.combat.PickLooks;
import com.rajozost.anticheat.core.movement.MotionView;
import com.rajozost.anticheat.core.sight.BlockView;

import java.util.function.Supplier;

/**
 * ReachA-D, HitboxA, B and D, MisplaceA/B and BacktrackE for one player, on its network thread. The rules on attacks are
 * here; those on a right click's hit point in {@link HitPointRules}, BacktrackE in {@link HeldViewRule}. One cheat is
 * reported in one family ({@link CombatReports}): the others buffer quietly.
 *
 * <p>All use {@link AttackResult}, which already holds the most favourable legitimate interpretation of the attack, so a
 * legitimate client fails none of them; any legitimate failure is a model bug, not a threshold to raise. Attacks that
 * could not be evaluated (status other than OK) and attacks while the client may be in spectator mode are skipped
 * without changing buffers; a degraded target (lost updates) only fails ReachB, when even the box of every position the
 * client can show is beyond reach.
 *
 * <p><b>Reach or hitbox.</b> A hit whose look ray enters the vanilla box only beyond reach, while the box's nearest point
 * is within reach, is explained equally well by longer reach and by a grown box (Hitboxes): the client ray-traces the
 * grown box against the unchanged 3.0. Only two kinds of hit tell them apart: a nearest point beyond reach needs longer
 * reach, and a ray that misses the box needs a grown box. Such an ambiguous hit therefore goes to ReachA only if
 * {@link CombatAttribution#reachShown}, and to HitboxB otherwise. The other one's buffer does not change.
 *
 * <p><b>The player's own aim.</b> A client aims with one fixed look interpretation (yaw source x trig implementation,
 * {@link AttackResult#reachInterpretations}), so the ones a legitimate player's hits in this and the previous
 * {@link #INTERPRETATION_BLOCK} hits allow always share one; the block lets a client that switches (OptiFine fast math
 * toggled) settle again. MisplaceB measures a hit under the shared ones only.
 *
 * <p><b>1.9+ clients</b> are judged on their release's pick ({@link AttackGeometry#setVersion}: border, eye heights, look
 * formula, pick yaw). One that skips idle ticks is judged with the exact eye and look of 1.8 in a span proven one tick
 * ({@link AttackGeometry#setTickProven}), and with every eye and look such a tick allows otherwise.
 */
public final class CombatChecks extends CheckFamily implements AttackListener, PlayerContext.InteractListener,
        PlayerContext.TickListener {

    /** A Reach or Hitbox alert names Backtrack too when the client's view was held back at least this long. */
    private static final long HELD_NOTE_NANOS = 50_000_000L;
    /** Hits within reach per interpretation block (see class comment). */
    static final int INTERPRETATION_BLOCK = 64;
    private static final int ALL_INTERPRETATIONS = (1 << PickLooks.INTERPRETATIONS) - 1;

    private final SubCheck reachA = sub(CheckType.REACH_A);
    private final SubCheck reachB = sub(CheckType.REACH_B);
    private final SubCheck hitboxA = sub(CheckType.HITBOX_A);
    private final SubCheck hitboxB = sub(CheckType.HITBOX_B);
    private final SubCheck misplaceB = sub(CheckType.MISPLACE_B);
    private final CombatReports reports = new CombatReports();
    private final CombatAttribution attribution = reports.attribution;
    private final HeldViewRule heldView = new HeldViewRule(sub(CheckType.BACKTRACK_E));
    private final HitPointRules hitPoints = new HitPointRules(sub(CheckType.REACH_C), sub(CheckType.REACH_D),
            sub(CheckType.HITBOX_D), sub(CheckType.MISPLACE_A), reports);
    /** 1.13+ hits that wait for the main thread to look for water or a low ceiling; made with the first one. */
    private volatile SwimHits swimHits;

    /** Interpretations every hit within reach of the previous / current block allowed. */
    private int previousInterpretations = ALL_INTERPRETATIONS;
    private int currentInterpretations = ALL_INTERPRETATIONS;
    private int blockHits;

    public CombatChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.REACH_A, CheckType.REACH_B, CheckType.HITBOX_A, CheckType.HITBOX_B,
                CheckType.BACKTRACK_E, CheckType.REACH_C, CheckType.MISPLACE_A, CheckType.MISPLACE_B, CheckType.HITBOX_D,
                CheckType.REACH_D);
    }

    /** ReachA/B and HitboxA/B judge hits on mobs too (their 1.8.9 box, {@code MobSizes}). */
    @Override
    public boolean acceptsMobs() {
        return true;
    }

    /** Whether hits wait for {@link #drain}. Any thread. */
    public boolean hasQueued() {
        SwimHits hits = swimHits;
        return hits != null && hits.waiting();
    }

    /**
     * Main thread: whether the attackers of the hits that only a lower pose's eye explains can have had that pose.
     * They are judged on the player's next tick or attack, on its network thread.
     */
    public void drain(MotionView world) {
        SwimHits hits = swimHits;
        if (hits != null) {
            hits.answer(world);
        }
    }

    /** {@link #drain(MotionView)} on a modern server, whose clients' blocks are known for each of their ticks. */
    public void drain(BlockView blocks) {
        SwimHits hits = swimHits;
        if (hits != null) {
            hits.answer(blocks);
        }
    }

    /** Judges the hits {@link #drain} has answered, in order. */
    private void judgeAnswered(PlayerContext player) {
        SwimHits hits = swimHits;
        if (hits != null) {
            for (AttackResult a = hits.take(); a != null; a = hits.take()) {
                judge(player, a);
            }
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        reports.tickNanos(nanos);
        judgeAnswered(player);
        reports.releaseOld();
    }

    @Override
    public void onHitPoint(PlayerContext player, HitPointResult r) {
        hitPoints.onHitPoint(player, r);
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        hitPoints.onInteract(player, entityId, at);
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        judgeAnswered(player);
        if (a.swimEye && !a.spectatorPossible && player.blocksKnown() && !a.lying) {
            SwimHits hits = swimHits;
            if (hits == null) {
                swimHits = hits = new SwimHits();
            }
            if (hits.add(a)) {
                return;
            }
        }
        judge(player, a);
    }

    private void judge(PlayerContext player, AttackResult a) {
        if (a.spectatorPossible) {
            return;
        }
        switch (a.status) {
            case OK:
                judgeHit(player, a);
                if (a.minRayDistance <= a.reachLimit && a.floorNanos >= 0L) {
                    // A view that is not held back passes: the stalls of a line must not add up over a session (#132).
                    double held = HitValidator.backtrackExcess(a);
                    heldView.judge(player, a, held == held ? held : 0.0D);
                }
                break;
            case HELD:
                // Acknowledgements held back beyond the window (a spawn or a teleport): only the fresh view says what
                // the client can have shown.
                double held = HitValidator.backtrackExcess(a);
                if (held == held) {
                    heldView.judge(player, a, held);
                }
                break;
            case DEGRADED:
            case UNAIMED:
            case VEHICLE:
                judgeCoarse(player, a);
                break;
            default:
                break;
        }
    }

    /**
     * Lost updates, an attack beyond what a 1.9+ span holds (judged before its tick's rotation is known), or a rider
     * (placed by its vehicle): only ReachB, on the box of every position the client can show. A coarse bound, so a hit
     * within it says nothing and leaves the buffer as it is. NaN: not judged.
     */
    private void judgeCoarse(PlayerContext player, AttackResult a) {
        double excess = a.minPointDistance - a.reachLimit;
        if (excess > reachB.settings().margin && reachB.settings().enabled) {
            // Beyond reach on every position: only longer reach explains it, unless a hit point named the cheat.
            fail(player, reachB, excess, a, attribution.attackOwner(true), String.format("nearest point %.3f > %.1f %s",
                    a.minPointDistance, a.reachLimit, a.status == AttackResult.Status.VEHICLE
                            ? "wherever the vehicles put the riders" : "on every position the client can show ("
                            + (a.status == AttackResult.Status.UNAIMED
                            ? "an attack beyond the 16 its span holds, in any direction" : "its view lost updates") + ")"));
        }
    }

    private void judgeHit(PlayerContext player, AttackResult a) {
        double pointExcess = a.minPointDistance - a.reachLimit;
        boolean rayHits = a.minRayDistance != Double.POSITIVE_INFINITY;
        boolean ambiguous = rayHits && a.minRayDistance > a.reachLimit && pointExcess <= 0;
        attribution.attack(pointExcess > 0, ambiguous, a.requiredExpansion > hitboxA.settings().margin && pointExcess <= 0);
        boolean reachShown = attribution.reachShown();
        int named = attribution.hitPointOwner();
        int owner = attribution.attackOwner(reachShown);
        reports.undecided = named == CombatAttribution.NONE && !reachShown && !attribution.missShown();
        reports.release(owner, !reports.undecided);

        // ReachA and HitboxB: only defined when some legitimate ray hits the box; a miss is HitboxA's evidence.
        if (rayHits && !(ambiguous && owner != CombatAttribution.REACH)
                && CombatReports.fails(reachA, a.minRayDistance - a.reachLimit)) {
            fail(player, reachA, a.minRayDistance - a.reachLimit, a, owner, String.format(
                    "ray %.3f > %.1f (vanilla rotation %.3f)", a.minRayDistance, a.reachLimit, a.vanillaRayDistance));
        }
        if (rayHits && !(ambiguous && owner == CombatAttribution.REACH)
                && CombatReports.fails(hitboxB, ambiguous ? a.reachExpansion : 0.0D)) {
            fail(player, hitboxB, a.reachExpansion, a, owner, String.format(
                    "hitbox must grow %.3f to be hit within %.1f (ray %.3f, nearest point %.3f)", a.reachExpansion,
                    a.reachLimit, a.minRayDistance, a.minPointDistance));
        }
        if (CombatReports.fails(reachB, pointExcess)) {
            fail(player, reachB, pointExcess, a, owner, String.format("nearest point %.3f > %.1f", a.minPointDistance,
                    a.reachLimit));
        }
        if (CombatReports.fails(hitboxA, a.requiredExpansion)) {
            fail(player, hitboxA, a.requiredExpansion, a, owner, String.format("hitbox must grow %.3f to be hit (ray %s)",
                    a.requiredExpansion, CombatReports.ray(a.minRayDistance, "%.3f")));
        }
        judgeOwnAim(player, a, pointExcess, rayHits, owner);
        reports.undecided = false;
    }

    /**
     * MisplaceB: every hit beyond reach under the player's own aim interpretation adds 1, any other hit takes
     * {@code decay} (0.002: three within about 500 hits are confirmed). ReachA and HitboxB each see only their
     * share of these hits and forget them within about 100; a Misplace of a few hundredths of a block makes one only
     * now and then, when the target was really between 3.0 and 3.0 + its shift away.
     */
    private void judgeOwnAim(PlayerContext player, AttackResult a, double pointExcess, boolean rayHits, int owner) {
        double ray = a.mob ? a.minRayDistance : a.rayDistanceWithin(previousInterpretations & currentInterpretations);
        double beyond = rayHits ? Math.max(pointExcess, ray - a.reachLimit) : pointExcess;
        if (CombatReports.fails(misplaceB, beyond)) {
            reports.fail(player, misplaceB, owner, 1.0D, beyond, String.format(
                    "%.3f beyond %.1f%s (ray %s under the player's own aim, nearest point %.3f)", beyond, a.reachLimit,
                    a.mob ? " on a mob" : "", rayHits ? String.format("%.3f", ray) : "misses", a.minPointDistance));
        }
        if (!a.mob && a.reachInterpretations != 0) {
            narrowInterpretations(a.reachInterpretations);
        }
    }

    /** Keeps the look interpretations every hit within reach of this block allowed. */
    private void narrowInterpretations(int allowed) {
        if ((allowed & currentInterpretations) != 0) {
            currentInterpretations &= allowed;
        }
        if (++blockHits >= INTERPRETATION_BLOCK) {
            previousInterpretations = currentInterpretations;
            currentInterpretations = ALL_INTERPRETATIONS;
            blockHits = 0;
        }
    }

    /** A failure of an attack that {@code owner} explains; with Backtrack if the view was held back when it hit. */
    private void fail(PlayerContext player, SubCheck rule, double magnitude, AttackResult a, int owner, String detail) {
        String held = a.heldNanos < HELD_NOTE_NANOS ? "" : String.format(" + Backtrack: view held %.0fms%s",
                a.heldNanos / 1e6, a.freshRayDistance != a.freshRayDistance ? ""
                        : ", ray " + CombatReports.ray(a.freshRayDistance, "%.3f") + " on the target's fresh position");
        reports.fail(player, rule, owner, CombatReports.weight(magnitude), magnitude,
                detail + held + CombatReports.onMob(player, a));
    }

    /** Confirmed failures not reported because another family named the cheat. */
    public int quietConfirmations(CheckType type) {
        return sub(type).quietConfirmations();
    }

    /** Failures whose report waits for the owner of the player's hits. */
    public int heldReports() {
        return reports.held();
    }

    /** Right clicks on entities ReachC judged. */
    public long judgedRightClicks() {
        return sub(CheckType.REACH_C).judged;
    }

    /** Right clicks on players with a hit point that MisplaceA, HitboxD and ReachD judged. */
    public long judgedHitPoints() {
        return sub(CheckType.MISPLACE_A).judged;
    }

    public long evaluatedAttacks() {
        return attribution.attacks;
    }
}
