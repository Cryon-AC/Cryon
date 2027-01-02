package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.function.Supplier;

/**
 * AnchorAuraB's look-alikes: item frames for glowstone. A client lights the anchor itself only with real glowstone; with a
 * look-alike it does so once the server's answer is there, a round trip later. So the real one comes back at the first
 * click, and nothing after it counts.
 */
final class AnchorBait extends HotbarBait {

    /** The check holds at any ping; with more than this a dark anchor would be in the way of its player. */
    private static final long MOST_PING_NANOS = 300_000_000L;
    /** The server has not carried out the click yet. */
    private static final long CLICKED = Long.MAX_VALUE;

    /** The newest transaction before the server's answer to the last look-alike used: until then the client sees none. */
    private long dark = Long.MIN_VALUE;
    private int darkNumber;

    AnchorBait(Session session, Supplier<CheckConfig> config, WatchOnly watch) {
        super(CheckType.ANCHORAURA_B, ConnectionEvents.ITEM_GLOWSTONE, ConnectionEvents.HOTBAR_GLOWSTONE, false, session,
                config, watch);
    }

    @Override
    protected ItemStack stack(boolean fake, int look, int amount) {
        return Lookalikes.glowstone(fake, look, amount);
    }

    @Override
    protected boolean allowed() {
        return super.allowed() && session.context().latency().medianRttNanos() <= MOST_PING_NANOS;
    }

    /** Not with glowstone in the off hand: the block itself looks for it there while the main hand clicks. */
    @Override
    protected boolean ready() {
        return super.ready() && session.engine().heldItemId(player, ServerEngine.SLOT_OFFHAND) != item;
    }

    /** Registered after the check, which has seen the click by then. */
    @Override
    public void onPlaceTarget(PlayerContext context, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        LatencyTracker latency = context.latency();
        if (context.hand().usedItemId() == item) {
            if (ours) {
                dark = fake ? CLICKED : dark;
                darkNumber = number;
                realAgain(session.heldSlot());
                used(session.heldSlot());
            }
        } else if (latency.ackedSequence() <= dark) {
            // It clicked an anchor that is dark to it: it may have put a block of its own beside it, which nobody else has.
            session.engine().resendInventory(player);
        }
    }

    @Override
    public void onBlockPlace(PlayerContext context, int face, long nanos) {
        // onPlaceTarget
    }

    @Override
    public void onBlockSequence(PlayerContext context, int sequence, long nanos) {
        if (sequence < number) {
            dark = Long.MIN_VALUE; // a new world: it counts from the start
        }
        super.onBlockSequence(context, sequence, nanos);
    }

    @Override
    void clicksDone(PacketSendEvent event, int last) {
        super.clicksDone(event, last);
        if (dark == CLICKED && last >= darkNumber) {
            dark = session.context().latency().sentSequence();
        }
    }
}
