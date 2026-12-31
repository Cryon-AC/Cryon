package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Random;
import java.util.function.Consumer;

/**
 * The rockets a {@link JudgeRun}'s player lights while it glides, and the Riptide trident it draws and throws itself
 * with: its own part, and what the server makes of it.
 */
final class Flights {

    /** {@code ClientboundAddEntityPacket} of a rocket that carries the client, or the packet that takes it away. */
    private record Rocket(int id, boolean comes) {
    }

    /** The client let go of its trident: whether that threw it. */
    record Release(boolean thrown) {
    }

    private static final int FIRST_ID = 5000;
    private static final int MOST = 3;
    /** Ticks a trident is drawn at least, and the vanilla client needs. */
    private static final int DRAWN = 8;
    private static final double ROOF = 90.0D;

    private final RealClient client;
    private final PlayerContext player;
    private final Scene scene;
    /** Rain falls the whole time. */
    private final boolean rain;

    private final Deque<Integer> burning = new ArrayDeque<>();
    private final Object[] shown = new Object[1 << 12];
    private int rockets;
    private int drawn = -1;

    Flights(RealClient client, PlayerContext player, Scene scene, boolean rain) {
        this.client = client;
        this.player = player;
        this.scene = scene;
        this.rain = rain;
    }

    /** The server's tick. */
    void serve(Random r, long begin, boolean glides, Consumer<Object> down) {
        if (!scene.rockets || r.nextInt(12) != 0) {
            return;
        }
        if (glides && burning.size() < MOST) {
            int id = FIRST_ID + rockets++;
            burning.add(id);
            player.serverRocket(begin, id);
            down.accept(new Rocket(id, true));
        } else if (!burning.isEmpty()) {
            int id = burning.poll();
            player.serverDestroyEntities(begin, new int[] {id});
            down.accept(new Rocket(id, false));
        }
    }

    /** The client handles it; false if it is none of these. */
    boolean handled(Object what) throws ReflectiveOperationException {
        if (!(what instanceof Rocket rocket)) {
            return false;
        }
        if (rocket.comes) {
            shown[rocket.id - FIRST_ID] = client.gear.rocket();
        } else {
            client.gear.remove(shown[rocket.id - FIRST_ID]);
        }
        return true;
    }

    /** Whether rain falls on a player there: here and there a roof keeps it off, and none falls high up. */
    boolean rains(double x, double y, double z) {
        boolean roof = (Math.floorDiv((int) Math.floor(x), 4) + Math.floorDiv((int) Math.floor(z), 4) & 1) != 0;
        return rain && y < ROOF && !roof;
    }

    /** The client's hands, before its tick. */
    void hands(Random r, JudgeRun how, Consumer<Object> up) throws ReflectiveOperationException {
        if (scene.riptide == 0) {
            return;
        }
        if (drawn < 0) {
            if (r.nextInt(10) == 0) {
                client.gear.use("TRIDENT");
                up.accept("use");
                drawn = 0;
            }
        } else if (++drawn >= (how.throwsEarly ? DRAWN / 2 : DRAWN) && r.nextInt(5) == 0) {
            if (how.throwsEarly) {
                client.gear.drawn();
            }
            drawn = -1;
            up.accept(new Release(client.gear.release(scene.riptide, how.throwsFar,
                    rains(client.number("getX"), client.number("getY"), client.number("getZ")) || how.throwsDry)));
        }
    }

    void released(long now) {
        player.clientDigging(now, ConnectionEvents.DIG_RELEASE_USE_ITEM);
    }
}
