package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;
import com.rajozost.anticheat.live.RemoteMob;
import com.rajozost.anticheat.live.RemotePlayer;

/**
 * A {@link Fighter} among the mobs of its pen: it takes one after the other of the kind it hit least, aims at the middle
 * of small ones and looks further down for them. The mobs hop and walk at it and knock it about.
 */
public final class MobHunter extends Fighter {

    private static final int LONGEST = 160;

    private final double homeX;
    private final double homeZ;
    private final double pen;
    private int target = Integer.MIN_VALUE;
    private int left;
    /** Attacks on slimes, on young mobs and on the rest. */
    public int slimeHits;
    public int babyHits;
    public int grownHits;
    private int attacks;

    /** A pen of {@code pen} blocks to every side. */
    public MobHunter(double homeX, double homeZ, double pen) {
        super("(mobs)");
        this.homeX = homeX;
        this.homeZ = homeZ;
        this.pen = pen;
        maxPitch = 60.0F;
    }

    private boolean inPen(RemotePlayer r) {
        return r instanceof RemoteMob && Math.abs(r.x - homeX) < pen && Math.abs(r.z - homeZ) < pen;
    }

    private int hitsOn(RemoteMob m) {
        return m.type == RemoteMob.SLIME ? slimeHits : m.baby() ? babyHits : grownHits;
    }

    @Override
    protected RemotePlayer target(Bot b) {
        RemotePlayer now = null;
        int seen = 0;
        int fewest = Integer.MAX_VALUE;
        RemotePlayer other = null;
        for (RemotePlayer r : b.players()) {
            if (!inPen(r)) {
                continue;
            }
            now = r.entityId == target ? r : now;
            int h = hitsOn((RemoteMob) r);
            seen = h < fewest ? 0 : seen;
            if (h <= fewest && b.random.nextInt(++seen) == 0) {
                fewest = h;
                other = r;
            }
        }
        if (now == null || --left <= 0) {
            now = other;
            target = now == null ? Integer.MIN_VALUE : now.entityId;
            left = LONGEST / 2 + b.random.nextInt(LONGEST / 2);
        }
        return now;
    }

    /** It hits the mob in its way too, which knocks that one aside: else a crowd around the bot hides its target. */
    @Override
    protected boolean bystander(RemotePlayer r) {
        return !inPen(r);
    }

    @Override
    protected double aimHeight(RemotePlayer t, double onPlayer) {
        return onPlayer / 1.8D * t.height();
    }

    @Override
    public void afterMove(Bot b) {
        if (b.attacksSent == attacks) {
            return;
        }
        int hits = b.attacksSent - attacks;
        attacks = b.attacksSent;
        if (!(b.hitEntity instanceof RemoteMob)) {
            return;
        }
        RemoteMob m = (RemoteMob) b.hitEntity;
        if (m.type == RemoteMob.SLIME) {
            slimeHits += hits;
        } else if (m.baby()) {
            babyHits += hits;
        } else {
            grownHits += hits;
        }
    }
}
