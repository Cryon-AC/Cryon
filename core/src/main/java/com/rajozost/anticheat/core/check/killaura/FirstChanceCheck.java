package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.Clicks;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.self.SelfState;

/**
 * TriggerBotB (triggerbot, auto-mace): with a weapon that charges, a player who hits the same number of ticks after the
 * first one in which it can, again and again, or never sooner ({@link FirstChance}). See {@code docs/checks/killaura.md}.
 *
 * <p>For 1.9+ clients on a modern server: who hits as fast as it can click is TriggerBotA's ({@link TriggerCheck}), and
 * who waits for the charge clicks too seldom for it. A chance: the weapon is charged, and a player comes under the
 * crosshair and within reach. The same for hits on the way down only (critical hits, a mace), where the fall may come
 * last. O(players in range) in the ticks that may be one, no allocation.
 */
final class FirstChanceCheck {

    /** Fewest ticks a charge takes: with less, who clicks all the time hits as soon as it can. */
    private static final int SHORTEST = 8;
    /** A miss so many ticks before the first chance was meant for it. */
    private static final int EARLY = 5;
    /** A fall this fast (blocks per tick) goes past a player's reach within two or three ticks. */
    private static final double DIVE = -0.6D;

    private final SubCheck check;
    private final Crosshair crosshair;
    private final Evidence evidence = new Evidence(2 * FirstChance.KINDS);
    /** Hits while the player does not go up; only those on the way down. */
    private final FirstChance any = new FirstChance(evidence, 0);
    private final FirstChance falling = new FirstChance(evidence, FirstChance.KINDS);

    /** How far up the player moved in the last tick, NaN when that or the crosshair at its end is not known. */
    private double moved = Double.NaN;
    private double lastY = Double.NaN;
    private boolean ground;

    /** Fewest ticks since the last click or the last other item in the hand, and before that click. */
    private int charged;
    private int chargedBefore;
    private boolean missed;
    private int slot = -1;

    FirstChanceCheck(SubCheck check, Crosshair crosshair) {
        this.check = check;
        this.crosshair = crosshair;
    }

    /**
     * Before the crosshair is scanned at the end of this tick. {@code blockClick}: it had a C07 START, the attack key on
     * a block; {@code mobHits}: its attacks on anything but a player; {@code using}: it surely uses an item, and cannot
     * hit.
     */
    void onTick(AimTick t, boolean oneTick, boolean blockClick, int mobHits, boolean using) {
        Clicks made = t.player.clicks();
        boolean click = blockClick || made.clicksThisTick() > 0 || made.attacksThisTick() > 0;
        boolean hit = made.attacksThisTick() > mobHits;
        if (oneTick && t.usable && moved == moved) {
            judge(t, hit, using);
        } else {
            any.unknown();
            falling.unknown();
        }
        if (click) {
            chargedBefore = charged;
            charged = 0;
            missed = made.attacksThisTick() == 0;
        }
        hold(t.player.hand().heldSlot());
        charged++;
        SelfState self = t.player.self();
        moved = oneTick && t.usable && crosshair.knowsEyes() ? self.y() - lastY : Double.NaN;
        lastY = t.usable ? self.y() : Double.NaN;
        ground = self.onGround();
    }

    /** Another item in the hand starts the charge over. Not for a chance that is open: a module takes the mace out for it. */
    private void hold(int now) {
        if (now != slot) {
            slot = now;
            if (!open()) {
                charged = 0;
                chargedBefore = 0;
            }
        }
    }

    private boolean open() {
        return any.open() || falling.open();
    }

    private void judge(AimTick t, boolean hit, boolean using) {
        int need = need(t);
        boolean early = missed && charged <= EARLY && chargedBefore >= need;
        if (need < SHORTEST || using || !open() && !early && charged < need) {
            any.unknown();
            falling.unknown();
            return;
        }
        int on = crosshair.at(t.yaw, t.pitch);
        int can = on == Crosshair.ON ? FirstChance.YES : on == Crosshair.OFF ? FirstChance.NO : FirstChance.UNKNOWN;
        boolean down = !ground && moved < 0D;
        boolean dive = down && moved <= DIVE;
        boolean said = any.tick(ground || down ? can : FirstChance.UNKNOWN, hit, early, dive);
        said |= falling.tick(down ? can : FirstChance.NO, hit, early, dive);
        if (said) {
            check.judged++;
            settle(t);
        }
    }

    /** Most ticks until the weapon is charged ({@code Player.getCurrentItemAttackStrengthDelay}). */
    private static int need(AimTick t) {
        SyncedValue speed = t.player.modernSelf().attribute(ConnectionEvents.ATTRIBUTE_ATTACK_SPEED);
        return (int) Math.min(1000D, Math.ceil(20D / Math.max(0.01D, speed.low()) - 1.0E-4D));
    }

    private void settle(AimTick t) {
        int says = evidence.settle();
        if (says < 0) {
            check.pass();
        } else if (says > 0) {
            int kind = evidence.strongest();
            check.failWeighted(t.player, evidence.value(), 2D, kind < FirstChance.KINDS
                    ? any.text(kind, "it first could")
                    : falling.text(kind - FirstChance.KINDS, "it first could on the way down"));
        }
    }

    /** What the first chances say against a hand, in the units of {@link Evidence}. */
    double evidence() {
        return evidence.value();
    }
}
