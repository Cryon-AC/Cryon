package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.version.Protocols;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** The real client on a boat or mount that cheats a little: VehicleA-C have to catch every one of these. */
enum RideCheats {

    HOVER("stays in the air", "stone", Lists.FALLING, (ride, t) -> falls(ride, 0.0D)),
    SINK("sinks slowly", "stone", Lists.FALLING, (ride, t) -> falls(ride, -0.03D)),
    RISE("flies up", "stone", EnumSet.allOf(Ride.Mount.class), (ride, t) -> up(ride, 0.1D)),
    SPIDER("climbs walls", "steps", Lists.FALLING, (ride, t) -> {
        if ((Boolean) Reach.get(ride.vehicle, "horizontalCollision")) {
            up(ride, 0.2D);
        }
    }),
    FAST_BOAT("goes a fiftieth faster", "stone", EnumSet.of(Ride.Mount.BOAT), (ride, t) -> {
        double[] motion = ride.motion();
        ride.push(new double[] {motion[0] * 1.02D, motion[1], motion[2] * 1.02D});
    }),
    FAST_MOUNT("goes a twentieth faster", "stone", EnumSet.complementOf(EnumSet.of(Ride.Mount.BOAT)),
            (ride, t) -> ride.speed(1.05D)),
    FAST_SWIMMER("swims a twentieth faster", "pool", EnumSet.of(Ride.Mount.NAUTILUS), (ride, t) -> ride.speed(1.05D)),
    JUMP("jumps a twentieth higher", "stone", Lists.JUMPING, (ride, t) -> ride.jump(1.05D)),
    FULL_JUMP("jumps as high at a tap as at a full press", "stone", EnumSet.of(Ride.Mount.HORSE), (ride, t) -> ride.charge()),
    DASHES("does not rest between two dashes", "stone", Lists.DASHING,
            (ride, t) -> Reach.field(ride.vehicle.getClass(), "dashCooldown").set(ride.vehicle, 0)),
    STAY("does not go back where the server puts it", "stone", EnumSet.allOf(Ride.Mount.class), (ride, t) -> { });

    /** Kept in their own class: an enum's constants are made before its fields. */
    private static final class Lists {
        /** A happy ghast flies. */
        static final Set<Ride.Mount> FALLING = EnumSet.complementOf(EnumSet.of(Ride.Mount.HAPPY_GHAST));
        static final Set<Ride.Mount> JUMPING = EnumSet.of(Ride.Mount.HORSE, Ride.Mount.CAMEL, Ride.Mount.CAMEL_HUSK);
        static final Set<Ride.Mount> DASHING = EnumSet.of(Ride.Mount.CAMEL, Ride.Mount.CAMEL_HUSK, Ride.Mount.NAUTILUS);
    }

    private static final int TICKS = 600;
    private static final int RUNS = 8;

    final String text;
    private final String scene;
    private final Set<Ride.Mount> mounts;
    private final RideRun.Cheat before;

    RideCheats(String text, String scene, Set<Ride.Mount> mounts, RideRun.Cheat before) {
        this.text = text;
        this.scene = scene;
        this.mounts = mounts;
        this.before = before;
    }

    /** What it falls in the next tick, in the air. */
    private static void falls(Ride ride, double dy) throws ReflectiveOperationException {
        if (!(Boolean) ride.call("onGround") && ride.motion()[1] < dy) {
            up(ride, dy);
        }
    }

    private static void up(Ride ride, double dy) throws ReflectiveOperationException {
        double[] motion = ride.motion();
        // A boat takes its gravity before it moves.
        ride.push(new double[] {motion[0], ride.mount == Ride.Mount.BOAT ? dy + 0.04D : dy, motion[2]});
    }

    /** The mounts it is not caught on. */
    Set<Ride.Mount> missed(RealClient client, List<Scene> scenes) throws ReflectiveOperationException {
        Set<Ride.Mount> missed = EnumSet.noneOf(Ride.Mount.class);
        Scene where = scenes.stream().filter(s -> s.name.equals(scene)).findFirst().orElseThrow();
        for (Ride.Mount mount : mounts) {
            if (Ride.exists(client, mount) && !caught(new RideRun(client, where, mount, before))) {
                missed.add(mount);
            }
        }
        return missed;
    }

    private boolean caught(RideRun run) throws ReflectiveOperationException {
        run.ignoresServer = this == STAY;
        for (int seed = 0; seed < RUNS && run.flags.isEmpty(); seed++) {
            run.run(seed, TICKS);
        }
        return !run.flags.isEmpty();
    }
}
