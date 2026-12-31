package com.rajozost.anticheat.recorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.SeenEntity;
import io.netty.buffer.ByteBuf;

import java.util.Locale;

/**
 * What a 1.8 server sends a client about the player and the game, into the recording; {@link EntityPackets} has the rest.
 * Chat, names, tab list, scoreboards, titles, signs, maps, chunks and blocks are not read. Network thread.
 */
final class ServerPackets {

    private static final int HOTBAR_FIRST = 36;
    private static final int HOTBAR_LAST = 44;

    private ServerPackets() {
    }

    static void read(Connection c, ByteBuf buf, long now) {
        ConnectionEvents sink = c.sink;
        int id = Wire.varInt(buf);
        switch (id) {
            case 0x00:
                sink.serverKeepAlive(now, Wire.varInt(buf));
                break;
            case 0x01:
                sink.serverJoinGame(now, buf.readInt());
                newWorld(sink, buf, now);
                break;
            case 0x06:
                health(c, buf, now);
                break;
            case 0x07:
                buf.skipBytes(5);
                sink.serverRespawn(now);
                newWorld(sink, buf, now);
                break;
            case 0x08:
                sink.serverPlayerPosLook(now, buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readFloat(),
                        buf.readFloat(), buf.readUnsignedByte());
                break;
            case 0x09:
                sink.serverHeldItemChange(now, buf.readByte());
                break;
            case 0x20:
                attributes(c, buf, now);
                break;
            case 0x27:
                explosion(sink, buf, now);
                break;
            case 0x2B:
                change(sink, buf, now);
                break;
            case 0x32:
                sink.serverTransaction(now, buf.readUnsignedByte(), buf.readShort(), buf.readBoolean());
                break;
            case 0x39:
                sink.serverAbilities(now, buf.readUnsignedByte() & 15, buf.readFloat(), buf.readFloat());
                break;
            case 0x42:
                combat(c, buf, now);
                break;
            case 0x43:
                sink.serverCamera(now, Wire.varInt(buf));
                break;
            case 0x44:
                border(sink, buf, now);
                break;
            default:
                if (id >= 0x2D && id <= 0x36) {
                    windows(sink, buf, now, id);
                } else {
                    EntityPackets.read(c, buf, now, id);
                }
                break;
        }
    }

    private static void newWorld(ConnectionEvents sink, ByteBuf buf, long now) {
        sink.serverGameMode(now, buf.readUnsignedByte() & 7);
        newWorld(sink, now);
    }

    /** The blocks are not recorded, and a replay must know that. */
    static void newWorld(ConnectionEvents sink, long now) {
        sink.traceChunk(now, ConnectionEvents.CHUNK_NEW_WORLD_UNFOLLOWED, 0, 0);
    }

    private static void explosion(ConnectionEvents sink, ByteBuf buf, long now) {
        buf.skipBytes(16);
        buf.skipBytes(Math.multiplyExact(buf.readInt(), 3)); // the blocks it takes
        sink.serverExplosion(now, buf.readFloat(), buf.readFloat(), buf.readFloat());
    }

    private static void change(ConnectionEvents sink, ByteBuf buf, long now) {
        if (buf.readUnsignedByte() == 3) {
            sink.serverGameMode(now, (int) buf.readFloat());
        }
    }

    /** A 1.9+ client opens the death screen on it (1.8.9 only once the health is 0). */
    private static void combat(Connection c, ByteBuf buf, long now) {
        if (Protocols.combatEventKills(c.version.protocol()) && Wire.varInt(buf) == 2
                && Wire.varInt(buf) == c.seen.selfEntityId()) {
            c.sink.serverSelfDeath(now);
        }
    }

    private static void health(Connection c, ByteBuf buf, long now) {
        float health = buf.readFloat();
        c.food = Wire.varInt(buf);
        c.sink.serverHealth(now, health, c.food);
        if (health <= 0.0F) {
            c.sink.serverSelfDeath(now);
        }
    }

    private static void windows(ConnectionEvents sink, ByteBuf buf, long now, int id) {
        switch (id) {
            case 0x2D:
                int opened = buf.readUnsignedByte();
                String type = Wire.string(buf);
                buf.skipBytes(Wire.varInt(buf)); // the title
                int slots = buf.readUnsignedByte();
                if (("minecraft:chest".equals(type) || "minecraft:container".equals(type)) && slots > 0 && slots <= 54
                        && slots % 9 == 0) {
                    sink.serverChestSlots(now, slots);
                }
                sink.serverOpenWindow(now, opened);
                break;
            case 0x2E:
                sink.serverCloseWindow(now, buf.readUnsignedByte());
                break;
            case 0x2F:
                int window = buf.readByte();
                int slot = buf.readShort();
                if (window == 0) {
                    hotbar(sink, buf, now, slot);
                }
                sink.serverSetSlot(now, window, slot);
                break;
            case 0x30:
                int all = buf.readUnsignedByte();
                if (all == 0) {
                    int count = Math.min(buf.readShort(), HOTBAR_LAST + 1);
                    for (int i = 0; i < count; i++) {
                        hotbar(sink, buf, now, i);
                    }
                }
                sink.serverWindowItems(now, all);
                break;
            case 0x36: // a sign's editor covers the open window
                sink.serverCloseWindow(now, 0);
                break;
            default:
                break;
        }
    }

    private static void hotbar(ConnectionEvents sink, ByteBuf buf, long now, int slot) {
        int stack = Wire.stack(buf);
        if (slot >= HOTBAR_FIRST && slot <= HOTBAR_LAST) {
            sink.serverSlotItem(now, 0, slot, Items.key(stack));
        }
    }

    private static void attributes(Connection c, ByteBuf buf, long now) {
        if (Wire.varInt(buf) != c.seen.selfEntityId()) {
            return;
        }
        int count = buf.readInt();
        for (int i = 0; i < count; i++) {
            String key = Wire.string(buf);
            double base = buf.readDouble();
            int n = Wire.varInt(buf);
            if (n < 0 || n > buf.readableBytes() / 25) {
                throw new IllegalArgumentException(n + " modifiers");
            }
            long[] most = new long[n];
            long[] least = new long[n];
            double[] amounts = new double[n];
            int[] operations = new int[n];
            for (int k = 0; k < n; k++) {
                most[k] = buf.readLong();
                least[k] = buf.readLong();
                amounts[k] = buf.readDouble();
                operations[k] = buf.readByte();
            }
            if (key.toLowerCase(Locale.ROOT).endsWith("movementspeed")) {
                c.sink.serverMovementSpeed(now, base, most, least, amounts, operations);
            }
        }
    }

    private static void border(ConnectionEvents sink, ByteBuf buf, long now) {
        int action = Wire.varInt(buf);
        if (action == 0) {
            sink.serverWorldBorder(now, 0, 0.0D, 0.0D, 0.0D, buf.readDouble(), 0L, 0);
        } else if (action == 1) {
            sink.serverWorldBorder(now, 1, 0.0D, 0.0D, buf.readDouble(), buf.readDouble(), Wire.varLong(buf), 0);
        } else if (action == 2) {
            sink.serverWorldBorder(now, 2, buf.readDouble(), buf.readDouble(), 0.0D, 0.0D, 0L, 0);
        } else if (action == 3) {
            sink.serverWorldBorder(now, 3, buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    Wire.varLong(buf), Wire.varInt(buf));
        }
    }

    /** Whether the client keeps the entity's motion, which is then recorded: its own, a fireball's, a boat's, a 1.7 client's mob's. */
    static boolean keepsMotion(Connection c, int entity) {
        SeenEntity other = c.seen.entity(entity);
        return entity == c.seen.selfEntityId() || other != null && other.keepsMotion(c.version.protocol());
    }
}
