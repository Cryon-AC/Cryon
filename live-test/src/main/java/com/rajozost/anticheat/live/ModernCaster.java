package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;

/** Casts its rod and reels in again, over and over ({@code LiveRods} has the hook hold somebody meanwhile). */
public final class ModernCaster implements ModernClient.Script {

    private static final int C_USE_ITEM = 0x40;
    /** Long enough for the hook to be seen, and for a player it pulled to be on its feet again. */
    private static final int EVERY = 10;
    private static final float DOWN = 60.0F;

    private volatile boolean on;
    private volatile double[] stands = new double[3];
    private int sequence;

    public void on(boolean on) {
        this.on = on;
    }

    @Override
    public void packet(int id, Buf in) {
    }

    @Override
    public void placed(double x, double y, double z) {
        stands = new double[] {x, y, z};
    }

    @Override
    public void tick(int tick, Connection out) throws IOException {
        if (on && tick % EVERY == 0) {
            Buf use = new Buf().writeVarInt(0).writeVarInt(++sequence).writeFloat(0.0F).writeFloat(DOWN);
            if (Connection.BOTS < Protocols.V1_21) {
                double[] at = stands; // for OldItems
                use.writeDouble(at[0]).writeDouble(at[1]).writeDouble(at[2]).writeBoolean(true);
            }
            out.send(C_USE_ITEM, use);
            ModernBuilder.swing(out);
        }
    }

    @Override
    public float yaw(int tick, float now) {
        return 0.0F;
    }

    @Override
    public float pitch(int tick, float now) {
        return DOWN;
    }
}
