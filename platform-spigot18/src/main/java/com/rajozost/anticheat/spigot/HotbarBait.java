package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.function.Supplier;

/**
 * Look-alikes of something in the hotbar, and the off hand or not, that is used up on blocks: a click that does nothing at the server leaves one less
 * in the client's slot, and nobody tells it of a look-alike's.
 */
abstract class HotbarBait extends ItemBait
        implements PlayerContext.PlaceListener, PlayerContext.BlockClickListener {

    /** Window 0's first hotbar slot. */
    static final int HOTBAR_SLOT = 36;
    private static final int HOTBAR = 9;
    /** So many in one slot: a click that does nothing at the server shows one less for a moment. */
    private static final int LEAST = 4;

    /** The client used one of ours in this slot, and the server has not written the slot since; -1: none. */
    private int used = -1;
    /** The number of the client's last click on a block, and of the one that used it: the server answers with it. */
    protected int number;
    private int usedNumber;

    HotbarBait(CheckType rule, int item, int kind, boolean offHand, Session session, Supplier<CheckConfig> config,
               WatchOnly watch) {
        super(rule, item, kind, HOTBAR, offHand, session, config, watch);
    }

    @Override
    void sent(PacketSendEvent event, int slot, int amount) {
        super.sent(event, slot, amount);
        used = slot == used ? -1 : used;
    }

    @Override
    protected void over(long now) {
        used = ours ? -1 : used;
        super.over(now);
    }

    /** The server has carried out the client's clicks on blocks up to this number, and has written what changed. */
    void clicksDone(PacketSendEvent event, int last) {
        int slot = used;
        if (slot >= 0 && last >= usedNumber) {
            used = -1;
            event.getTasksAfterSend().add(() -> {
                int amount = clicks.done() ? amount(slot) : 0;
                if (amount > 0) {
                    write(slot, amount); // the client may show another count, if the click did nothing at the server
                }
            });
        }
    }

    @Override
    public void onClickPoint(PlayerContext context, boolean offHand, int x, int y, int z, int face, float cursorX,
                             float cursorY, float cursorZ, long nanos) {
        // only its number
    }

    @Override
    public void onBlockSequence(PlayerContext context, int sequence, long nanos) {
        number = sequence;
    }

    /** The click just told of was with one of ours, or of those that were, in this slot. */
    protected final void used(int slot) {
        used = slot;
        usedNumber = number;
    }

    @Override
    protected boolean ready() {
        return most() >= LEAST;
    }

    private int most() {
        int most = amount(ServerEngine.SLOT_OFFHAND);
        for (int slot = 0; slot < HOTBAR; slot++) {
            most = Math.max(most, amount(slot));
        }
        return most;
    }
}
