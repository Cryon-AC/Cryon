package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.autototem.SpareTotemChecks;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * AutoTotemC's look-alikes: every totem in the hotbar and the main inventory but one, while the off hand has one that can pop
 * ({@link SpareTotemChecks#draw}). The one in the off hand is {@link TotemBait}'s. Whichever hand the server's own totem comes
 * into, it saves the player.
 */
final class SpareTotems extends ItemBait {

    /** Window 0's first slot of the main inventory. */
    static final int MAIN_INVENTORY = 9;
    /** The hotbar and the main inventory. */
    private static final int SLOTS = 36;

    /** The slots that held a totem when they were written, and which of them is a real one to the client. */
    private long slots;
    private int real;

    SpareTotems(Session session, Supplier<CheckConfig> config, WatchOnly watch) {
        super(CheckType.AUTOTOTEM_C, ConnectionEvents.ITEM_TOTEM, 0, SLOTS, false, session, config, watch);
    }

    @Override
    protected ItemStack stack(boolean fake, int look, int amount) {
        return Lookalikes.totem(fake, look);
    }

    @Override
    protected boolean ready() {
        return session.engine().heldItemId(player, ServerEngine.SLOT_OFFHAND) == item && spare() != 0L;
    }

    private long spare() {
        long spare = 0L;
        for (int slot = 0; slot < SLOTS; slot++) {
            spare |= amount(slot) > 0 ? 1L << slot : 0L;
        }
        return spare;
    }

    @Override
    protected void draw() {
        fake = true;
        slots = spare();
        real = SpareTotemChecks.draw(slots, ThreadLocalRandom.current().nextDouble());
    }

    @Override
    protected boolean fake(int slot) {
        return fake && slot != real;
    }

    @Override
    protected void tell(long now) {
        session.sink().serverSpareTotems(now, ours ? slots : 0L, ours ? real : SpareTotemChecks.NONE);
    }

    /** A module that looks for a totem may find none. */
    boolean hidden() {
        return ours;
    }
}
