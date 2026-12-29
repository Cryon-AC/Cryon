package com.rajozost.anticheat.spigot;

import io.netty.buffer.ByteBuf;

/** A {@code MOVE_PLAYER_POS_ROT} as a 1.21.2/1.21.3 client wrote it. */
final class OwnMove {

    private static final int ID = 0x1D;
    private static final int YAW = 1 + 3 * Double.BYTES;
    private static final int FLAGS = YAW + 2 * Float.BYTES;

    double x;
    double y;
    double z;
    float yaw;
    float pitch;
    boolean onGround;

    /** Whether {@code frame} is one, which this then says. Reads without moving the reader index. */
    boolean read(ByteBuf frame) {
        int at = frame.readerIndex();
        if (frame.writerIndex() - at != FLAGS + 1 || frame.getByte(at) != ID) {
            return false;
        }
        x = frame.getDouble(at + 1);
        y = frame.getDouble(at + 1 + Double.BYTES);
        z = frame.getDouble(at + 1 + 2 * Double.BYTES);
        yaw = frame.getFloat(at + YAW);
        pitch = frame.getFloat(at + YAW + Float.BYTES);
        onGround = (frame.getByte(at + FLAGS) & 1) != 0;
        return true;
    }
}
