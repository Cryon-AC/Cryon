package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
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
 * FakeLagD: own ticks held back until the hit, then sent at once with it. See {@code docs/checks/backtrack-fakelag.md}.
 *
 * <p>A FakeLag that flushes on attack (LiquidBounce, Vape, Drip LagRange, HitFlick with Blink) or a LagRange that holds
 * its packets, or the whole client, while a target walks up lets go when it pays. The network, a Wi-Fi stall, a server
 * that reads late and a frame hitch do not know what a packet holds or where a target is. Three signs, each on its own:
 * <ol>
 * <li><b>The attack ends the stall.</b> The burst that ends it has one attack, in its last tick. The network releases on
 * a timer of its own, so its last tick is a random tick of the player's own click stream; a frozen client handles the
 * clicks made during the freeze in the first tick it catches up, not the last.
 * <p>So the null hypothesis needs no model of the connection, only the player's own clicking: the chance that a random
 * fighting tick has an attack and none in the {@code N - 1} ticks before it is the share of fighting ticks that do
 * ({@code q(N)}, counted per player, with a prior at its bound {@code 1 / N} and capped there). For each stall of
 * {@value #MIN_GAP_MS} ms or more whose burst brought {@value #MIN_TICKS}+ ticks, {@value #MIN_PACKETS_BEFORE}+ client
 * packets before its last tick, and ended in a fighting tick, the hit (the burst's only attack in its last tick) and
 * {@code q(N)} go into a ring of the last {@value #WINDOW} such stalls. A hit fails when the ring holds
 * {@value #MIN_HITS}+ hits (plus the check's margin) and so many that a Poisson count with the ring's expected hits
 * reaches it with a chance of {@value #TAIL} or less. The packet minimum keeps out TCP's own releases: a lost segment is
 * resent after three duplicate ACKs or when a later segment is SACKed, so the attack's packets can release a stall only
 * when few packets went out behind the lost one.</li>
 * <li><b>The target comes into reach during the stall</b>, stall after stall, far more often than during as many ticks
 * of the fight at any other time ({@link ReachStalls}): fails at a chance of 10^-{@value #REACH_LOG} (margin on top),
 * and the next failure needs new stalls. Only for clients that send a packet every tick: one that skips idle ticks
 * (1.9+) has gaps while the player stands and waits for the target.</li>
 * <li><b>The attack comes behind the first tick of a frame.</b> Vanilla handles packets at the start of a frame, then
 * runs every tick that is due, and reads the mouse once per frame: every click of a frame is in its first tick. An
 * answer to a transaction written at {@code s} is from a frame that began after {@code s + floor} (the line's fastest
 * round trip), counted from when the last flying packet before the answer arrived. If that is {@code k} ticks or more,
 * the next {@code k} flying packets are all that frame's, and an attack behind the first of them is no click: an aura
 * or a triggerbot in a client that froze, or ticks held in a queue that lets the answers pass. As in TickBase, delays
 * only shorten the proven time; it needs {@value #ALLOWANCE_MS} ms more, plus the floor's own spread. Only for 1.8
 * clients (1.7 answers inside its ticks, 1.9+ is not verified), and not for {@value #SLOW_TIMER_MS} ms after a silence
 * of over {@value #FREEZE_MS} ms, which can slow the vanilla timer (client reference M6). One failure per stall.</li>
 * </ol>
 *
 * <p>Works at any floor (the signs are the order of packets and the target's place, not delays). O(1) per tick, O(20)
 * per attack, O(64) per stall, no allocation unless it reports.
 */
public final class FlushChecks implements PlayerContext.TickListener, PlayerContext.TransactionListener,
        AttackListener {

    /** A stall: no flying packet for this long. */
    static final int MIN_GAP_MS = 100;
    /** The burst that ends a stall: flying packets at most this far apart. */
    static final int BURST_MS = 20;
    static final int MIN_TICKS = 3;
    /**
     * Client packets the burst brought before its attack's tick (the lost segment and three after it): a lost segment
     * is resent after three duplicate ACKs or when a later segment is SACKed, so with this many sent behind it, the
     * attack's own packets cannot have been what released it.
     */
    static final int MIN_PACKETS_BEFORE = 4;
    /** A fighting tick: an own attack in it or in the ticks before it, up to this many. */
    static final int COMBAT_TICKS = 60;
    /** Longest pattern counted (ticks); longer bursts use it. */
    static final int MAX_TICKS = 20;
    static final int WINDOW = 16;
    static final int MIN_HITS = 4;
    static final double TAIL = 1e-5D;
    /** Prior weight (fighting ticks) at the bound {@code 1 / N}: a new player's clicking is not known yet. */
    static final double PRIOR_TICKS = 200.0D;
    /** The counts are halved when the fighting ticks pass this (~20 minutes of fighting), so they follow the player. */
    static final double HALVE_AT_TICKS = 24_000.0D;
    /** Chance (log10, negated) of so many stalls with the target coming into reach at which that sign fails. */
    static final double REACH_LOG = 4.0D;
    static final int ALLOWANCE_MS = 5;
    /** Own transactions answered before the floor is trusted (about 10 s): the first seconds of a session are slow. */
    static final int MIN_ANSWERS = 200;
    /** The most ticks one vanilla frame runs. */
    static final int FRAME_TICKS = 10;
    static final int FREEZE_MS = 500;
    static final int SLOW_TIMER_MS = 10_000;
    private static final double FULL_WEIGHT_MS = 500.0D;
    private static final long MS = 1_000_000L;
    private static final long TICK_NANOS = 50L * MS;

    private final Supplier<CheckConfig> config;
    private final SubCheck check = new SubCheck(CheckType.FAKELAG_D);
    private final ViolationSink sink;

    private boolean attackInTick;
    private long lastFlying = Long.MIN_VALUE;
    private long tick;
    private long lastAttackTick = Long.MIN_VALUE / 2;

    /** Fighting ticks, and per N the fighting ticks with an attack and none in the N - 1 ticks before. */
    private double combatTicks;
    private final double[] patternTicks = new double[MAX_TICKS + 1];

    // The burst being read.
    private boolean burst;
    private long burstGap;
    private int burstTicks;
    private boolean burstLastAttacked;
    private boolean burstEarlierAttack;
    private long burstFloor;
    /** Whether the burst's last tick so far is a fighting tick. */
    private boolean burstCombat;
    /** {@link PlayerContext#clientPackets()} at the burst's first flying packet, and at the one before its last. */
    private long burstFirstPackets;
    private long burstPacketsBeforeLast;
    private long lastTickPackets;

    // The last stalls judged: hit or not, and q(N).
    private final boolean[] ringHit = new boolean[WINDOW];
    private final double[] ringQ = new double[WINDOW];
    private int ringNext;
    private int ringCount;

    private long judged;
    private long hits;

    /** The player attacked last, in which tick, and whether it came into reach during the stalls. */
    private int target = -1;
    private long targetTick = Long.MIN_VALUE / 2;
    private final ReachStalls reach = new ReachStalls();
    private final Aabb box = new Aabb();

    // The last answered own transaction: its number, when it was written, the last flying packet that arrived before the
    // answer and the flying packets since.
    private long answered;
    private long answerSent;
    private long flyingBeforeAnswer = Long.MIN_VALUE;
    private int ticksSinceAnswer;
    /** Arrival of the last flying packet or answer: a frozen game sends neither. */
    private long lastHeard = Long.MIN_VALUE;
    private long timerSlowUntil;
    private boolean burstLateAttack;
    private long lateAttacks;

    public FlushChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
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
        answered = sequence;
        answerSent = nanos - rttNanos;
        flyingBeforeAnswer = lastFlying;
        ticksSinceAnswer = 0;
    }

    private void heard(long nanos) {
        if (lastHeard == Long.MIN_VALUE || nanos - lastHeard > FREEZE_MS * MS) {
            timerSlowUntil = nanos + SLOW_TIMER_MS * MS;
        }
        lastHeard = nanos;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // ViaVersion's idle packet for a 1.9+ client: written on the translator's clock, not a tick of the client.
            return;
        }
        boolean attacked = attackInTick;
        attackInTick = false;
        long gap = lastFlying == Long.MIN_VALUE ? 0L : nanos - lastFlying;
        lastFlying = nanos;
        tick++;
        heard(nanos);
        boolean combat = attacked || tick - lastAttackTick <= COMBAT_TICKS;
        if (burst) {
            if (gap <= BURST_MS * MS) {
                burstTicks++;
                burstPacketsBeforeLast = lastTickPackets;
                burstEarlierAttack |= burstLastAttacked;
                burstLastAttacked = attacked;
                burstCombat = combat;
            } else {
                finishBurst(player);
            }
        }
        if (!burst && gap >= MIN_GAP_MS * MS) {
            burst = true;
            burstLateAttack = false;
            reach.stallBegins();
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
        if (attacked && burst && burstTicks > 1 && !burstLateAttack) {
            judgeLateAttack(player, nanos);
        }
        ticksSinceAnswer++;
        // The player's own clicking, every tick (stall or not: under the null hypothesis a stall changes nothing).
        if (combat) {
            combatTicks++;
        }
        if (attacked) {
            long interval = tick - lastAttackTick;
            int upTo = (int) Math.min(MAX_TICKS, interval);
            for (int n = 1; n <= upTo; n++) {
                patternTicks[n]++;
            }
            lastAttackTick = tick;
        }
        if (combatTicks > HALVE_AT_TICKS) {
            combatTicks *= 0.5D;
            for (int n = 1; n <= MAX_TICKS; n++) {
                patternTicks[n] *= 0.5D;
            }
        }
        boolean fighting = tick - targetTick <= ReachStalls.FIGHT_TICKS && !player.skipsTicks();
        reach.tick(fighting ? targetDistance(player) : Double.NaN);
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

    /** Third sign: the tick that just ended with an attack was certainly not the first of its frame. */
    private void judgeLateAttack(PlayerContext player, long nanos) {
        if (ticksSinceAnswer < 1 || ticksSinceAnswer >= FRAME_TICKS || answered < MIN_ANSWERS
                || flyingBeforeAnswer == Long.MIN_VALUE || nanos - timerSlowUntil < 0L
                || player.legacyClient() || Protocols.newerThan18(player.protocol())) {
            return;
        }
        LatencyTracker latency = player.latency();
        long floor = latency.floorNanos(nanos);
        long proven = answerSent + floor - flyingBeforeAnswer;
        if (proven < (ticksSinceAnswer + 1) * TICK_NANOS + ALLOWANCE_MS * MS
                + latency.floorSpreadNanos(nanos, floor)) {
            return;
        }
        burstLateAttack = true;
        lateAttacks++;
        CheckSettings s = config.get().get(CheckType.FAKELAG_D);
        if (s.enabled) {
            fail(player, s, String.format("attack in tick %d of a frame that began %.0fms after the last tick; a click is"
                    + " always in the first", ticksSinceAnswer + 1, proven / 1e6));
        }
    }

    private void fail(PlayerContext player, CheckSettings s, String detail) {
        check.failWeighted(player, s, sink, 1.0D + Math.min(1.0D, burstGap / 1e6 / FULL_WEIGHT_MS), burstGap / 1e6,
                detail);
    }

    /** Second sign: the target came into reach during this stall, as during too many of the last ones. */
    private void judgeReach(PlayerContext player) {
        double log = reach.stallEnded(burstTicks);
        CheckSettings s = config.get().get(CheckType.FAKELAG_D);
        if (log > -REACH_LOG - s.margin || !s.enabled) {
            return;
        }
        fail(player, s, String.format("%.0fms without ticks, and the target came into reach meanwhile, as in %d of the last"
                + " %d stalls; %.1f expected (chance 10^%.1f)", burstGap / 1e6, reach.hits(), reach.stalls(),
                reach.expected(), log));
        reach.forget();
    }

    private void finishBurst(PlayerContext player) {
        burst = false;
        judgeReach(player);
        if (burstTicks < MIN_TICKS || !burstCombat
                || burstPacketsBeforeLast - burstFirstPackets + 1 < MIN_PACKETS_BEFORE) {
            return;
        }
        int n = Math.min(MAX_TICKS, burstTicks);
        double bound = 1.0D / n;
        double q = Math.min(bound, (patternTicks[n] + PRIOR_TICKS * bound) / (combatTicks + PRIOR_TICKS));
        boolean hit = burstLastAttacked && !burstEarlierAttack;
        ringHit[ringNext] = hit;
        ringQ[ringNext] = q;
        ringNext = (ringNext + 1) % WINDOW;
        ringCount = Math.min(WINDOW, ringCount + 1);
        judged++;
        CheckSettings s = config.get().get(CheckType.FAKELAG_D);
        if (!hit) {
            check.pass(s);
            return;
        }
        hits++;
        int h = 0;
        double expected = 0.0D;
        for (int i = 0; i < ringCount; i++) {
            h += ringHit[i] ? 1 : 0;
            expected += ringQ[i];
        }
        if (h < MIN_HITS + Math.round(s.margin)) {
            return;
        }
        double tail = poissonTail(h, expected);
        if (tail > TAIL || !s.enabled) {
            return;
        }
        fail(player, s, String.format("%.0fms without ticks (floor %s), then %d ticks at once, the only attack in the last;"
                + " %d of the last %d stalls ended so, %.1f expected from the player's clicking", burstGap / 1e6,
                burstFloor < 0 ? "-" : String.format("%.0fms", burstFloor / 1e6), burstTicks, h, ringCount, expected));
    }

    /** P(X >= h) for X Poisson with mean {@code mean}. O(h), no allocation. */
    static double poissonTail(int h, double mean) {
        double term = Math.exp(-mean);
        double below = 0.0D;
        for (int k = 0; k < h; k++) {
            below += term;
            term *= mean / (k + 1);
        }
        return Math.max(0.0D, 1.0D - below);
    }

    public long judged() {
        return judged;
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

    public long failures() {
        return check.failures();
    }

    public int violations() {
        return check.violations();
    }

    public double buffer() {
        return check.buffer();
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.FAKELAG_D;
    }
}
