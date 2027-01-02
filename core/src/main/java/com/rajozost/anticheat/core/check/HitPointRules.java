package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.HitPointResult;
import com.rajozost.anticheat.core.combat.HitPoints;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * MisplaceA, HitboxD, ReachD and ReachC on a right click's hit point: the client's own ray-trace result, relative to
 * where it showed the target. A vanilla client's lies on the vanilla box (grown by the border) around that position
 * and on the click's look ray, both exactly (float precision), within reach. Each cheat breaks exactly one of these,
 * so each point is reported under one name (and names the owner of the player's attacks, {@link CombatAttribution}):
 * <ul>
 *   <li>made up (inside the box off its surface, far off it): AutoBlockD's, none of these;</li>
 *   <li>off every legitimate ray from every legitimate view of the target: the client showed the target elsewhere
 *   (MisplaceA); its distance is the move's, so ReachC leaves it;</li>
 *   <li>outside the vanilla box on a ray: a box moved towards the attacker (ReachD, box-moving reach) or a grown one
 *   (HitboxD);</li>
 *   <li>on the box and a ray but beyond reach: a longer ray (ReachC).</li>
 * </ul>
 * 1.8 and 1.9+ clients, each on its release's pick box; the 1.7 protocol has no hit point. A 1.13+ client whose eye was
 * inside the box sends the eye ({@code Protocols.hitPointAtEyeInside}), a point inside the box off its surface: not
 * judged, as a made-up one. A click that could not be judged geometrically is judged by ReachC alone, on its distance at
 * arrival.
 */
final class HitPointRules {

    private final SubCheck reach;
    private final SubCheck movedBox;
    private final SubCheck grownBox;
    private final SubCheck misplaced;
    private final CombatReports reports;
    /** Entity of the latest INTERACT_AT and its packet number: the INTERACT of the same click is not judged again. */
    private int lastAtEntity = -1;
    private long lastAtPacket = Long.MIN_VALUE;

    HitPointRules(SubCheck reachC, SubCheck reachD, SubCheck hitboxD, SubCheck misplaceA, CombatReports reports) {
        this.reach = reachC;
        this.movedBox = reachD;
        this.grownBox = hitboxD;
        this.misplaced = misplaceA;
        this.reports = reports;
    }

    void onHitPoint(PlayerContext player, HitPointResult r) {
        if (r.status != AttackResult.Status.OK || r.spectatorPossible) {
            judgeReach(player, r.arrivalReachExcess, true, r.targetId);
            return;
        }
        if (!r.spear && HitPoints.madeUp(r.hitX, r.hitY, r.hitZ, r.rounding, r.border, r.halfWidth, r.height)) {
            return;
        }
        misplaced.judged++;
        CombatAttribution attribution = reports.attribution;
        attribution.event();
        boolean offRay = r.rayResidual > misplaced.settings().margin;
        boolean outside = r.outsideBox > 0.0D;
        boolean movable = r.movedBox != Double.POSITIVE_INFINITY;
        // Off every ray the line to the hit point is not the client's, so no move explains it.
        int box = !outside ? CombatAttribution.NONE : attribution.outsidePoint(r.outsideBox,
                HitPoints.outsideAxis(r.hitX, r.hitY, r.hitZ, r.border, r.halfWidth, r.height), !offRay && movable);
        if (CombatReports.fails(grownBox, box != CombatAttribution.REACH ? r.outsideBox : 0.0D)) {
            failBox(player, grownBox, box, r, movable ? ", the player's hit points showed a bigger box"
                    : ", where only a bigger box reaches");
        }
        if (CombatReports.fails(movedBox, box != CombatAttribution.HITBOX ? r.outsideBox : 0.0D)) {
            failBox(player, movedBox, box, r, String.format(", on the box moved %.3f towards the player", r.movedBox));
        }
        if (CombatReports.fails(misplaced, r.rayResidual)) {
            reports.report(player, misplaced, CombatReports.weight(r.rayResidual), r.rayResidual, String.format(
                    "block-hit point %.4f off every look ray to the target%s", r.rayResidual,
                    r.attackerPositionApproximate ? " (eye within 0.03)" : ""));
        }
        if (!offRay) {
            judgeReach(player, r.arrivalReachExcess, true, r.targetId);
        }
        // The owner: a moved target, a grown box, else reach (a box moved closer, a longer ray, or a clean click whose
        // box and position were vanilla). An outside point not yet told grown or moved names none.
        int family = offRay ? CombatAttribution.MISPLACE : outside ? box : CombatAttribution.REACH;
        if (family != CombatAttribution.NONE) {
            attribution.hitPoint(family, outside);
            reports.release(family, true);
        }
    }

    /** Buffered quietly while the points have not told a grown box from a moved one. */
    private void failBox(PlayerContext player, SubCheck rule, int box, HitPointResult r, String why) {
        double weight = CombatReports.weight(r.outsideBox);
        if (box == CombatAttribution.NONE) {
            rule.failQuietly(rule.settings(), weight);
        } else {
            reports.report(player, rule, weight, r.outsideBox, String.format(
                    "block-hit point %.4f outside the vanilla hitbox (%.4f, %.4f, %.4f)%s", r.outsideBox, r.hitX, r.hitY,
                    r.hitZ, why));
        }
    }

    /**
     * ReachC: a right click on an entity (aura AutoBlock "interact") beyond the entity reach. The client's mouse-over
     * finds the entity only within 3.0 (6.0 in creative) of the eye, and INTERACT_AT carries the hit point on its ray,
     * so the distance is exact; the server itself accepts right clicks up to 6 blocks. A hit point on a player that is
     * queued for its geometry is judged with it, on its distance at arrival.
     */
    void onInteract(PlayerContext player, int entityId, boolean at) {
        long packet = player.clientPackets();
        boolean sameClick = !at && entityId == lastAtEntity && packet == lastAtPacket + 1;
        lastAtEntity = at ? entityId : -1;
        lastAtPacket = packet;
        if (!sameClick && !player.lastInteractQueued()) {
            judgeReach(player, player.lastInteractExcess(), at, entityId);
        }
    }

    /** {@code excess}: NaN if it cannot be judged. */
    private void judgeReach(PlayerContext player, double excess, boolean at, int entityId) {
        if (excess != excess || !reach.settings().enabled) {
            return;
        }
        reach.judged++;
        if (CombatReports.fails(reach, excess)) {
            TrackedPlayer mob = player.mobs().get(entityId);
            reports.report(player, reach, CombatReports.weight(excess), excess, String.format(
                    "right click %.3f beyond reach (%s)%s", excess, at ? "hit point" : "INTERACT without hit point",
                    mob == null ? "" : " on a " + MobSizes.name(mob.mobType())));
        }
    }
}
