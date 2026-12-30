package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetCooldown;
import com.rajozost.anticheat.core.ConnectionEvents;

/**
 * Whether the client of a modern server may have an item on cooldown. It sends the use of such an item all the same and
 * does not start it ({@code MultiPlayerGameMode.useItem}): a golden apple that a plugin lets a player eat every few
 * seconds. The server's cooldown ends earlier than the client's, by the way there and back. Owned by the connection's
 * thread.
 */
final class ItemCooldowns {

    /** More at once than a player has kinds of items on cooldown. */
    private static final int MOST = 16;

    private final int[] items = new int[MOST];
    private int count;
    /** More than those: any item may have one until the next respawn. */
    private boolean many;
    /** The transaction before the last packet that ended one. */
    private long endSeq = -1L;

    void sent(PacketSendEvent event, long sequence) {
        WrapperPlayServerSetCooldown packet = new WrapperPlayServerSetCooldown(event);
        // From 1.21.2 on by the item's group, which is the item's own name if it has none.
        Object item = packet.getCooldownGroup() != null ? packet.getCooldownGroup() : packet.getItem();
        sent(item == null ? 0 : item.hashCode(), packet.getCooldownTicks(), sequence);
    }

    private void sent(int item, int ticks, long sequence) {
        int i = 0;
        while (i < count && items[i] != item) {
            i++;
        }
        if (ticks <= 0) {
            endSeq = sequence;
            if (i < count) {
                items[i] = items[--count];
            }
        } else if (i == MOST) {
            many = true;
        } else if (i == count) {
            items[count++] = item;
        }
    }

    /** The client gets a new player, which has none. */
    void respawned(long sequence) {
        endSeq = count > 0 || many ? sequence : endSeq;
        count = 0;
        many = false;
    }

    /** {@code kind}, one of {@code USE_*}: a use that the client starts for sure is not, while an item may be on cooldown. */
    int use(int kind, long acked) {
        return (kind == ConnectionEvents.USE_BOW || kind == ConnectionEvents.USE_CONSUME)
                && (count > 0 || many || acked <= endSeq) ? ConnectionEvents.USE_HELD : kind;
    }
}
