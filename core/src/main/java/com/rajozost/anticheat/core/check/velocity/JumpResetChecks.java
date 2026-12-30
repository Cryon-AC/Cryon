package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.KeyInput;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.InputKeys;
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
 * {@code margin} early jumps per reset fail; a reset in a tick with more time for the keys than usual counts as less
 * than one ({@link JumpTiming#ease}). Where the client reports its keys (1.21.2+), a press up to
 * {@link #EARLY_TICKS} ticks after the knockback is a miss like an early one.
 *
 * <h2>VelocityI: a jump in the knockback tick far more often than in the tick before</h2>
 * VelocityE is silenced by a single early jump in its window, so a module that also jumps at random in fights passes
 * it at any reset rate. A human's jump in the knockback tick is anticipation, which misses by a tick as often as it
 * hits; a module adds a spike in exactly that tick. {@link JumpTiming} keeps the last knockbacks and compares; a reset
 * fails when the binomial tail is below {@code 10^-margin}. A 1.21.2+ client whose keys are reported is judged by its
 * presses of the jump key, also the ones that came too late to jump.
 *
 * A knockback is placed in the first tick whose packet acknowledges it, and only when that is one certain tick. An
 * explosion adds to the motion, and a velocity may lift as a jump does: no tick either may have come in is used. Nor is
 * one whose frame gave the hand more time than a tick ({@link InputTime}).
 */
public final class JumpResetChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.MotionListener, PlayerContext.TransactionListener {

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
    /** VelocityE by positions: landings in a row without a jump that show the player neither holds nor buffers it. */
    static final int QUIET_LANDINGS = 20;
    static final byte OUTCOME_NONE = 0;
    static final byte OUTCOME_RESET = 1;
    /** Jumped too early, or by the keys pressed too late. */
    static final byte OUTCOME_MISSED = 2;
    /** Share of a knockback the client moved in its tick, at most this in the sum ({@code /ac profile}). */
    public static final double MAX_TAKEN = 1.5D;

    private final SubCheck resets = sub(CheckType.VELOCITY_E);
    private final SubCheck timing = sub(CheckType.VELOCITY_I);
    private final Effect jump = new Effect();
    /**
     * Pushes that may not have been applied yet and hide whether the client jumped (an explosion, a velocity that lifts
     * as a jump does): from the first one's transaction to the last one's. A second one before the first was answered
     * (two TNT in a tick) keeps the first's start: the client may take them in different ticks.
     */
    private long hidingFrom = -1;
    private long hidingTo = -1;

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
    private final double[] resetX = new double[MAX_PENDING];
    private final double[] resetY = new double[MAX_PENDING];
    private final double[] resetZ = new double[MAX_PENDING];
    private int resetPending;
    private final byte[] outcomes = new byte[RESET_HISTORY];
    private int outcomeCount;
    private int outcomeNext;
    /** What each reset among them is worth in percent: less where the tick had more time for the keys. */
    private final byte[] worths = new byte[RESET_HISTORY];
    private int windowWorth;
    /** Exact jump resets and missed ones among {@link #outcomes}, kept as they enter and leave. */
    private int windowResets;
    private int windowMissed;
    private long tickNo;
    private long lastJumpTick = Long.MIN_VALUE / 2;
    /** That jump was made in the tick of a knockback. */
    private boolean lastJumpReset;
    private long jumpResets;
    /** VelocityE: hit since the last landing, and landings after a hit in a row that no jump followed at once. */
    private boolean hitInAir;
    private int quietLandings;
    /** VelocityI's evidence. */
    private final JumpTiming jumpTiming = new JumpTiming();
    private final InputTime inputTime = new InputTime();
    /** The time the hand had for this tick's keys. */
    private long keyNanos;
    /** The client's keys are reported (1.21.2+), and the jump key was up in the last tick. */
    private boolean keyed;
    private boolean jumpKeyUp;
    /** {@link #jumpKeyUp} before this tick. */
    private boolean jumpKeyWasUp;
    /** The jump key went down in this tick. */
    private boolean pressed;
    /** The tick of the last outcome if that was {@link #OUTCOME_NONE}: a press soon after makes it a miss. */
    private long noneTick = Long.MIN_VALUE / 2;
    /** Lowest log10 chance seen (0 before one), for diagnostics. */
    private double iLowestLog;
    private long knockbacks;
    private double knockbackTaken;

    public JumpResetChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.VELOCITY_E, CheckType.VELOCITY_I);
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        if (likeAJump(y)) {
            // Also in the tick of another knockback.
            hideJumps(player.latency().sentSequence());
            return;
        }
        if (x * x + z * z < MIN_HORIZONTAL * MIN_HORIZONTAL) {
            return;
        }
        if (resetPending == MAX_PENDING) {
            removeReset(0);
        }
        resetSeq[resetPending] = player.latency().sentSequence();
        resetTick[resetPending] = -1;
        resetUnclear[resetPending] = false;
        resetX[resetPending] = x;
        resetY[resetPending] = y;
        resetZ[resetPending] = z;
        resetPending++;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        inputTime.onAnswer(nanos);
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        hideJumps(player.latency().sentSequence());
    }

    /** Whether a velocity lifts as a jump of a level the client may have does. */
    private boolean likeAJump(double y) {
        return jumpReplaced(y, 0.01D, Math.max(JUMP_BOOST_LEVELS, jump.max()));
    }

    /** {@code seq}: the transaction written before what hides them. */
    private void hideJumps(long seq) {
        hidingFrom = hidingTo < 0 ? seq : Math.min(hidingFrom, seq);
        hidingTo = Math.max(hidingTo, seq);
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        if (effectId == JUMP_BOOST) {
            jump.set(amplifier + 1, player.latency().sentSequence());
            // A knockback on its way may lift as a jump of the new level does.
            for (int i = resetPending - 1; i >= 0; i--) {
                if (likeAJump(resetY[i])) {
                    hideJumps(resetSeq[i]);
                    removeReset(i);
                }
            }
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // A translator's packet for a tick the client skipped (it moved nothing): the next packet is the tick.
            return;
        }
        keyNanos = inputTime.onTick(nanos, player.skipsTicks());
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        boolean usable = hasPrev && self.hasPosition() && self.hasLook()
                && player.pendingTeleports() == 0 && player.placements() == prevPlacements
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !(player.selfEntityId() != -1 && player.riding().possiblyRiding(player.selfEntityId(), acked))
                && !player.possiblyDead(acked) && !player.loadingWorld()
                && !(hidingTo >= 0 && hidingFrom <= acked);
        if (hidingTo >= 0 && hidingTo < acked) {
            hidingTo = -1;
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
     * neither while on the ground. Two in one tick (two attackers, a plugin that sends its own) are one: the client
     * jumps once.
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
        observe(player.keys(), self, usable, known, exactJump);
        boolean hit = false;
        boolean placed = false;
        for (int i = 0; i < resetPending; ) {
            if (!usable) {
                resetUnclear[i] = true;
            }
            if (resetTick[i] < 0 && acked >= resetSeq[i]) {
                // The first tick that may hold the knockback.
                resetTick[i] = tickNo;
                hit = true;
            }
            if (resetTick[i] >= 0 && acked > resetSeq[i]) {
                // Certainly applied by now: only a knockback that may have come in this tick alone is placed.
                if (resetTick[i] == tickNo && !resetUnclear[i]) {
                    placed = true;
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
        if (placed) {
            byte outcome = outcome(exactJump, jumped);
            if (outcome >= 0) {
                settleReset(player, outcome);
            }
            jumpTiming(player);
        }
        landing(hit, usable, known, jumped);
        if (jumped) {
            lastJumpTick = tickNo;
            lastJumpReset = placed;
        }
        latePress();
    }

    /**
     * VelocityE: what a knockback in this tick says about the jump, or -1. A player who came down in the tick right
     * before it could not have jumped any sooner, and a jump key that is held or was pressed a little early jumps in
     * exactly this tick: the landing times that jump, not the packet. It counts where the keys show a press in this
     * tick, or by positions once {@link #QUIET_LANDINGS} landings without a hit were followed by no jump. A jump in the
     * tick of the knockback before is no early one for the next.
     */
    private byte outcome(boolean exactJump, boolean jumped) {
        if (tickNo - lastJumpTick <= EARLY_TICKS) {
            return lastJumpReset ? -1 : OUTCOME_MISSED;
        }
        boolean free = keyed ? jumpKeyWasUp : prevUsable && (ppOnGround || quietLandings >= QUIET_LANDINGS);
        if (!prevOnGround || !free || keyNanos > JumpTiming.LONGEST_NANOS) {
            return -1;
        }
        return exactJump ? OUTCOME_RESET : jumped ? -1 : OUTCOME_NONE;
    }

    /** VelocityE by positions: the first tick on the ground after a hit, without another hit in it. */
    private void landing(boolean hit, boolean usable, boolean known, boolean jumped) {
        if (prevOnGround && !ppOnGround && hitInAir && !hit) {
            if (jumped || !usable) {
                quietLandings = 0;
            } else if (known) {
                quietLandings++;
            }
        }
        hitInAir = hit || hitInAir && !prevOnGround;
    }

    /** VelocityE by the keys: a press soon after a knockback without a jump aimed at it and missed. */
    private void latePress() {
        if (pressed && noneTick < tickNo && tickNo - noneTick <= EARLY_TICKS) {
            outcomes[(outcomeNext + RESET_HISTORY - 1) % RESET_HISTORY] = OUTCOME_MISSED;
            windowMissed++;
            noneTick = Long.MIN_VALUE / 2;
        }
    }

    /** VelocityI: what this tick says, by the client's keys where they are reported. */
    private void observe(KeyInput keys, SelfState self, boolean usable, boolean known, boolean exactJump) {
        boolean reported = keys.inputReported();
        keyed |= reported;
        if (!keyed) {
            // Standing: on the ground after the last two moves. A held jump key leaves the ground the tick after
            // landing, so bunny hops never count and cannot raise the share before the knockback tick.
            jumpTiming.onTick(usable && prevUsable && ppOnGround && prevOnGround && known, exactJump, keyNanos);
            return;
        }
        boolean key = (keys.inputKeys() & InputKeys.JUMP) != 0;
        boolean judged = usable && reported && jumpKeyUp;
        jumpKeyWasUp = jumpKeyUp;
        pressed = judged && key;
        jumpTiming.onKeyedTick(judged, prevOnGround, self.onGround(), key || exactJump, keyNanos);
        jumpKeyUp = reported && !key;
    }

    private void settleReset(PlayerContext player, byte outcome) {
        if (outcomeCount == RESET_HISTORY) {
            // Full: the oldest outcome (at outcomeNext) leaves the window.
            countOutcome(outcomes[outcomeNext], -1);
            windowWorth -= worths[outcomeNext];
            outcomeCount--;
        }
        outcomes[outcomeNext] = outcome;
        worths[outcomeNext] = (byte) (outcome == OUTCOME_RESET ? 100.0D / JumpTiming.ease(keyNanos) : 0.0D);
        windowWorth += worths[outcomeNext];
        outcomeNext = (outcomeNext + 1) % RESET_HISTORY;
        outcomeCount++;
        countOutcome(outcome, 1);
        noneTick = outcome == OUTCOME_NONE ? tickNo : Long.MIN_VALUE / 2;
        if (outcome == OUTCOME_RESET) {
            jumpResets++;
        }
        int resets = windowResets;
        int missed = windowMissed;
        CheckSettings s = settings(CheckType.VELOCITY_E);
        boolean significant = windowWorth >= MIN_RESETS * 100 && missed <= s.margin * resets;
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
                + "knockbacks on the ground, %d jumps early%s", resets, outcomeCount, missed, keyed ? " or late" : ""));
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
        } else if (outcome == OUTCOME_MISSED) {
            windowMissed += delta;
        }
    }

    /** VelocityI: the knockback came in this tick; judges a jump in it against the ticks beside knockbacks. */
    private void jumpTiming(PlayerContext player) {
        if (!jumpTiming.onKnockback()) {
            return;
        }
        double log = jumpTiming.log10Chance();
        iLowestLog = Math.min(iLowestLog, log);
        CheckSettings s = settings(CheckType.VELOCITY_I);
        boolean jumped = jumpTiming.jumpedNow();
        if (!s.enabled || jumped != log < -s.margin) {
            // A jump explained by the ticks beside: neither pass nor fail. A knockback without a jump while the
            // window is still significant: no pass either, so a module that resets a share of the knockbacks only
            // cannot pay its failures back with the others.
            return;
        }
        if (!jumped) {
            timing.pass(s);
            return;
        }
        // Weight 1, as VelocityE: the tail is in the detail.
        timing.failWeighted(player, s, sink, 1.0D, 0.0D, jumpTiming.detail(log));
    }

    private void removeReset(int i) {
        resetPending--;
        for (int k = i; k < resetPending; k++) {
            resetSeq[k] = resetSeq[k + 1];
            resetTick[k] = resetTick[k + 1];
            resetUnclear[k] = resetUnclear[k + 1];
            resetX[k] = resetX[k + 1];
            resetY[k] = resetY[k + 1];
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

    /** VelocityI: lowest log10 chance seen (0 before one). */
    public double jumpTimingLowestLog() {
        return iLowestLog;
    }

    /** VelocityE: knockbacks on the ground met with an exact jump reset, and with a jump 1-3 ticks early. */
    public long jumpResets() {
        return jumpResets;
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
