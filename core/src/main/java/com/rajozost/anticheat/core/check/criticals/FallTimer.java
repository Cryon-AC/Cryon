package com.rajozost.anticheat.core.check.criticals;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.FreezeDip;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.TickRate;
import com.rajozost.anticheat.core.self.SelfState;

import java.util.Arrays;

/** CriticalsC: a timer slowed on the way down of a jump in a fight, against real time and the player's ground ticks. */
final class FallTimer {

    static final double TICK_MS = 50.0D;
    /** The last falls and ground stretches whose medians are compared. */
    static final int PHASES = 10;
    /** Falls the line's noise is read from, the oldest dropped. */
    static final int NOISE_PHASES = 40;
    /** With fewer falls than this, the ways up of the last jumps are read too. */
    static final int NOISE_LEAST = 16;
    /** The share of a jittery line's falls that lie one deviation or more below real time. */
    static final double NOISE_SHARE = 0.16D;
    /** How many times one fall's noise the median of {@link #PHASES} must be off: about five deviations. */
    static final double NOISE_FACTOR = 2.0D;
    /** Fewest ticks in a phase: shorter ones are mostly clock quantization. */
    static final int MIN_PHASE_TICKS = 5;
    /** A jump is about 12 ticks; longer air phases are falls, not criticals. */
    static final int MAX_AIR_TICKS = 40;
    /** Ground stretches longer than this are cut: the end is what matters, right before the next jump. */
    static final int MAX_GROUND_TICKS = 40;
    /** Most clock progress credited per tick of a phase, so one stall moves a phase but not the median. */
    static final double MAX_RATIO = 3.0D;
    /** A jump falls for about 6 ticks plus the landing tick; shorter falls are mostly clock quantization. */
    static final int MIN_FALL_TICKS = 4;
    private static final long NO_FALL = Long.MIN_VALUE;
    /** The clock moves in steps of one transaction (one per server tick), so it may be short by up to one step. */
    static final long CLOCK_STEP_NANOS = 50_000_000L;
    /** Fewest ground stretches before their median replaces real time (1.0) as the baseline. */
    static final int MIN_GROUND_PHASES = 3;
    /** After a tick that fell this far the next one falls at least as far or lands: a 1.9+ client sends it. */
    private static final double SENT_DROP = 0.07D;
    private static final long MS = 1_000_000L;

    private final SubCheck check;
    private boolean clockStarted;
    private boolean wasOnGround = true;
    private long phaseStartClock;
    private long phaseStartNanos;
    private int phaseTicks;
    private boolean phaseAttacked;
    private boolean phaseUsable;
    /** Every tick of the phase, of the way up and of the way down sent a packet: their number is known. */
    private boolean phaseExact;
    private boolean riseExact;
    private boolean fallExact;
    private final double[] sorted = new double[NOISE_PHASES];
    private final double[] air = new double[NOISE_PHASES];
    private int airCount;
    private int airNext;
    private final double[] rises = new double[NOISE_LEAST - PHASES];
    private int riseCount;
    private int riseNext;
    private final double[] ground = new double[PHASES];
    private int groundCount;
    private int groundNext;
    private long airPhases;
    /** The value of {@link #airPhases} when the check last failed one. */
    private long lastJudgedFall;
    private double lastAirMedian = Double.NaN;
    private boolean hasLastY;
    private double lastY;
    /** How far the last packet went down. */
    private double lastDrop;
    private long lastClock;
    private long lastNanos;
    private long fallStartNanos;
    private long fallStartClock = NO_FALL;
    private int fallTicks;
    private double lastGroundMedian = Double.NaN;
    private final FallFrames frames = new FallFrames();
    /** What vanilla's timer loses after a freeze, and the longest tick (ms) it explains in this phase and its fall. */
    private final FreezeDip dip = new FreezeDip(FreezeDip.HELD_NANOS);
    private double phaseTickMs = TICK_MS;
    private double fallTickMs = TICK_MS;

    FallTimer(SubCheck check) {
        this.check = check;
    }

    /**
     * A flying packet that ended a tick. {@code combat}: an attack in it or shortly before. {@code adjacent}: no tick was
     * left out between this packet and the one before. A client that skips idle ticks may leave out the top of a jump;
     * from there on every tick falls too far to be left out ({@link #SENT_DROP}).
     */
    void onTick(PlayerContext player, long nanos, boolean attacked, boolean combat, boolean adjacent) {
        LatencyTracker latency = player.latency();
        SelfState self = player.self();
        if (latency.ackedSequence() == 0) {
            return;
        }
        long clock = latency.lastAckNanos() - latency.lastRttNanos();
        boolean descending = self.positionExact() && hasLastY && self.y() < lastY;
        boolean certain = adjacent || lastDrop >= SENT_DROP;
        lastDrop = descending ? lastY - self.y() : 0.0D;
        if (self.positionExact()) {
            lastY = self.y();
            hasLastY = true;
        }
        long previousClock = lastClock;
        long previousNanos = lastNanos;
        lastClock = clock;
        lastNanos = nanos;
        double step = clockStarted ? (nanos - previousNanos) / 1e6D : TICK_MS;
        if (certain) {
            frames.tick(step);
        }
        if (step * MS > FreezeDip.GAP_NANOS) {
            dip.froze(nanos, nanos - previousNanos);
        }
        if (!clockStarted) {
            clockStarted = true;
            startPhase(clock, nanos, self.onGround());
            return;
        }
        phaseExact &= certain;
        if (self.onGround() != wasOnGround) {
            frames.late(step);
            endPhase(player, clock, nanos, combat);
            startPhase(clock, nanos, self.onGround());
            return;
        }
        if (!wasOnGround) {
            fall(descending, step, certain ? previousClock : clock, certain ? previousNanos : nanos, certain);
        }
        phaseTicks++;
        phaseAttacked |= attacked;
        phaseUsable &= player.pendingTeleports() == 0 && TickRate.normal(player.tickRate())
                && !player.riding().possiblyRiding(player.selfEntityId(), latency.ackedSequence());
        if (wasOnGround && phaseTicks > MAX_GROUND_TICKS) {
            // Keep only the ground ticks right before the next jump.
            startPhase(clock, nanos, true);
        }
    }

    /**
     * A tick in the air. The fall starts after the previous tick (the top of the jump): only the way down is measured.
     * After a top that may have been left out ({@code certain} is false) it starts with this tick.
     */
    private void fall(boolean descending, double step, long fromClock, long fromNanos, boolean certain) {
        boolean counts = fallStartClock != NO_FALL;
        fallExact &= certain;
        if (descending && !counts) {
            counts = certain;
            riseExact = phaseExact;
            fallExact = true;
            fallStartClock = fromClock;
            fallStartNanos = fromNanos;
            fallTickMs = longestTick(fromNanos);
            frames.fallStarts(fallTickMs);
        }
        if (counts) {
            fallTicks++;
            frames.late(step);
        }
    }

    /** The longest a tick of a client without a timer takes (ms): 50, and up to a quarter more after a freeze. */
    private double longestTick(long nanos) {
        return TICK_MS / (1.0D - dip.share(nanos));
    }

    private void startPhase(long clock, long nanos, boolean onGround) {
        wasOnGround = onGround;
        phaseStartClock = clock;
        phaseStartNanos = nanos;
        phaseTickMs = longestTick(nanos);
        phaseTicks = 0;
        phaseAttacked = false;
        phaseUsable = true;
        phaseExact = true;
        riseExact = false;
        fallExact = true;
        fallStartClock = NO_FALL;
        fallTicks = 0;
    }

    private void endPhase(PlayerContext player, long clock, long nanos, boolean combat) {
        // The phase ends with this tick: its ticks are the ones since the start, this one included.
        int ticks = phaseTicks + 1;
        if (!phaseUsable || !(wasOnGround ? phaseExact : fallExact) || !(combat || phaseAttacked)
                || ticks < MIN_PHASE_TICKS) {
            return;
        }
        double ratio = slowness(clock - phaseStartClock, nanos - phaseStartNanos, ticks, phaseTickMs);
        if (wasOnGround) {
            ground[groundNext] = ratio;
            groundNext = (groundNext + 1) % PHASES;
            groundCount = Math.min(PHASES, groundCount + 1);
            return;
        }
        // The way down: from the top of the jump to the landing tick, which is one more tick.
        int falling = fallTicks + 1;
        if (ticks > MAX_AIR_TICKS || !phaseAttacked || fallStartClock == NO_FALL || falling < MIN_FALL_TICKS) {
            return;
        }
        if (ticks > falling && riseExact) {
            rises[riseNext] = slowness(fallStartClock - phaseStartClock, fallStartNanos - phaseStartNanos,
                    ticks - falling, phaseTickMs);
            riseNext = (riseNext + 1) % rises.length;
            riseCount = Math.min(rises.length, riseCount + 1);
        }
        ratio = slowness(clock - fallStartClock, nanos - fallStartNanos, falling, fallTickMs);
        if (ratio > 1.0D && frames.explainFall()) {
            // Ticks on time that waited for the client's next frame look like this too.
            ratio = 1.0D;
        }
        air[airNext] = ratio;
        airNext = (airNext + 1) % NOISE_PHASES;
        airCount = Math.min(NOISE_PHASES, airCount + 1);
        airPhases++;
        if (airCount >= PHASES) {
            judge(player);
        }
    }

    /** One more fall: the medians against real time, the ground and the line's noise. */
    private void judge(PlayerContext player) {
        double airMedian = median(air, airNext, PHASES);
        double groundMedian = groundCount >= MIN_GROUND_PHASES ? median(ground, groundNext, groundCount) : 1.0D;
        lastAirMedian = airMedian;
        lastGroundMedian = groundMedian;
        double margin = check.settings().margin;
        double excess = Math.min(airMedian - 1.0D, airMedian - groundMedian);
        double least = excess < margin ? margin : Math.max(margin, NOISE_FACTOR * noise());
        boolean noise = excess < least;
        if (!noise || excess >= margin && airPhases - lastJudgedFall >= PHASES) {
            lastJudgedFall = airPhases;
            double weight = 1.0D + Math.min(1.0D, Math.max(0.0D, excess - least) / Math.max(0.05D, margin));
            if (noise && check.buffer() == 0.0D && weight < check.settings().threshold) {
                // Chance makes one of these: it counts, and the next one is reported.
                check.failQuietly(check.settings(), weight);
                return;
            }
            check.failWeighted(player, weight, excess * 100.0D, String.format(
                    "ticks on the way down %.0f%% slower (median of %d jumps), ground %.0f%%",
                    (airMedian - 1.0D) * 100.0D, PHASES, (groundMedian - 1.0D) * 100.0D));
        } else if (excess < margin) {
            check.pass();
        }
    }

    /**
     * Arrival time, capped by the clock lower bound plus one transaction step. Arrival times are exact but follow
     * uplink holds and clumps; the clock is not affected by those, but moves in steps of one transaction and jumps
     * ahead when the server writes an extra transaction after a burst (a hit), which legit falls with attacks hit
     * often. A slow timer stretches both, network effects rarely both at once. Up to {@code tickMs} a tick is real time:
     * vanilla's own timer after a freeze.
     */
    private static double slowness(long clockNanos, long arrivalNanos, int ticks, double tickMs) {
        double ms = Math.min(clockNanos + CLOCK_STEP_NANOS, arrivalNanos) / 1e6;
        double ratio = ms / (ticks * TICK_MS);
        if (ratio > 1.0D) {
            ratio = Math.max(1.0D, ms / (ticks * tickMs));
        }
        return Math.min(MAX_RATIO, Math.max(0.0D, ratio));
    }

    /**
     * How much the line's jitter moves one fall (share of its time). A fall of 6 ticks is timed by its first and last
     * packet, so 20 ms of jitter moves it by 7 %. It makes as many falls faster than real time as slower, so the falls
     * below real time measure it. A timer that catches up in some falls makes those too: what this noise explains still
     * fails, once per {@link #PHASES} falls, and is reported from the second one on.
     */
    private double noise() {
        int count = airCount;
        System.arraycopy(air, 0, sorted, 0, count);
        for (int i = 1; i <= riseCount && count < NOISE_LEAST; i++) {
            sorted[count++] = rises[(riseNext - i + rises.length) % rises.length];
        }
        Arrays.sort(sorted, 0, count);
        return Math.max(0.0D, 1.0D - sorted[(int) (NOISE_SHARE * count)]);
    }

    /** The median of the last {@code count} values of a ring whose next slot is {@code next}. */
    private double median(double[] ring, int next, int count) {
        for (int i = 0; i < count; i++) {
            sorted[i] = ring[(next - 1 - i + ring.length) % ring.length];
        }
        Arrays.sort(sorted, 0, count);
        return count % 2 == 1 ? sorted[count / 2] : (sorted[count / 2 - 1] + sorted[count / 2]) / 2.0D;
    }

    /** Falls with an attack measured so far. */
    long falls() {
        return airPhases;
    }

    /** Latest median slowness of the falls (1.0 = real time), NaN before {@link #PHASES} were measured. */
    double airMedian() {
        return lastAirMedian;
    }

    double groundMedian() {
        return lastGroundMedian;
    }
}
