package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * The scale and both reaches a modern server told its client about itself, with the values they have without modifiers: a
 * respawn that keeps no attributes ({@link ConnectionEvents#RESPAWN_KEEPS_ATTRIBUTES}, a death) gives the client a new
 * player with those, and the server repeats only what differs on its own new player. Network thread.
 */
final class OwnAttributes {

    private double scale = 1.0D;
    private double plainScale = 1.0D;
    private double range = ModernSelf.DEFAULT_ENTITY_RANGE;
    private double plainRange = ModernSelf.DEFAULT_ENTITY_RANGE;
    private double blockRange = ModernSelf.DEFAULT_BLOCK_RANGE;
    private double plainBlockRange = ModernSelf.DEFAULT_BLOCK_RANGE;

    void set(int attribute, double value, double plain) {
        if (attribute == ConnectionEvents.ATTRIBUTE_SCALE) {
            scale = value;
            plainScale = plain;
        } else if (attribute == ConnectionEvents.ATTRIBUTE_ENTITY_RANGE) {
            range = value;
            plainRange = plain;
        } else if (attribute == ConnectionEvents.ATTRIBUTE_BLOCK_RANGE) {
            blockRange = value;
            plainBlockRange = plain;
        }
    }

    /**
     * The client's new player after a respawn that kept no attributes. 1.21+ hand the values without modifiers over
     * ({@code AttributeMap.assignBaseValues}), 1.20.5 and 1.20.6 start from the defaults. Returns whether that changed
     * anything.
     */
    boolean newPlayer(ConnectionEvents sink, long now, int self, int protocol) {
        if (protocol < Protocols.V1_21) {
            plainScale = 1.0D;
            plainRange = ModernSelf.DEFAULT_ENTITY_RANGE;
            plainBlockRange = ModernSelf.DEFAULT_BLOCK_RANGE;
        }
        boolean changed = scale != plainScale || range != plainRange || blockRange != plainBlockRange;
        if (scale != plainScale) {
            scale = plainScale;
            sink.serverEntityAttribute(now, self, ConnectionEvents.ATTRIBUTE_SCALE, scale);
        }
        if (range != plainRange) {
            range = plainRange;
            sink.serverEntityAttribute(now, self, ConnectionEvents.ATTRIBUTE_ENTITY_RANGE, range);
        }
        if (blockRange != plainBlockRange) {
            blockRange = plainBlockRange;
            sink.serverEntityAttribute(now, self, ConnectionEvents.ATTRIBUTE_BLOCK_RANGE, blockRange);
        }
        return changed;
    }
}
