package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.function.Supplier;

/**
 * AutoTotemC's look-alikes: every totem in the hotbar and the main inventory, while the off hand has one that can pop. The
 * one in the off hand is {@link TotemBait}'s. Whichever hand the server's own totem comes into, it saves the player.
 */
final class SpareTotems extends ItemBait {

    /** Window 0's first slot of the main inventory. */
    static final int MAIN_INVENTORY = 9;
    /** The hotbar and the main inventory. */
    private static final int SLOTS = 36;

    SpareTotems(Session session, Supplier<CheckConfig> config, WatchOnly watch) {
        super(CheckType.AUTOTOTEM_C, ConnectionEvents.ITEM_TOTEM, ConnectionEvents.HOTBAR_TOTEMS, SLOTS, session, config,
                watch);
    }

    @Override
    protected ItemStack stack(boolean fake, int look, int amount) {
        return Lookalikes.totem(fake, look);
    }

    @Override
    protected boolean ready() {
        if (session.engine().heldItemId(player, ServerEngine.SLOT_OFFHAND) != item) {
            return false;
        }
        for (int slot = 0; slot < SLOTS; slot++) {
            if (amount(slot) > 0) {
                return true;
            }
        }
        return false;
    }

    /** A module that looks for a totem finds none. */
    boolean hidden() {
        return fake;
    }
}
