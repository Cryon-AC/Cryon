package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.movement.ClientJumpBoost;
import com.rajozost.anticheat.core.movement.OwnTraits;
import com.rajozost.anticheat.core.self.ModernSelf;

/**
 * Network thread: what a modern server gave its client that changes how it moves and that 1.8 does not have, attributes
 * ({@link ModernSelf}) and effects, as the {@link OwnTraits} of each tick.
 */
final class GivenTraits {

    /** Effects by their number in {@link ConnectionEvents#serverEntityEffect}. */
    private static final int LEVITATION = 25;
    private static final int SLOW_FALLING = 28;
    private static final int DOLPHINS_GRACE = 30;
    /** From 1.20.5 on. */
    static final int WEAVING = 37;

    /** Levels, 0 without the effect. */
    private final SyncedValue levitation = new SyncedValue(0.0D);
    private final SyncedValue slowFalling = new SyncedValue(0.0D);
    private final SyncedValue dolphinsGrace = new SyncedValue(0.0D);
    private final SyncedValue weaving = new SyncedValue(0.0D);
    private final SyncedValue[] effects = {levitation, slowFalling, dolphinsGrace, weaving};

    /** An effect given, or taken with {@code amplifier} -1, after transaction {@code sent}. */
    void effect(int effectId, int amplifier, long sent, int protocol) {
        SyncedValue effect = effectId == LEVITATION ? levitation : effectId == SLOW_FALLING ? slowFalling
                : effectId == DOLPHINS_GRACE ? dolphinsGrace : effectId == WEAVING ? weaving : null;
        if (effect != null) {
            effect.set(ClientJumpBoost.held((int) effect.latest(), Math.max(0, amplifier + 1), protocol), sent);
        }
    }

    /** The client gets a new player, without effects, with what was written after transaction {@code sent}. */
    void newEntity(long sent) {
        for (SyncedValue effect : effects) {
            if (effect.latest() != 0.0D) {
                effect.set(0.0D, sent);
            }
        }
    }

    /**
     * Before a tick of a client that had answered {@code acked}: what it certainly has, into {@code out}. False while
     * something else may have reached it, or it is given what the engine does not play.
     */
    boolean write(ModernSelf self, long acked, OwnTraits out) {
        if (self.startedGlide()) {
            levitation.proven(0.0D, acked); // no client begins to glide while it has it
        }
        boolean sure = true;
        for (SyncedValue effect : effects) {
            effect.onAcked(acked);
            sure &= effect.sure(acked);
        }
        for (int i = ConnectionEvents.ATTRIBUTE_STEP_HEIGHT; i <= ConnectionEvents.ATTRIBUTE_BOUNCINESS; i++) {
            sure &= self.attribute(i).sure(acked);
        }
        out.changing = !sure;
        out.levitation = (int) levitation.applied();
        out.slowFalling = slowFalling.applied() > 0.0D;
        out.dolphinsGrace = dolphinsGrace.applied() > 0.0D;
        out.weaving = weaving.applied() > 0.0D;
        out.stepHeight = value(self, ConnectionEvents.ATTRIBUTE_STEP_HEIGHT);
        out.sneakSpeed = value(self, ConnectionEvents.ATTRIBUTE_SNEAKING_SPEED);
        out.usePace = self.usePace();
        out.waterEfficiency = value(self, ConnectionEvents.ATTRIBUTE_WATER_EFFICIENCY);
        out.movementEfficiency = value(self, ConnectionEvents.ATTRIBUTE_MOVEMENT_EFFICIENCY);
        out.gravity = self.attribute(ConnectionEvents.ATTRIBUTE_GRAVITY).applied();
        out.jumpStrength = value(self, ConnectionEvents.ATTRIBUTE_JUMP_STRENGTH);
        return sure && plain(self, ConnectionEvents.ATTRIBUTE_AIR_DRAG) && plain(self, ConnectionEvents.ATTRIBUTE_FRICTION)
                && plain(self, ConnectionEvents.ATTRIBUTE_BOUNCINESS);
    }

    private static float value(ModernSelf self, int attribute) {
        return (float) self.attribute(attribute).applied();
    }

    private static boolean plain(ModernSelf self, int attribute) {
        return self.attribute(attribute).applied() == ModernSelf.plain(attribute);
    }
}
