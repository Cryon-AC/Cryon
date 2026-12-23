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
import com.rajozost.anticheat.core.tracking.SkipClock;
import com.rajozost.anticheat.core.version.Protocols;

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
 * An ABORT, and an instant START elsewhere, start the damage over ({@link #restart}). The FINISH item counts only if
 * the slot has not changed since the START's tick: a client that changes its item starts the dig again. A tick with an
 * attack deals no damage (1.8.x): its one mouse-over was the entity, not the block.
 *
 * <h2>1.9+ clients ({@code docs/CLIENT-1.9.md})</h2>
 * Same damage per tick, with the release's tool and hardness rules where they break faster ({@link BreakSpeed}). The
 * order differs: a fresh click sends START, then its swing, then damages and swings again in the same tick; a held
 * click moving to a new block sends START and one swing, without damage in that tick. Every tick spent digging,
 * the break delay included, swings once, after the tick's FINISH. So the ticks dealing damage and spent in the delay
 * since START are at most the swings since START, which bounds them instead of the swing before START. A client that
 * skips idle ticks ({@link PlayerContext#tickGap}) may dig through ticks without a flying packet: the dig and the break
 * delay before it count as many ticks as it can have skipped, each once ({@link SkipClock}) and within the swing bound.
 * Those a break needed are used up for the next one.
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

    /** A FINISH at {@link #x}, {@link #y}, {@link #z} is timed; after an ABORT too (see {@link #restart}). */
    private boolean digging;
    /** {@link #digging} before the START whose target has not arrived yet. */
    private boolean diggingBefore;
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
    private float hardness;
    private boolean harvest;
    /** A 1.9+ client's dig: damage ticks bounded by its swings since START. */
    private boolean modern;
    private long swingsAtStart;
    private int damageTicks;
    private float progress;
    /** Sum before hardness, only needed to credit a faster item at FINISH without storing the ticks. */
    private double totalStrength;
    private int ticks;
    private int delayTicks;
    /** The held slot when the START's tick ended ({@link #SLOT_OPEN}: that tick is not over). */
    private int slotAfterStart;
    /** A client that skips ticks: those its breaks needed, and with those counted since the last break. */
    private final SkipClock kept = new SkipClock();
    private final SkipClock skips = new SkipClock();
    /** Skipped ticks counted since the last break: in its delay, and since the damage last started over. */
    private int delaySkips;
    private int digSkips;
    /** Flying packets of ticks that needed neither delay nor damage any more: so many skipped ticks were not needed. */
    private int spareTicks;
    private static final int SLOT_OPEN = -2;

    private final SubCheck a = new SubCheck(CheckType.FASTBREAK_A);
    private long judged;
    private double maxSpeed;

    public FastBreakChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        if (awaitingFinish) {
            // Its target never came.
            broken(0);
        }
        awaitingFinish = false;
        if (action == ConnectionEvents.DIG_START) {
            boolean timed = !player.gameMode().possibly(GameModeTracker.CREATIVE);
            diggingBefore = timed && digging;
            digging = timed;
            awaitingStart = timed;
            modern = Protocols.newerThan18(player.protocol());
            restart(player);
            // A swing earlier in the START's tick counts as that tick's: 1.8.9 swings before START, 1.9+ after it, and
            // both swing once more after the tick's damage, so every order gives the START tick two.
            swingsAtStart = player.swings() - (player.swungThisTick() ? 1 : 0);
            if (modern && delay > 0) {
                // The ticks it may have run since the last flying packet spent the break delay first.
                spendDelay(player.skipsTicks() ? skips.mostAt(player, nanos) : 0);
                slot = slot || delay == 0;
            }
            // Only a fresh click (C0A before START) damages in the START tick; a 1.9+ client's swings come after START
            // and bound its damage ticks instead.
            damagePending = slot && (modern || player.swungThisTick());
        } else if (action == ConnectionEvents.DIG_ABORT) {
            digging &= !awaitingStart;
            awaitingStart = false;
            restart(player);
            // Back on the block from the next tick; a 26.3+ client's teleport ABORT comes before its tick's dig.
            damagePending = digging && modern && slot;
        } else if (action == ConnectionEvents.DIG_FINISH) {
            // Swings ViaVersion dropped while a window the server opened was open do not bound the ticks: not judged.
            awaitingFinish = digging && !awaitingStart && !player.swingMayBeDropped();
            if (awaitingFinish) {
                if (modern) {
                    // The ticks since the last flying packet up to this one: its own and those it may have skipped;
                    // the FINISH's tick swings after it.
                    span(player, player.skipsTicks() ? skips.mostAt(player, nanos) : 0, 0);
                } else if (damagePending && progress < 1.0F) {
                    damage(player);
                }
            }
            if (!awaitingFinish) {
                broken(0);
            }
            digging = false;
            awaitingStart = false;
            delay = BREAK_DELAY_TICKS;
            slot = false;
        }
    }

    /** A break is over, and {@code needed} of the skipped ticks counted for it had to run: the next one starts there. */
    private void broken(int needed) {
        skips.giveBack(kept, needed);
        kept.copy(skips);
        delaySkips = 0;
        digSkips = 0;
        spareTicks = 0;
    }

    /** The break delay runs in the {@code most} ticks the client can have skipped too. */
    private void spendDelay(int most) {
        int spent = Math.min(delay, most);
        if (spent > 0) {
            skips.take(spent);
            delaySkips += spent;
            delay -= spent;
        }
    }

    /**
     * The damage starts over. A START does that, and an ABORT: {@code resetBlockRemoving} sets {@code curBlockDamageMP}
     * to 0 but keeps {@code currentBlock}, so with the button held the crosshair may come back to the same block and
     * {@code onPlayerDamageBlock} goes on from 0 without a new START. The server times a break from the START and
     * accepts it after an ABORT, so that FINISH is timed from the ABORT here.
     */
    private void restart(PlayerContext player) {
        // The skipped ticks of the dig given up do not count, nor those of the delay its flying packets covered.
        delaySkips = Math.max(0, delaySkips - spareTicks);
        digSkips = 0;
        spareTicks = 0;
        skips.giveBack(kept, delaySkips);
        // The first tick back on the block damages before its swing.
        swingsAtStart = player.swings() - 1;
        damageTicks = 0;
        progress = 0.0F;
        totalStrength = 0.0D;
        ticks = 0;
        delayTicks = 0;
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (player.legacyClient() && blockId > 0 && blockId < 4096) {
            // A 1.7 client digs the block ViaRewind shows it (an iron trapdoor is a wooden one): its time is 1.7's.
            blockId = LegacyBlocks.map(blockId << 4) >>> 4;
        }
        if (awaitingStart) {
            awaitingStart = false;
            double damage = BreakSpeed.damage(blockId, itemId, efficiency);
            if (Double.isInfinite(damage)) {
                // Broken at once: nothing to time. The server keeps the block it was digging before, so a FINISH for
                // that one still breaks it; the client dropped it (currentBlock's y is -1): no damage from here on.
                digging = diggingBefore;
                return;
            }
            this.x = x;
            this.y = y;
            this.z = z;
            this.blockId = blockId;
            this.itemId = itemId;
            base = damage;
            slotAfterStart = SLOT_OPEN;
            if (!(base > 0.0D)) {
                // Unknown or unbreakable: nothing to time.
                digging = false;
            } else {
                strength = BreakSpeed.effectiveStrength(blockId, itemId, efficiency);
                hardness = BreakSpeed.hardness(blockId);
                harvest = BreakSpeed.canHarvest(blockId, itemId);
                if (modern) {
                    base = modernRules(blockId, itemId, efficiency, player.protocol());
                }
            }
        } else if (awaitingFinish) {
            awaitingFinish = false;
            if (x != this.x || y != this.y || z != this.z || blockId != this.blockId) {
                broken(0);
                return;
            }
            double finish = BreakSpeed.damage(blockId, itemId, efficiency);
            if (modern && finish > 0.0D && !Double.isInfinite(finish)) {
                float keepStrength = strength;
                float keepHardness = hardness;
                boolean keepHarvest = harvest;
                strength = BreakSpeed.effectiveStrength(blockId, itemId, efficiency);
                hardness = BreakSpeed.hardness(blockId);
                harvest = BreakSpeed.canHarvest(blockId, itemId);
                finish = modernRules(blockId, itemId, efficiency, player.protocol());
                strength = keepStrength;
                hardness = keepHardness;
                harvest = keepHarvest;
            }
            if (finish > base && (slotAfterStart < 0 || slotAfterStart == player.heldSlot())) {
                // The START's tick changed the slot after it (clickBlock does not sync the slot, onPlayerDamageBlock
                // does), or the main thread had not moved the item yet: the faster item counts for every tick. A slot
                // changed later does not: isHittingPosition compares the held item, so the client starts over.
                this.itemId = itemId;
                judge(player, totalStrength / strength * finish, LATE_TOOL_EPSILON);
            } else {
                judge(player, progress, 0.0D);
            }
        }
    }

    /**
     * The 1.9+ release's rules where they break faster than 1.8's (set in {@link #strength}, {@link #hardness},
     * {@link #harvest}, which hold 1.8's): the damage per tick taken.
     */
    private double modernRules(int blockId, int itemId, int efficiency, int protocol) {
        float own = BreakSpeed.modernStrength(blockId, itemId, protocol);
        double old = BreakSpeed.relativeDamage(hardness, strength, harvest);
        if (own < 0.0F) {
            return old;
        }
        if (own > 1.0F && efficiency > 0) {
            own += (float) (efficiency * efficiency + 1);
        }
        float ownHardness = BreakSpeed.modernHardness(blockId, protocol);
        double mine = BreakSpeed.relativeDamage(ownHardness, own, true);
        if (mine <= old) {
            return old;
        }
        strength = own;
        hardness = ownHardness;
        harvest = true;
        return mine;
    }

    /**
     * A 1.9+ client's ticks since the last flying packet: the first one as prepared then, up to {@code gap} skipped
     * ones more before it (the break delay first). A tick deals damage only while the ticks since START stay within the
     * swings since START less {@code spare}: every digging tick swings once after its damage or delay, and the START's tick once more
     * after a fresh click (none after a held button's START, which deals no damage), so at a tick's end the ticks
     * since START are at most the swings less 1 ({@code spare} 1); at FINISH, whose own swing follows it, the swings
     * ({@code spare} 0).
     */
    private void span(PlayerContext player, int gap, int spare) {
        if (damagePending) {
            if (progress >= 1.0F) {
                spareTicks++;
            } else {
                damageWithin(player, spare);
            }
        }
        if (gap == 0) {
            return;
        }
        int before = delay;
        spendDelay(gap);
        delayTicks += before - delay;
        int damaged = 0;
        // Out of swings, or broken already: more ticks change nothing.
        while (damaged < gap - (before - delay) && damageWithin(player, spare)) {
            damaged++;
        }
        skips.take(damaged);
        digSkips += damaged;
    }

    /** One 1.9+ damage tick if a swing since START is left for it; false once none is, or the block is broken. */
    private boolean damageWithin(PlayerContext player, int spare) {
        if (progress >= 1.0F || damageTicks + delayTicks >= player.swings() - swingsAtStart - spare) {
            return false;
        }
        damageTicks++;
        damage(player);
        return true;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean skipping = player.skipsTicks();
        if (awaitingFinish) {
            awaitingFinish = false;
            broken(0);
        }
        int before = delaySkips + digSkips;
        if (player.swingMayBeDroppedInTick()) {
            digging = false;
        }
        if (digging && !awaitingStart) {
            if (modern) {
                span(player, skipping ? skips.most(player, nanos) : 0, 1);
            } else if (damagePending && progress < 1.0F
                    && (player.attacksThisTick() == 0 || player.cameraAwayThisTick())) {
                damage(player);
            }
        } else if (delay == 0) {
            spareTicks++;
        } else if (skipping) {
            // The break delay runs in ticks without a flying packet too.
            spendDelay(skips.most(player, nanos));
        }
        if (skipping) {
            skips.settle(player);
            kept.settle(player);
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
            if (slotAfterStart == SLOT_OPEN) {
                slotAfterStart = player.heldSlot();
            }
            ticks += 1 + delaySkips + digSkips - before;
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
        if (progress >= 1.0F) {
            return;
        }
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
        progress += BreakSpeed.relativeDamage(hardness, speed, harvest);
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
        if (modern) {
            // The damage beyond 1 took ticks the break did not need.
            int spare = damage > 1.0D ? (int) ((damage - 1.0D) * damageTicks / damage) : 0;
            broken(Math.max(0, delaySkips + digSkips - spareTicks - spare));
        }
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

    /**
     * Network thread: the most levels of Haste the client may have now, the old and the new level until it answered a
     * change (a dig's START that may break its block at once, {@link BreakSpeed#mayBreakAtOnce}).
     */
    public int hasteLevel(PlayerContext player) {
        haste.settle(player.latency().ackedSequence());
        return haste.max();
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
