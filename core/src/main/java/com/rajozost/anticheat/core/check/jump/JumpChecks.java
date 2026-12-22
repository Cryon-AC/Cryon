package com.rajozost.anticheat.core.check.jump;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.self.SelfState;

import java.util.Locale;
import java.util.function.Supplier;

/**
 * JumpA for 1.21.2+ clients whose keys are reported ({@code PlayerContext.inputKeys}, read before ViaVersion), the
 * version branch that needs no movement engine (1.8.9's is in {@code PredictionChecks}). Decompiled 1.21.11
 * {@code LivingEntity.aiStep}: {@code noJumpDelay} counts down at the start of each tick, a jump from the ground needs
 * the jump key and {@code noJumpDelay == 0} and sets it to 10, and only a tick without the jump key (or flying, or
 * immobile) clears it. {@code LocalPlayer.applyInput} takes the key from the keys the tick sends ({@code jumping =
 * input.keyPresses.jump()}; auto-jump presses it there too). So a ground jump less than 10 ticks after the last one,
 * with the jump key down in every tick between, never happens in vanilla: NoJumpDelay.
 * <p>
 * A jump is counted only where the client was on the ground at the end of the previous tick, is in the air now and rose
 * by the jump power itself ({@code (double) (0.42F + jump boost)}, {@code jumpFromGround}): a ceiling, a cobweb or a
 * higher motion (knockback, a bounce) that changes the rise only hides a jump, and a hidden jump only makes the next
 * one look later. Judged with ViaVersion 5.13+'s tick end only (one flying packet per tick); a tick whose only flying
 * packet was a use rotation is counted too, each such rotation as a tick ({@code PlayerContext.stillUseRotations}, so
 * never too few), and a key released in it is seen ({@code inputKeysThroughout}). Teleports, respawns, riding and any
 * chance to fly start over.
 */
public final class JumpChecks implements PlayerContext.TickListener, PlayerContext.MotionListener {

    /** {@code LivingEntity.noJumpDelay} after a jump. */
    static final int JUMP_DELAY = 10;
    /** The rise of a jump tick is the jump power to the last bits of a double sum. */
    static final double RISE_EPSILON = 1.0E-9D;
    /** Potion id of jump boost. */
    static final int JUMP_BOOST = 8;
    private static final long NONE = Long.MIN_VALUE;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck jumpA = new SubCheck(CheckType.JUMP_A);

    /** Client ticks judged, the ticks a use rotation may have stood for included. */
    private long tick;
    private long uses;
    private boolean prevKnown;
    private double prevY;
    private boolean prevGround;
    private long lastJump = NONE;
    /** The jump key was down in every tick since {@link #lastJump}. */
    private boolean held;
    /** Jumps in a row that came too early. */
    private int early;
    private long teleports;
    private int respawns;
    /** Jump boost level (amplifier + 1, 0 none) and, until a transaction after the change is answered, the one before. */
    private int boost;
    private int boostBefore;
    private long boostSeq = -1L;

    // Counters for tests and /ac info.
    private long jumps;
    private long earlyJumps;

    public JumpChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (!player.inputReported()) {
            // A 1.8 client, or one whose keys are not read: nothing to judge (the stream reports them from its start).
            return;
        }
        CheckSettings s = config.get().get(CheckType.JUMP_A);
        long stillUses = player.stillUseRotations();
        long extra = stillUses - uses;
        uses = stillUses;
        long answers = player.teleportAnswers();
        int lives = player.respawns();
        boolean moved = answers != teleports || lives != respawns;
        teleports = answers;
        respawns = lives;
        if (boostSeq >= 0L && player.latency().ackedSequence() > boostSeq) {
            boostBefore = boost;
            boostSeq = -1L;
        }
        SelfState self = player.self();
        if (!s.enabled || !player.tickEndReported() || moved || !self.hasPosition()
                || player.pendingTeleports() > 0 || player.possiblyMayFly()
                || player.riding().riding(player.selfEntityId())) {
            forget();
            return;
        }
        // Never fewer ticks than the client ran: each use rotation may have stood for a tick of its own.
        tick += 1L + Math.max(0L, extra);
        int keys = player.inputKeys();
        double y = self.y();
        boolean ground = self.onGround();
        if (prevKnown && prevGround && !ground && (keys & InputKeys.JUMP) != 0 && jumpRise(y - prevY)) {
            jumps++;
            long since = tick - lastJump;
            boolean heldThroughout = held && (player.inputKeysThroughout() & InputKeys.JUMP) != 0;
            if (lastJump != NONE && heldThroughout && since < JUMP_DELAY) {
                earlyJumps++;
                early++;
                if (early > (int) s.margin) {
                    String detail = String.format(Locale.ROOT, "jumped %d ticks after the last jump with the jump key"
                            + " down in every tick between; the delay is %d", since, JUMP_DELAY);
                    jumpA.failWeighted(player, s, sink, 1.0D, JUMP_DELAY - since, detail);
                }
            } else {
                early = 0;
                jumpA.pass(s);
            }
            lastJump = tick;
            held = true;
        } else if ((player.inputKeysThroughout() & InputKeys.JUMP) == 0) {
            held = false;
        }
        prevKnown = true;
        prevY = y;
        prevGround = ground;
    }

    /** {@code dy} is the rise of {@code jumpFromGround} with the jump boost the client may have. */
    private boolean jumpRise(double dy) {
        return Math.abs(dy - power(boost)) <= RISE_EPSILON
                || boostBefore != boost && Math.abs(dy - power(boostBefore)) <= RISE_EPSILON;
    }

    /** {@code LivingEntity.getJumpPower}: {@code (float) jump_strength (0.42F) + 0.1F * (amplifier + 1)} in float. */
    static double power(int level) {
        float boostPower = level > 0 ? 0.1F * (float) level : 0.0F;
        return (double) (0.42F + boostPower);
    }

    private void forget() {
        prevKnown = false;
        lastJump = NONE;
        held = false;
        early = 0;
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        if (effectId != JUMP_BOOST) {
            return;
        }
        // Amplifiers 128-255 are negative jump boost in later releases; such a jump is not counted.
        int level = amplifier < 0 ? 0 : amplifier < 128 ? amplifier + 1 : -1;
        if (boostSeq < 0L) {
            boostBefore = boost;
        }
        boost = level;
        boostSeq = player.latency().sentSequence();
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        // A higher vertical motion replaces the jump's (Math.max in jumpFromGround): the rise is not the jump power.
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        // Added after the jump: the rise is not the jump power.
    }

    /** Ground jumps counted. */
    public long jumps() {
        return jumps;
    }

    /** Jumps that came before the delay with the key held throughout. */
    public long earlyJumps() {
        return earlyJumps;
    }

    public long failures() {
        return jumpA.failures();
    }

    public int violations() {
        return jumpA.violations();
    }

    public double buffer() {
        return jumpA.buffer();
    }
}
