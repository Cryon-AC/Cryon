package com.rajozost.anticheat.recorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.OtherTargets;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;

/**
 * What a 1.8 server tells a client about the entities around it, into the recording: their number, kind and place. Another
 * player's UUID, skin and equipment are passed over. Network thread.
 */
final class EntityPackets {

    private static final int ITEM_FRAME = 71;
    private static final int SLIME_SIZE = 16;
    private static final int AGE = 12;
    private static final int HURT = 2;
    private static final int DEAD = 3;
    private static final int USE_DONE = 9;
    /** Horizontally, in blocks: within it a recording holds where others look and when they swing. */
    private static final double NEAR = 12.0D;

    private EntityPackets() {
    }

    static void read(Connection c, ByteBuf buf, long now, int packet) {
        ConnectionEvents sink = c.sink;
        if (packet == 0x1A || packet == 0x1B) {
            int id = buf.readInt();
            if (packet == 0x1A) {
                status(c, now, id, buf.readByte());
            } else {
                int vehicle = buf.readInt();
                if (buf.readUnsignedByte() == 0) {
                    sink.serverAttachEntity(now, id, vehicle);
                }
            }
            return;
        }
        switch (packet) {
            case 0x0C:
            case 0x0E:
            case 0x0F:
                spawn(c, buf, now, packet);
                break;
            case 0x0B:
            case 0x12:
            case 0x13:
            case 0x15:
            case 0x16:
            case 0x17:
            case 0x18:
                moves(c, buf, now, packet);
                break;
            case 0x1C:
                metadata(c, buf, now, Wire.varInt(buf));
                break;
            case 0x1D:
            case 0x1E:
                int id = Wire.varInt(buf);
                int effect = buf.readUnsignedByte();
                if (id != c.context.selfEntityId()) {
                    break;
                }
                if (packet == 0x1D) {
                    sink.serverEntityEffect(now, id, effect, buf.readByte());
                } else {
                    sink.serverRemoveEntityEffect(now, id, effect);
                }
                break;
            default:
                break;
        }
    }

    private static void moves(Connection c, ByteBuf buf, long now, int packet) {
        ConnectionEvents sink = c.sink;
        int id = Wire.varInt(buf);
        switch (packet) {
            case 0x0B:
                if (buf.readUnsignedByte() == 0 && near(c, id)) {
                    sink.serverEntityCue(now, id, ConnectionEvents.CUE_SWING);
                }
                break;
            case 0x12:
                if (ServerPackets.keepsMotion(c, id)) {
                    sink.serverEntityVelocity(now, id, buf.readShort(), buf.readShort(), buf.readShort());
                }
                break;
            case 0x13:
                destroy(sink, buf, now, id);
                break;
            case 0x15:
                sink.serverEntityRelativeMove(now, id, buf.readByte(), buf.readByte(), buf.readByte(), buf.readBoolean());
                break;
            case 0x16:
                int yaw = buf.readByte();
                int pitch = buf.readByte();
                sink.serverEntityRotation(now, id, buf.readBoolean());
                look(c, now, id, yaw, pitch);
                break;
            default:
                boolean teleport = packet == 0x18;
                int x = teleport ? buf.readInt() : buf.readByte();
                int y = teleport ? buf.readInt() : buf.readByte();
                int z = teleport ? buf.readInt() : buf.readByte();
                int turned = buf.readByte();
                int tilted = buf.readByte();
                if (teleport) {
                    sink.serverEntityTeleport(now, id, x, y, z, buf.readBoolean());
                } else {
                    sink.serverEntityRelativeMove(now, id, x, y, z, buf.readBoolean());
                }
                look(c, now, id, turned, tilted);
                break;
        }
    }

    private static void destroy(ConnectionEvents sink, ByteBuf buf, long now, int count) {
        if (count < 0 || count > buf.readableBytes()) {
            throw new IllegalArgumentException(count + " entities");
        }
        int[] ids = new int[count];
        for (int i = 0; i < count; i++) {
            ids[i] = Wire.varInt(buf);
        }
        sink.serverDestroyEntities(now, ids);
    }

    private static void spawn(Connection c, ByteBuf buf, long now, int packet) {
        ConnectionEvents sink = c.sink;
        int id = Wire.varInt(buf);
        if (packet == 0x0C) {
            buf.skipBytes(16);
            sink.serverSpawnPlayer(now, id, buf.readInt(), buf.readInt(), buf.readInt());
            look(c, now, id, buf.readByte(), buf.readByte());
            buf.skipBytes(2);
            int flags = Wire.toMetadata(buf, 0, 0) ? buf.readUnsignedByte() : 0;
            if (flags != 0) {
                sink.serverEntityFlags(now, id, flags);
            }
            return;
        }
        int type = buf.readUnsignedByte();
        int x = buf.readInt();
        int y = buf.readInt();
        int z = buf.readInt();
        buf.skipBytes(2);
        if (packet == 0x0F) {
            buf.skipBytes(1);
            sink.serverSpawnMob(now, id, type, x, y, z);
            int vx = buf.readShort();
            int vy = buf.readShort();
            int vz = buf.readShort();
            if (Protocols.legacy(c.version.protocol())) {
                sink.serverEntityVelocity(now, id, vx, vy, vz);
            }
            size(sink, buf, now, id, type, true);
            return;
        }
        int data = buf.readInt();
        if (type == ITEM_FRAME) {
            sink.serverSpawnHanging(now, id, 0, 0, x >> 5, y >> 5, z >> 5, data);
        } else if (OtherTargets.isObject(type)) {
            boolean moving = data > 0;
            sink.serverSpawnObject(now, id, type, x, y, z, moving ? buf.readShort() : 0, moving ? buf.readShort() : 0,
                    moving ? buf.readShort() : 0);
        }
    }

    private static void metadata(Connection c, ByteBuf buf, long now, int id) {
        ConnectionEvents sink = c.sink;
        int start = buf.readerIndex();
        if (id == c.context.selfEntityId()) {
            if (Wire.toMetadata(buf, 0, 0)) {
                sink.serverSelfFlags(now, buf.readUnsignedByte());
            }
            buf.readerIndex(start);
            // The health is here up to a tick before its own packet; 0 is the client's death.
            if (Wire.toMetadata(buf, 3, 6) && buf.readFloat() <= 0.0F) {
                sink.serverSelfDeath(now);
            }
        } else if (c.context.entities().get(id) != null) {
            if (Wire.toMetadata(buf, 0, 0)) {
                sink.serverEntityFlags(now, id, buf.readUnsignedByte());
            }
        } else {
            TrackedPlayer mob = c.context.mobs().get(id);
            if (mob != null) {
                size(sink, buf, now, id, mob.mobType(), false);
            }
        }
    }

    /** What the metadata says of a mob's box; {@code spawns}: a grown mob is not worth a record then. */
    private static void size(ConnectionEvents sink, ByteBuf buf, long now, int id, int type, boolean spawns) {
        if (MobSizes.slime(type)) {
            if (Wire.toMetadata(buf, 0, SLIME_SIZE)) {
                sink.serverSlimeSize(now, id, buf.readByte());
            }
        } else if ((MobSizes.zombie(type) || MobSizes.animal(type)) && Wire.toMetadata(buf, 0, AGE)) {
            int age = buf.readByte();
            boolean baby = MobSizes.zombie(type) ? age != 0 : age < 0;
            if (baby || !spawns) {
                sink.serverMobBaby(now, id, baby);
            }
        }
    }

    private static void status(Connection c, long now, int id, int status) {
        boolean self = id == c.context.selfEntityId();
        if (status == HURT && (self || near(c, id))) {
            c.sink.serverEntityCue(now, id, ConnectionEvents.CUE_HURT);
        } else if (status == DEAD && self) {
            c.sink.serverSelfDeath(now);
        } else if (status == USE_DONE && self) {
            c.sink.serverUseDone(now);
        }
    }

    private static void look(Connection c, long now, int id, int yaw, int pitch) {
        if (near(c, id)) {
            c.sink.serverEntityLook(now, id, yaw, pitch);
        }
    }

    private static boolean near(Connection c, int id) {
        TrackedPlayer other = c.context.entities().get(id);
        if (other == null) {
            return false;
        }
        double dx = other.serverX() - c.context.self().x();
        double dz = other.serverZ() - c.context.self().z();
        return dx * dx + dz * dz <= NEAR * NEAR;
    }
}
