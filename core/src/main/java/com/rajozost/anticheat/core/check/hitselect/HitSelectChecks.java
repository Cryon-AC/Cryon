package com.rajozost.anticheat.core.check.hitselect;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;

import java.util.function.Supplier;

/**
 * HitSelectA: the player never clicks while the target cannot take damage, and clicks again exactly when it can. See
 * {@code docs/checks/hitselect.md}.
 *
 * <p>A 1.8 server gives damage and knockback to a hit only when the target's hurt resistance has run down to half
 * ({@code hurtResistantTime <= 10}), so after a landed hit the next 9 ticks of clicks are wasted. A HitSelect module
 * (Slinky Burst, Raven) cancels every click in that span and lets the next one through: the client goes silent for 9
 * ticks after each landed hit, with the target in reach, and the first click after it comes in tick 10-12. A hand that
 * clicks keeps clicking into the span now and then; a hand that times its hits on purpose misses tick 10 by a tick or
 * two, early as often as late.
 *
 * <p>A sample starts at a landed hit: an attack on a target whose last landed hit from this player is 10 or more client
 * ticks old (the module's own prediction). It counts only while the target is certainly within 3 blocks of the eye
 * (every lag branch) through ticks 1-9, so a clicker would have had it to hit. It ends at the first click or attack:
 * <i>early</i> before tick 10, <i>on time</i> in ticks 10-12, late after. When the last {@value #WINDOW} samples have
 * no early one and at least {@code margin} on time, every {@value #FAIL_EVERY}th sample after fails (weight 1;
 * threshold 2.5, decay per sample that does not hold). Measured on all traces (2026-11-23): humans with 20 samples in a
 * row without an early click had at most 16 on time (a deliberate one-hit-per-knockback test); 0 legit failures.
 * Client ticks are counted from tick-ending flying packets, so ping and jitter do not move them. O(lag branches) per
 * tick while a sample is open, no allocation unless it reports.
 */
public final class HitSelectChecks implements PlayerContext.TickListener, PlayerContext.FlagListener {

    /** Ticks of hurt resistance after a landed hit in which another hit does nothing. */
    static final int RESIST_TICKS = 10;
    /** Last tick after {@link #RESIST_TICKS} that still counts as on time. */
    static final int ON_TIME_SLACK = 2;
    /** Samples judged at once. */
    static final int WINDOW = 20;
    /** Samples between two failures while the window holds. */
    static final int FAIL_EVERY = 5;
    /** Ticks after a landed hit after which an open sample is dropped (the fight paused). */
    static final int MAX_AGE = 30;
    static final double REACH = 3.0D;
    /** Targets remembered for their last landed hit. */
    private static final int TARGETS = 8;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.HITSELECT_A);

    private long tick;
    private final int[] targetIds = new int[TARGETS];
    private final long[] landedTicks = new long[TARGETS];
    private int targetNext;
    /** Attacks of the span this tick closes, in order. */
    private final int[] attacked = new int[8];
    private int attackedCount;

    private boolean sampleOpen;
    private int sampleTarget;
    private long sampleStart;

    private final boolean[] early = new boolean[WINDOW];
    private final boolean[] onTime = new boolean[WINDOW];
    private int count;
    private int next;
    private int earlyInWindow;
    private int onTimeInWindow;
    private long samples;
    private long nextFail;
    private int bestOnTime;

    private final Aabb box = new Aabb();

    public HitSelectChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        java.util.Arrays.fill(targetIds, Integer.MIN_VALUE);
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.ATTACK && attackedCount < attacked.length) {
            attacked[attackedCount++] = target;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tick++;
        boolean usable = player.self().hasPosition() && !player.selfPossiblyRiding()
                && player.cameraEntityId() < 0;
        boolean clicked = player.clicksThisTick() > 0 || player.attacksThisTick() > 0;
        if (sampleOpen) {
            long age = tick - sampleStart;
            if (!usable) {
                sampleOpen = false;
            } else if (clicked) {
                record(player, age);
                sampleOpen = false;
            } else if (age < RESIST_TICKS && !certainlyInReach(player, sampleTarget)) {
                sampleOpen = false;
            } else if (age > MAX_AGE) {
                sampleOpen = false;
            }
        }
        for (int i = 0; i < attackedCount; i++) {
            int id = attacked[i];
            int slot = slotOf(id);
            if (slot < 0) {
                slot = targetNext;
                targetNext = (targetNext + 1) % TARGETS;
                targetIds[slot] = id;
                landedTicks[slot] = Long.MIN_VALUE / 2;
            }
            if (tick - landedTicks[slot] >= RESIST_TICKS) {
                landedTicks[slot] = tick;
                if (usable && certainlyInReach(player, id)) {
                    sampleOpen = true;
                    sampleTarget = id;
                    sampleStart = tick;
                }
            }
        }
        attackedCount = 0;
    }

    private int slotOf(int id) {
        for (int i = 0; i < TARGETS; i++) {
            if (targetIds[i] == id) {
                return i;
            }
        }
        return -1;
    }

    /** Every lag branch of the target within {@link #REACH} of the eye; false for anything not a tracked player. */
    private boolean certainlyInReach(PlayerContext player, int id) {
        TrackedPlayer target = player.entities().get(id);
        if (target == null || target.degraded() || target.branchCount() == 0
                || !target.spawnedOnClient(player.latency().ackedSequence())) {
            return false;
        }
        double ex = player.self().x();
        double ey = player.self().y() + (player.self().sneaking() ? 1.54D : 1.62D);
        double ez = player.self().z();
        for (int b = 0; b < target.branchCount(); b++) {
            box.setPlayer(target.branchX(b), target.branchY(b), target.branchZ(b));
            box.expand(Aabb.COLLISION_BORDER);
            if (Intersections.pointDistance(ex, ey, ez, box) + target.branchRadius(b) > REACH) {
                return false;
            }
        }
        return true;
    }

    private void record(PlayerContext player, long age) {
        boolean isEarly = age < RESIST_TICKS;
        boolean isOnTime = !isEarly && age <= RESIST_TICKS + ON_TIME_SLACK;
        if (count == WINDOW) {
            if (early[next]) {
                earlyInWindow--;
            }
            if (onTime[next]) {
                onTimeInWindow--;
            }
        }
        early[next] = isEarly;
        onTime[next] = isOnTime;
        next = (next + 1) % WINDOW;
        count = Math.min(WINDOW, count + 1);
        if (isEarly) {
            earlyInWindow++;
        }
        if (isOnTime) {
            onTimeInWindow++;
        }
        samples++;
        if (count < WINDOW) {
            return;
        }
        if (earlyInWindow == 0) {
            bestOnTime = Math.max(bestOnTime, onTimeInWindow);
        }
        CheckSettings s = config.get().get(CheckType.HITSELECT_A);
        if (!s.enabled) {
            return;
        }
        if (earlyInWindow == 0 && onTimeInWindow >= s.margin) {
            if (samples >= nextFail) {
                nextFail = samples + FAIL_EVERY;
                check.fail(player, s, sink, 0.0D, String.format("no click in the %d ticks after %d landed hits in a row"
                        + " (target in reach), next click %d-%d ticks after the hit %d of %d times; this one %d",
                        RESIST_TICKS - 1, WINDOW, RESIST_TICKS, RESIST_TICKS + ON_TIME_SLACK, onTimeInWindow, WINDOW,
                        age));
            }
        } else {
            check.pass(s);
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.HITSELECT_A;
    }

    /** Landed hits judged (a click after them with the target in reach). */
    public long samples() {
        return samples;
    }

    /** Most on-time samples in a window of {@value #WINDOW} without an early click. */
    public int bestOnTime() {
        return bestOnTime;
    }

    public long failures() {
        return check.failures();
    }

    public int violations() {
        return check.violations();
    }

    public double buffer() {
        return check.buffer();
    }
}
