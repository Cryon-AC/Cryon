package com.rajozost.anticheat.core.check.fastbreak;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.DugBlock;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.BreakSpeed;
import com.rajozost.anticheat.core.self.ModernSelf;

/**
 * The most damage a dig can have done to its block, added up as the client does it ({@code curBlockDamageMP}): the
 * item's speed on the block, the player's effects and attributes, the ground, the block's hardness. The block and the
 * item are 1.8's ({@link BreakSpeed}), with the faster rules of a 1.9+ client, or on a modern server what the server
 * says of them ({@link DugBlock}). Where the client may have one of two values, the faster counts. Network thread.
 */
final class DigDamage {

    static final int HASTE = 3;
    static final int MINING_FATIGUE = 4;
    static final int CONDUIT_POWER = 29;

    private final PotionLevel haste = new PotionLevel();
    private final PotionLevel conduit = new PotionLevel();
    private final PotionLevel fatigue = new PotionLevel();
    /** What {@link #haste} was at the last flying packet, for the ticks the client skipped since. */
    private int hasteBefore;

    private float strength;
    private float hardness;
    private boolean harvest;
    /** Damage per tick of the dug block with the START item, on the ground, without effects. */
    private double base;
    private float progress;
    /** Sum before hardness, only needed to credit a faster item at FINISH without storing the ticks. */
    private double totalStrength;
    /** On a modern server the same in two parts: what multiplied the item's own speed, and what came of Efficiency. */
    private double totalShare;
    private double totalEfficiency;
    private double pausedBase;
    private float pausedProgress;
    private double pausedStrength;
    private double pausedShare;
    private double pausedEfficiency;

    /** False for a block that is not known, cannot be broken or breaks at once: {@link #base} says which. */
    boolean start(PlayerContext player, int blockId, int itemId, int efficiency, boolean modern) {
        DugBlock own = player.digs().dug();
        base = own != null ? own.damage() : BreakSpeed.damage(blockId, itemId, efficiency);
        if (!(base > 0.0D) || Double.isInfinite(base)) {
            return false;
        }
        take(own, blockId, itemId, efficiency);
        if (own == null && modern) {
            base = modernRules(blockId, itemId, efficiency, player.protocol());
        }
        return true;
    }

    double base() {
        return base;
    }

    private void take(DugBlock own, int blockId, int itemId, int efficiency) {
        strength = own != null ? own.speed() : BreakSpeed.effectiveStrength(blockId, itemId, efficiency);
        hardness = own != null ? own.hardness() : BreakSpeed.hardness(blockId);
        harvest = own != null ? own.drops() : BreakSpeed.canHarvest(blockId, itemId);
    }

    /** The damage per tick of the item at FINISH, NaN or infinite as at the start. */
    double finish(PlayerContext player, int blockId, int itemId, int efficiency, boolean modern) {
        DugBlock own = player.digs().dug();
        if (own != null) {
            return own.damage();
        }
        double finish = BreakSpeed.damage(blockId, itemId, efficiency);
        if (modern && finish > 0.0D && !Double.isInfinite(finish)) {
            float keepStrength = strength;
            float keepHardness = hardness;
            boolean keepHarvest = harvest;
            take(null, blockId, itemId, efficiency);
            finish = modernRules(blockId, itemId, efficiency, player.protocol());
            strength = keepStrength;
            hardness = keepHardness;
            harvest = keepHarvest;
        }
        return finish;
    }

    /** What the dig would have done had every tick been dug with the item at FINISH, {@code finish} per tick. */
    double withFinish(PlayerContext player, double finish) {
        DugBlock own = player.digs().dug();
        if (own != null) {
            double sum = own.speed() * totalShare + (own.speed() > 1.0F ? totalEfficiency : 0.0D);
            return sum / own.hardness() / (own.drops() ? 30.0D : 100.0D);
        }
        return totalStrength / strength * finish;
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

    void restart() {
        progress = 0.0F;
        totalStrength = 0.0D;
        totalShare = 0.0D;
        totalEfficiency = 0.0D;
    }

    float progress() {
        return progress;
    }

    /** What the dig had done stays, for {@link #resume}. */
    void pause() {
        pausedBase = base;
        pausedProgress = progress;
        pausedStrength = totalStrength;
        pausedShare = totalShare;
        pausedEfficiency = totalEfficiency;
    }

    void resume() {
        base = pausedBase;
        progress = pausedProgress;
        totalStrength = pausedStrength;
        totalShare = pausedShare;
        totalEfficiency = pausedEfficiency;
    }

    boolean broken() {
        return progress >= 1.0F;
    }

    /** EntityPlayer.getToolDigEfficiency, then Block.getPlayerRelativeBlockHardness, in client float order. */
    void tick(PlayerContext player, boolean ground, boolean skipped) {
        if (broken()) {
            return;
        }
        // Both clients process the tick's packets before clicks. An answer before FINISH counts already.
        settle(player.latency().ackedSequence());
        ModernSelf self = player.modernSelf();
        float efficiency = self == null || strength <= 1.0F ? 0.0F
                : (float) self.attribute(ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY).high();
        int most = Math.max(haste.max(), conduit.max());
        float share = 1.0F + (skipped ? Math.max(most, hasteBefore) : most) * 0.2F;
        float speed = (strength + efficiency) * share;
        int level = fatigue.min();
        if (level > 0) {
            // With a negative 1.7 factor, taking the highest possible Haste would subtract too much.
            float factor = player.legacyClient() ? Math.max(0.0F, 1.0F - level * 0.2F) : fatigueFactor(level);
            speed *= factor;
            share *= factor;
        }
        if (self != null) {
            float factor = (float) self.attribute(ConnectionEvents.ATTRIBUTE_BLOCK_BREAK_SPEED).high();
            speed *= factor;
            share *= factor;
        }
        if (!ground) {
            speed /= 5.0F;
            share /= 5.0F;
        }
        totalStrength += speed;
        if (self != null) {
            totalShare += share;
            totalEfficiency += (float) self.attribute(ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY).high() * share;
        }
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

    void effect(PlayerContext player, int effectId, int amplifier) {
        PotionLevel level = effectId == HASTE ? haste : effectId == MINING_FATIGUE ? fatigue
                : effectId == CONDUIT_POWER ? conduit : null;
        if (level != null) {
            level.set(amplifier + 1, player.latency().sentSequence(), player.latency().ackedSequence());
        }
    }

    private void settle(long acked) {
        haste.settle(acked);
        conduit.settle(acked);
        fatigue.settle(acked);
    }

    /** A flying packet: the ticks skipped after it may have the Haste of now. */
    void endTick(PlayerContext player) {
        settle(player.latency().ackedSequence());
        hasteBefore = Math.max(haste.max(), conduit.max());
    }

    /** The most levels of Haste the client may have now. */
    int hasteLevel(PlayerContext player) {
        haste.settle(player.latency().ackedSequence());
        return haste.max();
    }

    /** A potion level the client may have: the old and new level both count until the change is acked. */
    private static final class PotionLevel {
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
