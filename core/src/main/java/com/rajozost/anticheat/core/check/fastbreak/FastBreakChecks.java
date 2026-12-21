package com.rajozost.anticheat.core.check.fastbreak;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.movement.LegacyBlocks;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * FastBreakA: a block finished ({@code C07} FINISH) before the client's ticks since its START could have dealt the
 * block's damage. See {@code docs/checks/fastbreak.md}.
 *
 * <h2>Model (PlayerControllerMP, 1.8.9)</h2>
 * Every tick the attack key is held on a block, {@code onPlayerDamageBlock} first spends {@code blockHitDelay} (5
 * after each break) and otherwise adds the block's relative hardness to {@code curBlockDamageMP}; at 1 it sends
 * FINISH. A fresh click sends START from {@code clickMouse} and damages in the same tick, before the flying packet
 * ends it. The damage of a tick uses {@code onGround} from the move of the tick before, Haste ({@code *(1 + 0.2 *
 * level)}) and the version-specific Mining Fatigue factor.
 *
 * <p>Here each client tick is given the most damage it could have dealt: the platform's {@link BreakSpeed} for the
 * block and the better of the items held at START and FINISH, as on the ground if either of the last two flying
 * packets said so, never in water, with the highest Haste and lowest Mining Fatigue the client may have had (a change
 * counts once a later transaction is acknowledged), the START tick included after a swing in that tick (a fresh click)
 * and the break delay spent on every tick.
 * A break <b>fails</b> when that damage is below {@code 1 / (1 + margin)}, i.e. it was more than {@code 1 + margin}
 * times as fast as vanilla. Creative play is not judged; nor is a block that changed between START and FINISH.
 */
public final class FastBreakChecks implements PlayerContext.DigListener, PlayerContext.TickListener,
        PlayerContext.MotionListener {

    static final int HASTE = 3;
    static final int MINING_FATIGUE = 4;
    /** {@code blockHitDelay} set after every break. */
    static final int BREAK_DELAY_TICKS = 5;
    /** Only for a stronger tool first seen at FINISH, where its float additions cannot be replayed. */
    private static final double LATE_TOOL_EPSILON = 1e-3D;
    /** Speed beyond vanilla (x1) at which a failure weighs the full 2. */
    private static final double FULL_WEIGHT_AT = 1.0D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private final Effect haste = new Effect();
    private final Effect fatigue = new Effect();
    private boolean ground = true;
    private boolean groundBefore = true;
    /** The client's blockHitDelay, as low as it can be. */
    private int delay;
    /** The current client tick may still deal damage (the break delay was over at its start). */
    private boolean slot = true;

    private boolean digging;
    private boolean awaitingStart;
    private boolean awaitingFinish;
    /** Count the tick when it ends or FINISH arrives, after any effect update since the last flying. */
    private boolean damagePending;
    private int x;
    private int y;
    private int z;
    private int blockId;
    private int itemId;
    /** Damage per tick of the dug block with the START item, on the ground, without effects. */
    private double base;
    private float strength;
    private boolean harvest;
    private float progress;
    /** Sum before hardness, only needed to credit a faster item at FINISH without storing the ticks. */
    private double totalStrength;
    private int ticks;
    private int delayTicks;

    private final SubCheck a = new SubCheck(CheckType.FASTBREAK_A);
    private long judged;
    private double maxSpeed;

    public FastBreakChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        awaitingFinish = false;
        if (action == ConnectionEvents.DIG_START) {
            digging = !player.gameMode().possibly(GameModeTracker.CREATIVE);
            awaitingStart = digging;
            // Only a fresh click (C0A before START) damages in the START tick.
            damagePending = slot && player.swungThisTick();
            base = Double.NaN;
            progress = 0.0F;
            totalStrength = 0.0D;
            ticks = 0;
            delayTicks = 0;
        } else if (action == ConnectionEvents.DIG_ABORT) {
            digging = false;
            awaitingStart = false;
        } else if (action == ConnectionEvents.DIG_FINISH) {
            awaitingFinish = digging && !awaitingStart;
            if (awaitingFinish && damagePending) {
                damage(player);
            }
            digging = false;
            awaitingStart = false;
            delay = BREAK_DELAY_TICKS;
            slot = false;
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (player.legacyClient() && blockId > 0 && blockId < 4096) {
            // A 1.7 client digs the block ViaRewind shows it (an iron trapdoor is a wooden one): its time is 1.7's.
            blockId = LegacyBlocks.map(blockId << 4) >>> 4;
        }
        if (awaitingStart) {
            awaitingStart = false;
            this.x = x;
            this.y = y;
            this.z = z;
            this.blockId = blockId;
            this.itemId = itemId;
            base = BreakSpeed.damage(blockId, itemId, efficiency);
            if (!(base > 0.0D) || Double.isInfinite(base)) {
                // Unknown, unbreakable or broken at once: nothing to time.
                digging = false;
            } else {
                strength = BreakSpeed.effectiveStrength(blockId, itemId, efficiency);
                harvest = BreakSpeed.canHarvest(blockId, itemId);
            }
        } else if (awaitingFinish) {
            awaitingFinish = false;
            if (x != this.x || y != this.y || z != this.z || blockId != this.blockId) {
                return;
            }
            double finish = BreakSpeed.damage(blockId, itemId, efficiency);
            if (finish > base) {
                // A slot change the server applied late: the faster item counts for every tick.
                this.itemId = itemId;
                judge(player, totalStrength / strength * finish, LATE_TOOL_EPSILON);
            } else {
                judge(player, progress, 0.0D);
            }
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        awaitingFinish = false;
        if (digging && !awaitingStart && damagePending) {
            damage(player);
        }
        groundBefore = ground;
        ground = player.self().onGround();
        // The next tick: the break delay goes first.
        if (delay > 0) {
            delay--;
            slot = false;
        } else {
            slot = true;
        }
        if (digging && !awaitingStart) {
            ticks++;
            damagePending = slot;
            if (!slot) {
                delayTicks++;
            }
        }
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        long seq = player.latency().sentSequence();
        if (effectId == HASTE) {
            haste.set(amplifier + 1, seq, player.latency().ackedSequence());
        } else if (effectId == MINING_FATIGUE) {
            fatigue.set(amplifier + 1, seq, player.latency().ackedSequence());
        }
    }

    /** EntityPlayer.getToolDigEfficiency, then Block.getPlayerRelativeBlockHardness, in client float order. */
    private void damage(PlayerContext player) {
        // Both clients process the tick's packets before clicks. An answer before FINISH counts already.
        long acked = player.latency().ackedSequence();
        haste.settle(acked);
        fatigue.settle(acked);
        float speed = strength * (1.0F + haste.max() * 0.2F);
        int level = fatigue.min();
        if (level > 0) {
            // With a negative 1.7 factor, taking the highest possible Haste would subtract too much.
            speed *= player.legacyClient() ? Math.max(0.0F, 1.0F - level * 0.2F) : fatigueFactor(level);
        }
        if (!ground && !groundBefore) {
            speed /= 5.0F;
        }
        totalStrength += speed;
        progress += BreakSpeed.relativeDamage(blockId, speed, harvest);
    }

    private static float fatigueFactor(int level) {
        switch (level) {
            case 1: return 0.3F;
            case 2: return 0.09F;
            case 3: return 0.0027F;
            default: return 8.1E-4F;
        }
    }

    private void judge(PlayerContext player, double damage, double epsilon) {
        judged++;
        CheckSettings s = config.get().get(CheckType.FASTBREAK_A);
        double speed = damage > 0.0D ? 1.0D / damage : Double.POSITIVE_INFINITY;
        if (!s.enabled) {
            return;
        }
        if (damage >= (1.0D - epsilon) / (1.0D + s.margin)) {
            a.pass(s);
            return;
        }
        maxSpeed = Math.max(maxSpeed, Math.min(speed, 100.0D));
        double weight = 1.0D + Math.min(1.0D, (speed - 1.0D) / FULL_WEIGHT_AT);
        String speedText = Double.isInfinite(speed) ? "no damage possible" : String.format("x%.2f", speed);
        a.failWeighted(player, s, sink, weight, Math.min(speed, 100.0D) - 1.0D, String.format(
                "block %d at %d,%d,%d with item %d broken after %d ticks (%d in the break delay): %.0f%% of "
                        + "its damage at most, %s vanilla speed",
                blockId, x, y, z, itemId, ticks, delayTicks, 100.0D * damage, speedText));
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.FASTBREAK_A;
    }

    public double buffer() {
        return a.buffer();
    }

    public int violations() {
        return a.violations();
    }

    public long failures() {
        return a.failures();
    }

    /** Breaks timed from START to FINISH on a known block. */
    public long judged() {
        return judged;
    }

    /** Fastest failed break, as a multiple of vanilla speed (capped at 100). */
    public double maxSpeed() {
        return maxSpeed;
    }

    /** A potion level the client may have: the old and new level both count until the change is acked. */
    private static final class Effect {
        private int level;
        private int high;
        private int low;
        private long seq = -1;

        void set(int newLevel, long sentSeq, long acked) {
            settle(acked);
            int value = Math.max(0, newLevel);
            if (seq < 0) {
                high = level;
                low = level;
            }
            high = Math.max(high, value);
            low = Math.min(low, value);
            level = value;
            seq = sentSeq;
        }

        void settle(long acked) {
            if (seq >= 0 && acked > seq) {
                seq = -1;
            }
        }

        int max() {
            return seq < 0 ? level : high;
        }

        int min() {
            return seq < 0 ? level : low;
        }
    }
}
