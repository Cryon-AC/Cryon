package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;
import com.rajozost.anticheat.live.RemotePlayer;

/**
 * KillAura that goes for the weakest player within reach that its AntiBot takes for real ({@link
 * RemotePlayer#looksReal}): looks at it at once and hits it 10 times a second, whatever is in the way. Until it knows a
 * real one it hits the nearest player, as its user would by hand.
 */
public final class WeakestAura implements Bot.Script {
    private static final double REACH = 4.2D;

    /** Attacks sent. */
    public volatile int hits;

    @Override
    public void tick(Bot b) {
        RemotePlayer target = null;
        RemotePlayer nearest = null;
        for (RemotePlayer r : b.players()) {
            if (Math.abs(r.y - b.p.y) > 3.0D) {
                continue;
            }
            if (nearest == null || distance(b, r) < distance(b, nearest)) {
                nearest = r;
            }
            if (r.looksReal() && distance(b, r) <= REACH && (target == null || r.health < target.health)) {
                target = r;
            }
        }
        target = target == null ? nearest : target;
        if (target == null) {
            b.forward = 0;
            return;
        }
        float[] look = b.rotationTo(target.x, target.y + 0.9D, target.z);
        b.turnYaw = Bot.wrap(look[0] - b.yaw);
        b.turnPitch = look[1] - b.pitch;
        double distance = distance(b, target);
        b.forward = distance > 2.4D ? 1 : 0;
        if (distance <= REACH && b.ticks % 2 == 0) {
            b.swing();
            b.attack(target);
            hits++;
        }
    }

    private static double distance(Bot b, RemotePlayer r) {
        return Math.hypot(r.x - b.p.x, r.z - b.p.z);
    }
}
