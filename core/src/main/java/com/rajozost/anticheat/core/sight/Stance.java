package com.rajozost.anticheat.core.sight;

import com.rajozost.anticheat.core.combat.AttackResult;

/** Where a client stood when it attacked, for what the blocks there tell of its pose ({@link BlockView#lowestPose}). */
public final class Stance {

    /** Its feet, as its last position packet has them, and how far off they may be. */
    public final double x;
    public final double y;
    public final double z;
    public final double slack;
    /** It may have sprinted, so swum. */
    public final boolean maySwim;
    /** The most its box may be of a player's: above 1 only by a modern server's word. */
    public final double scale;
    /** What it had answered when it attacked, and when that was. */
    public final long ackedSequence;
    public final long nanos;
    /** The same of the end of its tick before, in which it took its pose. */
    public final long tickAcked;
    public final long tickNanos;

    public Stance(AttackResult a) {
        x = a.eyeX;
        y = a.eyeY;
        z = a.eyeZ;
        slack = a.eyeSlack;
        maySwim = a.maySwim;
        scale = a.scale;
        ackedSequence = a.ackedSequenceAtArrival;
        nanos = a.arrivalNanos;
        tickAcked = a.tickAcked;
        tickNanos = a.tickNanos;
    }
}
