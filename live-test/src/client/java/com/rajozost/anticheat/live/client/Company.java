package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Others around the real client: a player, a mob, a boat and a happy ghast that walk after it. The server tells of their
 * places; the client shows each on its way there, and there they push its player ({@code LivingEntity.pushEntities},
 * {@code AbstractBoat.tick}) or stand in its way ({@code Entity.canBeCollidedWith}).
 */
final class Company {

    /** {@code VecDeltaCodec}. */
    private static final double HAIR = 1.0E-7D;
    private static final double STEPS = 4096.0D;
    private static final double SPEED = 0.35D;
    private static final double REACH = 2.5D;
    private static final int LONG_REST = 120;
    /** {@code Pose.CROUCHING}: how much of a player's height is left. */
    private static final double CROUCHED = 1.5D / 1.8D;

    private enum Kind {
        PLAYER(0.6D, 1.8D, false, 0.0D), MOB(1.4D, 2.7D, false, 0.0D), BOAT(1.375D, 0.5625D, true, 0.2D),
        GHAST(4.0D, 4.0D, true, 0.0D);

        final double half;
        final double height;
        final boolean solid;
        final double reach;

        Kind(double width, double height, boolean solid, double reach) {
            this.half = width / 2.0D;
            this.height = height;
            this.solid = solid;
            this.reach = reach;
        }
    }

    private static final class Other {
        final Kind kind;
        final int id;
        final Object body;
        /** A player: whom the client's own can hit. */
        final Object rival;
        /** Where the server has it. */
        final double[] at = new double[3];
        /** Where the client shows it, what it is on its way to, and in how many ticks. */
        final double[] shown = new double[3];
        final double[] to = new double[3];
        int left;
        /** A player's size as the server has it, and as the client shows it. */
        double[] size = {1.0D, 1.0D};
        double[] seen = size;
        boolean here;
        /** Ticks a boat or ghast stays where it was put. */
        int rests;
        /** Places on their way to the client. */
        int coming;

        Other(Kind kind, RealClient client) throws ReflectiveOperationException {
            this(kind, client, 100 + kind.ordinal());
        }

        Other(Kind kind, RealClient client, int id) throws ReflectiveOperationException {
            this.kind = kind;
            this.id = id;
            this.body = client.stranger();
            this.rival = kind == Kind.PLAYER ? client.rival() : null;
        }

        double[] box() {
            double half = kind.half * seen[0];
            return new double[] {shown[0] - half, shown[1], shown[2] - half, shown[0] + half,
                shown[1] + kind.height * seen[1], shown[2] + half};
        }
    }

    /** One place on its way to the client, and its size there; {@code first}: its spawn. */
    record Place(int id, double x, double y, double z, double[] size, boolean first) {
    }

    private final RealClient client;
    private final List<Other> others = new ArrayList<>();
    private final boolean ticksFirst;
    private final int lerp;
    /**
     * A 26.3+ client queues what such a server tells it ({@code SteppedInterpolationHandler}), not played here:
     * each place is only told once it shows the last one.
     */
    private final boolean oneByOne;
    /** A cheat: how much farther the client goes in a tick in which another player pushes it. */
    double farther;

    Company(RealClient client, Random r) throws ReflectiveOperationException {
        this.client = client;
        oneByOne = Protocols.statesSteps(client.protocol);
        ticksFirst = r.nextBoolean();
        lerp = r.nextBoolean() ? 3 : 10;
        Kind kind = Kind.values()[r.nextInt(Kind.values().length)];
        others.add(new Other(kind, client));
        others.add(new Other(Kind.values()[(kind.ordinal() + 1) % Kind.values().length], client));
        if (r.nextInt(3) > 0) {
            // Those that only push: a mob or two players, or fewer.
            others.removeIf(o -> o.kind != Kind.PLAYER && o.kind != Kind.MOB);
            while (others.isEmpty() || others.size() < 2 && r.nextInt(3) == 0) {
                others.add(new Other(Kind.PLAYER, client, 100 + Kind.values().length + others.size()));
            }
        }
        client.solids = this::solids;
    }

    /** The server's tick: they walk after the player, now and then are put somewhere else near it, and rest. */
    List<Place> serve(PlayerContext player, long now, Random r) throws ReflectiveOperationException {
        List<Place> sent = new ArrayList<>();
        double[] target = {client.number("getX"), client.number("getY"), client.number("getZ")};
        for (Other o : others) {
            if (oneByOne && (o.coming > 0 || o.left > 0)) {
                continue;
            }
            if (r.nextInt(80) == 0 || !o.here) {
                o.at[0] = target[0] + r.nextInt(7) - 3;
                o.at[1] = target[1] - (o.kind.solid && r.nextBoolean() ? o.kind.height : 0.0D);
                o.at[2] = target[2] + r.nextInt(7) - 3;
                spawn(player, now, o);
                sent.add(new Place(o.id, o.at[0], o.at[1], o.at[2], o.size, !o.here));
                o.here = true;
                o.coming++;
                o.rests = o.kind.solid ? r.nextInt(LONG_REST) : 0;
            } else if (o.rests > 0) {
                o.rests--;
            } else if (r.nextInt(100) >= 60) {
                int[] d = new int[3];
                for (int i = 0; i < 3; i++) {
                    double way = Math.max(-SPEED, Math.min(SPEED, (target[i] - o.at[i]) * r.nextDouble()));
                    d[i] = i == 1 && o.kind.solid ? 0 : (int) Math.round(way * STEPS);
                    o.at[i] = d[i] == 0 ? o.at[i] : (Math.round(o.at[i] * STEPS) + d[i]) / STEPS;
                }
                player.serverEntityDelta(now, o.id, d[0], d[1], d[2], true);
                resize(player, now, o, r);
                sent.add(new Place(o.id, o.at[0], o.at[1], o.at[2], o.size, false));
                o.coming++;
            }
        }
        return sent;
    }

    /** Now and then a player crouches, gets up, grows or shrinks. */
    private void resize(PlayerContext player, long now, Other o, Random r) {
        if (o.kind != Kind.PLAYER || r.nextInt(12) > 0) {
            return;
        }
        boolean crouches = r.nextBoolean();
        double scale = client.protocol < Protocols.V1_20_5 || r.nextInt(3) > 0 ? 1.0D : 0.5D + r.nextDouble();
        player.serverEntityPose(now, o.id, crouches ? ConnectionEvents.POSE_CROUCHING : ConnectionEvents.POSE_STANDING);
        if (client.protocol >= Protocols.V1_20_5) {
            player.serverEntityAttribute(now, o.id, ConnectionEvents.ATTRIBUTE_SCALE, scale);
        }
        o.size = new double[] {scale, crouches ? scale * CROUCHED : scale};
    }

    private static void spawn(PlayerContext player, long now, Other o) {
        if (o.here) {
            player.serverEntityPosition(now, o.id, o.at[0], o.at[1], o.at[2], true, true);
        } else if (o.kind == Kind.PLAYER) {
            player.serverEntitySpawn(now, o.id, -1, o.at[0], o.at[1], o.at[2]);
        } else {
            player.serverEntitySpawn(now, o.id, ConnectionEvents.SPAWN_OTHER, o.at[0], o.at[1], o.at[2]);
            player.serverEntityBody(now, o.id, o.at[0], o.at[1], o.at[2], o.kind.half + o.kind.reach + 0.01D, o.kind.height);
            if (o.kind == Kind.MOB) {
                player.serverEntityPushes(now, o.id);
            } else if (o.kind == Kind.BOAT) {
                player.serverEntityBoat(now, o.id, o.kind.half);
            }
        }
    }

    /** A place reached the client. */
    void told(Place place) {
        for (Other o : others) {
            if (o.id == place.id) {
                o.coming--;
                o.to[0] = place.x;
                o.to[1] = place.y;
                o.to[2] = place.z;
                o.seen = place.size;
                o.left = place.first ? 1 : o.kind == Kind.BOAT ? lerp : 3;
            }
        }
    }

    /** The client's player hits another that is near: its id, or -1 for none. */
    int hit() throws ReflectiveOperationException {
        double[] p = client.box();
        for (Other o : others) {
            double[] b = o.box();
            if (o.rival != null && o.here && p[3] + REACH > b[0] && p[0] - REACH < b[3] && p[5] + REACH > b[2]
                    && p[2] - REACH < b[5] && p[4] + 1.0D > b[1] && p[1] - 1.0D < b[4]) {
                client.attack(o.rival);
                return o.id;
            }
        }
        return -1;
    }

    /** They tick in the client's level, before its player or after it, and push it as they do. */
    void tick(boolean before) throws ReflectiveOperationException {
        if (before != ticksFirst) {
            return;
        }
        for (Other o : others) {
            // 26.3 shows a player faster the further it is behind: 1 tick of the 3, then 1.25.
            double part = client.protocol == Protocols.V26_3 && o.left == 2 && o.kind == Kind.PLAYER ? 0.625D
                    : 1.0D / Math.max(1, o.left);
            for (int i = 0; i < 3 && o.left > 0; i++) {
                o.shown[i] += (o.to[i] - o.shown[i]) * part;
            }
            o.left = Math.max(0, o.left - 1);
            if (!meets(o)) {
                continue;
            }
            client.pushedBy(o.body, o.shown);
            if (farther > 0.0D && o.kind == Kind.PLAYER) {
                double[] motion = client.vector("getDeltaMovement");
                client.push(motion[0] + Math.copySign(farther, motion[0]), motion[1], motion[2]);
            }
        }
    }

    private boolean meets(Other o) throws ReflectiveOperationException {
        double[] b = o.box();
        double[] p = client.box();
        double r = o.kind.reach;
        return o.here && p[3] > b[0] - r && p[0] < b[3] + r && p[5] > b[2] - r && p[2] < b[5] + r && p[4] > b[1]
                && p[1] < b[4] && (o.kind != Kind.BOAT || p[1] <= b[1]);
    }

    /** {@code EntityGetter.getEntityCollisions}: it asks {@link #HAIR} around the box. */
    private List<double[]> solids(double[] box) {
        List<double[]> met = new ArrayList<>();
        for (Other o : others) {
            double[] b = o.box();
            if (o.kind.solid && o.here && box[3] + HAIR > b[0] && box[0] - HAIR < b[3] && box[4] + HAIR > b[1]
                    && box[1] - HAIR < b[4] && box[5] + HAIR > b[2] && box[2] - HAIR < b[5]) {
                met.add(b);
            }
        }
        return met;
    }
}
