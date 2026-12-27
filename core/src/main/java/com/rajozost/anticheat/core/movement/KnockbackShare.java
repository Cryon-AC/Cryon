package com.rajozost.anticheat.core.movement;

/** A tick no input explains, in which a knockback was due or just after one: how much of it the client took. */
final class KnockbackShare {

    private final Choice chosen;
    private final ClientState client;
    private final InputSearch search;
    private final Verdict verdict;
    private final StartOptions options;

    /** A sprinting hit multiplies the motion by 0.6 (EntityPlayer.attackTargetEntityWithCurrentItem). */
    static final double HIT_SLOWDOWN = 0.6D;
    /** A position moves less than this between share 0 and 1 on an axis: that axis does not tell the share. */
    private static final double SHARE_BLIND = 1.0E-4D;
    /** A share this close to 0.6 or 0.36 after the velocity tick is taken for a sprinting hit. */
    private static final double SHARE_HIT = 1.0E-3D;
    /** Step of a share when testing which coordinates it moves at a solution. */
    private static final double SHARE_STEP = 0.05D;
    private final PlayerPhysics explained = new PlayerPhysics();
    /**
     * {@link ClientState#preferTrig} before this tick: what the client's legit ticks showed, for the searches after a
     * miss.
     */
    int trigBefore;
    boolean found;
    boolean explosion;
    boolean ignored;
    double horizontal;
    double vertical;
    int tick;

    KnockbackShare(Choice chosen, ClientState client, InputSearch search, Verdict verdict, StartOptions options) {
        this.chosen = chosen;
        this.client = client;
        this.search = search;
        this.verdict = verdict;
        this.options = options;
    }

    /**
     * A strict tick no legit input explains, in which an S12 may have arrived or up to {@link
     * MovementPredictor#KNOCKBACK_TICKS} after one. Tries the same inputs with only a share of the knockback: the
     * velocity's horizontal and vertical parts scaled on their own ({@code motion = share x velocity}), the velocity
     * ignored altogether (once it was certainly applied), or in the ticks after, the start's motion scaled (a knockback
     * cut a few ticks late). Positions are linear in the share until a block clips them: the share is solved per axis
     * from shares 0 and 1 (and as a projection on x/z), then checked by running it. Found if one ends within the
     * tolerance.
     */
    void find(BlockStates w, ClientTick t) {
        boolean velocityTick = t.velocity != 0;
        tick = velocityTick ? 0 : client.sinceVelocity;
        explosion = velocityTick && t.velocityAdds;
        int slowdowns = Math.min(t.attacks, InputRun.MAX_SLOWDOWNS);
        search.runs.velCand = 0;
        if (t.velocity == 2) {
            // Dropped: the inputs alone, with the motion the client had (the search had to apply it).
            for (int k = 0; k <= slowdowns; k++) {
                for (int j = 0; j <= options.jumpKeys(); j++) {
                    for (int keys = 0; keys < 9; keys++) {
                        search.runs.run(w, t, search.trial, false, k, trigBefore, chosen.sprintSpeed,
                                chosen.playedItem, j, keys);
                        if (InputSearch.distance(t, search.trial) <= verdict.tolerance) {
                            follow(t, search.trial);
                            found = true;
                            ignored = true;
                            horizontal = 0.0D;
                            vertical = 0.0D;
                            chosen.usedVelocity = true;
                            chosen.usedCand = 0;
                            chosen.tieMask = 1 << 1;
                            return;
                        }
                    }
                }
            }
        }
        ignored = false;
        double bestDist = Double.MAX_VALUE;
        int bestCand = 0;
        search.runs.scaleStart = !velocityTick;
        // Each velocity the tick offered (the newest, then the older alternatives).
        for (int cand = 0; cand <= (velocityTick ? t.velAlts : 0); cand++) {
        search.runs.velCand = cand;
        for (int k = 0; k <= slowdowns; k++) {
            for (int jump = InputRun.NO_JUMP; jump <= options.jumpKeys(); jump++) {
                for (int keys = 0; keys < 9; keys++) {
                    search.runs.scaleH = 0.0D;
                    search.runs.scaleV = 0.0D;
                    search.runs.run(w, t, search.trial, velocityTick, k, trigBefore, chosen.sprintSpeed,
                            chosen.playedItem, jump, keys);
                    double x0 = search.trial.x;
                    double y0 = search.trial.y;
                    double z0 = search.trial.z;
                    search.runs.scaleH = 1.0D;
                    search.runs.scaleV = 1.0D;
                    search.runs.run(w, t, search.trial, velocityTick, k, trigBefore, chosen.sprintSpeed,
                            chosen.playedItem, jump, keys);
                    double ax = search.trial.x - x0;
                    double ay = search.trial.y - y0;
                    double az = search.trial.z - z0;
                    boolean infoX = Math.abs(ax) >= SHARE_BLIND;
                    boolean infoZ = Math.abs(az) >= SHARE_BLIND;
                    boolean infoY = Math.abs(ay) >= SHARE_BLIND;
                    int informative = (infoX ? 1 : 0) + (infoZ ? 1 : 0) + (infoY ? 1 : 0);
                    double den = ax * ax + az * az;
                    for (int c = 0; c < 4; c++) {
                        double h;
                        if (c == 0) {
                            h = 1.0D;
                        } else if (c == 1) {
                            if (!infoX && !infoZ) {
                                continue;
                            }
                            h = ((t.x - x0) * ax + (t.z - z0) * az) / den;
                        } else if (c == 2) {
                            if (!infoX || !infoZ) {
                                continue;
                            }
                            h = (t.x - x0) / ax;
                        } else {
                            if (!infoX || !infoZ) {
                                continue;
                            }
                            h = (t.z - z0) / az;
                        }
                        for (int e = 0; e < 2; e++) {
                            if (e == 1 && (!infoY || !velocityTick)) {
                                continue;
                            }
                            double v = e == 0 ? 1.0D : (t.y - y0) / ay;
                            // More coordinates must tell the share than shares are fitted: with one axis clipped
                            // by a wall, a fitted share matches any input on the other.
                            int fitted = (c == 0 ? 0 : 1) + e;
                            if (fitted == 0 || informative <= fitted || h < 0.0D || h > 1.0D || v < 0.0D
                                    || v > 1.0D) {
                                continue;
                            }
                            if (!velocityTick && (Math.abs(h - HIT_SLOWDOWN) < SHARE_HIT
                                    || Math.abs(h - HIT_SLOWDOWN * HIT_SLOWDOWN) < SHARE_HIT)) {
                                // The motion cut the way a sprinting hit cuts it: a hit counted in another tick (held
                                // packets), not a knockback cut.
                                continue;
                            }
                            search.runs.scaleH = h;
                            search.runs.scaleV = v;
                            search.runs.run(w, t, search.trial, velocityTick, k, trigBefore, chosen.sprintSpeed,
                                    chosen.playedItem, jump, keys);
                            double d = InputSearch.distance(t, search.trial);
                            if (d < bestDist && (d > verdict.tolerance
                                    || sensitive(w, t, k, jump, keys, velocityTick, h, v, c != 0, e == 1) > fitted)) {
                                bestDist = d;
                                horizontal = h;
                                vertical = v;
                                bestCand = cand;
                                explained.copyFrom(search.trial);
                            }
                        }
                    }
                }
            }
        }
        }
        search.runs.velCand = 0;
        search.runs.scaleH = 1.0D;
        search.runs.scaleV = 1.0D;
        search.runs.scaleStart = false;
        found = bestDist <= verdict.tolerance;
        if (found) {
            follow(t, explained);
            if (velocityTick) {
                // The client handled it: dropped from the queue like an applied one.
                chosen.usedVelocity = true;
                chosen.usedCand = bestCand;
                chosen.tieMask = 1 << (bestCand + 1);
                explosion = bestCand == 0 ? t.velocityAdds : t.altAdds[bestCand - 1];
            }
        }
    }

    /**
     * How many coordinates of the tick's end move when a fitted share moves by {@link #SHARE_STEP} around (h, v): a
     * wall that clips an axis at the solution leaves that axis telling nothing, though it moved between 0 and 1.
     * Leaves {@link InputSearch#trial} as it was (the run at h, v).
     */
    private int sensitive(BlockStates w, ClientTick t, int k, int jump, int keys, boolean vel, double h, double v,
                          boolean fitH, boolean fitV) {
        double x = search.trial.x;
        double y = search.trial.y;
        double z = search.trial.z;
        boolean mx = false;
        boolean my = false;
        boolean mz = false;
        for (int i = 0; i < 2; i++) {
            if (i == 0 ? !fitH : !fitV) {
                continue;
            }
            search.runs.scaleH = i == 0 ? (h > 0.5D ? h - SHARE_STEP : h + SHARE_STEP) : h;
            search.runs.scaleV = i == 1 ? (v > 0.5D ? v - SHARE_STEP : v + SHARE_STEP) : v;
            search.runs.run(w, t, search.trial, vel, k, trigBefore, chosen.sprintSpeed, chosen.playedItem, jump, keys);
            mx |= Math.abs(search.trial.x - x) >= SHARE_BLIND * SHARE_STEP;
            my |= Math.abs(search.trial.y - y) >= SHARE_BLIND * SHARE_STEP;
            mz |= Math.abs(search.trial.z - z) >= SHARE_BLIND * SHARE_STEP;
        }
        search.runs.scaleH = h;
        search.runs.scaleV = v;
        search.runs.run(w, t, search.trial, vel, k, trigBefore, chosen.sprintSpeed, chosen.playedItem, jump, keys);
        return (mx ? 1 : 0) + (my ? 1 : 0) + (mz ? 1 : 0);
    }

    /**
     * Continues from the tick that explained the client (its motion and on-ground; the correction of a tick no input
     * explains can leave a motion the client does not have, as when it ends just short of the floor).
     */
    private void follow(ClientTick t, PlayerPhysics p) {
        client.state.copyFrom(p);
        client.state.x = t.x;
        client.state.y = t.y;
        client.state.z = t.z;
    }
}
