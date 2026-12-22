package com.rajozost.anticheat.core.check.hitselect;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.TickMark;

import java.util.function.Consumer;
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
 *
 * <p>Clicks a module can fake (review 2026-12-20): an attack on an id the client was never sent is no click on a
 * target, and a swing without an attack in ticks 1-9 is no early click when every legitimate look of its tick held
 * the target within 3.0 ({@link PlayerContext#clickPickedProbe}): {@code clickMouse} then sends {@code C02} on it. A
 * swing that may have missed, or with a dig (a block in front), still counts.
 *
 * <p>HitSelectB ("wait for first hit"): the player stood next to another player for {@value #FIRST_SILENT} ticks or
 * more without a click and without using an item, was hit (own {@code S12}, processed by the client when it answered
 * the transaction after it), and clicked within {@value #FIRST_REACT} ticks of that. A hand that waits reacts to the
 * hit in 3+ ticks (seeing it takes 150 ms+); the module only lifts its block on the hurt, under a clicker or a hand that
 * was clicking all along. {@value #FIRST_MIN} of the last {@value #FIRST_WINDOW} such engagements fast fails each fast
 * one. Measured on all traces (2026-11-24): 0 of 85 legit engagements fast. O(players near) per tick.
 *
 * <p>1.9+ clients (ViaVersion) are judged with their release's eyes, pick border and target boxes
 * ({@link PlayerContext#maxPointDistance}). One that skips idle ticks may have run ticks between two flying packets
 * ({@link TickMark}): a click is early by the flying packets alone, on time (or fast) only with every
 * possible tick added, and left out when those ticks decide.
 */
public final class HitSelectChecks implements PlayerContext.TickListener, PlayerContext.FlagListener,
        PlayerContext.MotionListener, PlayerContext.ItemUseListener, Consumer<TrackedPlayer> {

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
    /** HitSelectB: silent ticks next to a player before the hit. */
    static final int FIRST_SILENT = 10;
    /** HitSelectB: most ticks from the processed hit to the first click that count as fast. */
    static final int FIRST_REACT = 1;
    static final int FIRST_WINDOW = 4;
    static final int FIRST_MIN = 3;
    /** HitSelectB: ticks after the hit after which the engagement is dropped. */
    private static final int FIRST_MAX = 20;
    /** Targets remembered for their last landed hit. */
    private static final int TARGETS = 8;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.HITSELECT_A);
    private final SubCheck first = new SubCheck(CheckType.HITSELECT_B);

    // HitSelectB state.
    private boolean usingItem;
    private int silent;
    private boolean kbPending;
    private long kbSeq;
    private int silentAtKb;
    private long kbTick = -1;
    private final boolean[] fast = new boolean[FIRST_WINDOW];
    private int firstCount;
    private int firstNext;
    private int fastInWindow;
    private long engagements;
    private boolean anyNear;
    /** The player {@link #accept} scans for; set for the scan only. */
    private PlayerContext scanPlayer;
    private double scanX;
    private double scanZ;
    private long scanAcked;
    /** The start of the span that closed at {@link #kbTick}. */
    private final TickMark kbMark = new TickMark();

    private long tick;
    /** The start of the open span (the last flying packet). */
    private final TickMark spanStart = new TickMark();
    private final int[] targetIds = new int[TARGETS];
    private final long[] landedTicks = new long[TARGETS];
    /** The start of the span that closed at {@link #landedTicks}. */
    private final TickMark[] landedMarks = new TickMark[TARGETS];
    private int targetNext;
    /** Attacks of the span this tick closes on entities the client was sent, in order. */
    private final int[] attacked = new int[8];
    private int attackedCount;
    private int knownAttacks;
    /** Early clicks not counted: a swing alone while the target was certainly under the crosshair. */
    private long skippedSwings;

    private boolean sampleOpen;
    private int sampleTarget;
    private long sampleStart;
    private final TickMark sampleMark = new TickMark();
    private long unsure;

    private final boolean[] early = new boolean[WINDOW];
    private final boolean[] onTime = new boolean[WINDOW];
    private int count;
    private int next;
    private int earlyInWindow;
    private int onTimeInWindow;
    private long samples;
    private long nextFail;
    private int bestOnTime;

    public HitSelectChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        java.util.Arrays.fill(targetIds, Integer.MIN_VALUE);
        for (int i = 0; i < TARGETS; i++) {
            landedMarks[i] = new TickMark();
        }
    }

    /**
     * An attack on an id the server never spawned for the client (it ignores it) is no click on a target: one per landed
     * hit used to count as early and kept HitSelectA from judging (review 2026-12-20).
     */
    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause != PlayerContext.FlagCause.ATTACK
                || player.entities().get(target) == null && player.mobs().get(target) == null) {
            return;
        }
        knownAttacks++;
        if (attackedCount < attacked.length) {
            attacked[attackedCount++] = target;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tick++;
        boolean usable = player.self().hasPosition() && !player.selfPossiblyRiding()
                && player.cameraEntityId() < 0;
        boolean clicked = player.clicksThisTick() > 0 || knownAttacks > 0;
        if (sampleOpen) {
            long age = tick - sampleStart;
            // clickMouse sends C02 on what the mouse-over holds: a swing alone while every legitimate look held the
            // target is no vanilla click (a fake one to look like a hand clicking into the span).
            boolean fake = clicked && knownAttacks == 0 && age < RESIST_TICKS && player.clickPickedProbe();
            if (fake) {
                skippedSwings++;
            }
            if (!usable) {
                sampleOpen = false;
            } else if (clicked && !fake) {
                if (age >= RESIST_TICKS && age <= RESIST_TICKS + ON_TIME_SLACK
                        && age + sampleMark.skipped(player) > RESIST_TICKS + ON_TIME_SLACK) {
                    unsure++;
                } else {
                    record(player, age);
                }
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
            long since = tick - landedTicks[slot];
            if (since >= RESIST_TICKS || since + landedMarks[slot].skipped(player) >= RESIST_TICKS) {
                landedTicks[slot] = tick;
                landedMarks[slot].set(spanStart);
                // Landed only thanks to ticks that may not have run: counted from, but no sample.
                if (since >= RESIST_TICKS && usable && certainlyInReach(player, id)) {
                    sampleOpen = true;
                    sampleTarget = id;
                    sampleStart = tick;
                    sampleMark.set(spanStart);
                }
            }
        }
        attackedCount = 0;
        knownAttacks = 0;
        // The next tick's click is tested against the target while it could still be an early one.
        player.probePick(sampleOpen && tick + 1 - sampleStart < RESIST_TICKS ? sampleTarget : -1);
        firstHit(player, usable, clicked);
        spanStart.set(player);
    }

    private void firstHit(PlayerContext player, boolean usable, boolean clicked) {
        if (!usable) {
            silent = 0;
            kbPending = false;
            kbTick = -1;
            return;
        }
        if (kbPending && player.latency().ackedSequence() > kbSeq) {
            kbPending = false;
            if (silentAtKb >= FIRST_SILENT && kbTick < 0) {
                kbTick = tick;
                kbMark.set(spanStart);
            }
        }
        if (kbTick >= 0) {
            long react = tick - kbTick;
            if (clicked) {
                if (react <= FIRST_REACT && react + kbMark.skipped(player) > FIRST_REACT) {
                    unsure++;
                } else {
                    judgeFirst(player, react);
                }
                kbTick = -1;
            } else if (react > FIRST_MAX) {
                kbTick = -1;
            }
        }
        if (clicked || usingItem) {
            silent = 0;
            return;
        }
        scanPlayer = player;
        scanX = player.self().x();
        scanZ = player.self().z();
        scanAcked = player.latency().ackedSequence();
        anyNear = false;
        player.entities().forEach(this);
        scanPlayer = null;
        silent = anyNear ? silent + 1 : 0;
    }

    /** Scans one tracked player for HitSelectB: certainly within reach on every branch. No allocation. */
    @Override
    public void accept(TrackedPlayer target) {
        if (anyNear || target.degraded() || target.branchCount() == 0 || !target.spawnedOnClient(scanAcked)) {
            return;
        }
        for (int b = 0; b < target.branchCount(); b++) {
            double dx = target.branchX(b) - scanX;
            double dz = target.branchZ(b) - scanZ;
            if (dx * dx + dz * dz > 16.0D) {
                return;
            }
        }
        // Certainly within reach from every eye the client may have had.
        anyNear = scanPlayer.maxPointDistance(target) <= REACH;
    }

    private void judgeFirst(PlayerContext player, long react) {
        boolean isFast = react <= FIRST_REACT;
        if (firstCount == FIRST_WINDOW && fast[firstNext]) {
            fastInWindow--;
        }
        fast[firstNext] = isFast;
        firstNext = (firstNext + 1) % FIRST_WINDOW;
        firstCount = Math.min(FIRST_WINDOW, firstCount + 1);
        if (isFast) {
            fastInWindow++;
        }
        engagements++;
        CheckSettings s = config.get().get(CheckType.HITSELECT_B);
        if (!s.enabled) {
            return;
        }
        if (isFast && fastInWindow >= FIRST_MIN) {
            first.fail(player, s, sink, 0.0D, String.format("stood next to a player %d+ ticks without clicking, was hit"
                    + " and clicked %d tick%s later; %d of the last %d engagements like that", FIRST_SILENT, react,
                    react == 1 ? "" : "s", fastInWindow, firstCount));
        } else if (!isFast) {
            first.pass(s);
        }
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        if (!kbPending) {
            kbPending = true;
            kbSeq = player.latency().sentSequence();
            silentAtKb = silent;
        }
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        usingItem = true;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        if (!fromServer) {
            usingItem = false;
        }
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
        return target != null && !target.degraded() && target.branchCount() > 0
                && target.spawnedOnClient(player.latency().ackedSequence())
                && player.maxPointDistance(target) <= REACH;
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
        return type == CheckType.HITSELECT_A || type == CheckType.HITSELECT_B;
    }

    /** HitSelectB: engagements judged (silent next to a player, hit, then a click). */
    public long engagements() {
        return engagements;
    }

    public long failures(CheckType type) {
        return type == CheckType.HITSELECT_B ? first.failures() : check.failures();
    }

    public int violations(CheckType type) {
        return type == CheckType.HITSELECT_B ? first.violations() : check.violations();
    }

    /** Landed hits judged (a click after them with the target in reach). */
    public long samples() {
        return samples;
    }

    /** Swings alone in ticks 1-9 not counted as early: the target was certainly under the crosshair. */
    public long skippedSwings() {
        return skippedSwings;
    }

    /** Samples and engagements left out: ticks a 1.9+ client may have skipped decide whether the click was on time. */
    public long unsure() {
        return unsure;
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
