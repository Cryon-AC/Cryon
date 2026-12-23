package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.version.Protocols;
import net.minecraft.entity.ai.attributes.AttributeModifier;
import net.minecraft.init.Bootstrap;
import net.minecraft.potion.PotionEffect;
import net.minecraft.util.AxisAlignedBB;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * The legit vanilla 1.7.10 client of {@link VanillaClient17Test} behind a server 1-2 ticks away each way, as the 1.8
 * oracle's {@code serverEventsFlagNothing}: a transaction every tick, the echo of its sprint, its movement speed, and
 * now and then a refused move ({@code S08}), a knockback, an explosion, a hit of its own, effects, hunger, a stalled
 * connection and a relative teleport. 1.7.10 handles its packets at the start of a tick
 * ({@code PlayerControllerMP.updateController}), in order; ViaRewind passes them on as the 1.8 server wrote them, but
 * the {@code S08}: the eye, absolute (a relative axis added to the last position the client sent), and the client's
 * last on-ground, which the answer echoes. Nothing may flag.
 */
class ServerEvents17Test {

    private static final int SETBACK = 1;
    private static final int KNOCK = 2;
    private static final int EXPLODE = 4;
    private static final int HITS = 8;
    private static final int EFFECTS = 16;
    private static final int HUNGER = 32;
    private static final int JITTER = 64;
    private static final int RELATIVE = 128;
    private static final String[] NAMES = {"setback", "knockback", "explosion", "hits", "effects", "hunger", "jitter",
            "relative"};
    private static final int[] SETS = {SETBACK, KNOCK, EXPLODE, HITS, EFFECTS, HUNGER, JITTER, RELATIVE,
            KNOCK | HITS | JITTER, KNOCK | EXPLODE | EFFECTS | HUNGER | JITTER,
            SETBACK | KNOCK | EXPLODE | HITS | EFFECTS | HUNGER | JITTER,
            SETBACK | KNOCK | EXPLODE | JITTER | RELATIVE};
    private static final int TARGET = 2;
    private static final long TICK = VanillaClient17Test.TICK;
    private static final int TICKS = VanillaClient17Test.TICKS;
    private static final long SPRINT_MOST = 0x662A6B8DDA3E4C1CL;
    private static final long SPRINT_LEAST = 0x881396EA6097278DL;
    private static final List<VanillaClient17Test.Result> RESULTS = Collections.synchronizedList(new ArrayList<>());

    @BeforeAll
    static void bootstrap() {
        Bootstrap.func_151354_b();
    }

    private static String names(int events) {
        StringBuilder sb = new StringBuilder();
        IntStream.range(0, NAMES.length).filter(i -> (events & 1 << i) != 0)
                .forEach(i -> sb.append(sb.length() > 0 ? "+" : "").append(NAMES[i]));
        return sb.toString();
    }

    /** Runs that flagged once and lie beyond the seeds CI plays: scenario and events, seed. */
    private static final String[] RARE = {
        "water jitter | 22",
        "water setback | 82",
        "water setback+knockback+explosion+jitter+relative | 89",
        "water relative | 114",
        "water knockback | 118",
        "ladders knockback+hits+jitter | 79",
        "mixed effects | 101",
        "speed-jump-boost setback | 22",
        "speed-jump-boost relative | 22",
        "speed-jump-boost setback+knockback+explosion+jitter+relative | 22"
    };

    @TestFactory
    Stream<DynamicTest> serverEventsFlagNothing() {
        String only = VanillaClient17Test.ONLY;
        return Stream.of("stone", "ice", "room", "terrain", "terrain-sneak", "shapes-sneak", "water", "web", "ladders",
                        "steps", "mixed", "speed-jump-boost")
                .flatMap(name -> IntStream.of(SETS).mapToObj(e -> name + " " + names(e) + " " + e))
                .filter(n -> only.isEmpty() || n.startsWith(only))
                .map(n -> DynamicTest.dynamicTest(n.substring(0, n.lastIndexOf(' ')), () -> {
                    Scenario s = Scenario.all().stream().filter(x -> x.name.equals(n.substring(0, n.indexOf(' '))))
                            .findFirst().orElseThrow(IllegalStateException::new);
                    int events = Integer.parseInt(n.substring(n.lastIndexOf(' ') + 1));
                    VanillaClient17Test.Result r =
                            new VanillaClient17Test.Result(n.substring(0, n.lastIndexOf(' ')));
                    for (int seed = VanillaClient17Test.FIRST; seed < VanillaClient17Test.SEEDS; seed++) {
                        new Run(s, seed, events, r).play();
                    }
                    for (String line : RARE) {
                        int seed = Integer.parseInt(line.substring(line.indexOf(" | ") + 3));
                        if (line.startsWith(r.name + " | ") && seed >= VanillaClient17Test.SEEDS) {
                            new Run(s, seed, events, r).play();
                        }
                    }
                    RESULTS.add(r);
                    // Random keys and a random camera on the same tick look like a movement fix by chance.
                    r.flags.remove(CheckType.KILLAURA_H);
                    if (!r.flags.isEmpty() || r.failures > 0) {
                        fail(r.name + " flagged " + r.flags + " (PredictionA failures " + r.failures + " of "
                                + r.judged + " judged): " + r.details);
                    }
                }));
    }

    @AfterAll
    static void report() {
        long ticks = 0;
        long judged = 0;
        long strict = 0;
        long failures = 0;
        for (VanillaClient17Test.Result r : RESULTS) {
            ticks += r.ticks;
            judged += r.judged;
            strict += r.strict;
            failures += r.failures;
        }
        System.out.println(String.format(Locale.ROOT, "1.7.10 client behind a server: %d runs, %d ticks, %d judged, "
                + "%d strictly, %d failures", RESULTS.size(), ticks, judged, strict, failures));
    }

    private static final class Run {
        private final Scenario scenario;
        private final int seed;
        private final int events;
        private final VanillaClient17Test.Result result;
        private final Random r;
        private final VanillaWorld17 world = new VanillaWorld17();
        private final PhysicsOracle17Test.States states = new PhysicsOracle17Test.States();
        private final VanillaPlayer17 v;
        private final Scenario.Keys keys;
        private final PlayerContext ctx;
        private final PredictionChecks prediction;
        private final StringBuilder recent = new StringBuilder();
        private int tick;

        // The connection: client-bound packets by the client tick that handles them, server-bound by the server's.
        private final Map<Integer, List<Consumer<VanillaPlayer17>>> toClient = new HashMap<>();
        private final Map<Integer, List<LongConsumer>> toServer = new HashMap<>();
        private final List<Consumer<VanillaPlayer17>> written = new ArrayList<>();
        private List<LongConsumer> out = new ArrayList<>();
        private int due;

        // The server's player.
        private boolean sprint;
        private boolean echoed;
        private boolean speedSprint;
        private boolean speedDirty;
        private int speed;
        private int slowness;
        private int jumpBoost;
        private int blindness = -1;
        private double ax;
        private double ay;
        private double az;
        private boolean awaiting;
        private int setbackIn;
        private short nextId = -2;
        /** ViaRewind's player: the last position and on-ground the client sent. */
        private double sentX;
        private double sentY;
        private double sentZ;
        private boolean sentGround;

        Run(Scenario s, int seed, int events, VanillaClient17Test.Result result) {
            this.scenario = s;
            this.seed = seed;
            this.events = events;
            this.result = result;
            this.r = new Random(s.name.hashCode() * 31L + seed + 7919L * events);
            this.v = PhysicsOracle17Test.setUp(s, r, world, states);
            this.keys = s.new Keys(r);
            CheckConfig cfg = CheckConfig.defaults();
            ViolationSink sink = viol -> {
                result.flags.merge(viol.check, 1, Integer::sum);
                if (result.details.size() < 4) {
                    result.details.add("seed " + seed + " tick " + tick + " " + viol.check + " " + viol.detail
                            + (VanillaClient17Test.DEBUG ? "\n" + recent : ""));
                }
            };
            this.prediction = new PredictionChecks(() -> cfg, sink);
            this.ctx = new PlayerContext(new UUID(1L, seed), "oracle");
            ctx.clientVersion(0L, Protocols.V1_7_6);
            ctx.addTickListener(new TimerChecks(() -> cfg, sink));
            ctx.addTickListener(prediction);
            ctx.addMotionListener(prediction);
            ctx.addItemUseListener(prediction);
            ctx.addFlagListener(prediction);
            ctx.addHealthListener(prediction);
            VanillaClient17Test.World view = new VanillaClient17Test.World(states);
            ctx.addTickListener((p, n) -> prediction.drain(view));
        }

        void play() {
            long start = 1_000_000_000L;
            join(start);
            start += TICK / 2;
            int up = 1 + r.nextInt(2);
            int down = 1 + r.nextInt(2);
            int clientTicks = TICKS + VanillaClient17Test.FLUSH;
            for (int i = 0; i < clientTicks + up; i++) {
                if (i < clientTicks) {
                    out = new ArrayList<>();
                    clientTick(i);
                    toServer.put(i + up, out);
                    if (i < TICKS) {
                        result.ticks++;
                    }
                }
                long n = start + (i + 1) * TICK;
                for (LongConsumer c : toServer.getOrDefault(i, Collections.emptyList())) {
                    c.accept(n);
                    n += 1_000L;
                }
                toServer.remove(i);
                serverTick(start + (i + 1) * TICK + TICK / 2);
                for (Consumer<VanillaPlayer17> p : written) {
                    int stall = (events & JITTER) != 0 && r.nextInt(25) == 0 ? 1 + r.nextInt(3) : 0;
                    due = Math.max(due, i + down + stall);
                    toClient.computeIfAbsent(due, x -> new ArrayList<>()).add(p);
                }
                written.clear();
            }
            result.judged += prediction.judged();
            result.strict += prediction.strict();
            result.failures += prediction.failures();
            result.maxOffset = Math.max(result.maxOffset, prediction.maxPassed());
        }

        private void join(long nanos) {
            ctx.serverJoinGame(nanos, VanillaClient17Test.SELF);
            ctx.serverGameMode(nanos, ConnectionEvents.GAME_MODE_SURVIVAL);
            ctx.serverHealth(nanos, 20.0F, 20);
            ctx.serverAbilities(nanos, 0, 0.05F, 0.1F);
            speed = scenario.speed;
            slowness = scenario.slowness;
            jumpBoost = scenario.jumpBoost;
            movementSpeed(nanos);
            if (jumpBoost >= 0) {
                ctx.serverEntityEffect(nanos, VanillaClient17Test.SELF, 8, jumpBoost);
            }
            ctx.serverPlayerPosLook(nanos, scenario.startX, scenario.startY, scenario.startZ, 0.0F, 0.0F, 0);
            v.teleport(scenario.startX, scenario.startY + (double) 1.62F, scenario.startZ);
            ctx.serverTransaction(nanos, 0, (short) -1, false);
            ctx.clientTransaction(nanos + 1L, 0, (short) -1, true);
            ctx.clientFlying(nanos + 2L, true, v.posX, v.feet(), v.posZ, true, 0.0F, 0.0F, false);
            ctx.serverSpawnPlayer(nanos + 3L, TARGET, (int) (v.posX * 32), (int) (v.feet() * 32),
                    (int) (v.posZ * 32) + 64);
            written.clear();
            ax = sentX = v.posX;
            ay = sentY = v.feet();
            az = sentZ = v.posZ;
            setbackIn = 10 + r.nextInt(40);
        }

        // ---- the client ---------------------------------------------------------------------------------------------

        private double lastX;
        private double lastY;
        private double lastZ;
        private float lastYaw;
        private float lastPitch;
        private int positionTicks;
        private boolean clientSprint;
        private boolean clientSneak;

        private void clientTick(int t) {
            int from = recent.length();
            recent.append("  t").append(t);
            for (Consumer<VanillaPlayer17> p : toClient.getOrDefault(t, Collections.emptyList())) {
                p.accept(v);
            }
            toClient.remove(t);
            if ((events & HITS) != 0 && r.nextInt(6) == 0) {
                v.hit();
                boolean counts = r.nextBoolean();
                recent.append(" HIT");
                out.add(n -> {
                    ctx.clientSwing(n);
                    ctx.clientAttack(n, TARGET);
                    if (counts) {
                        sprint = false;
                    }
                });
            }
            Scenario.Input in = keys.next(v.posX, v.posZ);
            v.rotationYaw = in.yaw;
            v.forwardKey = in.forward;
            v.strafeKey = in.strafe;
            v.jumpKey = in.jump;
            v.sneakKey = in.sneak;
            v.sprintKey = in.sprint;
            v.tick();
            boolean sprinting = v.isSprinting();
            if (sprinting != clientSprint) {
                clientSprint = sprinting;
                out.add(n -> {
                    ctx.clientEntityAction(n, sprinting ? ConnectionEvents.ACTION_START_SPRINTING
                            : ConnectionEvents.ACTION_STOP_SPRINTING);
                    sprint = sprinting;
                });
            }
            boolean sneaking = v.isSneaking();
            if (sneaking != clientSneak) {
                clientSneak = sneaking;
                out.add(n -> ctx.clientEntityAction(n, sneaking ? ConnectionEvents.ACTION_START_SNEAKING
                        : ConnectionEvents.ACTION_STOP_SNEAKING));
            }
            double x = v.posX;
            double y = v.feet();
            double z = v.posZ;
            float yaw = v.rotationYaw;
            float pitch = v.rotationPitch;
            boolean ground = v.onGround;
            double dx = x - lastX;
            double dy = y - lastY;
            double dz = z - lastZ;
            boolean moved = dx * dx + dy * dy + dz * dz > 9.0E-4D || positionTicks >= 20;
            boolean rotated = yaw != lastYaw || pitch != lastPitch;
            if (VanillaClient17Test.DEBUG) {
                recent.append(String.format(Locale.ROOT, " | %s | sprint %b | %s%s%n", in, sprinting,
                        PhysicsOracle17Test.state(v), moved ? " SENT" : ""));
                if (recent.length() > 5000) {
                    recent.delete(0, recent.indexOf("\n", 2500) + 1);
                }
            } else {
                recent.setLength(from);
            }
            out.add(n -> {
                tick = t;
                sentGround = ground;
                if (moved) {
                    sentX = x;
                    sentY = y;
                    sentZ = z;
                }
                ctx.clientFlying(n, moved, x, y, z, rotated, yaw, pitch, ground);
                if (moved && !awaiting) {
                    accept(n, x, y, z);
                }
            });
            positionTicks++;
            if (moved) {
                lastX = x;
                lastY = y;
                lastZ = z;
                positionTicks = 0;
            }
            if (rotated) {
                lastYaw = yaw;
                lastPitch = pitch;
            }
        }

        // ---- the server ---------------------------------------------------------------------------------------------

        /** {@code PlayerConnection}: a move, taken or (now and then) refused, back to the last one or halfway. */
        private void accept(long n, double x, double y, double z) {
            if ((events & SETBACK) == 0 || --setbackIn > 0) {
                ax = x;
                ay = y;
                az = z;
                return;
            }
            setbackIn = 10 + r.nextInt(40);
            double sx = ax;
            double sz = az;
            if (y == ay && r.nextBoolean()) {
                double hx = (ax + x) * 0.5D;
                double hz = (az + z) * 0.5D;
                if (world.getCollidingBoundingBoxes(v, AxisAlignedBB.getBoundingBox(hx - 0.3D, y, hz - 0.3D, hx + 0.3D,
                        y + 1.8D, hz + 0.3D)).isEmpty()) {
                    sx = hx;
                    sz = hz;
                }
            }
            awaiting = true;
            teleport(n, sx, ay, sz, 0);
        }

        /** An {@code S08} with the client's own look, through ViaRewind. */
        private void teleport(long n, double x, double y, double z, int relative) {
            ctx.serverPlayerPosLook(n, x, y, z, 0.0F, 0.0F,
                    relative | PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH);
            double tx = (relative & 1) != 0 ? x + sentX : x;
            double ty = (relative & 2) != 0 ? y + sentY : y;
            double tz = (relative & 4) != 0 ? z + sentZ : z;
            boolean ground = sentGround;
            written.add(c -> {
                c.teleportKeepingLook(tx, ty + (double) 1.62F, tz);
                double cx = c.posX;
                double cy = c.feet();
                double cz = c.posZ;
                float yaw = c.rotationYaw;
                float pitch = c.rotationPitch;
                recent.append(String.format(Locale.ROOT, " S08 %s %s %s", tx, ty, tz));
                out.add(m -> {
                    sentX = cx;
                    sentY = cy;
                    sentZ = cz;
                    ctx.clientFlying(m, true, cx, cy, cz, true, yaw, pitch, ground);
                    awaiting = false;
                    ax = cx;
                    ay = cy;
                    az = cz;
                });
            });
        }

        private void serverTick(long n) {
            boolean before = r.nextBoolean();
            if (before) {
                happen(n);
            }
            short id = nextId--;
            ctx.serverTransaction(n, 0, id, false);
            written.add(c -> out.add(m -> ctx.clientTransaction(m, 0, id, true)));
            if (sprint != echoed) {
                echoed = sprint;
                boolean flag = sprint;
                ctx.serverSelfFlags(n, flag ? 8 : 0);
                written.add(c -> {
                    c.serverFlags(flag);
                    recent.append(" S1C ").append(flag);
                });
            }
            if (sprint != speedSprint || speedDirty) {
                movementSpeed(n);
            }
            if (!before) {
                happen(n + (r.nextBoolean() ? 1_000L : TICK / 3));
            }
        }

        private void movementSpeed(long n) {
            speedSprint = sprint;
            speedDirty = false;
            List<AttributeModifier> list = new ArrayList<>();
            if (speed >= 0) {
                list.add(new AttributeModifier(new UUID(VanillaClient17Test.SPEED_MOST,
                        VanillaClient17Test.SPEED_LEAST), "speed", 0.20000000298023224D * (speed + 1), 2));
            }
            if (slowness >= 0) {
                list.add(new AttributeModifier(new UUID(VanillaClient17Test.SLOW_MOST, VanillaClient17Test.SLOW_LEAST),
                        "slowness", -0.15000000596046448D * (slowness + 1), 2));
            }
            if (sprint) {
                list.add(new AttributeModifier(new UUID(SPRINT_MOST, SPRINT_LEAST), "sprint", 0.30000001192092896D, 2));
            }
            ctx.serverMovementSpeed(n, 0.10000000149011612D,
                    list.stream().mapToLong(m -> m.getID().getMostSignificantBits()).toArray(),
                    list.stream().mapToLong(m -> m.getID().getLeastSignificantBits()).toArray(),
                    list.stream().mapToDouble(AttributeModifier::getAmount).toArray(),
                    list.stream().mapToInt(AttributeModifier::getOperation).toArray());
            written.add(c -> {
                c.serverMovementSpeed(list);
                recent.append(" S20 ").append(list.size());
            });
        }

        private void effect(long n, int id, int old, int amplifier) {
            if (old >= 0) {
                ctx.serverRemoveEntityEffect(n, VanillaClient17Test.SELF, id);
                written.add(c -> c.removePotionEffect(id));
            }
            if (amplifier >= 0) {
                ctx.serverEntityEffect(n, VanillaClient17Test.SELF, id, amplifier);
                written.add(c -> c.addPotionEffect(new PotionEffect(id, 1_000_000, amplifier)));
            }
            written.add(c -> recent.append(" S1D ").append(id).append(':').append(amplifier));
        }

        /** What the server does this tick besides its echoes. */
        private void happen(long n) {
            if ((events & KNOCK) != 0 && r.nextInt(15) == 0) {
                for (int k = r.nextInt(5) == 0 ? 2 : 1; k > 0; k--) {
                    double a = r.nextDouble() * Math.PI * 2.0D;
                    double h = r.nextInt(4) == 0 ? r.nextDouble() * 1.5D : 0.4D + 0.5D * r.nextInt(2);
                    int x = (int) (Math.cos(a) * h * 8000.0D);
                    int y = (int) (0.4000000059604645D * 8000.0D);
                    int z = (int) (Math.sin(a) * h * 8000.0D);
                    ctx.serverEntityVelocity(n, VanillaClient17Test.SELF, x, y, z);
                    written.add(c -> {
                        c.motionX = (double) x / 8000.0D;
                        c.motionY = (double) y / 8000.0D;
                        c.motionZ = (double) z / 8000.0D;
                        recent.append(" S12");
                    });
                }
            }
            if ((events & EXPLODE) != 0 && r.nextInt(20) == 0) {
                float x = (r.nextFloat() - 0.5F) * 2.0F;
                float y = r.nextFloat() * 0.8F;
                float z = (r.nextFloat() - 0.5F) * 2.0F;
                ctx.serverExplosion(n, x, y, z);
                written.add(c -> {
                    c.motionX += (double) x;
                    c.motionY += (double) y;
                    c.motionZ += (double) z;
                    recent.append(" S27");
                });
            }
            if ((events & EFFECTS) != 0 && r.nextInt(12) == 0) {
                int amplifier = r.nextInt(3) - 1;
                switch (r.nextInt(4)) {
                    case 0:
                        speedDirty = speed != amplifier;
                        speed = amplifier;
                        break;
                    case 1:
                        speedDirty = slowness != amplifier;
                        slowness = amplifier;
                        break;
                    case 2:
                        effect(n, 8, jumpBoost, amplifier);
                        jumpBoost = amplifier;
                        break;
                    default:
                        effect(n, 15, blindness, amplifier);
                        blindness = amplifier;
                }
            }
            if ((events & HUNGER) != 0 && r.nextInt(20) == 0) {
                int food = r.nextBoolean() ? 6 : 7 + r.nextInt(14);
                ctx.serverHealth(n, 20.0F, food);
                written.add(c -> c.food = food);
            }
            if ((events & RELATIVE) != 0 && !awaiting && r.nextInt(40) == 0) {
                int rel = r.nextInt(3) == 0 ? 1 + r.nextInt(7) : 7;
                teleport(n, (rel & 1) != 0 ? r.nextInt(3) - 1 : ax, (rel & 2) != 0 ? r.nextInt(3) : ay + 1.0D,
                        (rel & 4) != 0 ? r.nextInt(3) - 1 : az, rel);
            }
        }
    }
}
