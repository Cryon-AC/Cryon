package com.rajozost.anticheat.recorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.replay.SeenEntity;
import io.netty.buffer.ByteBuf;

/**
 * What a client sends a 1.8 server, into the recording. Chat, commands, tab completion, signs, books and the client's
 * settings are not read. Network thread.
 */
final class ClientPackets {

    /** The world ends at 30 million; a cheat may send anything. */
    private static final double WORLD = 3.2E7D;
    private static final int SPLASH_BIT = 0x4000;
    private static final int NO_STACK = -1;

    private ClientPackets() {
    }

    static void read(Connection c, ByteBuf buf, long now) {
        ConnectionEvents sink = c.sink;
        int id = Wire.varInt(buf);
        switch (id) {
            case 0x00:
                sink.clientKeepAlive(now, Wire.varInt(buf));
                break;
            case 0x02:
                useEntity(c, buf, now);
                break;
            case 0x03:
            case 0x04:
            case 0x05:
            case 0x06:
                flying(sink, buf, now, id == 0x04 || id == 0x06, id == 0x05 || id == 0x06);
                break;
            case 0x07:
                dig(sink, buf, now);
                break;
            case 0x08:
                place(c, buf, now);
                break;
            case 0x09:
                sink.clientHeldItemChange(now, buf.readShort());
                break;
            case 0x0A:
                sink.clientSwing(now);
                break;
            case 0x0B:
                entityAction(sink, buf, now);
                break;
            case 0x0C:
                steer(sink, buf, now);
                break;
            case 0x0D:
                sink.clientCloseWindow(now, buf.readUnsignedByte());
                break;
            case 0x0E:
                click(sink, buf, now);
                break;
            case 0x0F:
                sink.clientTransaction(now, buf.readByte(), buf.readShort(), buf.readBoolean());
                break;
            case 0x13:
                sink.clientAbilities(now, buf.readUnsignedByte() & 15);
                break;
            case 0x16:
                status(sink, now, Wire.varInt(buf));
                break;
            case 0x17:
                c.version.payload(c, buf, now);
                break;
            case 0x18:
                sink.clientRawFields(now, ConnectionEvents.RAW_SPECTATE, 0, 0, 0, 0, 0);
                break;
            default:
                break;
        }
    }

    private static void status(ConnectionEvents sink, long now, int status) {
        if (status == ConnectionEvents.STATUS_PERFORM_RESPAWN || status == ConnectionEvents.STATUS_OPEN_INVENTORY) {
            sink.clientStatus(now, status);
        }
    }

    private static void dig(ConnectionEvents sink, ByteBuf buf, long now) {
        int action = buf.readUnsignedByte();
        long block = buf.readLong();
        sink.clientRawFields(now, ConnectionEvents.RAW_DIG, action, Wire.x(block), Wire.y(block), Wire.z(block),
                buf.readUnsignedByte());
        sink.clientDigging(now, action);
    }

    private static void steer(ConnectionEvents sink, ByteBuf buf, long now) {
        float strafe = buf.readFloat();
        float forward = buf.readFloat();
        int keys = buf.readUnsignedByte();
        sink.clientSteerVehicle(now, strafe, forward, (keys & 1) != 0, (keys & 2) != 0);
    }

    private static void flying(ConnectionEvents sink, ByteBuf buf, long now, boolean moves, boolean looks) {
        double x = moves ? buf.readDouble() : 0.0D;
        double y = moves ? buf.readDouble() : 0.0D;
        double z = moves ? buf.readDouble() : 0.0D;
        float yaw = looks ? buf.readFloat() : 0.0F;
        float pitch = looks ? buf.readFloat() : 0.0F;
        // Also false for NaN.
        if (Math.abs(x) <= WORLD && Math.abs(y) <= WORLD && Math.abs(z) <= WORLD
                && Math.abs(yaw) <= Float.MAX_VALUE && Math.abs(pitch) <= Float.MAX_VALUE) {
            sink.clientFlying(now, moves, x, y, z, looks, yaw, pitch, buf.readBoolean());
        }
    }

    private static void useEntity(Connection c, ByteBuf buf, long now) {
        int target = Wire.varInt(buf);
        int type = Wire.varInt(buf);
        if (type == 1) {
            SeenEntity hit = c.seen.entity(target);
            if (hit != null && hit.player()) {
                c.hits(target, now);
            }
            c.sink.clientAttack(now, target);
        } else if (type == 2) {
            c.sink.clientInteractEntity(now, target, true, buf.readFloat(), buf.readFloat(), buf.readFloat());
        } else {
            c.sink.clientInteractEntity(now, target, false, Float.NaN, Float.NaN, Float.NaN);
        }
    }

    private static void entityAction(ConnectionEvents sink, ByteBuf buf, long now) {
        int entity = Wire.varInt(buf);
        int action = Wire.varInt(buf);
        int value = Wire.varInt(buf);
        sink.clientRawFields(now, ConnectionEvents.RAW_ENTITY_ACTION, action, entity, value, 0, 0);
        if (action == 5) {
            sink.clientRidingJump(now, value);
        } else if (action == ConnectionEvents.ACTION_START_SNEAKING || action == ConnectionEvents.ACTION_STOP_SNEAKING
                || action == ConnectionEvents.ACTION_START_SPRINTING || action == ConnectionEvents.ACTION_STOP_SPRINTING
                || action == ConnectionEvents.ACTION_OPEN_HORSE_INVENTORY) {
            sink.clientEntityAction(now, action);
        }
    }

    private static void click(ConnectionEvents sink, ByteBuf buf, long now) {
        int window = buf.readUnsignedByte();
        int slot = buf.readShort();
        int button = buf.readByte();
        int number = buf.readShort();
        int mode = buf.readByte();
        int stack = Wire.stack(buf);
        sink.clientClickAction(now, number);
        sink.clientClickedItem(now, stack == NO_STACK ? -1 : stack >>> 16);
        sink.clientWindowClick(now, window, slot, button, mode);
    }

    private static void place(Connection c, ByteBuf buf, long now) {
        ConnectionEvents sink = c.sink;
        long block = buf.readLong();
        int face = buf.readUnsignedByte();
        int stack = Wire.stack(buf);
        int x = buf.readUnsignedByte();
        int y = buf.readUnsignedByte();
        int z = buf.readUnsignedByte();
        sink.clientRawFields(now, ConnectionEvents.RAW_PLACE, face, Wire.x(block), Wire.y(block), Wire.z(block),
                x << 16 | y << 8 | z | (stack == NO_STACK ? ConnectionEvents.RAW_PLACE_NO_ITEM : 0));
        if (face == ConnectionEvents.PLACE_FACE_USE_ITEM) {
            if (stack != NO_STACK) {
                sink.clientUsedStack(now, Items.key(stack));
            }
            sink.traceUsedItem(now, stack == NO_STACK ? 0 : stack >>> 16, stack == NO_STACK ? 0 : stack & 0xFFFF);
            sink.traceItemUse(now, stack == NO_STACK ? ConnectionEvents.USE_NONE : use(c, stack >>> 16, stack & 0xFFFF));
            sink.clientBlockPlace(now, face);
        } else {
            sink.clientBlockPlace(now, face);
            sink.placeTarget(now, Wire.x(block), Wire.y(block), Wire.z(block), x, y, z);
        }
    }

    /** What a use of the item does ({@code Item.onItemRightClick} of 1.8), as far as the packets tell. */
    private static int use(Connection c, int item, int damage) {
        switch (item) {
            case 267: // the swords
            case 268:
            case 272:
            case 276:
            case 283:
                return ConnectionEvents.USE_BLOCK;
            case 261: // a bow, which needs an arrow
                return c.seen.gameMode() == GameModeTracker.CREATIVE ? ConnectionEvents.USE_BOW
                        : ConnectionEvents.USE_UNCLEAR;
            case 373:
                return (damage & SPLASH_BIT) != 0 ? ConnectionEvents.USE_NONE : ConnectionEvents.USE_CONSUME;
            case 322: // golden apple, milk
            case 335:
                return ConnectionEvents.USE_CONSUME;
            default:
                return !Items.edible(item) ? ConnectionEvents.USE_NONE
                        : c.food >= 0 && c.food <= 18 ? ConnectionEvents.USE_CONSUME
                        : c.food >= 20 ? ConnectionEvents.USE_NONE : ConnectionEvents.USE_UNCLEAR;
        }
    }
}
