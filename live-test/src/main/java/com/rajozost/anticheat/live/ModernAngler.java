package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.util.Random;

/**
 * Fishes in the water in front of it: casts, reels in when it thinks that a fish bites, and casts again. Each way of an
 * AutoFish to notice the bite, and a hand that hears it.
 */
public final class ModernAngler implements ModernClient.Script {

    /** Who fishes; also a player name in the live test. */
    public enum Way {
        /** Hears the splash. */
        HAND,
        /** Reels in on the splash's packet. */
        SOUND,
        /** On the hook's downward motion, as late as a hand. */
        MOTION,
        /** On the hook's own bite flag, as late as a hand. */
        FLAG
    }

    private static final int S_ADD_ENTITY = 0x01;
    private static final int S_LOGIN = 0x30;
    private static final int S_SET_ENTITY_DATA = 0x61;
    private static final int S_SET_ENTITY_MOTION = 0x63;
    private static final int S_SOUND = 0x73;
    private static final int C_USE_ITEM = 0x40;
    /** The hook's {@code EntityType}. */
    private static final int FISHING_BOBBER = 156;
    /** {@code EntityDataSerializers} ids of the hook's own fields, and their places. */
    private static final int INT = 1;
    private static final int BOOLEAN = 8;
    private static final int HOOKED = 8;
    private static final int BITING = 9;
    /** The splash of a bite ({@code FishingHook.catchingFish}); no other sound at a hook has this volume. */
    private static final float SPLASH_VOLUME = 0.25F;
    /** What an AutoFish that watches the hook waits for (blocks per tick, -350 of 1.8's steps). */
    private static final double DIP = -350.0D / 8000.0D;
    /** Ticks from a cast until the hook lies still. */
    private static final int SETTLES = 30;
    /** Into the water in front of it. */
    private static final float PITCH = 25.0F;
    /** Ticks after which a hand draws in a hook that nothing bit. */
    private static final int LONGEST = 900;

    private final Way way;
    private final Random random;
    private int self = -1;
    private int hook = -1;
    private boolean biting;
    /** Ticks until it uses the rod, or -1. */
    private int due = -1;
    private int sinceCast;
    private boolean cast;
    private int sequence;
    private volatile boolean started;
    private volatile int bites;
    private volatile int reeled;

    public ModernAngler(Way way, long seed) {
        this.way = way;
        random = new Random(seed);
    }

    public void start() {
        started = true;
    }

    public void stop() {
        started = false;
    }

    /** Bites it heard. */
    public int bites() {
        return bites;
    }

    /** Times it reeled in on what it took for a bite. */
    public int reeled() {
        return reeled;
    }

    @Override
    public void packet(int id, Buf in) {
        if (id == S_LOGIN) {
            self = in.readInt();
        } else if (id == S_ADD_ENTITY) {
            spawned(in);
        } else if (id == S_SOUND) {
            sound(in);
        } else if (id == S_SET_ENTITY_MOTION) {
            if (in.readVarInt() == hook) {
                double[] v = in.readMotion();
                if (way == Way.MOTION && sinceCast > SETTLES && v[0] == 0.0D && v[2] == 0.0D && v[1] < DIP) {
                    notices(4 + random.nextInt(4));
                }
            }
        } else if (id == S_SET_ENTITY_DATA && in.readVarInt() == hook) {
            data(in);
        }
    }

    private void spawned(Buf in) {
        int id = in.readVarInt();
        in.readUuid();
        // ViaVersion spawns the orbs of a catch with what they are worth where a hook has its owner.
        boolean hooks = in.readVarInt() == FISHING_BOBBER;
        in.skip(3 * 8);
        in.readMotion();
        in.skip(3);
        if (hooks && in.readVarInt() == self) {
            hook = id;
            biting = false;
        }
    }

    private void sound(Buf in) {
        if (in.readVarInt() == 0) {
            in.readString();
            if (in.readBoolean()) {
                in.readFloat();
            }
        }
        in.readVarInt();
        in.skip(3 * 4);
        if (hook != -1 && in.readFloat() == SPLASH_VOLUME) {
            bites++;
            if (way == Way.SOUND) {
                notices(0);
            } else if (way == Way.HAND) {
                notices(4 + random.nextInt(8));
            }
        }
    }

    private void data(Buf in) {
        for (int field = in.readUnsignedByte(); field == HOOKED || field == BITING; field = in.readUnsignedByte()) {
            int serializer = in.readVarInt();
            if (serializer != (field == HOOKED ? INT : BOOLEAN)) {
                throw new IllegalStateException("hook data field " + field + " with serializer " + serializer);
            }
            if (field == HOOKED) {
                in.readVarInt();
            } else {
                biting = in.readBoolean();
            }
        }
    }

    private void notices(int ticks) {
        if (cast && due < 0) {
            due = ticks;
        }
    }

    @Override
    public void tick(int tick, Connection out) throws IOException {
        if (!started && !cast) {
            return;
        }
        sinceCast++;
        if (cast && way == Way.FLAG && biting) {
            notices(4 + random.nextInt(4));
        }
        if (due > 0) {
            due--;
        } else if (due == 0) {
            due = -1;
            use(out);
            if (cast) {
                reeled++;
                hook = -1;
                biting = false;
            }
            cast = !cast;
            sinceCast = 0;
        } else if (cast && sinceCast > LONGEST) {
            due = 0;
            reeled--;
        } else if (!cast) {
            due = 15 + random.nextInt(20);
        }
    }

    private void use(Connection out) throws IOException {
        out.send(C_USE_ITEM, new Buf().writeVarInt(0).writeVarInt(++sequence).writeFloat(0.0F).writeFloat(PITCH));
        ModernBuilder.swing(out);
    }

    @Override
    public float yaw(int tick, float now) {
        return 0.0F;
    }

    @Override
    public float pitch(int tick, float now) {
        return PITCH;
    }
}
