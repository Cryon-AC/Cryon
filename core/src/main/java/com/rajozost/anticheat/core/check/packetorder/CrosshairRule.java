package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;

/** PacketOrderA: everything a tick clicks is what one crosshair pick found, one entity or one block. */
final class CrosshairRule {

    private static final String[] ENTITY_NAMES = {"", "attacked", "right-clicked"};
    private static final String[] BLOCK_NAMES = {"", "dug", "clicked"};

    private final SubCheck rule;
    // The first entity and block of the tick, and the first conflict found.
    private int entityKind;
    private int entityId;
    private int blockKind;
    private boolean blockKnown;
    private int blockX;
    private int blockY;
    private int blockZ;
    private String conflict;
    /** Ticks with an attack, entity right click, dig or block click. */
    long judged;

    CrosshairRule(SubCheck rule) {
        this.rule = rule;
    }

    /** Nothing was clicked in this tick yet. */
    boolean empty() {
        return entityKind == PacketOrderChecks.NONE && blockKind == PacketOrderChecks.NONE;
    }

    void entity(int kind, int id) {
        if (conflict == null) {
            if (blockKind != PacketOrderChecks.NONE) {
                conflict = String.format("%s entity %d and %s block %s in one tick (vanilla: one crosshair pick)",
                        ENTITY_NAMES[kind], id, BLOCK_NAMES[blockKind], blockText());
            } else if (entityKind != PacketOrderChecks.NONE && id != entityId && kind != entityKind) {
                conflict = String.format("%s entity %d and %s entity %d in one tick (vanilla: one crosshair pick)",
                        ENTITY_NAMES[entityKind], entityId, ENTITY_NAMES[kind], id);
            }
        }
        if (entityKind == PacketOrderChecks.NONE) {
            entityKind = kind;
            entityId = id;
        }
    }

    void block(int kind, boolean known, int x, int y, int z) {
        if (conflict == null) {
            if (entityKind != PacketOrderChecks.NONE) {
                conflict = String.format("%s entity %d and %s block %s in one tick (vanilla: one crosshair pick)",
                        ENTITY_NAMES[entityKind], entityId, BLOCK_NAMES[kind],
                        known ? x + "," + y + "," + z : "?");
            } else if (known && blockKnown && kind != blockKind && (x != blockX || y != blockY || z != blockZ)) {
                conflict = String.format("%s block %d,%d,%d and %s block %d,%d,%d in one tick (vanilla: one pick)",
                        BLOCK_NAMES[blockKind], blockX, blockY, blockZ, BLOCK_NAMES[kind], x, y, z);
            }
        }
        if (blockKind == PacketOrderChecks.NONE) {
            blockKind = kind;
        }
        if (known && !blockKnown) {
            blockKnown = true;
            blockX = x;
            blockY = y;
            blockZ = z;
        }
    }

    private String blockText() {
        return blockKnown ? blockX + "," + blockY + "," + blockZ : "?";
    }

    /** The end of a tick; not {@code judge}: it may be two, or the camera is not the player's. */
    void onTick(PlayerContext player, boolean judge) {
        String failure = conflict;
        boolean clicked = !empty();
        entityKind = PacketOrderChecks.NONE;
        blockKind = PacketOrderChecks.NONE;
        blockKnown = false;
        conflict = null;
        if (!clicked || !judge || !rule.settings().enabled) {
            return;
        }
        judged++;
        if (failure != null) {
            rule.fail(player, 1.0D, failure);
        } else {
            rule.pass();
        }
    }
}
