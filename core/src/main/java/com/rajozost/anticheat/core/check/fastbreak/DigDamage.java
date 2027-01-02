package com.rajozost.anticheat.core.check.fastbreak;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.DugBlock;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.movement.BreakSpeed;
import com.rajozost.anticheat.core.movement.ClientJumpBoost;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.version.Protocols;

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

    /** Times which a dig goes with the eyes in water before 1.21. Aqua Affinity takes it away ({@code EyesInWater}). */
    private static final float UNDER_WATER = 0.2F;

    private final PotionLevel haste = new PotionLevel();
    private final PotionLevel conduit = new PotionLevel();
    private final PotionLevel fatigue = new PotionLevel();

    private float strength;
    private float hardness;
    private boolean harvest;
    /** Damage per tick of the dug block with the START item, on the ground, without effects. */
    private double base;
    private float progress;
    /** Ticks it took. */
    private int ticks;
    private int pausedTicks;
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
    /** The same digs for a client whose eyes may be in water; null where nobody can tell. */
    private WetDigs wet;
    /** {@link #progress} had its eyes been in water all the time: as many ticks as that takes count. */
    private float wetProgress;
    private float pausedWetProgress;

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

    void mayBeWet(WetDigs digs) {
        wet = digs;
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
        ticks = 0;
        totalStrength = 0.0D;
        totalShare = 0.0D;
        totalEfficiency = 0.0D;
        wetProgress = 0.0F;
        if (wet != null) {
            wet.restart();
        }
    }

    float progress() {
        return progress;
    }

    /** What the dig had done stays, for {@link #resume}. */
    void pause() {
        pausedBase = base;
        pausedProgress = progress;
        pausedTicks = ticks;
        pausedStrength = totalStrength;
        pausedShare = totalShare;
        pausedEfficiency = totalEfficiency;
        pausedWetProgress = wetProgress;
        if (wet != null) {
            wet.pause();
        }
    }

    void resume() {
        base = pausedBase;
        progress = pausedProgress;
        ticks = pausedTicks;
        totalStrength = pausedStrength;
        totalShare = pausedShare;
        totalEfficiency = pausedEfficiency;
        wetProgress = pausedWetProgress;
        if (wet != null) {
            wet.resume();
        }
    }

    int ticks() {
        return ticks;
    }

    /** Whether it is broken by now for a client with dry eyes. */
    boolean broken() {
        return progress >= 1.0F;
    }

    /** More ticks change nothing, not for wet eyes either. */
    boolean enough() {
        return (wet == null ? progress : wetProgress) >= 1.0F;
    }

    /** What {@link WetDigs} needs of the dig that ends with the item it began with, or with the one at FINISH. */
    WetDigs.Break end(DugBlock finish) {
        WetDigs.Break end = new WetDigs.Break();
        end.speed = finish != null ? finish.speed() : strength;
        end.needed = finish != null ? finish.hardness() * (finish.drops() ? 30.0D : 100.0D)
                : hardness * (harvest ? 30.0D : 100.0D);
        return end;
    }

    /**
     * EntityPlayer.getToolDigEfficiency, then Block.getPlayerRelativeBlockHardness, in client float order.
     * {@code anytime}: the client skipped flying packets, so the tick was at any time since the last one, with what it
     * had then.
     */
    void tick(PlayerContext player, boolean ground, boolean anytime) {
        if (enough()) {
            return;
        }
        // Both clients process the tick's packets before clicks. An answer before FINISH counts already.
        settle(player.latency().ackedSequence());
        ModernSelf self = player.modernSelf();
        float ofItem = self == null ? 0.0F : most(self, ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY, anytime);
        float efficiency = strength <= 1.0F ? 0.0F : ofItem;
        float share = 1.0F + Math.max(haste.max(anytime), conduit.max(anytime)) * 0.2F;
        float speed = (strength + efficiency) * share;
        int level = fatigue.min(anytime);
        if (level > 0) {
            // With a negative 1.7 factor, taking the highest possible Haste would subtract too much.
            float factor = player.legacyClient() ? Math.max(0.0F, 1.0F - level * 0.2F)
                    : fatigueFactor(level, player.protocol());
            speed *= factor;
            share *= factor;
        }
        float underWater = self == null ? 1.0F : player.protocol() < Protocols.V1_21 ? UNDER_WATER
                : most(self, ConnectionEvents.ATTRIBUTE_SUBMERGED_MINING_SPEED, anytime);
        if (self != null) {
            // Water may also make it faster than on land, which counts until it is known where the eyes were.
            float factor = most(self, ConnectionEvents.ATTRIBUTE_BLOCK_BREAK_SPEED, anytime)
                    * Math.max(1.0F, underWater);
            speed *= factor;
            share *= factor;
        }
        if (!ground) {
            speed /= 5.0F;
            share /= 5.0F;
        }
        float damage = BreakSpeed.relativeDamage(hardness, speed, harvest);
        if (wet != null) {
            float slower = Math.min(1.0F, underWater);
            wetProgress += damage * slower;
            wet.dug(share, ofItem * share, slower);
        }
        if (broken()) {
            return;
        }
        ticks++;
        totalStrength += speed;
        totalShare += share;
        totalEfficiency += ofItem * share;
        progress += damage;
    }

    /** The highest the client may have of an {@code ATTRIBUTE_}. */
    private static float most(ModernSelf self, int attribute, boolean anytime) {
        SyncedValue value = self.attribute(attribute);
        return (float) (anytime ? value.highSinceMark() : value.high());
    }

    /** {@code Player.getDestroySpeed}. */
    private static float fatigueFactor(int level, int protocol) {
        if (protocol >= Protocols.V26_3) {
            return (float) Math.pow(0.3D, level);
        }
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
            // Of a weaker Mining Fatigue than the one it has, it may count either: a 1.15 client goes on to the weaker.
            int given = level == fatigue ? amplifier + 1
                    : ClientJumpBoost.held(level.latest(), amplifier + 1, player.protocol());
            level.set(given, player.latency().sentSequence(), player.latency().ackedSequence());
        }
    }

    private void settle(long acked) {
        haste.settle(acked);
        conduit.settle(acked);
        fatigue.settle(acked);
    }

    /** A flying packet: the ticks skipped after it may have what the client has now, and all it gets until the next. */
    void endTick(PlayerContext player) {
        settle(player.latency().ackedSequence());
        haste.mark();
        conduit.mark();
        fatigue.mark();
        ModernSelf self = player.modernSelf();
        if (self != null) {
            self.attribute(ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY).mark();
            self.attribute(ConnectionEvents.ATTRIBUTE_BLOCK_BREAK_SPEED).mark();
            self.attribute(ConnectionEvents.ATTRIBUTE_SUBMERGED_MINING_SPEED).mark();
        }
    }

    /** The most levels of Haste the client may have now. */
    int hasteLevel(PlayerContext player) {
        haste.settle(player.latency().ackedSequence());
        return haste.max(false);
    }

    /** A potion level the client may have: the old and new level both count until the change is acked. */
    private static final class PotionLevel {
        private int level;
        private int high;
        private int low;
        private long seq = -1;
        /** The highest and lowest since {@link #mark}. */
        private int most;
        private int least;

        int latest() {
            return level;
        }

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
            most = Math.max(most, value);
            least = Math.min(least, value);
        }

        void mark() {
            most = max(false);
            least = min(false);
        }

        void settle(long acked) {
            if (seq >= 0 && acked > seq) {
                seq = -1;
            }
        }

        int max(boolean sinceMark) {
            return sinceMark ? most : seq < 0 ? level : high;
        }

        int min(boolean sinceMark) {
            return sinceMark ? least : seq < 0 ? level : low;
        }
    }
}
