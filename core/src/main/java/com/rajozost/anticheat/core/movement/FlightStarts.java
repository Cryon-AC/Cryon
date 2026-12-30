package com.rajozost.anticheat.core.movement;

/**
 * What throws a modern server's client between its moves: its own Riptide trident before a tick, and after it the rockets
 * that carry its glide and whoever it ran into while it spun. What the packets do not tell for certain is another start
 * ({@link ClientState#altStarts}).
 */
final class FlightStarts {

    /** {@code LivingEntity.checkAutoSpinAttack}: what a hit leaves of the motion. */
    private static final double REBOUND = -0.2D;
    /** {@code Player.causeExtraKnockback}: and what the hit took before, of a sprint with a charged weapon. */
    private static final double SPRINT_HIT = 0.6D;

    private final ClientState client;
    /** Ticks left of the spin of the last throw there may have been. */
    private int spins;

    FlightStarts(ClientState client) {
        this.client = client;
    }

    /** Before every tick, also one that is not played. */
    void next(ClientTick t) {
        spins = t.riptide > 0 || t.otherRiptide > 0 ? Gliding.SPIN_TICKS : Math.max(0, spins - 1);
        // Whom the spin meets ends a sprint as well: that one says nothing of the forward key.
        t.stopJudged &= spins == 0 || !t.passed && !t.besideVehicle;
    }

    /** Before a tick in which the client may have thrown itself: each start with the throw and without. */
    void thrown(BlockStates w, ClientTick t) {
        int n = client.altStartCount;
        boolean exact = client.exact();
        for (int i = 0; i <= n; i++) {
            PlayerPhysics from = client.start(i);
            if (from.inWater || t.rain || client.posSlack > 0.0D) {
                thrown(w, t, from, t.riptide);
                if (t.otherRiptide != t.riptide) {
                    thrown(w, t, from, t.otherRiptide);
                }
            }
        }
        client.opened(n, exact);
    }

    private void thrown(BlockStates w, ClientTick t, PlayerPhysics from, int level) {
        if (level <= 0) {
            return;
        }
        PlayerPhysics p = client.addStart(from);
        if (p == null) {
            t.noJudge = true;
            return;
        }
        // A tick that only lands within a slack may have done so by the wrong sine table.
        p.trig = client.preferTrig;
        p.yaw = t.yaw;
        p.pitch = t.pitch;
        p.own = t.own;
        p.uncertain = false;
        p.riptide(w, SpecialMotion.riptideStrength(t.protocol, level));
        // A block not known stopped the lift, or a push of the server's came before the throw, which adds to it.
        t.noJudge |= p.uncertain || t.velocity != 0;
    }

    /** After a tick. */
    void end(ClientTick t) {
        int n = client.altStartCount;
        boolean exact = client.exact();
        for (int i = n; i >= 0; i--) {
            PlayerPhysics p = client.start(i);
            // Where its motion is not known, it may be that of a throw all the same.
            p.spin = exact ? p.spin : Math.max(p.spin, spins);
            spun(p, t);
        }
        if (t.rockets > 0) {
            for (int i = client.altStartCount; i >= 0; i--) {
                carried(client.start(i), t);
            }
        }
        client.opened(n, exact);
        if (client.altStartCount > n && !exact && client.settle == 0) {
            // Only one of them is gone on from while the motion is not known, and no slack stands for a rebound.
            client.motionSlack = Margins.MAX_SLACK;
        }
    }

    /** {@code LivingEntity.aiStep}: somebody in the way of a spin ends it, and so does a wall. */
    private void spun(PlayerPhysics p, ClientTick t) {
        if (p.spin == 0) {
            return;
        }
        p.spin--;
        if (t.besideVehicle || t.passed) {
            hits(p, 1.0D);
            hits(p, SPRINT_HIT);
        }
        p.spin = p.collidedHorizontally ? 0 : p.spin;
    }

    private void hits(PlayerPhysics from, double sideways) {
        PlayerPhysics p = client.addStart(from);
        if (p == null) {
            client.settle = 0;
            client.motionSlack = Margins.MAX_SLACK;
            return;
        }
        p.motionX = p.motionX * sideways * REBOUND;
        p.motionY *= REBOUND;
        p.motionZ = p.motionZ * sideways * REBOUND;
        p.spin = 0;
    }

    /** As many rockets as the client surely has, or some of those on their way too. */
    private void carried(PlayerPhysics p, ClientTick t) {
        if ((p.body & Body.GLIDES) == 0) {
            return;
        }
        p.trig = client.preferTrig; // as for a throw
        for (int rockets = t.sureRockets + 1; rockets <= t.rockets; rockets++) {
            PlayerPhysics other = client.addStart(p);
            if (other == null) {
                client.settle = 0;
                client.motionSlack = Margins.MAX_SLACK;
                break;
            }
            other.rockets(rockets);
        }
        p.rockets(t.sureRockets);
    }
}
