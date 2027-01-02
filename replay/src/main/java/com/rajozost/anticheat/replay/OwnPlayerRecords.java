package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import java.io.DataInputStream;
import java.io.IOException;

/** Reads the records of what the server tells the client about its own player, what moves it and what flies at it. */
final class OwnPlayerRecords {

    private OwnPlayerRecords() {
    }

    static void replay(DataInputStream in, byte type, long nanos, ConnectionEvents sink) throws IOException {
        switch (type) {
            case TraceFormat.SERVER_OWN_MOTION:
                sink.serverOwnMotion(nanos, in.readBoolean(), in.readDouble(), in.readDouble(), in.readDouble());
                break;
            case TraceFormat.SERVER_ROCKET:
                sink.serverRocket(nanos, in.readInt());
                break;
            case TraceFormat.SERVER_USE_DONE:
                sink.serverUseDone(nanos);
                break;
            case TraceFormat.SERVER_SELF_USE:
                sink.serverSelfUse(nanos, in.readUnsignedByte());
                break;
            case TraceFormat.SERVER_SPAWN_FIREBALL:
                sink.serverSpawnFireball(nanos, in.readInt(), in.readByte(), in.readDouble(), in.readDouble(),
                        in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble());
                break;
            case TraceFormat.SERVER_ENTITY_SHIELD:
                sink.serverEntityShield(nanos, in.readInt(), in.readBoolean());
                break;
            case TraceFormat.SERVER_FIREBALL_MOTION:
                sink.serverFireballMotion(nanos, in.readInt(), in.readBoolean(), in.readDouble(), in.readDouble(),
                        in.readDouble());
                break;
            case TraceFormat.SERVER_ENTITY_VELOCITY:
                sink.serverEntityVelocity(nanos, in.readInt(), in.readShort(), in.readShort(), in.readShort());
                break;
            case TraceFormat.SERVER_EXPLOSION:
                sink.serverExplosion(nanos, in.readFloat(), in.readFloat(), in.readFloat());
                break;
            case TraceFormat.SERVER_ENTITY_EFFECT:
                sink.serverEntityEffect(nanos, in.readInt(), in.readUnsignedByte(), in.readByte());
                break;
            case TraceFormat.SERVER_REMOVE_ENTITY_EFFECT:
                sink.serverRemoveEntityEffect(nanos, in.readInt(), in.readUnsignedByte());
                break;
            case TraceFormat.SERVER_MOVEMENT_SPEED:
                movementSpeed(in, nanos, sink);
                break;
            case TraceFormat.TRACE_BLOCK_STATE:
                sink.traceBlockState(nanos, in.readUnsignedShort(), boxes(in), boxes(in), in.readFloat(), in.readFloat(),
                        in.readFloat(), in.readUnsignedByte(), in.readInt());
                break;
            case TraceFormat.SERVER_ORE_BAIT:
                sink.serverOreBait(nanos, in.readByte(), in.readByte(), in.readInt(), in.readShort(), in.readInt());
                break;
            default:
                vehicle(in, type, nanos, sink);
        }
    }

    /** The boat or mount the player moves itself. */
    private static void vehicle(DataInputStream in, byte type, long nanos, ConnectionEvents sink) throws IOException {
        switch (type) {
            case TraceFormat.SERVER_VEHICLE:
                sink.serverVehicle(nanos, in.readInt(), in.readUnsignedByte(), in.readFloat(),
                        in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(), in.readDouble());
                break;
            case TraceFormat.CLIENT_VEHICLE_MOVE:
                sink.clientVehicleMove(nanos, in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readFloat(), in.readFloat());
                break;
            case TraceFormat.SERVER_VEHICLE_MOVE:
                sink.serverVehicleMove(nanos, in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readFloat(), in.readFloat());
                break;
            case TraceFormat.SERVER_VEHICLE_MOTION:
                sink.serverVehicleMotion(nanos, in.readInt(), in.readDouble(), in.readDouble(), in.readDouble());
                break;
            case TraceFormat.SERVER_WINDOW_KIND:
                sink.serverWindowKind(nanos, in.readBoolean());
                break;
            case TraceFormat.SERVER_VEHICLE_TELEPORT:
                sink.serverVehicleTeleport(nanos, in.readInt());
                break;
            case TraceFormat.SERVER_SPARE_TOTEMS:
                sink.serverSpareTotems(nanos, in.readLong(), in.readByte());
                break;
            default:
                throw new IOException("unknown record type " + type);
        }
    }

    private static double[] boxes(DataInputStream in) throws IOException {
        double[] boxes = new double[6 * in.readUnsignedByte()];
        for (int i = 0; i < boxes.length; i++) {
            boxes[i] = in.readDouble();
        }
        return boxes;
    }

    private static void movementSpeed(DataInputStream in, long nanos, ConnectionEvents sink) throws IOException {
        double base = in.readDouble();
        int n = in.readUnsignedShort();
        long[] most = new long[n];
        long[] least = new long[n];
        double[] amounts = new double[n];
        int[] ops = new int[n];
        for (int i = 0; i < n; i++) {
            most[i] = in.readLong();
            least[i] = in.readLong();
            amounts[i] = in.readDouble();
            ops[i] = in.readUnsignedByte();
        }
        sink.serverMovementSpeed(nanos, base, most, least, amounts, ops);
    }
}
