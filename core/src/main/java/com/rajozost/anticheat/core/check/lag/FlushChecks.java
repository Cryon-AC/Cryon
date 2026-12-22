package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

import java.util.function.Supplier;

/**
 * FakeLagD: own packets held until an own attack, then flushed with it. See {@code docs/checks/backtrack-fakelag.md}.
 *
 * <p>A FakeLag that flushes on attack (LiquidBounce, Vape, Drip LagRange, HitFlick with Blink) holds every own packet
 * and sends the held ticks the moment the player attacks: the burst that ends the stall has one attack, in its last
 * tick. The network does not know what a packet holds. A lost uplink segment, a Wi-Fi stall or a server that reads
 * late release on a timer of their own, so the last tick of a stall's burst is a random tick of the player's own click
 * stream. A frozen client handles the clicks made during the freeze in the first tick it catches up, not the last.
 *
 * <p>So the null hypothesis needs no model of the connection, only the player's own clicking: the chance that a random
 * fighting tick has an attack and none in the {@code N - 1} ticks before it is the share of fighting ticks that do
 * ({@code q(N)}, counted per player, with a prior at its bound {@code 1 / N} and capped there). For each stall of
 * {@value #MIN_GAP_MS} ms or more whose burst brought {@value #MIN_TICKS}+ ticks, {@value #MIN_PACKETS_BEFORE}+ client
 * packets before its last tick, and ended in a fighting tick, the hit (the burst's only attack in its last tick) and
 * {@code q(N)} go into a ring of the last {@value #WINDOW} such stalls. A hit fails when the ring holds
 * {@value #MIN_HITS}+ hits (plus the check's margin) and so many that a Poisson count with the ring's expected hits
 * reaches it with a chance of {@value #TAIL} or less.
 *
 * <p>The packet minimum keeps out TCP's own releases: a lost segment is resent after three duplicate ACKs or when a
 * later segment is SACKed, so the attack's packets can release a stall only when few packets went out behind the
 * lost one. Works at any floor (the test is on the order of packets, not their delay). O(1) per tick, O(20) per
 * attack, no allocation.
 */
public final class FlushChecks implements PlayerContext.TickListener, AttackListener {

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
    private static final double FULL_WEIGHT_MS = 500.0D;
    private static final long MS = 1_000_000L;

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

    public FlushChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult result) {
        // Resolved at the flying packet that ends the attack's tick, before that tick's listeners run.
        attackInTick = true;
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
    }

    private void finishBurst(PlayerContext player) {
        burst = false;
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
        check.failWeighted(player, s, sink, 1.0D + Math.min(1.0D, burstGap / 1e6 / FULL_WEIGHT_MS), burstGap / 1e6,
                String.format("%.0fms without ticks (floor %s), then %d ticks at once, the only attack in the last;"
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
