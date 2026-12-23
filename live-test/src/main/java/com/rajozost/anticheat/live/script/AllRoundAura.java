package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;
import com.rajozost.anticheat.live.RemotePlayer;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * KillAura that hits in every direction without turning, behind an AntiBot ({@link Bot#notReal}): the named player in
 * front of it 3 times a second, and any other player it takes for real at once.
 */
public final class AllRoundAura implements Bot.Script {
    private static final double REACH = 4.0D;

    private final String target;
    private final Set<Integer> hit = new HashSet<>();
    /** Other players within reach that it has not hit: entity id, and why its AntiBot leaves the player out. */
    private final Map<Integer, String> leftOut = new HashMap<>();
    private Aim aim;
    private int t;

    public AllRoundAura(String target) {
        this.target = target;
    }

    /** Players other than its target that it hit. */
    public int hit() {
        return hit.size();
    }

    /** Players other than its target that its AntiBot left out until they were gone, each with the reason. */
    public Map<Integer, String> leftOut() {
        return leftOut;
    }

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
    }

    @Override
    public void tick(Bot b) {
        b.forward = 0;
        b.strafe = 0;
        RemotePlayer front = b.player(target);
        if (front == null) {
            return;
        }
        aim.toward(b, front.x, front.y + 1.2D, front.z);
        RemotePlayer other = null;
        for (RemotePlayer r : b.players()) {
            if (r != front && Math.hypot(r.x - b.p.x, r.z - b.p.z) <= REACH) {
                String why = b.notReal(r);
                if (why == null) {
                    other = r;
                } else {
                    leftOut.put(r.entityId, why);
                }
            }
        }
        if (other != null) {
            hit.add(other.entityId);
            leftOut.remove(other.entityId);
        }
        if (other != null || ++t % 7 == 0) {
            b.swing();
            b.attack(other != null ? other : front);
        }
    }
}
