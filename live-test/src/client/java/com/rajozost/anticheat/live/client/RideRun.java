package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.vehicle.VehicleChecks;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;

/**
 * VehicleA-C against the real client on a boat or mount: what it sends goes through a delay to the checks, which read the
 * scene's blocks, while the server now and then throws the vehicle, puts it back or teleports it.
 */
final class RideRun {

    /** What a cheat does to its vehicle right before its tick. */
    interface Cheat {
        void before(Ride ride, int tick) throws ReflectiveOperationException;
    }

    private static final int SELF = 1;
    private static final long TICK = 50_000_000L;
    /** Out of the scene, it fell: nothing more happens. */
    private static final double LOWEST = -40.0D;

    private record Sent(long at, Object what) {
    }

    private record Ping(short id) {
    }

    private record Push(double[] motion) {
    }

    private record Stick() {
    }

    private record Back(double[] to) {
    }

    private record Teleport(double[] to, double[] motion) {
    }

    private final RealClient client;
    private final Scene scene;
    private final Ride.Mount mount;
    private final Cheat cheat;
    /** The client does not go where the server puts it. */
    boolean ignoresServer;

    long moves;
    long judged;
    long judgedAir;
    long jumps;
    final Map<String, Integer> flags = new TreeMap<>();
    final List<String> examples = new ArrayList<>();

    private final Deque<Sent> down = new ArrayDeque<>();
    private final Deque<Sent> up = new ArrayDeque<>();
    private PlayerContext player;
    private Wire wire;
    private Ride ride;
    private String now = "";
    /** The last things its server did to the vehicle that its client had, for a failure's message. */
    private String done = "";
    private short action;
    private int tick;
    /** Ticks a pig or strider may still be faster, as the bridge counts them. */
    private int boost;
    private long at;
    /** Where the server has the vehicle. */
    private double[] server;

    RideRun(RealClient client, Scene scene, Ride.Mount mount, Cheat cheat) {
        this.client = client;
        this.scene = scene;
        this.mount = mount;
        this.cheat = cheat;
    }

    /** The scenes of blocks and water: what a player wears and does there does not matter to its vehicle. */
    static boolean rides(Scene scene) {
        return scene.placed == null && !scene.glider && scene.riptide == 0 && scene.attributes.isEmpty()
                && scene.effects.isEmpty() && scene.enchanted == null && scene.worn == 0 && scene.thrown == 0.0D
                && scene.blown == 0.0D;
    }

    void run(int seed, int length) throws ReflectiveOperationException {
        Random r = new Random(scene.name.hashCode() * 31L + seed);
        client.enter(scene, r);
        Scene.Keys keys = scene.new Keys(r);
        Random random = new Random(r.nextLong());
        long delay = seed % 5 * TICK / 2;
        CheckConfig config = CheckConfig.defaults();
        VehicleChecks checks = new VehicleChecks(() -> config, this::flagged);
        player = new PlayerContext(new UUID(client.protocol, seed), "client");
        HorseJumpChecks keyed = new HorseJumpChecks(() -> config, this::flagged);
        player.addListeners(checks);
        player.addListeners(keyed);
        player.addListeners(new Place());
        wire = new Wire(player, client.protocol);
        down.clear();
        up.clear();
        done = "; ;";
        boost = 0;
        ride = new Ride(client, mount, r);
        server = ride.at();
        join();
        JudgedWorld world = new JudgedWorld(client.blocks, scene, null);
        client.packets = packet -> up.add(new Sent(at, packet));
        for (int t = 0; t < length && ride.at()[1] > LOWEST; t++) {
            long begin = (t + 2) * TICK;
            serve(random, begin, begin + delay);
            at = begin + 2 * delay;
            tick = t;
            receive(begin + delay);
            Scene.Input in = keys.next(client.number("getX"), client.number("getZ"));
            in.sneak = false;
            now = mount + " seed " + seed + " tick " + t + ": " + in;
            client.press(in);
            cheat.before(ride, t);
            ride.tick();
            up.add(new Sent(at, "end"));
            if (boost > 0 && --boost == 0) {
                up.add(new Sent(at, "slow"));
            }
            deliver(begin + TICK - 1L);
            checks.drain(world);
        }
        deliver(Long.MAX_VALUE);
        checks.drain(world);
        judged += checks.judged();
        judgedAir += checks.judgedAir();
        jumps += keyed.judged();
    }

    private void join() throws ReflectiveOperationException {
        player.serverVersion(0L, Math.max(client.protocol, Protocols.V1_20_5));
        player.clientVersion(0L, client.protocol);
        player.clientTickEnd(0L);
        player.serverJoinGame(0L, SELF);
        player.serverGameMode(0L, 0);
        ride.tell(player, 1L);
        player.serverAttachEntity(1L, SELF, Ride.ID);
        action = 0;
        for (int i = 0; i < 3; i++) {
            player.serverTransaction(2L + i, 0, --action, false);
        }
        for (int i = 1; i <= 3; i++) {
            player.clientTransaction(5L + i, 0, (short) -i, true);
        }
    }

    private void serve(Random r, long begin, long arrives) throws ReflectiveOperationException {
        if (r.nextInt(60) == 0) {
            double[] motion = {r.nextGaussian() * 0.4D, r.nextDouble() * 0.5D, r.nextGaussian() * 0.4D};
            player.serverVehicleMotion(begin, Ride.ID, motion[0], motion[1], motion[2]);
            down.add(new Sent(arrives, new Push(motion)));
        }
        if (r.nextInt(ignoresServer ? 20 : 80) == 0) {
            player.serverVehicleMove(begin, server[0], server[1], server[2], 0.0F, 0.0F);
            down.add(new Sent(arrives, new Back(server)));
        }
        if (client.protocol >= Protocols.V1_21_2 && r.nextInt(150) == 0) {
            double far = r.nextInt(4) == 0 ? 100.0D : 3.0D;
            double[] to = {server[0] + r.nextGaussian() * far, server[1] + r.nextInt(8), server[2] + r.nextGaussian() * far};
            player.serverVehicleTeleport(begin, Ride.ID);
            down.add(new Sent(arrives, new Teleport(to, new double[] {r.nextGaussian() * 0.2D, 0.0D,
                r.nextGaussian() * 0.2D})));
        }
        if (ride.hasStick() && !ride.boosted && r.nextInt(100) == 0) {
            ride.boosted = true;
            ride.tell(player, begin);
            down.add(new Sent(arrives, new Stick()));
        }
        player.serverTransaction(begin, 0, --action, false);
        down.add(new Sent(arrives, new Ping(action)));
    }

    private void receive(long until) throws ReflectiveOperationException {
        while (!down.isEmpty() && down.peek().at <= until) {
            Object what = down.remove().what;
            if (!(what instanceof Ping)) {
                done = done.substring(done.indexOf(';') + 1) + " " + what.getClass().getSimpleName() + " at " + tick + ";";
            }
            if (what instanceof Ping) {
                up.add(new Sent(at, what));
            } else if (what instanceof Push push) {
                ride.push(push.motion);
            } else if (what instanceof Stick) {
                boost = ride.boost() + 2;
            } else if (what instanceof Teleport teleport) {
                ride.teleport(teleport.to, teleport.motion, 0.0F, 0.0F);
            } else if (what instanceof Back back && !ignoresServer) {
                ride.back(back.to, 0.0F, 0.0F);
            }
        }
    }

    private void deliver(long until) throws ReflectiveOperationException {
        while (!up.isEmpty() && up.peek().at <= until) {
            Sent next = up.remove();
            if (next.what instanceof Ping ping) {
                player.clientTransaction(next.at, 0, ping.id, true);
            } else if (next.what.equals("end")) {
                wire.tickEnd(next.at);
            } else if (next.what.equals("slow")) {
                ride.boosted = false;
                ride.tell(player, next.at);
            } else {
                wire.write(next.at, next.what);
            }
        }
    }

    private void flagged(Violation v) {
        flags.merge(v.check.name(), 1, Integer::sum);
        if (examples.size() < 5) {
            examples.add(scene.name + " " + now + " " + v.check + " " + v.detail + ", had" + done + " at " + server[0] + " " + server[1] + " "
                    + server[2] + " blocks " + client.blocks.around(server[0], server[1], server[2]));
        }
    }

    /** Where the client says it is: what the server puts it back to. */
    private final class Place implements PlayerContext.VehicleListener {
        @Override
        public void onVehicleMove(PlayerContext player, long nanos, double x, double y, double z, float yaw, float pitch) {
            moves++;
            server = new double[] {x, y, z};
        }

        @Override
        public void onSteerVehicle(PlayerContext player, long nanos, float strafe, float forward, boolean jump,
                                   boolean unmount) {
            // Its keys are not told here.
        }

        @Override
        public void onRidingJump(PlayerContext player, long nanos, int boost) {
            // The checks' own.
        }
    }
}
