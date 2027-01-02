package com.rajozost.anticheat.core.check.knockbackdisplace;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.geometry.Intersections;

import java.util.function.Supplier;

/**
 * KnockbackDisplaceC, D and E: the yaw the server knocks the target back with was turned away for just the hit. See
 * {@code docs/checks/knockback-displace.md}.
 *
 * <p>{@code EntityHuman.attack} pushes the target along the attacker's yaw for every knockback level (sprinting counts as
 * one): {@code -sin(yaw) * level * 0.5, 0.1, cos(yaw) * level * 0.5}, with the yaw of the last packet before the attack.
 * Players flick by hand for the same push, so the pattern alone is no cheat: C ({@link AddedAngle}) fails angles no mouse
 * makes, D ({@link FlickShape}) weighs how the flicks were made, E ({@link FlickTiming}) when their turns began.
 */
public final class KnockbackDisplaceChecks extends CheckFamily implements AttackListener, PlayerContext.TickListener {

    private static final int MAX_SPAN = 16;

    private final LookTrail trail = new LookTrail();
    private final MouseSteps mouse = new MouseSteps();
    private final AddedAngle added;
    private final FlickShape shape;
    private final FlickTiming timing;

    /** Of the current tick: an attack on anything, a hit on a player, the yaw the server had then. */
    private boolean attacked;
    private boolean hit;
    private float hitYaw;
    /** No hit of the tick meets its target along the yaw the server has. */
    private boolean flickedMissed;

    public KnockbackDisplaceChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.KNOCKBACK_DISPLACE_C, CheckType.KNOCKBACK_DISPLACE_D,
                CheckType.KNOCKBACK_DISPLACE_E);
        added = new AddedAngle(sub(CheckType.KNOCKBACK_DISPLACE_C), mouse);
        shape = new FlickShape(sub(CheckType.KNOCKBACK_DISPLACE_D));
        timing = new FlickTiming(sub(CheckType.KNOCKBACK_DISPLACE_E));
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        attacked = true;
        if (attack.status != AttackResult.Status.OK || attack.spectatorPossible
                || attack.minRayDistance == Intersections.MISS) {
            // Not a hit along any legitimate ray: HitboxA's to judge.
            return;
        }
        if (!hit) {
            hit = true;
            hitYaw = player.self().yaw();
            flickedMissed = true;
        }
        // The server knocks back every target of the tick with the same yaw: one hit along it is enough to pass.
        flickedMissed &= attack.vanillaRayDistance == Intersections.MISS;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // ViaVersion's idle packet for a 1.9+ client: no tick of its own; the tick's attacks wait for the next one.
            return;
        }
        boolean own = player.self().hasLook() && !player.rotationForcedThisTick()
                && !player.camera().cameraAwayThisTick();
        trail.add(player.self().yaw(), player.self().pitch(), nanos, 1 + Math.min(player.spans().tickGap(), MAX_SPAN),
                own);
        boolean judged = hit && trail.own(1) && hitYaw == trail.yaw(1);
        mouse.onTick(player, trail, attacked);
        added.onTick(player, trail, judged, flickedMissed);
        shape.onTick(player, trail, judged);
        timing.onTick(player, trail, judged, player.clicks().swungInTick());
        attacked = false;
        hit = false;
    }

    /** Ticks with a hit whose flick KnockbackDisplaceC could judge. */
    public long judged() {
        return sub(CheckType.KNOCKBACK_DISPLACE_C).judged;
    }

    /** Flicks KnockbackDisplaceE judged. */
    long timed() {
        return sub(CheckType.KNOCKBACK_DISPLACE_E).judged;
    }

    /** The player's mouse step in degrees as KnockbackDisplaceC uses it, or 0 if not known yet. */
    public double mouseStep() {
        return mouse.step();
    }

    /** What KnockbackDisplaceD has against a hand, in the units of {@code Evidence}. */
    double evidence() {
        return shape.evidence();
    }

    /** The same of KnockbackDisplaceE. */
    double timingEvidence() {
        return timing.evidence();
    }
}
