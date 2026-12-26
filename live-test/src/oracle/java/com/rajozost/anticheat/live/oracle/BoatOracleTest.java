package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.StillWater;
import com.rajozost.anticheat.core.tracking.Boats;
import net.minecraft.server.AxisAlignedBB;
import net.minecraft.server.DispenserRegistry;
import net.minecraft.server.EntityMinecartRideable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.function.LongConsumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The legit vanilla client among boats and minecarts: it walks into them, stands on them and is moved over by them, with
 * vanilla's own {@code World.getCubes} and {@code EntityBoat} tick, while a server 1-2 ticks away each way (jitter in
 * both) moves, teleports, throws and removes the boats. PredictionA may not flag, and has to judge those ticks.
 */
class BoatOracleTest {

    private static final int BOATS = 3;
    private static final int FIRST_ID = 10;
    private static final double GROWN = 1.0D;

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    @TestFactory
    Stream<DynamicTest> boatsFlagNothing() {
        return Stream.of("stone", "ice", "steps", "terrain", "shapes", "water", "flowing-water", "slime", "ladders")
                .filter(n -> VanillaClientTest.ONLY.isEmpty() || n.equals(VanillaClientTest.ONLY))
                .flatMap(n -> Stream.of(runs(n, true), runs(n, false)));
    }

    /** {@code busy}: the boats hardly ever rest; else they lie still for most of the time, as boats do. */
    private static DynamicTest runs(String n, boolean busy) {
        return DynamicTest.dynamicTest(n + (busy ? " busy" : ""), () -> {
            VanillaClientTest.Result r = new VanillaClientTest.Result(n);
            long[] touched = new long[1];
            for (int seed = VanillaClientTest.FIRST; seed < VanillaClientTest.SEEDS; seed++) {
                new Run(VanillaClientTest.scenario(n), seed, r, true, busy).play(touched);
            }
            System.out.println(String.format(Locale.ROOT, "BOATS %-13s %-5s %d ticks, %d at a boat, judged %.3f "
                    + "strict %.3f, %d failures; %d boat places, %.3f exact, off %.2g", n, busy ? "busy" : "", r.ticks, touched[0], (double) r.judged / r.ticks,
                    (double) r.strict / r.ticks, r.failures, r.boats, (double) r.exactBoats / r.boats,
                    r.boatOff));
            assertTrue(r.boatOff < 1.0E-6D, n + ": a boat off by " + r.boatOff + ": " + r.details);
            if (!r.flags.isEmpty() || r.failures > 0) {
                fail(n + " flagged " + r.flags + " (" + r.failures + " failures): " + r.details);
            }
            assertTrue(busy || n.contains("water") || r.judged * 10 > r.ticks * 8, n + ": only " + r.judged + " of " + r.ticks + " judged");
        });
    }

    /** The boats have to count: without them in the model the same client fails. */
    @Test
    void withoutTheBoatsItFails() {
        VanillaClientTest.Result r = new VanillaClientTest.Result("stone, boats left out");
        long[] touched = new long[1];
        for (int seed = 0; seed < 4; seed++) {
            new Run(VanillaClientTest.scenario("stone"), seed, r, false, true).play(touched);
        }
        assertTrue(touched[0] > 60, "ticks at a boat: " + touched[0]);
        assertTrue(r.flags.getOrDefault(CheckType.PREDICTION_A, 0) > 0, "failures " + r.failures);
    }

    /** {@code BukkitPredictionWorld}: a boat whose place on the client is not known keeps the tick from being judged. */
    private static final class World extends VanillaClientTest.World {
        final Map<Integer, int[]> boats = new HashMap<>();
        private int[] known = new int[0];
        private int knownCount;

        World(PhysicsOracleTest.States states, Scenario s) {
            super(states, s.depthStrider, s.borderSize > 0.0D);
        }

        @Override
        public void knownBoats(int[] ids, int n) {
            known = ids;
            knownCount = n;
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            for (Map.Entry<Integer, int[]> e : boats.entrySet()) {
                double x = e.getValue()[0] / 32.0D;
                double y = e.getValue()[1] / 32.0D;
                double z = e.getValue()[2] / 32.0D;
                if (!known(e.getKey()) && maxX > x - 0.75D - GROWN && minX < x + 0.75D + GROWN && maxY > y - GROWN
                        && minY < y + 0.6D + GROWN && maxZ > z - 0.75D - GROWN && minZ < z + 0.75D + GROWN) {
                    return false;
                }
            }
            return true;
        }

        private boolean known(int id) {
            for (int i = 0; i < knownCount; i++) {
                if (known[i] == id) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final class Run {
        private final VanillaClientTest.Result result;
        private final boolean told;
        private final boolean busy;
        private final Random r;
        private final VanillaWorld client = new VanillaWorld();
        private final VanillaPlayer v;
        private final Scenario.Keys keys;
        private final World world;
        private final VanillaClientTest.Judge judge;
        private final PlayerContext ctx;
        private final Map<Integer, ClientVehicle> shown = new HashMap<>();
        /** What the client has not handled yet, in order, and when each part of it arrives. */
        private final Deque<Runnable> down = new ArrayDeque<>();
        private final Deque<Integer> downAt = new ArrayDeque<>();
        private final Deque<List<LongConsumer>> up = new ArrayDeque<>();
        private final Deque<Integer> upAt = new ArrayDeque<>();
        private List<LongConsumer> out = new ArrayList<>();
        private int now;
        private long nanos = 1_000_000_000L;
        private short nextId = -2;
        private int nextBoat = FIRST_ID;
        private double lastX;
        private double lastY;
        private double lastZ;
        private float lastYaw;
        private int positionTicks;
        /** The client's boats before they moved in the tick the server handles now. */
        private Map<Integer, AxisAlignedBB> then = new HashMap<>();
        private final double[] box = new double[6];
        private boolean sentSprint;
        private boolean sentSneak;

        Run(Scenario s, int seed, VanillaClientTest.Result result, boolean told, boolean busy) {
            this.result = result;
            this.told = told;
            this.busy = busy;
            r = new Random(s.name.hashCode() * 31L + seed + 15485863L);
            PhysicsOracleTest.States states = new PhysicsOracleTest.States();
            v = PhysicsOracleTest.setUp(s, r, client, states);
            keys = s.new Keys(r);
            world = new World(states, s);
            judge = new VanillaClientTest.Judge(s, seed, result, v, world, nanos);
            ctx = judge.ctx;
            nanos += VanillaClientTest.TICK / 2;
            if (told) {
                ctx.addTickListener((p, n) -> compare(p.boats()));
            }
        }

        /** The model's boats in the client's tick against the client's own: known ones exactly, others within reach. */
        private void compare(Boats model) {
            for (int s = model.next(0, v.locX, v.locY, v.locZ, 100.0D); s >= 0;
                 s = model.next(s + 1, v.locX, v.locY, v.locZ, 100.0D)) {
                AxisAlignedBB real = then.get(model.id(s));
                boolean exact = model.exact(s);
                model.copyPath(s, box, 0);
                if (!StillWater.still(world, box[0], box[1], box[2], box[3], box[4], box[5])) {
                    continue;
                }
                if (exact || real != null && !model.lost(s)) {
                    model.copyBox(s, box, 0);
                    result.boats++;
                    result.exactBoats += exact ? 1 : 0;
                    double off = real == null ? 100.0D : Math.max(Math.max(Math.max(box[0] - real.a, box[1] - real.b),
                            Math.max(box[2] - real.c, real.d - box[3])), Math.max(real.e - box[4], real.f - box[5]));
                    result.boatOff = Math.max(result.boatOff, off);
                    if (off > 1.0E-6D && result.details.size() < 6) {
                        result.details.add("tick " + judge.tick[0] + " boat " + model.id(s) + " off " + off + " exact "
                                + exact);
                    }
                }
            }
        }

        void play(long[] touched) {
            for (now = 0; now < VanillaClientTest.TICKS + VanillaClientTest.FLUSH; now++) {
                judge.tick[0] = now;
                nanos += VanillaClientTest.TICK;
                server();
                receive();
                clientTick(touched);
                send();
                if (now < VanillaClientTest.TICKS) {
                    result.ticks++;
                }
            }
            judge.count(result);
        }

        /** Its tick: a transaction, then what it does with the boats, before the client's packets of this tick. */
        private void server() {
            short id = nextId--;
            ctx.serverTransaction(nanos, 0, id, false);
            write(() -> out.add(n -> ctx.clientTransaction(n, 0, id, true)));
            if (world.boats.size() < BOATS && r.nextInt(15) == 0) {
                spawn();
            }
            for (Integer boat : new ArrayList<>(world.boats.keySet())) {
                int[] at = world.boats.get(boat);
                int act = r.nextInt(busy ? 60 : 1200);
                ClientVehicle c = shown.get(boat);
                if (c != null && (Math.abs(c.boat.locX * 32 - at[0]) > 16 || Math.abs(c.boat.locZ * 32 - at[2]) > 16)
                        && at[3] == 0) {
                    // The server's boat drifts in the flow, too.
                    at[3] = 1;
                    at[4] = (int) (c.boat.locX * 32) - at[0];
                    at[5] = (int) (c.boat.locZ * 32) - at[2];
                }
                if (at[3] > 0) {
                    at[3]--;
                    move(boat, at);
                } else if (act < 3) {
                    // Pushed or rowed for a while: at most 0.3 blocks a tick.
                    at[3] = 1 + r.nextInt(12);
                    at[4] = r.nextInt(19) - 9;
                    at[5] = r.nextInt(19) - 9;
                } else if (act == 3) {
                    teleport(boat, at, (int) (v.locX * 32) + r.nextInt(97) - 48, at[1], (int) (v.locZ * 32)
                            + r.nextInt(97) - 48);
                } else if (act == 4) {
                    teleport(boat, at, at[0] + r.nextInt(3) - 1, at[1], at[2] + r.nextInt(3) - 1);
                } else if (act == 5) {
                    velocity(boat, r.nextInt(1601) - 800, r.nextInt(801), r.nextInt(1601) - 800);
                } else if (act == 6 && r.nextInt(3) == 0) {
                    destroy(boat);
                }
            }
        }

        private void write(Runnable packet) {
            int least = downAt.isEmpty() ? now : Math.max(now, downAt.peekLast());
            down.add(packet);
            downAt.add(Math.min(now + 3, least + (r.nextInt(4) == 0 ? 1 : 0)));
        }

        private void spawn() {
            int id = nextBoat++;
            int x = (int) (v.locX * 32) + r.nextInt(161) - 80;
            int y = (int) Math.floor(v.locY) * 32 + r.nextInt(3) * 8;
            int z = (int) (v.locZ * 32) + r.nextInt(161) - 80;
            world.boats.put(id, new int[] {x, y, z, 0, 0, 0});
            if (told) {
                ctx.serverSpawnObject(nanos, id, Boats.TYPE, x, y, z, 0, 0, 0);
            } else {
                world.boats.clear();
                world.boats.put(id, new int[] {1 << 24, 0, 0, 0, 0, 0});
            }
            write(() -> {
                ClientVehicle c = new ClientVehicle(client, x, y, z);
                shown.put(id, c);
                client.vehicles.add(c.boat);
                EntityMinecartRideable cart = new EntityMinecartRideable(client, v.locX + 0.5D, v.locY, v.locZ);
                if (client.vehicles.size() == 1) {
                    client.vehicles.add(cart);
                }
            });
        }

        private void move(int id, int[] at) {
            boolean ground = r.nextBoolean();
            at[0] += at[4];
            at[2] += at[5];
            int x = at[0];
            int y = at[1];
            int z = at[2];
            ctx.serverEntityRelativeMove(nanos, id, at[4], 0, at[5], ground);
            write(() -> shown.get(id).move(x, y, z, ground));
        }

        private void teleport(int id, int[] at, int x, int y, int z) {
            at[0] = x;
            at[1] = y;
            at[2] = z;
            ctx.serverEntityTeleport(nanos, id, x, y, z, true);
            write(() -> shown.get(id).teleport(x, y, z, true));
        }

        private void velocity(int id, int x, int y, int z) {
            ctx.serverEntityVelocity(nanos, id, x, y, z);
            write(() -> shown.get(id).velocity(x, y, z));
        }

        private void destroy(int id) {
            world.boats.remove(id);
            ctx.serverDestroyEntities(nanos, new int[] {id});
            write(() -> client.vehicles.remove(shown.remove(id).boat));
        }

        private void receive() {
            while (!downAt.isEmpty() && downAt.peek() <= now) {
                downAt.poll();
                down.poll().run();
            }
        }

        private void clientTick(long[] touched) {
            Scenario.Input in = keys.next(v.locX, v.locZ);
            v.yaw = in.yaw;
            v.forwardKey = in.forward;
            v.strafeKey = in.strafe;
            v.jumpKey = in.jump;
            v.sneakKey = in.sneak;
            v.sprintKey = in.sprint;
            v.tick();
            boolean touches = false;
            for (ClientVehicle c : shown.values()) {
                touches |= ClientVehicle.touches(v, c.boat);
            }
            touched[0] += touches ? 1 : 0;
            if (VanillaClientTest.DEBUG) {
                judge.recent.append(String.format(Locale.ROOT, "  t%d %s | %s", now, in, PhysicsOracleTest.state(v)));
                shown.forEach((id, c) -> judge.recent.append(" boat ").append(id).append(' ')
                        .append(c.boat.getBoundingBox()));
                judge.recent.append('\n');
                judge.recent.delete(0, Math.max(0, judge.recent.length() - 12000));
            }
            report();
            for (ClientVehicle c : shown.values()) {
                c.boat.t_();
            }
        }

        /** {@code EntityPlayerSP.onUpdateWalkingPlayer}. */
        private void report() {
            boolean sprint = v.isSprinting();
            if (sprint != sentSprint) {
                out.add(n -> ctx.clientEntityAction(n, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                        : ConnectionEvents.ACTION_STOP_SPRINTING));
                sentSprint = sprint;
            }
            boolean sneak = v.isSneaking();
            if (sneak != sentSneak) {
                out.add(n -> ctx.clientEntityAction(n, sneak ? ConnectionEvents.ACTION_START_SNEAKING
                        : ConnectionEvents.ACTION_STOP_SNEAKING));
                sentSneak = sneak;
            }
            double x = v.locX;
            double y = v.getBoundingBox().b;
            double z = v.locZ;
            float yaw = v.yaw;
            boolean ground = v.onGround;
            double dx = x - lastX;
            double dy = y - lastY;
            double dz = z - lastZ;
            boolean moved = dx * dx + dy * dy + dz * dz > 9.0E-4D || positionTicks >= 20;
            boolean rotated = yaw != lastYaw;
            Map<Integer, AxisAlignedBB> boats = new HashMap<>();
            shown.forEach((id, c) -> boats.put(id, c.boat.getBoundingBox()));
            out.add(n -> then = boats);
            out.add(n -> ctx.clientFlying(n, moved, x, y, z, rotated, yaw, 0.0F, ground));
            positionTicks++;
            if (moved) {
                lastX = x;
                lastY = y;
                lastZ = z;
                positionTicks = 0;
            }
            lastYaw = yaw;
        }

        /** The tick's packets reach the server 0-2 ticks later, in order. */
        private void send() {
            int least = upAt.isEmpty() ? now : Math.max(now, upAt.peekLast());
            up.add(out);
            upAt.add(Math.min(now + 2, least + (r.nextInt(6) == 0 ? 1 : 0)));
            out = new ArrayList<>();
            while (!upAt.isEmpty() && (upAt.peek() <= now || now >= VanillaClientTest.TICKS)) {
                upAt.poll();
                for (LongConsumer packet : up.poll()) {
                    packet.accept(nanos);
                }
            }
        }
    }
}
