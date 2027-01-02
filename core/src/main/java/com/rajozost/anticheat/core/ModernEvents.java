package com.rajozost.anticheat.core;

/**
 * The part of {@link PlayerEvents} that only a modern server has: end crystals, the off hand, look-alike items and the exact
 * clicks on blocks. Written {@code PlayerContext.OffhandListener} like the rest.
 */
public interface ModernEvents {

    /**
     * End crystals the server spawns and removes for a 1.9+ client, on the network thread when the packet is written:
     * {@code latency().sentSequence()} is the transaction written before it. Position in 1/32 blocks.
     */
    interface CrystalListener {
        void onCrystalSpawn(PlayerContext player, int entityId, int fixedX, int fixedY, int fixedZ);

        default void onCrystalDestroy(PlayerContext player, int entityId) {
        }
    }

    /** Receives {@link ConnectionEvents#serverHotbarItems}, after transaction {@code latency().sentSequence()}. */
    interface HotbarItemsListener {
        void onHotbarItems(PlayerContext player, int flags, long nanos);
    }

    /** Receives the exact right clicks on blocks and the numbers of the block predictions, on a modern server. */
    interface BlockClickListener {
        /** {@link ConnectionEvents#clientClickPoint}, before the click reaches any other listener. */
        void onClickPoint(PlayerContext player, boolean offHand, int x, int y, int z, int face, float cursorX,
                          float cursorY, float cursorZ, long nanos);

        void onBlockSequence(PlayerContext player, int sequence, long nanos);
    }

    /**
     * Receives the player's totem pops, its swap key ({@link ConnectionEvents#OFFHAND_SWAP}), the slot changes that take
     * a totem in hand and the right clicks of the off hand, on a modern server.
     */
    interface OffhandListener {
        /** Written after transaction {@code latency().sentSequence()}. */
        default void onTotemPop(PlayerContext player, long nanos) {
        }

        /** {@code item}: the main hand's before the swap ({@link ConnectionEvents#traceUsedItem}), -1 if not known. */
        default void onOffhandSwap(PlayerContext player, int item, long nanos) {
        }

        /** A right click of the off hand: on a block, on an entity or with the item alone. */
        default void onOffhandClick(PlayerContext player) {
        }

        /** ... on a block, after {@link #onOffhandClick}; {@code item}: the off hand's 1.8 id at the server. */
        default void onOffhandUse(PlayerContext player, int item, int x, int y, int z, long nanos) {
        }

        default void onTotemHeld(PlayerContext player, long nanos) {
        }

        /** {@link ConnectionEvents#serverOffhandTotem}: written after transaction {@code latency().sentSequence()}. */
        default void onOffhandTotem(PlayerContext player, int flags, long nanos) {
        }

        /** {@link ConnectionEvents#serverSpareTotems}, likewise. */
        default void onSpareTotems(PlayerContext player, long slots, int real, long nanos) {
        }
    }
}
