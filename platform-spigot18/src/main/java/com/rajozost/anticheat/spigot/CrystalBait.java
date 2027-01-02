package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.function.Supplier;

/** CrystalAuraB's look-alikes: armor stands for end crystals. Placing some changes nothing: they stay until the check is done. */
final class CrystalBait extends HotbarBait implements PlayerContext.OffhandListener {

    CrystalBait(Session session, Supplier<CheckConfig> config, WatchOnly watch) {
        super(CheckType.CRYSTALAURA_B, ConnectionEvents.ITEM_END_CRYSTAL, 0, true, session, config, watch);
    }

    @Override
    protected ItemStack stack(boolean fake, int look, int amount) {
        return Lookalikes.crystals(fake, look, amount);
    }

    @Override
    public void onBlockPlace(PlayerContext context, int face, long nanos) {
        if (ours && context.hand().usedItemId() == item) {
            used(session.heldSlot());
        }
    }

    @Override
    public void onOffhandUse(PlayerContext context, int with, int x, int y, int z, long nanos) {
        if (ours && with == item) {
            used(ServerEngine.SLOT_OFFHAND);
        }
    }
}
