package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wall, Reach and Hitbox on a modern server: the player of {@link ModernPhaseTest}, who turns to another player among
 * the changing blocks and hits when the 1.21.11 client's crosshair is on it ({@code GameRenderer.pick}), or also when
 * only a cheat's is.
 */
class ModernWallTest {

    /** What the player hits besides what a legitimate one does. */
    enum Cheat {
        NONE,
        /** Through blocks. */
        WALLS,
        /** Up to 0.3 farther. */
        REACH,
        /** Up to 0.3 beside it. */
        HITBOX
    }

    private static final int TARGET = 2;
    /** {@code Pose} ids of the mover's. */
    private static final int[] POSES = {ConnectionEvents.POSE_STANDING, ConnectionEvents.POSE_CROUCHING,
            ConnectionEvents.POSE_SWIMMING};

    @Test
    void whatTheCrosshairReachesNeverFails() {
        long hits = 0;
        for (int seed = 0; seed < 300; seed++) {
            Fight f = new Fight(seed, Cheat.NONE);
            f.run(1200);
            assertEquals(new ArrayList<>(), f.failed, "seed " + seed);
            for (CheckType check : new CheckType[] {CheckType.REACH_A, CheckType.REACH_B, CheckType.HITBOX_A,
                    CheckType.HITBOX_B}) {
                assertEquals(0L, f.combat.failures(check), check + ", seed " + seed);
            }
            hits += f.hits;
        }
        assertTrue(hits > 10_000, "hits " + hits);
    }

    @Test
    void hitsThroughBlocksFail() {
        fails(Cheat.WALLS, 0.5D);
    }

    @Test
    void hitsFromTooFarFail() {
        fails(Cheat.REACH, 0.8D);
    }

    @Test
    void hitsBesideTheBoxFail() {
        fails(Cheat.HITBOX, 0.6D);
    }

    private static void fails(Cheat cheat, double share) {
        int cheated = 0;
        long failures = 0;
        for (int seed = 0; seed < 300; seed++) {
            Fight f = new Fight(seed, cheat);
            f.run(400);
            cheated += f.cheated;
            failures += f.failures();
        }
        assertTrue(cheated > 1000 && failures > share * cheated, failures + " of " + cheated);
    }

    static class Fight extends ModernPhaseTest.Walk {
        final List<String> failed = new ArrayList<>();
        final WallChecks wall = new WallChecks(CheckConfig::defaults, v -> failed.add(now + " " + v.check + " "
                + v.detail));
        final CombatChecks combat = new CombatChecks(CheckConfig::defaults, v -> { });
        final ClientSight sight = new ClientSight(lane, ClientSight.shapes(TABLE));
        final Cheat cheat;
        final double[] target;
        /** Tick -> yaw, pitch, and whether it hit. */
        final Map<Long, float[]> looks = new HashMap<>();
        /** The ticks in which it began or ceased to hold shift. */
        final Map<Long, Boolean> sneaks = new HashMap<>();
        boolean sneaking;
        /** The pose the server's player has by the client's last packet, and the one the server told the client. */
        final Map<Long, Integer> poses = new HashMap<>();
        int serverPose;
        int toldPose;
        final BlockRay ray = new BlockRay();
        final Vec3 look = new Vec3();
        /** Legitimate hits, and the others. */
        int hits;
        int cheated;

        Fight(int seed, Cheat cheat) {
            super(seed, ModernPhaseTest.Cheat.NONE);
            this.cheat = cheat;
            double x = X + 1 + random.nextInt(W - 1);
            double y = Y + 1 + random.nextInt(3);
            double z = z(0) + 1 + random.nextInt(W - 1);
            target = new double[] {x - 0.3F, y, z - 0.3F, x + 0.3F, y + 1.8F, z + 0.3F};
            ctx.serverSpawnPlayer(0, TARGET, (int) (x * 32), (int) (y * 32), (int) (z * 32));
            ctx.clientTickEnd(0);
            ctx.addAttackListener(wall);
            ctx.addTickListener(wall);
            ctx.readsBlocks(blocks);
            ctx.addAttackListener(combat);
            ctx.addTickListener(combat);
            // One that sprints may also swim.
            ctx.clientEntityAction(0, seed % 3 == 0 ? ConnectionEvents.ACTION_START_SPRINTING
                    : ConnectionEvents.ACTION_STOP_SPRINTING);
        }

        /** After the frame's mouse, before the tick's clicks. */
        @Override
        void picks(long tick) {
            double ex = mover.x;
            double ey = mover.eyeY();
            double ez = mover.z;
            double border = cheat == Cheat.HITBOX ? 0.3D : 0.0D;
            double dx = target[0] - border + random.nextDouble() * (0.6D + 2.0D * border) - ex;
            double dy = target[1] - border + random.nextDouble() * (1.8D + 2.0D * border) - ey;
            double dz = target[2] - border + random.nextDouble() * (0.6D + 2.0D * border) - ez;
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
            LookVector.variant(Protocols.lookFormula(Protocols.V1_21_11), 0, yaw, pitch, look);
            double t = reaches(ex, ey, ez, 0.0D);
            boolean legit = t <= 3.0D;
            t = legit ? t : reaches(ex, ey, ez, border);
            boolean hit = false;
            if (arrived && t <= (cheat == Cheat.REACH ? 3.3D : 3.0D) && random.nextInt(3) == 0) {
                boolean behind = t > 0.0D && ray.cast(TABLE, this::sees, false, ex, ey, ez, look.x * t, look.y * t,
                        look.z * t);
                hit = !behind || cheat == Cheat.WALLS;
                legit &= !behind;
                hits += hit && legit ? 1 : 0;
                cheated += hit && !legit ? 1 : 0;
            }
            looks.put(tick, new float[] {yaw, pitch, hit ? 1 : 0});
        }

        private int sees(int x, int y, int z) {
            return outside(x, y, z) ? around(x, y, z) : hasChunk(x, z) ? shown[index(x, y, z)] : 0;
        }

        /** How far the look goes to the target's box grown by {@code border}: 0 from inside it. */
        private double reaches(double ex, double ey, double ez, double border) {
            double[] from = {ex, ey, ez};
            double[] d = {look.x, look.y, look.z};
            double enter = 0.0D;
            double leave = Double.MAX_VALUE;
            for (int a = 0; a < 3; a++) {
                double one = (target[a] - border - from[a]) / d[a];
                double other = (target[a + 3] + border - from[a]) / d[a];
                enter = Math.max(enter, Math.min(one, other));
                leave = Math.min(leave, Math.max(one, other));
            }
            return enter <= leave ? enter : Double.MAX_VALUE;
        }

        @Override
        void moves(long tick) {
            super.moves(tick);
            if (mover.sneak != sneaking) {
                sneaking = mover.sneak;
                sneaks.put(tick, sneaking);
            }
            poses.put(tick, mover.pose());
        }

        /** {@code ServerPlayer.updatePlayerPose}, with the client's room for it. */
        @Override
        void serverTick() {
            super.serverTick();
            if (serverPose != toldPose) {
                int pose = toldPose = serverPose;
                toClient(() -> ctx.serverEntityPose(nanos(), ModernPhaseTest.SELF, POSES[pose]), () -> mover.told(pose));
            }
        }

        @Override
        void ticked(long tick, long nanos) {
            double[] p = packets.remove(tick);
            float[] l = looks.remove(tick);
            Integer pose = poses.remove(tick);
            if (p != null) {
                serverPose = pose;
                if (l[2] != 0) {
                    ctx.clientAttack(nanos, TARGET);
                    ctx.clientSwing(nanos);
                }
                Boolean sneak = sneaks.remove(tick);
                if (sneak != null) {
                    ctx.clientEntityAction(nanos, sneak ? ConnectionEvents.ACTION_START_SNEAKING
                            : ConnectionEvents.ACTION_STOP_SNEAKING);
                }
                ctx.clientFlying(nanos, p[0] != 0, p[1], p[2], p[3], true, l[0], l[1], p[5] != 0);
            }
        }

        @Override
        void judged() {
            wall.drainExact(sight);
            combat.drain(sight);
        }

        /** Of the cheat's check. */
        long failures() {
            return cheat == Cheat.WALLS ? wall.failures(CheckType.WALL_A)
                    + wall.failures(CheckType.WALL_C) + wall.failures(CheckType.WALL_D)
                    : cheat == Cheat.HITBOX ? combat.failures(CheckType.HITBOX_A)
                    : combat.failures(CheckType.REACH_A) + combat.failures(CheckType.HITBOX_B);
        }
    }
}
