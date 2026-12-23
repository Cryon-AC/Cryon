package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;

import java.util.function.Supplier;

/**
 * VelocityE and VelocityI: jump resets timed by the knockback packet. Whether the client took the knockback at all is
 * PredictionA's to judge; a jump in that tick is a vanilla move, which only its timing gives away. See
 * {@code docs/checks/velocity.md}. Network thread only, no allocation per tick.
 *
 * <h2>VelocityE: jump resets that only the packet explains</h2>
 * A jump in the tick the client applies a knockback replaces its vertical motion ({@code EntityLivingBase.jump}), a
 * vanilla move ("jump reset") that PredictionA accepts. A human can only hit that tick by anticipating the hit, so the
 * misses fall on both sides: some jumps come 1-3 ticks early (the knockback then lands in the air), others too late
 * (no jump). A module that jumps in response to the {@code S12} hits the tick and never jumps early. Over the last
 * {@link #RESET_HISTORY} knockbacks on the ground, {@link #MIN_RESETS}+ exact jump resets with at most
 * {@code margin} early jumps per reset fail.
 *
 * <h2>VelocityI: a jump in the knockback tick far more often than in the tick before</h2>
 * VelocityE is silenced by a single early jump in its window, so a module that also jumps at random in fights passes
 * it at any reset rate. A human's jump in the knockback tick is anticipation, which misses by a tick as often as it
 * hits; a module adds a spike in exactly that tick. Over the last {@link #I_WINDOW} placed knockbacks, the share of
 * ground ticks with a jump in the knockback tick is compared with the share in the tick before it, raised by
 * {@link #I_PEAK} (the sharpest anticipation allowed) and two standard errors; a reset fails when the binomial tail is
 * below {@code 10^-margin}.
 *
 * A knockback is placed in the first tick whose packet acknowledges it, and only when that is one certain tick. An
 * explosion adds to the motion: no tick it may have come in is used.
 */
public final class JumpResetChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.MotionListener {

    /** Knockbacks smaller than this (blocks per tick) are not used. */
    static final double MIN_HORIZONTAL = 0.1D;
    /** Float arithmetic in the client's movement code. */
    static final double EPSILON = 0.002D;
    /** {@code EntityLivingBase.getJumpUpwardsMotion()}. */
    static final double JUMP_MOTION = (double) 0.42F;
    /** Knockbacks in flight kept (FFA: several attackers, rods and arrows within one ping). */
    static final int MAX_PENDING = 16;
    static final int JUMP_BOOST = 8;
    /** Jump boost levels a knockback's vertical motion is compared with (VelocityE skips one that equals a jump). */
    static final int JUMP_BOOST_LEVELS = 2;
    /** VelocityE: knockbacks on the ground remembered, and the exact jump resets among them that are judged. */
    static final int RESET_HISTORY = 50;
    static final int MIN_RESETS = 18;
    /** VelocityE: a jump this many ticks before the knockback tick counts as an early (anticipated) jump. */
    static final int EARLY_TICKS = 3;
    static final byte OUTCOME_NONE = 0;
    static final byte OUTCOME_RESET = 1;
    static final byte OUTCOME_EARLY = 2;
    /** VelocityI: placed knockbacks kept, ground ticks needed in the knockback tick and in the tick before. */
    static final int I_WINDOW = 100;
    static final int I_MIN_TICKS = 20;
    static final int I_MIN_BEFORE = 10;
    /**
     * VelocityI: how much more often a human may jump in the knockback tick than in the tick before. A very good
     * jump-resetter (60 % in the tick, 20 % one tick early, 20 % late: {@code JumpTimingTest}) has 3.75; 4 is the
     * smallest whole step above it.
     */
    static final double I_PEAK = 4.0D;
    /** Share of a knockback the client moved in its tick, at most this in the sum ({@code /ac profile}). */
    public static final double MAX_TAKEN = 1.5D;

    private final SubCheck resets = sub(CheckType.VELOCITY_E);
    private final SubCheck timing = sub(CheckType.VELOCITY_I);
    private final Effect jump = new Effect();
    /**
     * Explosions that may not have been applied yet: from the first one's transaction to the last one's. A second
     * explosion before the first was answered (two TNT in a tick) keeps the first's start: the client may take them in
     * different ticks.
     */
    private long explosionFrom = -1;
    private long explosionTo = -1;

    private boolean hasPrev;
    private double prevX;
    private double prevY;
    private double prevZ;
    private boolean prevExact;
    /**
     * The last position sent was on the ground, and so was every tick since: the height is exact, also after ticks that
     * left the position out (no two floors are that close to each other).
     */
    private boolean standing;
    private boolean prevOnGround;
    private boolean ppOnGround = true;
    private boolean prevUsable;
    private long prevPlacements;
    // VelocityE: knockbacks waiting for their tick, the outcomes of the last ones, jump ticks.
    private final long[] resetSeq = new long[MAX_PENDING];
    private final long[] resetTick = new long[MAX_PENDING];
    private final boolean[] resetUnclear = new boolean[MAX_PENDING];
    private final byte[] resetOutcome = new byte[MAX_PENDING];
    private final double[] resetX = new double[MAX_PENDING];
    private final double[] resetZ = new double[MAX_PENDING];
    private int resetPending;
    private final byte[] outcomes = new byte[RESET_HISTORY];
    private int outcomeCount;
    private int outcomeNext;
    /** Exact jump resets and early jumps among {@link #outcomes}, kept as they enter and leave. */
    private int windowResets;
    private int windowEarly;
    private long tickNo;
    private long lastJumpTick = Long.MIN_VALUE / 2;
    private long jumpResets;
    private long earlyJumps;
    /**
     * VelocityI: this tick and the one before, each -1 (not usable, not standing on the ground for the two moves before
     * it or the height not known), 0 (standing, no jump) or 1 (an exact jump from standing); and per placed knockback
     * both.
     */
    private byte jumpObsNow = -1;
    private byte jumpObsBefore = -1;
    private final byte[] iBefore = new byte[I_WINDOW];
    private final byte[] iTick = new byte[I_WINDOW];
    private int iCount;
    private int iNext;
    private int iTicks;
    private int iTickJumps;
    private int iBefores;
    private int iBeforeJumps;
    /** Lowest log10 chance seen (0 before one), for diagnostics. */
    private double iLowestLog;
    private long knockbacks;
    private double knockbackTaken;

    public JumpResetChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.VELOCITY_E, CheckType.VELOCITY_I);
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        // Knockbacks only, and none a jump could be mistaken for.
        if (x * x + z * z < MIN_HORIZONTAL * MIN_HORIZONTAL
                || jumpReplaced(y, 0.01D, Math.max(JUMP_BOOST_LEVELS, jump.max()))) {
            return;
        }
        if (resetPending == MAX_PENDING) {
            removeReset(0);
        }
        resetSeq[resetPending] = player.latency().sentSequence();
        resetTick[resetPending] = -1;
        resetUnclear[resetPending] = false;
        resetX[resetPending] = x;
        resetZ[resetPending] = z;
        resetPending++;
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        long seq = player.latency().sentSequence();
        if (explosionTo < 0) {
            explosionFrom = seq;
        }
        explosionTo = seq;
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        if (effectId == JUMP_BOOST) {
            jump.set(amplifier + 1, player.latency().sentSequence());
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // A translator's packet for a tick the client skipped (it moved nothing): the next packet is the tick.
            return;
        }
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        boolean usable = hasPrev && self.hasPosition() && self.hasLook()
                && player.pendingTeleports() == 0 && player.placements() == prevPlacements
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !(player.selfEntityId() != -1 && player.riding().possiblyRiding(player.selfEntityId(), acked))
                && !player.possiblyDead(acked) && !player.loadingWorld()
                && !(explosionTo >= 0 && explosionFrom <= acked);
        if (explosionTo >= 0 && explosionTo < acked) {
            explosionTo = -1;
        }
        jumpResets(player, self, acked, usable);
        prevUsable = usable;
        ppOnGround = prevOnGround;
        jump.settle(acked);
        hasPrev = self.hasPosition();
        prevX = self.x();
        prevY = self.y();
        prevZ = self.z();
        prevExact = self.positionExact();
        standing = self.onGround() && usable && (prevExact || standing);
        prevOnGround = self.onGround();
        prevPlacements = player.placements();
    }

    /**
     * VelocityE: places each knockback in the tick the client applied it (only when that is one certain tick) and
     * records whether the client jumped in it from the ground, jumped up to {@link #EARLY_TICKS} ticks before it, or
     * neither while on the ground.
     */
    private void jumpResets(PlayerContext player, SelfState self, long acked, boolean usable) {
        tickNo++;
        boolean jumped = false;
        boolean exactJump = false;
        // A tick that leaves the position out after a known height moved less than a jump does.
        boolean known = standing || prevExact && self.positionExact();
        if (usable && prevOnGround) {
            double slack = (prevExact || standing ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                    + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + EPSILON;
            double dy = self.y() - prevY;
            jumped = jumpReplaced(dy, slack, jump.max());
            exactJump = jumped && known;
        }
        jumpObsBefore = jumpObsNow;
        // Standing: on the ground after the last two moves. A held jump key leaves the ground the tick after landing,
        // so bunny hops never count and cannot raise the share before the knockback tick.
        jumpObsNow = usable && prevUsable && ppOnGround && prevOnGround && known
                ? (byte) (exactJump ? 1 : 0) : (byte) -1;
        for (int i = 0; i < resetPending; ) {
            if (!usable) {
                resetUnclear[i] = true;
            }
            if (resetTick[i] < 0 && acked >= resetSeq[i]) {
                // The first tick that may hold the knockback.
                resetTick[i] = tickNo;
                boolean early = tickNo - lastJumpTick <= EARLY_TICKS;
                resetOutcome[i] = prevOnGround && exactJump ? OUTCOME_RESET
                        : early ? OUTCOME_EARLY : prevOnGround && !jumped ? OUTCOME_NONE : -1;
            }
            if (resetTick[i] >= 0 && acked > resetSeq[i]) {
                // Certainly applied by now: only a knockback that may have come in this tick alone is placed.
                if (resetTick[i] == tickNo && !resetUnclear[i]) {
                    if (resetOutcome[i] >= 0) {
                        settleReset(player, resetOutcome[i]);
                    }
                    jumpTiming(player);
                    // The next one may have replaced it in the same tick: then neither is measured.
                    if (resetPending == 1) {
                        measure(self, resetX[i], resetZ[i]);
                    }
                }
                removeReset(i);
                continue;
            }
            i++;
        }
        if (jumped) {
            lastJumpTick = tickNo;
        }
    }

    private void settleReset(PlayerContext player, byte outcome) {
        if (outcomeCount == RESET_HISTORY) {
            // Full: the oldest outcome (at outcomeNext) leaves the window.
            countOutcome(outcomes[outcomeNext], -1);
            outcomeCount--;
        }
        outcomes[outcomeNext] = outcome;
        outcomeNext = (outcomeNext + 1) % RESET_HISTORY;
        outcomeCount++;
        countOutcome(outcome, 1);
        if (outcome == OUTCOME_RESET) {
            jumpResets++;
        } else if (outcome == OUTCOME_EARLY) {
            earlyJumps++;
        }
        int resets = windowResets;
        int early = windowEarly;
        CheckSettings s = settings(CheckType.VELOCITY_E);
        boolean significant = resets >= MIN_RESETS && early <= s.margin * resets;
        if (!s.enabled || significant && outcome != OUTCOME_RESET) {
            // No pass while the window fails: a module that resets a share of the knockbacks only cannot pay its
            // failures back with the others.
            return;
        }
        if (!significant) {
            this.resets.pass(s);
            return;
        }
        // Weight 1: each failure is one more reset in a window that is already significant.
        this.resets.failWeighted(player, s, sink, 1.0D, 0.0D, String.format("jump reset in %d of the last %d "
                + "knockbacks on the ground, %d jumps early", resets, outcomeCount, early));
    }

    /** The share of the knockback the client moved along it in its tick ({@code /ac profile}). */
    private void measure(SelfState self, double x, double z) {
        double taken = ((self.x() - prevX) * x + (self.z() - prevZ) * z) / (x * x + z * z);
        knockbacks++;
        knockbackTaken += Math.max(0.0D, Math.min(MAX_TAKEN, taken));
    }

    private void countOutcome(byte outcome, int delta) {
        if (outcome == OUTCOME_RESET) {
            windowResets += delta;
        } else if (outcome == OUTCOME_EARLY) {
            windowEarly += delta;
        }
    }

    /**
     * VelocityI: records the knockback tick and the tick before it (whether the client jumped from the ground in them)
     * and judges a jump in the knockback tick against the rate in the tick before.
     */
    private void jumpTiming(PlayerContext player) {
        byte now = jumpObsNow;
        byte before = jumpObsBefore;
        if (now < 0 && before < 0) {
            return;
        }
        if (iCount == I_WINDOW) {
            forget(iBefore[iNext], iTick[iNext]);
        } else {
            iCount++;
        }
        iBefore[iNext] = before;
        iTick[iNext] = now;
        iNext = (iNext + 1) % I_WINDOW;
        if (now >= 0) {
            iTicks++;
            iTickJumps += now;
        }
        if (before >= 0) {
            iBefores++;
            iBeforeJumps += before;
        }
        if (now < 0 || iTicks < I_MIN_TICKS || iBefores < I_MIN_BEFORE) {
            return;
        }
        double log = VelocityHitChecks.log10Tail(iTicks, iTickJumps, jumpAllowance(iBeforeJumps, iBefores));
        iLowestLog = Math.min(iLowestLog, log);
        CheckSettings s = settings(CheckType.VELOCITY_I);
        boolean significant = log < -s.margin;
        if (!s.enabled || now == 1 != significant) {
            // A jump explained by the tick before: neither pass nor fail. A knockback without a jump while the
            // window is still significant: no pass either, so a module that resets a share of the knockbacks only
            // cannot pay its failures back with the others.
            return;
        }
        if (now == 0) {
            timing.pass(s);
            return;
        }
        // Weight 1, as VelocityE: the tail is in the detail.
        timing.failWeighted(player, s, sink, 1.0D, 0.0D, String.format("jumped in the knockback tick %d of %d times "
                + "on the ground, in the tick before %d of %d (1 in 10^%.1f for anticipation)", iTickJumps, iTicks,
                iBeforeJumps, iBefores, -log));
    }

    private void forget(byte before, byte now) {
        if (now >= 0) {
            iTicks--;
            iTickJumps -= now;
        }
        if (before >= 0) {
            iBefores--;
            iBeforeJumps -= before;
        }
    }

    /**
     * VelocityI: the highest jump rate a human's anticipation allows in the knockback tick: the rate in the tick before
     * (with one jump and one miss added, so that a short count of either is not certainty), raised by two standard
     * errors, times {@link #I_PEAK}.
     */
    static double jumpAllowance(int jumpsBefore, int ticksBefore) {
        double p = (jumpsBefore + 1.0D) / (ticksBefore + 2.0D);
        return Math.min(1.0D, I_PEAK * (p + 2.0D * Math.sqrt(p * (1.0D - p) / (ticksBefore + 2.0D))));
    }

    private void removeReset(int i) {
        resetPending--;
        for (int k = i; k < resetPending; k++) {
            resetSeq[k] = resetSeq[k + 1];
            resetTick[k] = resetTick[k + 1];
            resetUnclear[k] = resetUnclear[k + 1];
            resetOutcome[k] = resetOutcome[k + 1];
            resetX[k] = resetX[k + 1];
            resetZ[k] = resetZ[k + 1];
        }
    }

    /** A jump of any level the client may have sets motionY to exactly this. */
    private static boolean jumpReplaced(double dy, double slack, int maxBoost) {
        for (int level = 0; level <= maxBoost; level++) {
            if (Math.abs(dy - (JUMP_MOTION + 0.1D * level)) <= slack) {
                return true;
            }
        }
        return false;
    }

    /** Placed knockbacks whose share was measured ({@code /ac profile}). */
    public long knockbacks() {
        return knockbacks;
    }

    /** Sum of the shares of {@link #knockbacks()} (each 0-{@value #MAX_TAKEN}). */
    public double knockbackTaken() {
        return knockbackTaken;
    }

    /** The rules judged here. */
    public static boolean judges(CheckType type) {
        return type == CheckType.VELOCITY_E || type == CheckType.VELOCITY_I;
    }

    /** VelocityI: lowest log10 chance seen (0 before one), and the ground ticks counted in its window. */
    public double jumpTimingLowestLog() {
        return iLowestLog;
    }

    public int jumpTimingTicks() {
        return iTicks;
    }

    /** VelocityE: knockbacks on the ground met with an exact jump reset, and with a jump 1-3 ticks early. */
    public long jumpResets() {
        return jumpResets;
    }

    public long earlyJumps() {
        return earlyJumps;
    }

    /** A potion level the client may have, as the highest of the old and new level until the change is acked. */
    private static final class Effect {
        private int level;
        private int previous;
        private long seq = -1;

        void set(int newLevel, long sentSeq) {
            previous = Math.max(previous, level);
            level = Math.max(0, newLevel);
            seq = sentSeq;
        }

        void settle(long acked) {
            if (seq >= 0 && acked > seq) {
                previous = 0;
                seq = -1;
            }
        }

        int max() {
            return Math.max(level, previous);
        }
    }
}
