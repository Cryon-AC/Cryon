package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Teleports the check did not send (a plugin, a pearl, {@code /tp ~ ~1 ~}) and what they do to the client's motion in
 * 1.8.9's {@code NetHandlerPlayClient.handlePlayerPosLook}: an absolute axis clears it, a relative one adds to the
 * position and leaves it, and the on-ground and the cobweb of the last move go on. A legit client at 0-4 ticks of delay,
 * its packets in order, several of them in one frame: PredictionA fails nothing, and it judges the ticks around.
 */
class TeleportMotionTest {

    enum Events {
        /** Absolute teleports to where the client stood or near it. */
        ABSOLUTE,
        /** {@code /tp ~ ~ ~}-like ones, every mix of relative axes. */
        RELATIVE,
        /** A knockback or an explosion written right before an absolute one, and right after it. */
        KNOCKBACK,
        /** Jump Boost cleared and given again within a round trip. */
        JUMP_BOOST,
        ALL,
        /** Two to four setbacks to one place in as many ticks: the client starts from it with the same keys each time. */
        SETBACKS
    }

    /** Stone below y 0, a cobweb and a ceiling now and then. */
    private static final class World implements PredictionWorld {
        private int protocol = Protocols.V1_8;

        @Override
        public int protocol() {
            return protocol;
        }

        @Override
        public int state(int x, int y, int z) {
            if (y < 0) {
                return 1 << 4;
            }
            int m = Math.floorMod(x + 3 * z, 23);
            if (y == 2 && m < 6) {
                return 1 << 4;
            }
            return y == 0 && m >= 12 && m < 15 ? 30 << 4 : 0;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    private final World world = new World();
    private final CheckConfig config = CheckConfig.defaults();
    private int failures;
    private String first = "";
    private int timerFailures;
    private int tick;
    private final PredictionChecks checks = new PredictionChecks(() -> config, v -> {
        if (v.check == CheckType.PREDICTION_A && failures++ == 0) {
            first = "tick " + tick + ": " + v.detail;
        }
    });
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final PlayerPhysics client = new PlayerPhysics();
    private final ArrayDeque<Object[]> inFlight = new ArrayDeque<>();
    private long nanos = 1_000_000_000L;
    private short id = -1;
    private int delay;
    private int clientJump;
    /** Blocks the client cheats forward in its first tick after a teleport, how often it did, and in how many it failed. */
    private double hop;
    private boolean teleported;
    private int hops;
    /** A 1.21.2+ client whose ViaVersion ends its ticks: those without a flying packet of their own, and the setbacks left. */
    private boolean tickEnd;
    private int hiddenTicks;
    private int setbacks;

    TeleportMotionTest() {
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addHealthListener(checks);
        ctx.addTickListener(new TimerChecks(() -> config, v -> timerFailures++));
        ctx.addTickListener((pc, n) -> checks.drain(world));
        ctx.serverJoinGame(0L, 1);
        client.x = 0.5D;
        client.z = 0.5D;
        client.onGround = true;
    }

    private void modern(int protocol) {
        ctx.clientVersion(0L, protocol);
        ctx.clientTickEnd(0L);
        world.protocol = protocol;
        client.protocol = protocol;
        tickEnd = true;
    }

    private void send(Consumer<PlayerPhysics> p) {
        inFlight.addLast(new Object[] {tick + delay, p});
    }

    private void transaction() {
        ctx.serverTransaction(nanos, 0, id, false);
        short sent = id--;
        send(c -> ctx.clientTransaction(nanos, 0, sent, true));
    }

    private void teleport(double x, double y, double z, int relative) {
        ctx.serverPlayerPosLook(nanos, x, y, z, 0.0F, 0.0F,
                relative | PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH);
        send(c -> {
            c.x = (relative & 1) != 0 ? c.x + x : x;
            c.y = (relative & 2) != 0 ? c.y + y : y;
            c.z = (relative & 4) != 0 ? c.z + z : z;
            c.motionX = (relative & 1) != 0 ? c.motionX : 0.0D;
            c.motionY = (relative & 2) != 0 ? c.motionY : 0.0D;
            c.motionZ = (relative & 4) != 0 ? c.motionZ : 0.0D;
            c.placed();
            teleported = true;
            ctx.clientFlying(nanos, true, c.x, c.y, c.z, true, c.yaw, 0.0F, false);
        });
    }

    private void velocity(double x, double y, double z) {
        int ix = (int) (x * 8000.0D);
        int iy = (int) (y * 8000.0D);
        int iz = (int) (z * 8000.0D);
        ctx.serverEntityVelocity(nanos, 1, ix, iy, iz);
        send(c -> {
            c.motionX = ix / 8000.0D;
            c.motionY = iy / 8000.0D;
            c.motionZ = iz / 8000.0D;
        });
    }

    private void explosion(float x, float y, float z) {
        ctx.serverExplosion(nanos, x, y, z);
        send(c -> {
            c.motionX += x;
            c.motionY += y;
            c.motionZ += z;
        });
    }

    private void jumpBoost(int amplifier) {
        ctx.serverEntityEffect(nanos, 1, 8, amplifier);
        send(c -> clientJump = amplifier + 1);
    }

    private void events(Events e, Random r) {
        if (e == Events.ALL) {
            e = Events.values()[r.nextInt(4)];
        }
        double x = ctx.self().x();
        double y = ctx.self().y();
        double z = ctx.self().z();
        switch (e) {
            case ABSOLUTE:
                teleport(r.nextBoolean() ? x : x + r.nextInt(9) - 4, y, z, 0);
                break;
            case RELATIVE:
                int rel = 1 + r.nextInt(7);
                teleport((rel & 1) != 0 ? r.nextInt(3) - 1 : x, (rel & 2) != 0 ? r.nextInt(2) * 0.5D : y,
                        (rel & 4) != 0 ? r.nextInt(3) - 1 : z, rel);
                break;
            case KNOCKBACK:
                int n = r.nextInt(8);
                if ((n & 1) != 0) {
                    velocity(r.nextDouble() - 0.5D, 0.36D, r.nextDouble() - 0.5D);
                }
                if ((n & 2) != 0) {
                    explosion(0.3F, 0.2F, -0.1F);
                }
                teleport(x, y, z, r.nextInt(3) == 0 ? 2 : 0);
                if ((n & 4) != 0) {
                    velocity(0.4D, 0.36D, 0.0D);
                }
                break;
            default:
                jumpBoost(-1);
                if (r.nextBoolean()) {
                    jumpBoost(r.nextInt(3));
                }
        }
    }

    @SuppressWarnings("unchecked")
    private void run(int ticks, long seed, Events e) {
        Random r = new Random(seed);
        int forward = 1;
        int strafe = 0;
        boolean jump = false;
        double sentX = Double.NaN;
        double sentY = 0.0D;
        double sentZ = 0.0D;
        float sentYaw = Float.NaN;
        boolean sentGround = false;
        double backX = 0.0D;
        double backZ = 0.0D;
        int since = 0;
        for (int i = 0; i < ticks; i++) {
            transaction();
            if (e == Events.SETBACKS) {
                if (setbacks == 0 && i > 20 && r.nextInt(12) == 0) {
                    setbacks = 2 + r.nextInt(3);
                    backX = ctx.self().x();
                    backZ = ctx.self().z();
                }
                if (setbacks > 0) {
                    setbacks--;
                    teleport(backX, 0.0D, backZ, 0);
                }
            } else if (i > 20 && r.nextInt(9) == 0) {
                events(e, r);
                if (r.nextInt(4) == 0) {
                    transaction();
                    events(e, r);
                }
            }
            while (!inFlight.isEmpty() && (int) inFlight.peekFirst()[0] <= tick) {
                ((Consumer<PlayerPhysics>) inFlight.removeFirst()[1]).accept(client);
            }
            if (r.nextInt(6) == 0) {
                forward = r.nextInt(3) - 1;
                strafe = r.nextInt(3) - 1;
                jump = r.nextInt(3) == 0;
            }
            if (e != Events.SETBACKS || r.nextInt(3) == 0) {
                client.yaw += (float) (r.nextGaussian() * 6.0D);
            }
            client.moveSpeed = 0.1F;
            client.jumpBoost = clientJump;
            client.jumpTicks = 0;
            client.tick(world, forward, strafe, jump, false);
            if (teleported && hop != 0.0D) {
                client.x += hop;
                hops++;
            }
            boolean answered = teleported;
            teleported = false;
            since++;
            double dx = client.x - sentX;
            double dy = client.y - sentY;
            double dz = client.z - sentZ;
            boolean moved = Double.isNaN(sentX) || dx * dx + dy * dy + dz * dz > (tickEnd ? 4.0E-8D : 9.0E-4D)
                    || since >= 20;
            if (moved) {
                sentX = client.x;
                sentY = client.y;
                sentZ = client.z;
                since = 0;
            }
            if (!tickEnd || moved || client.yaw != sentYaw || client.onGround != sentGround || !answered) {
                ctx.clientFlying(nanos, moved, client.x, client.y, client.z, !tickEnd || client.yaw != sentYaw, client.yaw,
                        0.0F, client.onGround);
            } else {
                hiddenTicks++;
            }
            sentYaw = client.yaw;
            sentGround = client.onGround;
            nanos += 50_000_000L;
            tick++;
        }
    }

    @ParameterizedTest
    @EnumSource(Events.class)
    void legitMotionAroundATeleportIsPredicted(Events e) {
        long judged = 0;
        for (int d = 0; d <= 4; d++) {
            for (int seed = 0; seed < 6; seed++) {
                TeleportMotionTest t = new TeleportMotionTest();
                t.delay = d;
                t.run(600, 100 * d + seed, e);
                assertEquals(0, t.failures, e + " delay " + d + " seed " + seed + ": " + t.first);
                assertEquals(0, t.timerFailures, e + " delay " + d + " seed " + seed + ": an answer counted as a tick");
                assertEquals(0, t.ctx.unansweredTeleports(), e + " delay " + d + " seed " + seed);
                judged += t.checks.judged();
            }
        }
        // Ticks with a teleport on its way are not judged.
        assertTrue(judged > 5 * 6 * 600 * (e == Events.SETBACKS ? 0.35D : 0.6D), e + ": judged " + judged);
    }

    /**
     * 1.21.2+ through ViaVersion on the server: the answer counts as the movement of the tick after it, so a tick that
     * ends where the client last sent it was has no flying packet, and the next one is two ticks from the teleport.
     */
    @Test
    void aTickHiddenByATeleportAnswerIsPredicted() {
        int hidden = 0;
        for (int protocol : new int[] {Protocols.V1_21_2, Protocols.V1_21_11}) {
            for (int seed = 0; seed < 10; seed++) {
                TeleportMotionTest t = new TeleportMotionTest();
                t.modern(protocol);
                t.delay = seed % 3;
                t.run(600, seed, Events.SETBACKS);
                assertEquals(0, t.failures, protocol + " seed " + seed + ": " + t.first);
                hidden += t.hiddenTicks;
            }
        }
        assertTrue(hidden > 50, "hidden ticks " + hidden);
    }

    /**
     * The first tick after a teleport starts from a state known exactly (where the client answered, no motion, the
     * on-ground and cobweb it had), so it is judged like any other: before 2026-12-22 it was free. The rest of the
     * hops (307 of 420 fail) follow a state not known exactly: another hop, a cobweb, a position left out.
     */
    @Test
    void theFirstTickAfterATeleportIsJudged() {
        int hops = 0;
        int failures = 0;
        for (int seed = 0; seed < 6; seed++) {
            TeleportMotionTest t = new TeleportMotionTest();
            t.delay = seed % 3;
            t.hop = 0.05D;
            t.run(600, seed, Events.ABSOLUTE);
            hops += t.hops;
            failures += t.failures;
        }
        assertTrue(hops > 150, "hops " + hops);
        assertTrue(failures >= 0.65D * hops, failures + " failures of " + hops + " hops");
    }
}
