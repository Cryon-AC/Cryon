package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * The scale, both reaches and the step height a modern server told its client about itself, with the values they have
 * without modifiers: a respawn that keeps no attributes ({@link ConnectionEvents#RESPAWN_KEEPS_ATTRIBUTES}, a death)
 * gives the client a new player with those, and the server repeats only what differs on its own new player. Network
 * thread.
 */
final class OwnAttributes {

    /** By {@code ConnectionEvents.ATTRIBUTE_}. */
    private static final double[] DEFAULTS = new double[ConnectionEvents.ATTRIBUTE_STEP_HEIGHT + 1];

    static {
        DEFAULTS[ConnectionEvents.ATTRIBUTE_ENTITY_RANGE] = ModernSelf.DEFAULT_ENTITY_RANGE;
        DEFAULTS[ConnectionEvents.ATTRIBUTE_SCALE] = 1.0D;
        DEFAULTS[ConnectionEvents.ATTRIBUTE_BLOCK_RANGE] = ModernSelf.DEFAULT_BLOCK_RANGE;
        DEFAULTS[ConnectionEvents.ATTRIBUTE_STEP_HEIGHT] = ModernSelf.DEFAULT_STEP_HEIGHT;
    }

    private final double[] values = DEFAULTS.clone();
    private final double[] plain = DEFAULTS.clone();

    void set(int attribute, double value, double plain) {
        if (attribute >= 0 && attribute < values.length) {
            values[attribute] = value;
            this.plain[attribute] = plain;
        }
    }

    /**
     * The client's new player after a respawn that kept no attributes. 1.21+ hand the values without modifiers over
     * ({@code AttributeMap.assignBaseValues}), 1.20.5 and 1.20.6 start from the defaults. Returns whether that changed
     * anything.
     */
    boolean newPlayer(ConnectionEvents sink, long now, int self, int protocol) {
        boolean changed = false;
        for (int i = 0; i < values.length; i++) {
            if (protocol < Protocols.V1_21) {
                plain[i] = DEFAULTS[i];
            }
            if (values[i] != plain[i]) {
                values[i] = plain[i];
                sink.serverEntityAttribute(now, self, i, values[i]);
                changed = true;
            }
        }
        return changed;
    }
}
