package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;
import com.rajozost.anticheat.live.RemotePlayer;

import java.util.HashSet;
import java.util.Set;

/**
 * Stands before another player, follows it with the mouse for a while, then looks about on the far side, and so on. A
 * hand clicks at the rhythm of its fingers while it is on the player, and now and then at nothing; a triggerbot clicks as
 * soon as anybody is under the crosshair. Both have every invisible player they were shown in {@link #unseen}.
 */
public final class Clicker implements Bot.Script {

    private static final int ROUND = 160;
    private static final int ON_IT = 50;
    private static final double PER_SECOND = 9.0D;
    private static final double NEAR = 10.0D;

    private final boolean triggerbot;
    /** The players without a body that this client was shown. */
    private final Set<Integer> unseen = new HashSet<>();
    private Aim aim;
    private double nextClick;
    private float away;
    private int free;
    public volatile int shown;
    /** Clicks on one of them. */
    public volatile int taken;
    /** Those the client has now. */
    public volatile int left;
    /** Hands off the mouse, but it still sees whom the client has: a bot that does not go counts nothing. */
    public volatile boolean rests;

    public Clicker(boolean triggerbot) {
        this.triggerbot = triggerbot;
    }

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
        aim.maxTurn = 14.0F;
    }

    @Override
    public void tick(Bot b) {
        int now = 0;
        RemotePlayer t = null;
        for (RemotePlayer r : b.players()) {
            if (r.invisible) {
                unseen.add(r.entityId);
                now++;
            } else if (Math.hypot(r.x - b.p.x, r.z - b.p.z) < NEAR) {
                t = r;
            }
        }
        shown = unseen.size();
        left = now;
        if (rests || t == null) {
            return;
        }
        float[] at = b.rotationTo(t.x, t.y + 1.2D, t.z);
        boolean onIt = b.ticks % ROUND < ON_IT;
        if (onIt) {
            aim.toward(b, at[0], at[1]);
        } else {
            // About on the far side, no faster than somebody who looks for others.
            away += (b.random.nextFloat() - 0.5F) * 6.0F;
            away = Math.max(-60.0F, Math.min(60.0F, away));
            aim.maxTurn = 7.0F;
            aim.toward(b, at[0] + 180.0F + away, 4.0F);
            aim.maxTurn = 14.0F;
        }
        if (triggerbot ? b.hitEntity != null && --free <= 0 : clicks(b, onIt)) {
            b.attackClicks++;
            free = 2 + b.random.nextInt(2);
            if (b.hitEntity != null && b.hitEntity.invisible) {
                taken++;
            }
        }
    }

    private boolean clicks(Bot b, boolean onIt) {
        double clock = b.ticks * 50.0D;
        if (clock < nextClick) {
            return false;
        }
        double gap = onIt ? 1000.0D / PER_SECOND : 1500.0D;
        nextClick = clock + gap * Math.exp(b.random.nextGaussian() * (onIt ? 0.28D : 0.6D));
        return true;
    }
}
