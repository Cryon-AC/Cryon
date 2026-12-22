package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;
import com.rajozost.anticheat.live.RemotePlayer;

/**
 * Cheat: eats golden apples and hits its target meanwhile. The slot flicked out and back ends each meal for this client
 * only, the server goes on until {@code ItemUseFix} ends it at the hit.
 */
public final class GhostEater extends Fighter {
    private static final int CYCLE = 45;

    /** Meals with a landed hit in them the server finished all the same. */
    public int finished;
    private int hitMeals;
    private int t;
    private int nextHit;
    private int apples;
    private int hurts;

    public GhostEater(String targetName) {
        super(targetName);
    }

    /** Meals the server ended at a hit; 0 if it finished one of them. */
    public int ended() {
        return finished > 0 ? 0 : hitMeals;
    }

    @Override
    public void tick(Bot b) {
        super.tick(b);
        b.attackClicks = 0;
        int phase = t++ % CYCLE;
        int left = b.countItem(Eater.GOLDEN_APPLE);
        RemotePlayer target = target(b);
        if (phase == 0 && target != null) {
            if (target.hurts > hurts) {
                hitMeals++;
                finished += left < apples ? 1 : 0;
            }
            hurts = target.hurts;
            apples = left;
        }
        b.useKey = phase < 3;
        if (phase == 3) {
            b.flickSlot();
        } else if (b.hitEntity != null && phase >= 12 && phase < 30 && t >= nextHit) {
            b.swing();
            b.attack(b.hitEntity);
            nextHit = t + 10;
        }
    }
}
