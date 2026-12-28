package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.ClientSpeed;

import java.util.function.Consumer;

/**
 * What the {@link JudgeRun}'s server tells the client of the client's own player, as
 * {@code ServerEntity.sendDirtyEntityData} does each time it changes there: the flags of its sneak, sprint and swim, its
 * pose, and the movement speed that comes with a sprint. The server's player follows the client's packets, so all of it
 * is a round trip old when it comes back, and it takes the place of what the client has.
 */
final class Echoes {

    /** At the end of a client's tick: whether it swam, and its pose. */
    record Kept(boolean swims, Object pose) {
    }

    /** {@code ClientboundSetEntityDataPacket}: -1 or null for what it does not name. */
    private record Data(int flags, Object pose) {
    }

    /** {@code ClientboundUpdateAttributesPacket} with or without the sprint's modifier. */
    private record Speed(boolean sprints) {
    }

    private static final int SNEAKS = 2;
    private static final int SPRINTS = 8;
    private static final int SWIMS = 16;
    private static final double SPRINT_AMOUNT = 0.3F;
    private static final int MULTIPLY_TOTAL = 2;

    private final RealClient client;
    private final PlayerContext player;
    private final int self;
    private final double speed;
    private long changes;
    private boolean sprints;
    private boolean fast;
    private Kept kept;
    private int flags;
    private Object pose;

    /** Before the player's first tick. */
    Echoes(RealClient client, PlayerContext player, int self) throws ReflectiveOperationException {
        this.client = client;
        this.player = player;
        this.self = self;
        speed = client.attribute("MOVEMENT_SPEED");
        kept = new Kept(false, client.call("getPose"));
        pose = kept.pose;
        changes = player.self().sprintChanges();
    }

    /** The client's side: for the server, with its packets of the tick. */
    Kept keep() throws ReflectiveOperationException {
        return new Kept(client.is("isSwimming"), client.call("getPose"));
    }

    void arrives(Kept state) {
        kept = state;
    }

    /** The server's player hit somebody: that ends its sprint. */
    void hit() {
        sprints = false;
    }

    /** The end of the server's tick. */
    void serve(long begin, Consumer<Object> down) {
        if (player.self().sprintChanges() != changes) {
            changes = player.self().sprintChanges();
            sprints = player.self().sprinting();
        }
        int now = (player.self().sneaking() ? SNEAKS : 0) | (sprints ? SPRINTS : 0)
                | (sprints && kept.swims ? SWIMS : 0);
        if (now != flags || kept.pose != pose) {
            if (now != flags) {
                player.serverSelfFlags(begin, now);
            }
            if (kept.pose != pose) {
                player.serverEntityPose(begin, self, switch (kept.pose.toString()) {
                    case "STANDING" -> ConnectionEvents.POSE_STANDING;
                    case "CROUCHING" -> ConnectionEvents.POSE_CROUCHING;
                    case "SWIMMING" -> ConnectionEvents.POSE_SWIMMING;
                    default -> throw new IllegalStateException(kept.pose.toString());
                });
            }
            down.accept(new Data(now == flags ? -1 : now, kept.pose == pose ? null : kept.pose));
            flags = now;
            pose = kept.pose;
        }
        if (sprints != fast) {
            fast = sprints;
            int n = fast ? 1 : 0;
            long[] most = new long[n];
            long[] least = new long[n];
            double[] amounts = new double[n];
            int[] operations = new int[n];
            if (fast) {
                most[0] = ClientSpeed.SPRINT.getMostSignificantBits();
                least[0] = ClientSpeed.SPRINT.getLeastSignificantBits();
                amounts[0] = SPRINT_AMOUNT;
                operations[0] = MULTIPLY_TOTAL;
            }
            player.serverMovementSpeed(begin, speed, most, least, amounts, operations);
            down.accept(new Speed(fast));
        }
    }

    /** The client handles it; false if it is none of these. */
    boolean handled(Object what) throws ReflectiveOperationException {
        if (what instanceof Data data) {
            client.told(data.flags, data.pose);
        } else if (what instanceof Speed given) {
            client.sprintSpeed(given.sprints);
        } else {
            return false;
        }
        return true;
    }
}
