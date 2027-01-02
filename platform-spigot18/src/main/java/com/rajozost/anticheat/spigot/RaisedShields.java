package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.rajozost.anticheat.core.util.IntObjectMap;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * Which of the other players a modern server's client is shown with a raised shield: the hand they use
 * ({@code LivingEntity.DATA_LIVING_ENTITY_FLAGS}) holds one. Told on as {@code serverEntityShield} when that changes, with
 * a transaction right behind it. One for each session, network thread only.
 */
final class RaisedShields {

    /** The metadata field of what a player does with the item in its hand. */
    static final int FLAGS_INDEX = 8;

    /** A shield in the main hand, in the other one; the item in the main hand is in use, the one in the other. */
    private static final int MAIN = 1;
    private static final int OFF = 2;
    private static final int USES = 4;
    private static final int USES_OFF = 8;

    /** Every player of whom one of these is so. */
    private final IntObjectMap<int[]> players = new IntObjectMap<>(4);

    void flags(PacketSendEvent event, Session session, long now, int id, int flags) {
        set(event, session, now, id, USES | USES_OFF, (flags & 1) == 0 ? 0 : (flags & 2) == 0 ? USES : USES_OFF);
    }

    /** {@code shield}: the item's id on this server. Another item in the main hand, by far the most, is read raw. */
    void equipment(PacketSendEvent event, Session session, long now, int serverProtocol, int shield) {
        if (event.getLastUsedWrapper() == null) {
            Object buf = event.getByteBuf();
            int start = ByteBufHelper.readerIndex(buf);
            try {
                int id = ByteBufHelper.readVarInt(buf);
                if (ByteBufHelper.readByte(buf) == 0) {
                    boolean any = serverProtocol >= Protocols.V1_20_5 ? ByteBufHelper.readVarInt(buf) > 0
                            : ByteBufHelper.readBoolean(buf);
                    set(event, session, now, id, MAIN, any && ByteBufHelper.readVarInt(buf) == shield ? MAIN : 0);
                    return;
                }
            } finally {
                ByteBufHelper.readerIndex(buf, start);
            }
        }
        WrapperPlayServerEntityEquipment worn = new WrapperPlayServerEntityEquipment(event);
        for (Equipment e : worn.getEquipment()) {
            int hand = e.getSlot() == EquipmentSlot.MAIN_HAND ? MAIN : e.getSlot() == EquipmentSlot.OFF_HAND ? OFF : 0;
            set(event, session, now, worn.getEntityId(), hand,
                    e.getItem() != null && e.getItem().getType() == ItemTypes.SHIELD ? hand : 0);
        }
    }

    private void set(PacketSendEvent event, Session session, long now, int id, int mask, int value) {
        if (session.context().entities().get(id) == null) {
            return;
        }
        int[] one = players.get(id);
        int before = one == null ? 0 : one[0];
        int after = before & ~mask | value;
        if (after == before) {
            return;
        }
        if (after == 0) {
            players.remove(id);
        } else if (one == null) {
            players.put(id, new int[]{after});
        } else {
            one[0] = after;
        }
        if (up(after) != up(before)) {
            session.sink().serverEntityShield(now, id, up(after));
            OutboundBridge.schedulePostTransaction(event, session);
        }
    }

    private static boolean up(int state) {
        return (state & (MAIN | USES)) == (MAIN | USES) || (state & (OFF | USES_OFF)) == (OFF | USES_OFF);
    }

    void removed(int[] ids) {
        for (int i = 0; i < ids.length && players.size() > 0; i++) {
            players.remove(ids[i]);
        }
    }

    /** A new world. */
    void clear() {
        players.clear();
    }
}
