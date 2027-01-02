package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation.Config;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation.Module;
import com.rajozost.anticheat.core.sim.ChargedHand;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.sim.PointAim;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AimQ: auras that aim at one point of the body, on modern servers and on 1.8, against hands. */
class BodyPointTest {

    private static final int[][] RELEASES = {{Protocols.V1_21_11, Protocols.V1_21_11},
            {Protocols.V1_20_3, Protocols.V1_21_11}, {Protocols.V1_20_5, Protocols.V1_20_5}, {Protocols.V26_2, Protocols.V1_21_11}};
    /** The eyes and the middle of the box: where auras aim. */
    private static final double[] POINTS = {1.62D, 0.9D};

    /** A fight on a modern server and what AimQ said of it. */
    private static final class Fight {
        private final List<Violation> raised = new ArrayList<>();
        private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.AIM_Q) {
                raised.add(v);
            }
        });

        Fight(int seed, double seconds, Consumer<Config> setup) {
            Random r = new Random(seed * 77L + 1L);
            Config c = new Config();
            c.seed = seed;
            c.seconds = seconds;
            c.protocol = RELEASES[seed % RELEASES.length][0];
            c.server = RELEASES[seed % RELEASES.length][1];
            c.fps = 60D + r.nextInt(200);
            c.oneWay = 5D + r.nextInt(80);
            c.jitter = 0.3D + 4D * r.nextDouble();
            c.aim = HumanHand.CORPUS[r.nextInt(HumanHand.CORPUS.length)];
            c.hand = ChargedHand.Skill.random(r);
            c.jumps = r.nextDouble();
            c.spacing = r.nextDouble();
            setup.accept(c);
            PlayerContext player = new PlayerContext(new UUID(9L, seed), "sim");
            player.addListeners(checks);
            new ChargedFightSimulation(c, player).run();
        }

        private boolean confirmed() {
            return raised.stream().anyMatch(v -> v.confirmed);
        }
    }

    private static List<Fight> fights(int count, double seconds, Consumer<Config> setup) {
        return IntStream.range(0, count).parallel().mapToObj(seed -> new Fight(seed, seconds, setup))
                .collect(Collectors.toList());
    }

    private static void caught(String name, double seconds, Consumer<PointAim> aim) {
        for (double point : POINTS) {
            Module module = new Module();
            module.aura = new PointAim(point);
            aim.accept(module.aura);
            for (Fight f : fights(4, seconds, c -> c.module = module)) {
                assertTrue(f.confirmed(), name + " at " + point + ": evidence " + f.checks.bodyPointEvidence());
                String said = f.raised.get(0).detail;
                double height = Double.parseDouble(said.replaceAll(".*opponent (\\S+) blocks up.*", "$1"));
                assertEquals(point, height, 0.05D, said);
            }
        }
    }

    @Test
    void handsAreNeverReported() {
        long judged = 0L;
        for (Fight f : fights(24, 600D, c -> c.dives = c.seed % 4L == 0L)) {
            judged += f.checks.judged(CheckType.AIM_Q);
            assertEquals(0, f.raised.size());
            assertTrue(f.checks.bodyPointEvidence() < 3.0D, "evidence " + f.checks.bodyPointEvidence());
        }
        assertTrue(judged > 10_000L, "judged " + judged);
    }

    @Test
    void anAuraOnOnePointIsConfirmedWithinSeconds() {
        caught("at once", 20D, a -> { });
        caught("after its own move", 20D, a -> a.afterMove = true);
        caught("20 degrees a tick", 20D, a -> a.most = 20D);
        caught("wobbling", 20D, a -> a.wobble = 0.3D);
        caught("beside the middle", 40D, a -> a.side = 0.3D);
    }

    @Test
    void anAuraThatTakesAFewTicksIsConfirmed() {
        caught("60 to 100 % a tick", 90D, a -> a.shareMin = 0.6D);
    }

    @Test
    void anAuraThatTurnsForItsHitsAloneIsConfirmed() {
        caught("silent", 90D, a -> a.forHits = true);
    }

    /** 1.8: the opponent strafes 3 blocks away and jumps; the player hits every 4 ticks and stands. */
    private static final class Duel {
        private static final int A = 7;
        private static final double[] JUMP = {0.42D, 0.7532D, 1.0013D, 1.1661D, 1.2492D, 1.2522D, 1.1768D, 1.0244D,
                0.7967D, 0.4951D, 0.1212D, 0.0D};

        private final PlayerContext ctx = new PlayerContext(new UUID(9L, 9L), "t");
        private final List<Violation> raised = new ArrayList<>();
        private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);

        /** The aim closes a share of the angle to the middle of the body each tick and trembles by some degrees. */
        Duel(double share, double tremble, boolean sneaks) {
            ctx.addListeners(checks);
            ctx.serverJoinGame(0, 1);
            ctx.serverSpawnPlayer(2, A, 16, 64 * 32, 112);
            Random random = new Random(3L);
            long t = 10;
            double yaw = 0D;
            double pitch = 0D;
            ctx.clientFlying(t++, true, 0.5D, 64D, 0.5D, true, 0F, 0F, true);
            for (int i = 0; i < 2400; i++) {
                if (ctx.entities().get(A) != null && ctx.entities().get(A).branchCount() > 0) {
                    double dx = ctx.entities().get(A).branchX(0) - 0.5D;
                    double dz = ctx.entities().get(A).branchZ(0) - 0.5D;
                    double up = 65.62D - ctx.entities().get(A).branchY(0) - 0.9D;
                    yaw += share * (Math.toDegrees(Math.atan2(-dx, dz)) - yaw) + tremble * random.nextGaussian();
                    pitch += share * (Math.toDegrees(Math.atan2(up, Math.hypot(dx, dz))) - pitch)
                            + tremble * random.nextGaussian();
                }
                short before = (short) -(2 + 2 * i);
                short after = (short) -(3 + 2 * i);
                double height = i % 25 < JUMP.length ? JUMP[i % 25] : 0D;
                ctx.serverTransaction(t++, 0, before, false);
                ctx.serverEntityTeleport(t++, A, 16 + (int) (16D * Math.sin(i * 0.2D)),
                        (int) Math.floor((64D + height) * 32D), 112, true);
                ctx.serverTransaction(t++, 0, after, false);
                ctx.clientTransaction(t++, 0, before, true);
                ctx.clientTransaction(t++, 0, after, true);
                if (sneaks && i == 0) {
                    ctx.clientEntityAction(t++, 0);
                }
                if (i % 4 == 3) {
                    ctx.clientSwing(t++);
                    ctx.clientAttack(t++, A);
                }
                ctx.clientFlying(t++, true, 0.5D, 64D, 0.5D, true, (float) yaw, (float) pitch, true);
            }
        }

        private boolean confirmed() {
            return raised.stream().anyMatch(v -> v.check == CheckType.AIM_Q && v.confirmed);
        }
    }

    @Test
    void anAuraOn18IsConfirmed() {
        assertTrue(new Duel(1D, 0D, false).confirmed());
        assertTrue(new Duel(1D, 0.3D, false).confirmed());
    }

    @Test
    void aTremblingOrLateAimOn18Passes() {
        for (Duel d : new Duel[] {new Duel(1D, 3D, false), new Duel(0.35D, 1D, false)}) {
            assertTrue(d.checks.judged(CheckType.AIM_Q) > 200L);
            assertTrue(d.raised.stream().noneMatch(v -> v.check == CheckType.AIM_Q));
        }
    }

    /** Nobody knows how high the eyes of a sneaking player are while they go down: nothing is judged. */
    @Test
    void aSneakingPlayerIsNotJudged() {
        assertEquals(0L, new Duel(1D, 0D, true).checks.judged(CheckType.AIM_Q));
    }
}
