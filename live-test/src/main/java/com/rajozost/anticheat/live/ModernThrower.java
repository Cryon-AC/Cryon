package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.sim.ThrowSimulation;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Stands and throws healing potions at the ground, or shoots with a bow, as a hand or as a module does. The looks of
 * {@link Way#HAND} and {@link Way#MODULE} are {@link ThrowSimulation}'s; the test fills the hand.
 */
public final class ModernThrower implements ModernClient.Script {

    /** Who throws; also a player name in the live test. */
    public enum Way {
        /** Turns the mouse down and back. */
        HAND,
        /** Throws at the damage two to nine ticks after it, looking at the ground. */
        HEALS,
        /** Draws a bow and follows somebody with it. */
        BOW,
        /** The camera stays; only the throw's own rotation looks down. */
        SILENT,
        /** The packets look down for two ticks around the throw. */
        MODULE,
        /** Throws in the tick after the damage. */
        REFLEX,
        /** The packet before the shot looks at somebody, the camera does not. */
        BOWAIM;

        public boolean shoots() {
            return this == BOW || this == BOWAIM;
        }

        /** It throws at the damage. */
        public boolean waits() {
            return this == HEALS || this == REFLEX;
        }

        public boolean legit() {
            return ordinal() < SILENT.ordinal();
        }
    }

    private static final int S_SET_HEALTH = 0x66;
    private static final int C_PLAYER_ACTION = 0x28;
    private static final int C_USE_ITEM = 0x40;
    private static final int RELEASE_USE_ITEM = 5;
    /** Ticks from one silent throw or shot to the next, and of them those the bow is drawn. */
    private static final int EVERY = 40;
    private static final int DRAWN = 22;

    /** The looks after each tick and the pitch of its throw, NaN for none. */
    private final List<float[]> looks = new ArrayList<>();
    private final Way way;
    private final Random random;
    private float yaw;
    private float pitch;
    private float speed;
    private float health = Float.NaN;
    /** Ticks until it throws at the damage, or -1. */
    private int due = -1;
    private int sequence;
    private volatile boolean started;
    private int ticks;
    private volatile int used;

    public ModernThrower(Way way, long seed, int throwsDone) {
        this.way = way;
        random = new Random(seed);
        pitch = way.waits() ? 80.0F : 5.0F;
        if (way == Way.HAND || way == Way.MODULE) {
            ThrowSimulation.Config cfg = new ThrowSimulation.Config();
            cfg.seed = seed;
            cfg.throwsDone = throwsDone;
            cfg.moduleTicks = way == Way.MODULE ? 2 : 0;
            cfg.named = true;
            float[] thrown = {Float.NaN};
            new ThrowSimulation(cfg, events(thrown)).run();
        }
    }

    /** What the simulation tells of itself: a use comes before the look of its tick. */
    private ConnectionEvents events(float[] thrown) {
        return (ConnectionEvents) Proxy.newProxyInstance(ModernThrower.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, a) -> {
                    if (method.getName().equals("clientUseRotation")) {
                        thrown[0] = (float) a[5]; // the pitch
                    } else if (method.getName().equals("clientFlying")) {
                        looks.add(new float[] {(float) a[6], (float) a[7], thrown[0]});
                        thrown[0] = Float.NaN;
                    }
                    return null;
                });
    }

    public void start() {
        started = true;
    }

    public boolean done() {
        return !looks.isEmpty() && ticks >= looks.size();
    }

    /** Throws and shots. */
    public int used() {
        return used;
    }

    @Override
    public void packet(int id, Buf in) {
        if (id == S_SET_HEALTH) {
            float now = in.readFloat();
            if (now < health && started && way.waits() && due < 0) {
                due = way == Way.REFLEX ? 0 : 2 + random.nextInt(8);
            }
            health = now;
        }
    }

    @Override
    public void tick(int tick, Connection out) throws IOException {
        if (!started) {
            return;
        }
        if (looks.isEmpty()) {
            if (way.shoots()) {
                shoot(out);
            } else if (way == Way.SILENT) {
                follow();
                if (ticks % EVERY == 0) {
                    use(out, 88.0F);
                }
            } else if (due >= 0 && due-- == 0) {
                use(out, pitch);
            }
        } else if (ticks < looks.size()) {
            float[] look = looks.get(ticks);
            yaw = look[0];
            if (!Float.isNaN(look[2])) {
                use(out, look[2]);
            }
            pitch = look[1];
        }
        ticks++;
    }

    /** The bow goes off before the tick's look: the arrow has the one of the tick before. */
    private void shoot(Connection out) throws IOException {
        int step = ticks % EVERY;
        if (step == DRAWN) {
            out.send(C_PLAYER_ACTION, new Buf().writeVarInt(RELEASE_USE_ITEM).writePosition14(0, 0, 0).writeByte(0)
                    .writeVarInt(0));
            used++;
        }
        if (way == Way.BOWAIM && (step == DRAWN - 1 || step == DRAWN)) {
            // Away from the others, who stand to its right.
            yaw += step == DRAWN ? 60.0F : -60.0F;
            return;
        }
        follow();
        if (step == 0) {
            use(out, pitch);
            used--;
        }
    }

    /** The mouse after somebody who walks by. */
    private void follow() {
        speed = 0.8F * speed + (float) random.nextGaussian();
        yaw += speed - 0.02F * yaw;
    }

    private void use(Connection out, float itsPitch) throws IOException {
        out.send(C_USE_ITEM, new Buf().writeVarInt(0).writeVarInt(++sequence).writeFloat(yaw).writeFloat(itsPitch));
        used++;
    }

    @Override
    public float yaw(int tick, float now) {
        return yaw;
    }

    @Override
    public float pitch(int tick, float now) {
        return pitch;
    }
}
