package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.tracking.EntityTracker;

/**
 * KillAuraR (shield breaker): takes another item, the axe, into the hand the same number of ticks after its crosshair is
 * on a raised shield, again and again ({@link ShieldReaction}). See {@code docs/checks/killaura.md}.
 *
 * <p>For 1.9+ clients on a modern server. A program sees the shield when it goes up, or {@value #DELAY} ticks later, when
 * it stops hits. O(players in range), in ticks in which somebody has a shield up; no allocation.
 */
final class ShieldBreakCheck {

    /** {@code BlocksAttacks.blockDelayTicks}: for so long a raised shield stops nothing. */
    private static final int DELAY = 5;

    private final SubCheck check;
    private final Crosshair crosshair;
    private final Evidence evidence = new Evidence(2 * ShieldReaction.KINDS);
    private final ShieldReaction raised = new ShieldReaction(evidence, 0);
    private final ShieldReaction stops = new ShieldReaction(evidence, ShieldReaction.KINDS);
    /** The crosshair at the end of the last tick is known. */
    private boolean scanned;
    private int slot = -1;
    /** Ticks since the last other item, before this tick. */
    private int ago;

    ShieldBreakCheck(SubCheck check, Crosshair crosshair) {
        this.check = check;
        this.crosshair = crosshair;
    }

    /** Before the crosshair is scanned at the end of this tick; {@code using}: it surely uses an item itself. */
    void onTick(AimTick t, boolean oneTick, boolean using) {
        int held = t.player.hand().heldSlot();
        boolean took = held != slot;
        slot = held;
        ago++;
        if (scanned && oneTick && t.usable && !using) {
            judge(t, took);
        } else {
            raised.unknown();
            stops.unknown();
        }
        ago = took ? 0 : ago;
        scanned = oneTick && t.usable && crosshair.knowsEyes();
    }

    private void judge(AimTick t, boolean took) {
        EntityTracker players = t.player.entities();
        int now = FirstChance.NO;
        int ready = FirstChance.NO;
        if (players.anyShield()) {
            int on = crosshair.at(t.yaw, t.pitch);
            if (on == Crosshair.UNSURE || crosshair.met() == Crosshair.SEVERAL && on == Crosshair.ON) {
                now = FirstChance.UNKNOWN;
                ready = FirstChance.UNKNOWN;
            } else if (on == Crosshair.ON) {
                int up = players.shieldTicks(crosshair.met());
                now = up > 0 ? FirstChance.YES : FirstChance.NO;
                ready = up > DELAY ? FirstChance.YES : FirstChance.NO;
            }
        }
        boolean said = raised.tick(now, took, ago);
        said |= stops.tick(ready, took, ago);
        if (said) {
            check.judged++;
            settle(t);
        }
    }

    private void settle(AimTick t) {
        int says = evidence.settle();
        if (says < 0) {
            check.pass();
        } else if (says > 0) {
            int kind = evidence.strongest();
            check.failWeighted(t.player, evidence.value(), 2D, kind < ShieldReaction.KINDS
                    ? raised.text(kind, "a shield went up")
                    : stops.text(kind - ShieldReaction.KINDS, "a shield could stop a hit"));
        }
    }

    /** What speaks against a hand, in the units of {@link Evidence}. */
    double evidence() {
        return evidence.value();
    }
}
