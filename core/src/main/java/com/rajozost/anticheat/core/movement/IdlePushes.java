package com.rajozost.anticheat.core.movement;

/** A velocity that the client took in a tick it said nothing of. */
final class IdlePushes {

    private final Choice chosen;
    private final ClientState client;
    private final InputSearch search;
    private final IdleTicks idle;
    private final PlayerPhysics before = new PlayerPhysics();
    private final PlayerPhysics from = new PlayerPhysics();
    private final PlayerPhysics idleFirst = new PlayerPhysics();

    IdlePushes(Choice chosen, ClientState client, InputSearch search, IdleTicks idle) {
        this.chosen = chosen;
        this.client = client;
        this.search = search;
        this.idle = idle;
    }

    /**
     * Idle ticks ({@link IdleTicks}) with a velocity taken in an idle tick: a push smaller than the movement threshold (an
     * explosion far away), one that stops a fall, or one up against a ceiling. The idle ticks before it had no key; the
     * ones after it go on without a velocity, or the next push comes with the tick itself.
     */
    boolean idlePush(BlockStates w, ClientTick t, int starts) {
        boolean used = false;
        int most = Math.min(t.ghosts, ClientTick.MAX_GHOSTS);
        for (int si = 0; si <= starts && search.bestScore > Margins.LANDED; si++) {
            from.copyFrom(client.start(si));
            boolean sprint = client.lastSprinting;
            for (int n = most; n > 0 && search.bestScore > Margins.LANDED; n--) {
                used |= idlePushNow(from, w, t, n, sprint);
                before.copyFrom(from);
                search.prepareIdle(from, t, false, client.lastSneaking, client.preferTrig);
                from.airSprinting = sprint;
                from.crouched = before.sneaking;
                from.tick(w, 0, 0, false, false);
                from.poses.endPose(w);
                search.runs.simulations++;
                sprint = false;
                if (!client.idles(from) || IdleTicks.sameState(from, before)) {
                    break;
                }
            }
        }
        return used;
    }

    /** {@link #idlePush} in the first of {@code most} idle ticks from {@code from}. */
    private boolean idlePushNow(PlayerPhysics from, BlockStates w, ClientTick t, int most, boolean sprintBefore) {
        int pending = t.velocity;
        boolean used = false;
        int last = t.velAlts + t.idleAlts;
        PlayerPhysics p = idleFirst;
        for (int c = 0; c <= last && search.bestScore > Margins.LANDED; c++) {
            p.copyFrom(from);
            InputRun.push(p, t, c, 1.0D, 1.0D);
            // Less than 0.003 is no motion (LivingEntity.aiStep).
            double hidden = Math.max(client.omit, 0.003D);
            if (p.motionY > hidden && !p.walls.touchesCeiling(w) || p.motionY < -hidden && !p.onGround) {
                continue;
            }
            if (c <= t.velAlts) {
                t.velocity = 0;
                boolean here = idle.idleRuns(p, w, t, client.preferTrig, most, -1, sprintBefore);
                t.velocity = pending;
                if (here) {
                    used = true;
                    chosen.idleTook = true;
                    chosen.usedCand = c;
                    chosen.tieMask = 1 << (c + 1);
                }
            }
            if (c > 0 && search.bestScore > Margins.LANDED) {
                p.copyFrom(from);
                InputRun.push(p, t, c, 1.0D, 1.0D);
                int alts = t.velAlts;
                after(t, c);
                used |= idle.idleRuns(p, w, t, client.preferTrig, most, -1, sprintBefore);
                if (search.bestScore <= Margins.LANDED) {
                    // The tick's velocities are the ones left from here on.
                    return true;
                }
                t.velocity = pending;
                restore(t, alts);
            }
        }
        return used;
    }

    private final double[] pushes = new double[3 * (ClientTick.MAX_VELOCITY_ALTS + 1)];

    /** Leaves {@code t} the velocities that came after its choice {@code c}: the longer prefixes, without its own. */
    private void after(ClientTick t, int c) {
        t.velocity = 2;
        double x = t.altX[c - 1];
        double y = t.altY[c - 1];
        double z = t.altZ[c - 1];
        int left = Math.min(c - 1, t.velAlts);
        for (int d = 0; d <= left; d++) {
            pushes[3 * d] = d == 0 ? t.velX : t.altX[d - 1];
            pushes[3 * d + 1] = d == 0 ? t.velY : t.altY[d - 1];
            pushes[3 * d + 2] = d == 0 ? t.velZ : t.altZ[d - 1];
            if (t.altAdds[c - 1] && (d == 0 ? t.velocityAdds : t.altAdds[d - 1])) {
                velocity(t, d, pushes[3 * d] - x, pushes[3 * d + 1] - y, pushes[3 * d + 2] - z);
            }
        }
        t.velAlts = left;
    }

    private void restore(ClientTick t, int alts) {
        for (int d = 0; d <= t.velAlts; d++) {
            velocity(t, d, pushes[3 * d], pushes[3 * d + 1], pushes[3 * d + 2]);
        }
        t.velAlts = alts;
    }

    private static void velocity(ClientTick t, int d, double x, double y, double z) {
        if (d == 0) {
            t.velX = x;
            t.velY = y;
            t.velZ = z;
        } else {
            t.altX[d - 1] = x;
            t.altY[d - 1] = y;
            t.altZ[d - 1] = z;
        }
    }
}
