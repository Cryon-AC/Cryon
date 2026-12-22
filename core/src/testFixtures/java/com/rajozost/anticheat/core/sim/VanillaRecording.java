package com.rajozost.anticheat.core.sim;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;

/**
 * What a real client did in a {@link VanillaClientRun}: per tick its packets, position and on-ground, nothing of its
 * code. Played back it answers the same run (same seed and features) tick by tick. {@link #record} writes one while the
 * client plays.
 */
public final class VanillaRecording implements VanillaClient {

    private static final int END = 0;
    private static final int FLYING = 1;
    private static final int ACTION = 2;
    private static final int INPUT = 3;
    private static final int TICK_END = 4;

    private final DataInputStream in;
    public final String features;
    public final int seed;
    public final int ticks;
    private final int protocol;
    private long bx;
    private long by;
    private long bz;
    private boolean ground;

    /** The next recording in {@code in}, or null at its end. */
    public static VanillaRecording next(DataInputStream in) throws IOException {
        int protocol;
        try {
            protocol = in.readInt();
        } catch (EOFException e) {
            return null;
        }
        return new VanillaRecording(in, protocol, in.readUTF(), in.readInt(), in.readInt());
    }

    private VanillaRecording(DataInputStream in, int protocol, String features, int seed, int ticks) {
        this.in = in;
        this.protocol = protocol;
        this.features = features;
        this.seed = seed;
        this.ticks = ticks;
    }

    /** {@code client}, everything it does also written to {@code out} for a run of {@code ticks} ticks. */
    public static VanillaClient record(VanillaClient client, DataOutputStream out, String features, int seed, int ticks)
            throws IOException {
        out.writeInt(client.protocol());
        out.writeUTF(features);
        out.writeInt(seed);
        out.writeInt(ticks);
        return new Recorder(client, out);
    }

    @Override
    public void tick(int keys, float yaw, float pitch, Output out) {
        try {
            for (int event = in.readByte(); event != END; event = in.readByte()) {
                if (event == ACTION) {
                    out.action(in.readByte());
                } else if (event == INPUT) {
                    out.input(in.readByte());
                } else if (event == TICK_END) {
                    out.tickEnd();
                } else {
                    int flags = in.readByte();
                    boolean pos = (flags & 1) != 0;
                    boolean look = (flags & 2) != 0;
                    if (pos) {
                        position();
                    }
                    out.flying(pos, x(), y(), z(), look, look ? in.readFloat() : 0.0F, look ? in.readFloat() : 0.0F,
                            (flags & 4) != 0);
                }
            }
            position();
            ground = in.readBoolean();
        } catch (IOException e) {
            throw new IllegalStateException("recording " + protocol + " " + features + " " + seed, e);
        }
    }

    private void position() throws IOException {
        bx ^= in.readLong();
        by ^= in.readLong();
        bz ^= in.readLong();
    }

    @Override
    public int protocol() {
        return protocol;
    }

    @Override
    public void block(int x, int y, int z, int state) {
    }

    @Override
    public void spawn(double x, double y, double z, float yaw, float pitch) {
        bx = Double.doubleToRawLongBits(x);
        by = Double.doubleToRawLongBits(y);
        bz = Double.doubleToRawLongBits(z);
        ground = false;
    }

    @Override
    public void depthStrider(int level) {
    }

    @Override
    public void velocity(double x, double y, double z) {
    }

    @Override
    public void teleport(double x, double y, double z, float yaw, float pitch) {
        bx = Double.doubleToRawLongBits(x);
        by = Double.doubleToRawLongBits(y);
        bz = Double.doubleToRawLongBits(z);
    }

    @Override
    public void blockBack(int x, int y, int z, int state, double px, double py, double pz) {
        try {
            position();
        } catch (IOException e) {
            throw new IllegalStateException("recording " + protocol + " " + features + " " + seed, e);
        }
    }

    @Override
    public void useItem(boolean use) {
    }

    @Override
    public double x() {
        return Double.longBitsToDouble(bx);
    }

    @Override
    public double y() {
        return Double.longBitsToDouble(by);
    }

    @Override
    public double z() {
        return Double.longBitsToDouble(bz);
    }

    @Override
    public boolean onGround() {
        return ground;
    }

    private static final class Recorder implements VanillaClient, Output {
        private final VanillaClient client;
        private final DataOutputStream data;
        private Output out;
        private long bx;
        private long by;
        private long bz;

        Recorder(VanillaClient client, DataOutputStream data) {
            this.client = client;
            this.data = data;
        }

        @Override
        public void tick(int keys, float yaw, float pitch, Output out) {
            this.out = out;
            client.tick(keys, yaw, pitch, this);
            write(END);
            position(client.x(), client.y(), client.z());
            write(client.onGround() ? 1 : 0);
        }

        @Override
        public void flying(boolean pos, double x, double y, double z, boolean look, float yaw, float pitch,
                boolean ground) {
            write(FLYING);
            write((pos ? 1 : 0) | (look ? 2 : 0) | (ground ? 4 : 0));
            if (pos) {
                position(x, y, z);
            }
            if (look) {
                try {
                    data.writeFloat(yaw);
                    data.writeFloat(pitch);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }
            out.flying(pos, x, y, z, look, yaw, pitch, ground);
        }

        @Override
        public void action(int action) {
            write(ACTION);
            write(action);
            out.action(action);
        }

        @Override
        public void input(int keys) {
            write(INPUT);
            write(keys);
            out.input(keys);
        }

        @Override
        public void tickEnd() {
            write(TICK_END);
            out.tickEnd();
        }

        private void write(int b) {
            try {
                data.writeByte(b);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        private void position(double x, double y, double z) {
            try {
                long nx = Double.doubleToRawLongBits(x);
                long ny = Double.doubleToRawLongBits(y);
                long nz = Double.doubleToRawLongBits(z);
                data.writeLong(nx ^ bx);
                data.writeLong(ny ^ by);
                data.writeLong(nz ^ bz);
                bx = nx;
                by = ny;
                bz = nz;
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public int protocol() {
            return client.protocol();
        }

        @Override
        public void block(int x, int y, int z, int state) {
            client.block(x, y, z, state);
        }

        @Override
        public void spawn(double x, double y, double z, float yaw, float pitch) {
            bx = Double.doubleToRawLongBits(x);
            by = Double.doubleToRawLongBits(y);
            bz = Double.doubleToRawLongBits(z);
            client.spawn(x, y, z, yaw, pitch);
        }

        @Override
        public void depthStrider(int level) {
            client.depthStrider(level);
        }

        @Override
        public void velocity(double x, double y, double z) {
            client.velocity(x, y, z);
        }

        @Override
        public void teleport(double x, double y, double z, float yaw, float pitch) {
            bx = Double.doubleToRawLongBits(x);
            by = Double.doubleToRawLongBits(y);
            bz = Double.doubleToRawLongBits(z);
            client.teleport(x, y, z, yaw, pitch);
        }

        @Override
        public void blockBack(int x, int y, int z, int state, double px, double py, double pz) {
            client.blockBack(x, y, z, state, px, py, pz);
            position(client.x(), client.y(), client.z());
        }

        @Override
        public void useItem(boolean use) {
            client.useItem(use);
        }

        @Override
        public double x() {
            return client.x();
        }

        @Override
        public double y() {
            return client.y();
        }

        @Override
        public double z() {
            return client.z();
        }

        @Override
        public boolean onGround() {
            return client.onGround();
        }
    }
}
