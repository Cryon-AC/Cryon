package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.function.Consumer;

/**
 * KillAuraN: smoothed rotation onto a new target. AimH judges the turns towards the player last attacked, so the turn
 * of a smoothed aura from its old target onto the next one is not seen until the first hit on it. Here every tracked
 * player {@value #MIN_DISTANCE}-{@value #MAX_DISTANCE} blocks away other than the current target keeps its own
 * {@link ShareRun}: when {@value #RUN} yaw turns in a row are one share of the angle left to that player (AimH's rule,
 * within one mouse step), slow down as it closes, and the player attacks it within {@value #ATTACK_WINDOW} ticks after
 * the run, the switch fails. Every other switch (an attack on a new target while the last attack on the old one was at
 * most {@value #COMBAT_TICKS} ticks ago) passes. Judged only once the mouse step is known; a server rotation, riding, an
 * unknown look or position resets all runs. At most {@value #SLOTS} candidates at a time. No allocation after
 * construction.
 *
 * <p>With several players around, a hand passes one by at a fitting share now and then, the more often the coarser its
 * mouse step. So a run weighs what AimH's does ({@link AimHeuristics#PROP_FULL_STEP}), and one at a coarse step is only
 * reported once others confirm it (docs/checks/killaura.md, from 2026-12-22).
 */
final class SwitchAimCheck implements Consumer<TrackedPlayer> {

    static final int RUN = AimHeuristics.PROP_RUN;
    static final int COMBAT_TICKS = 20;
    static final int ATTACK_WINDOW = 10;
    static final int SLOTS = 4;
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;

    private final SubCheck check = new SubCheck(CheckType.KILLAURA_N);

    private final int[] slotId = new int[SLOTS];
    private final boolean[] slotSeen = new boolean[SLOTS];
    private final boolean[] slotHaveError = new boolean[SLOTS];
    private final double[] slotError = new double[SLOTS];
    private final long[] slotFullTick = new long[SLOTS];
    private final double[] slotShare = new double[SLOTS];
    private final ShareRun[] slotRun = new ShareRun[SLOTS];

    private long tick;
    private int current = -1;
    private long lastAttackTick = Long.MIN_VALUE / 2;
    private boolean havePrev;
    private float prevYaw;
    private long judged;

    // Scratch for accept().
    private double scanX;
    private double scanZ;
    private float scanYaw;
    private double scanTurn;
    private double scanStep;
    private long scanAcked;

    SwitchAimCheck() {
        for (int i = 0; i < SLOTS; i++) {
            slotId[i] = -1;
            slotFullTick[i] = Long.MIN_VALUE / 2;
            slotRun[i] = new ShareRun(RUN);
        }
    }

    /**
     * Called once per tick-ending flying with the first player attacked in the tick, or -1. {@code gap}: the most ticks
     * beyond one since the last call ({@link PlayerContext#tickGap}); the windows count the most ticks, and the runs
     * start again after a gap (the error at the tick before is not known).
     */
    void onTick(PlayerContext player, CheckSettings s, int attacked, boolean unknown, boolean forced, int gap,
                double mouseStep, ViolationSink sink) {
        tick += 1L + gap;
        SelfState self = player.self();
        boolean usable = self.hasLook() && self.hasPosition() && !unknown && !forced && !player.selfPossiblyRiding();
        float yaw = self.yaw();
        if (!usable || !havePrev) {
            clearSlots();
        } else if (tick - lastAttackTick <= COMBAT_TICKS && mouseStep > 0.0D) {
            if (gap > 0) {
                for (int i = 0; i < SLOTS; i++) {
                    slotHaveError[i] = false;
                    slotRun[i].clear();
                }
            }
            scanX = self.x();
            scanZ = self.z();
            scanYaw = yaw;
            scanTurn = Math.IEEEremainder((double) yaw - (double) prevYaw, 360.0D);
            scanStep = mouseStep;
            scanAcked = player.latency().ackedSequence();
            for (int i = 0; i < SLOTS; i++) {
                slotSeen[i] = false;
            }
            player.entities().forEach(this);
            for (int i = 0; i < SLOTS; i++) {
                if (!slotSeen[i]) {
                    free(i);
                }
            }
        } else {
            clearSlots();
        }
        havePrev = usable;
        prevYaw = yaw;
        if (attacked < 0) {
            return;
        }
        if (attacked != current && current >= 0 && tick - lastAttackTick <= COMBAT_TICKS && usable && s.enabled) {
            judged++;
            int slot = find(attacked);
            if (slot >= 0 && tick - slotFullTick[slot] <= ATTACK_WINDOW) {
                double fine = Math.min(1.0D, AimHeuristics.PROP_FULL_STEP / mouseStep);
                Violation v = check.failDeferred(player, s, 2.0D * fine * fine, 1.0D, String.format(
                        "switched from #%d to #%d after %d yaw turns in a row of %.3f of the angle left to it",
                        current, attacked, RUN, slotShare[slot]));
                if (v.confirmed || fine == 1.0D) {
                    check.report(sink, v);
                }
                slotFullTick[slot] = Long.MIN_VALUE / 2;
            } else {
                check.pass(s);
            }
        }
        current = attacked;
        lastAttackTick = tick;
        int slot = find(attacked);
        if (slot >= 0) {
            free(slot);
        }
    }

    /** Scans one tracked player during {@link #onTick}; no allocation. */
    @Override
    public void accept(TrackedPlayer target) {
        int id = target.entityId();
        if (id == current || target.branchCount() == 0 || target.degraded() || !target.spawnedOnClient(scanAcked)) {
            return;
        }
        double dx = target.branchX(0) - scanX;
        double dz = target.branchZ(0) - scanZ;
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < MIN_DISTANCE || distance > MAX_DISTANCE) {
            return;
        }
        int slot = find(id);
        if (slot < 0) {
            slot = find(-1);
            if (slot < 0) {
                return;
            }
            slotId[slot] = id;
        }
        slotSeen[slot] = true;
        double error = Math.IEEEremainder(Math.toDegrees(Math.atan2(dz, dx)) - 90.0D - scanYaw, 360.0D);
        if (slotHaveError[slot]) {
            ShareRun run = slotRun[slot];
            if (run.feed(scanTurn, slotError[slot], scanStep) == ShareRun.FULL) {
                if (run.slowsDown(scanStep)) {
                    slotFullTick[slot] = tick;
                    slotShare[slot] = run.share();
                }
                run.clear();
            }
        }
        slotHaveError[slot] = true;
        slotError[slot] = error;
    }

    private int find(int id) {
        for (int i = 0; i < SLOTS; i++) {
            if (slotId[i] == id) {
                return i;
            }
        }
        return -1;
    }

    private void free(int i) {
        slotId[i] = -1;
        slotHaveError[i] = false;
        slotFullTick[i] = Long.MIN_VALUE / 2;
        slotRun[i].clear();
    }

    private void clearSlots() {
        for (int i = 0; i < SLOTS; i++) {
            free(i);
        }
    }

    SubCheck check() {
        return check;
    }

    /** Target switches judged. */
    long judged() {
        return judged;
    }
}
