package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.BURST_NANOS;
import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;
import static com.rajozost.anticheat.core.util.Stamps.NEVER;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;

import java.util.function.Supplier;

/**
 * FakeLagD: own ticks held back for a hit and then sent at once. Three signs: the only attack is in the burst's last tick
 * ({@link AttackStalls}), the target came into reach meanwhile ({@link ReachStalls}), or an attack is proven to be behind
 * the first tick of its frame. See {@code docs/checks/backtrack-fakelag.md}.
 */
public final class FlushChecks extends CheckFamily
        implements PlayerContext.TickListener, PlayerContext.TransactionListener,
        AttackListener {

    /** A stall: no flying packet for this long. The second sign, which knows no line, counts shorter ones too. */
    static final int MIN_GAP_MS = 100;
    static final int REACH_GAP_MS = 70;
    /**
     * An answer {@code OVERDUE_MS} after the last tick and {@code SAME_FRAME_MS} before the next is from a frame that
     * ran without the tick that was due. A client that hitches answers in the frame that catches up.
     */
    static final int OVERDUE_MS = 55;
    static final int SAME_FRAME_MS = 15;
    /** A tick this far ahead of the 20 a second of the {@code PACE_TICKS} before it was not due: a hitch only delays. */
    static final int AHEAD_MS = 20;
    static final int PACE_TICKS = 10;
    /**
     * Client packets the burst brought before its attack's tick (the lost segment and three after it): a lost segment
     * is resent after three duplicate ACKs or when a later segment is SACKed, so with this many sent behind it, the
     * attack's own packets cannot have been what released it.
     */
    static final int MIN_PACKETS_BEFORE = 4;
    /** A fighting tick: an own attack in it or in the ticks before it, up to this many. */
    static final int COMBAT_TICKS = 60;
    /** Chance (log10, negated) of so many hits among those stalls at which the first sign fails. */
    static final double HIT_LOG = 5.0D;
    /** Chance (log10, negated) of so many stalls with the target coming into reach at which that sign fails. */
    static final double REACH_LOG = 4.0D;
    static final int ALLOWANCE_MS = 5;
    /** Own transactions answered before the floor is trusted (about 10 s): the first seconds of a session are slow. */
    static final int MIN_ANSWERS = 200;
    /** The most ticks one vanilla frame runs. */
    static final int FRAME_TICKS = 10;
    /** After a silence this long the vanilla timer can run slow for a while. */
    static final int FREEZE_MS = 500;
    static final int SLOW_TIMER_MS = 10_000;
    private static final double FULL_WEIGHT_MS = 500.0D;
    /** Two failures confirm. */
    private static final double MIN_WEIGHT = 1.25D;

    private final SubCheck check = sub(CheckType.FAKELAG_D);

    private boolean attackInTick;
    private long lastFlying = NEVER;
    private long tick;
    private long lastAttackTick = Long.MIN_VALUE / 2;

    // The burst being read: the gap before it, its ticks, whether its last one attacked, or one before that.
    private boolean burst;
    private long burstGap;
    private int burstTicks;
    private boolean burstLastAttacked;
    private boolean burstEarlierAttack;
    private boolean burstLateAttack;
    private long burstFloor;
    /** Whether the burst's last tick so far is a fighting tick. */
    private boolean burstCombat;
    /** {@link PlayerContext#clientPackets()} at the burst's first flying packet, and at the one before its last. */
    private long burstFirstPackets;
    private long burstPacketsBeforeLast;
    private long lastTickPackets;

    private final AttackStalls attackStalls = new AttackStalls();
    private long hits;
    private long lateAttacks;

    /** The player attacked last, in which tick, and whether it came into reach during the stalls. */
    private int target = -1;
    private long targetTick = Long.MIN_VALUE / 2;
    private final ReachStalls reach = new ReachStalls();
    private final Aabb box = new Aabb();

    // The last answered own transaction: its number, when it was written, the last flying packet that arrived before the
    // answer and the flying packets since.
    private long answered;
    private long answerSent;
    private long flyingBeforeAnswer = NEVER;
    private int ticksSinceAnswer;
    /** The first answer since the last flying packet that came {@link #OVERDUE_MS} after it. */
    private long overdueAnswer = NEVER;
    /** Arrival less 50 ms per tick, of the last ticks, and whether the last one was ahead of all of them. */
    private final long[] pace = new long[PACE_TICKS];
    private boolean ahead;
    /** Arrival of the last flying packet or answer: a frozen game sends neither. */
    private long lastHeard = NEVER;
    private long timerSlowUntil;

    public FlushChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.FAKELAG_D);
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult result) {
        // Resolved at the flying packet that ends the attack's tick, before that tick's listeners run.
        attackInTick = true;
        if (player.entities().get(result.targetId) != null) {
            if (result.targetId != target) {
                target = result.targetId;
                reach.retarget();
            }
            targetTick = tick;
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        heard(nanos);
        if (overdueAnswer == NEVER && lastFlying != NEVER && nanos - lastFlying >= OVERDUE_MS * MS) {
            overdueAnswer = nanos;
        }
        answered = sequence;
        answerSent = nanos - rttNanos;
        flyingBeforeAnswer = lastFlying;
        ticksSinceAnswer = 0;
    }

    private void heard(long nanos) {
        if (lastHeard == NEVER || nanos - lastHeard > FREEZE_MS * MS) {
            timerSlowUntil = nanos + SLOW_TIMER_MS * MS;
        }
        lastHeard = nanos;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean attacked = attackInTick;
        attackInTick = false;
        long gap = lastFlying == NEVER ? 0L : nanos - lastFlying;
        lastFlying = nanos;
        tick++;
        heard(nanos);
        boolean combat = attacked || tick - lastAttackTick <= COMBAT_TICKS;
        readBurst(player, nanos, gap, attacked, combat);
        readPace(nanos);
        if (attacked && burst && burstTicks > 1 && burstGap >= MIN_GAP_MS * MS && !burstLateAttack) {
            judgeLateAttack(player, nanos);
        }
        ticksSinceAnswer++;
        overdueAnswer = NEVER;
        if (combat) {
            attackStalls.tick();
        }
        if (attacked) {
            attackStalls.attack(tick - lastAttackTick);
            lastAttackTick = tick;
        }
        attackStalls.halve();
        boolean fighting = tick - targetTick <= ReachStalls.FIGHT_TICKS && !player.skipsTicks();
        reach.tick(fighting ? targetDistance(player) : Double.NaN);
    }

    private void readPace(long nanos) {
        long due = nanos - tick * 50 * MS;
        long earliest = Long.MAX_VALUE;
        for (long past : pace) {
            earliest = Math.min(earliest, past);
        }
        ahead = tick > PACE_TICKS && due < earliest - AHEAD_MS * MS;
        pace[(int) (tick % PACE_TICKS)] = due;
    }

    private void readBurst(PlayerContext player, long nanos, long gap, boolean attacked, boolean combat) {
        if (burst && gap <= BURST_NANOS) {
            burstTicks++;
            burstPacketsBeforeLast = lastTickPackets;
            burstEarlierAttack |= burstLastAttacked;
            burstLastAttacked = attacked;
            burstCombat = combat;
        } else if (burst) {
            burst = false;
            judgeReach(player);
            judgeAttack(player);
        }
        if (!burst && gap >= REACH_GAP_MS * MS) {
            burst = true;
            burstLateAttack = false;
            reach.stallBegins(ahead || overdueAnswer != NEVER && nanos - overdueAnswer >= SAME_FRAME_MS * MS,
                    lastAttackTick == tick - 1);
            burstGap = gap;
            burstTicks = 1;
            burstLastAttacked = attacked;
            burstEarlierAttack = false;
            burstFloor = player.latency().floorNanos(nanos);
            burstCombat = combat;
            burstFirstPackets = player.clientPackets();
            burstPacketsBeforeLast = burstFirstPackets - 1;
        }
        lastTickPackets = player.clientPackets();
    }

    /** Eye to the nearest point of the target's box as the client shows it (grown by the pick border), NaN if unknown. */
    private double targetDistance(PlayerContext player) {
        TrackedPlayer t = target < 0 ? null : player.entities().get(target);
        SelfState self = player.self();
        if (t == null || t.degraded() || !self.hasPosition()) {
            return Double.NaN;
        }
        double border = Protocols.pickBorder(player.protocol());
        double nearest = Double.POSITIVE_INFINITY;
        for (int b = 0; b < t.branchCount(); b++) {
            t.branchBox(b, box).expand(border + t.branchRadius(b));
            nearest = Math.min(nearest, Intersections.pointDistance(self.x(), self.eyeY(), self.z(), box));
        }
        return nearest;
    }

    /** First sign. */
    private void judgeAttack(PlayerContext player) {
        if (burstGap < MIN_GAP_MS * MS || burstTicks < AttackStalls.MIN_TICKS || !burstCombat
                || burstPacketsBeforeLast - burstFirstPackets + 1 < MIN_PACKETS_BEFORE) {
            return;
        }
        boolean hit = burstLastAttacked && !burstEarlierAttack;
        attackStalls.stallEnded(burstTicks, hit);
        check.judged++;
        if (!hit) {
            check.pass();
            return;
        }
        hits++;
        int of = attackStalls.beyondChance(AttackStalls.MIN_HITS + Math.round(check.settings().margin), HIT_LOG);
        if (of > 0) {
            fail(player, String.format("%.0fms without ticks (floor %s), then %d ticks at once, the only attack in the"
                    + " last; %d of the last %d stalls ended so, %.1f expected from the player's clicking", burstGap / 1e6,
                    burstFloor < 0 ? "-" : String.format("%.0fms", burstFloor / 1e6), burstTicks,
                    attackStalls.odds.hits, of, attackStalls.odds.expected));
        }
    }

    /** Second sign. */
    private void judgeReach(PlayerContext player) {
        double log = reach.stallEnded(burstTicks, burstGap >= MIN_GAP_MS * MS);
        if (log > -REACH_LOG - check.settings().margin || !check.settings().enabled) {
            return;
        }
        fail(player, String.format("%.0fms without ticks, and the target came into reach then, as in %d of the last"
                + " %d stalls; %.1f expected (chance 10^%.1f)", burstGap / 1e6, reach.odds.hits, reach.odds.size(),
                reach.odds.expected, log));
        reach.clear();
    }

    /**
     * Third sign: the tick that just ended with an attack was not the first of its frame. The answer came from a frame
     * that began a floor after it was written at the earliest, which proves how many ticks were due.
     */
    private void judgeLateAttack(PlayerContext player, long nanos) {
        if (ticksSinceAnswer < 1 || ticksSinceAnswer >= FRAME_TICKS || answered < MIN_ANSWERS
                || flyingBeforeAnswer == NEVER || nanos - timerSlowUntil < 0L
                || player.legacyClient() || Protocols.newerThan18(player.protocol())) {
            return;
        }
        LatencyTracker latency = player.latency();
        long floor = latency.floorNanos(nanos);
        long proven = answerSent + floor - flyingBeforeAnswer;
        if (proven >= (ticksSinceAnswer + 1) * TICK_NANOS + ALLOWANCE_MS * MS
                + latency.floorSpreadNanos(nanos, floor)) {
            burstLateAttack = true;
            lateAttacks++;
            fail(player, String.format("attack in tick %d of a frame that began %.0fms after the last tick; a click is"
                    + " always in the first", ticksSinceAnswer + 1, proven / 1e6));
        }
    }

    private void fail(PlayerContext player, String detail) {
        check.failWeighted(player, Math.max(MIN_WEIGHT, 1.0D + Math.min(1.0D, burstGap / 1e6 / FULL_WEIGHT_MS)),
                burstGap / 1e6, detail);
    }

    /** Stalls judged by whether they ended with an attack, and those that did. */
    public long judged() {
        return check.judged;
    }

    public long hits() {
        return hits;
    }

    /** Stalls judged by whether the target came into reach during them. */
    public long reachStalls() {
        return reach.judged();
    }

    /** Stalls with an attack proven to be behind the first tick of a frame. */
    public long lateAttacks() {
        return lateAttacks;
    }
}
