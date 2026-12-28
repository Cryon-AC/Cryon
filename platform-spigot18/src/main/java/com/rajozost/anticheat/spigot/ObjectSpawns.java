package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.tracking.Boats;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.core.tracking.OtherTargets;
import io.netty.buffer.ByteBuf;

/** The spawns of objects, read from the raw 1.8 packet. */
final class ObjectSpawns {

    private ObjectSpawns() {
    }

    /**
     * 1.8 {@code S0E}: var-int entity id, byte type, int x, y, z (1/32), two angle bytes, int data, and the speed as
     * three shorts if data is above 0. Reported are the ones a player can hit. True for those whose moment on the client
     * matters: a fireball (AntiFireball), an item frame (WallB, WallE), a boat before a 1.8 client (PredictionA) and,
     * with {@code crystals}, an end crystal (Reach/Hitbox judge a 1.9+ client's hits on it). Read without moving the
     * reader index and without allocating: dropped items and arrows come here too.
     */
    static boolean spawn(ByteBuf buf, boolean crystals, ConnectionEvents sink, long now) {
        int at = buf.readerIndex();
        int entityId = 0;
        byte part;
        int shift = 0;
        do {
            part = buf.getByte(at++);
            entityId |= (part & 0x7F) << shift;
            shift += 7;
        } while (part < 0 && shift < 35);
        int type = buf.getByte(at++);
        if (type == HangingSpawns.ITEM_FRAME) {
            HangingSpawns.itemFrame(buf, at, entityId, sink, now);
            return true;
        }
        if (!OtherTargets.isObject(type)) {
            return false;
        }
        boolean speed = buf.getInt(at + 14) > 0;
        sink.serverSpawnObject(now, entityId, type, buf.getInt(at), buf.getInt(at + 4), buf.getInt(at + 8),
                speed ? buf.getShort(at + 18) : 0, speed ? buf.getShort(at + 20) : 0,
                speed ? buf.getShort(at + 22) : 0);
        return Fireballs.isFireball(type) || type == (crystals ? ConnectionEvents.OBJECT_ENDER_CRYSTAL : Boats.TYPE);
    }
}
