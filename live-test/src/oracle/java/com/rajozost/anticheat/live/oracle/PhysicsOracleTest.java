package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.self.ClientBorder;
import net.minecraft.server.DispenserRegistry;
import net.minecraft.server.Enchantment;
import net.minecraft.server.GenericAttributes;
import net.minecraft.server.ItemStack;
import net.minecraft.server.Items;
import net.minecraft.server.MobEffect;
import net.minecraft.server.MobEffectList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Physics oracle ({@code docs/PHYSICS-ORACLE.md}): every scenario runs the same keys through vanilla 1.8.8's own
 * movement code ({@link VanillaPlayer} in a {@link VanillaWorld}) and through the core's {@link PlayerPhysics} on the
 * same blocks, and compares position, motion and onGround after every tick. A difference above {@link #TOLERANCE} on
 * a tick the model did not mark uncertain is a mismatch; the model is then put back on vanilla's state and goes on, so
 * one mistake is counted once, not for every tick after it.
 */
class PhysicsOracleTest {

    static final double TOLERANCE = 1.0E-9;
    static final int SEEDS = Integer.getInteger("oracle.seeds", 12);
    static final int TICKS = Integer.getInteger("oracle.ticks", 600);
    static final String ONLY = System.getProperty("oracle.only", "");

    /** Scenarios with a known, explained difference (name -> reason); they are reported but do not fail. */
    static final Map<String, String> KNOWN = new HashMap<>();

    static final String[] FEATURES = {"water", "lava", "ladder", "web", "wall", "step", "edge", "bounce", "slippery",
            "soul sand", "air", "world border"};

    private static final List<Result> RESULTS = Collections.synchronizedList(new ArrayList<>());

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    @TestFactory
    Stream<DynamicTest> scenarios() {
        return Scenario.all().stream()
                .filter(s -> ONLY.isEmpty() || s.name.equals(ONLY))
                .map(s -> DynamicTest.dynamicTest(s.name, () -> {
                    Result r = new Result(s.name);
                    for (int seed = 0; seed < SEEDS; seed++) {
                        run(s, seed, TICKS, r, null);
                    }
                    RESULTS.add(r);
                    if (r.mismatches > 0 && !KNOWN.containsKey(s.name)) {
                        fail(r.mismatches + " of " + r.ticks + " ticks differ from vanilla, first:\n" + r.first());
                    }
                }));
    }

    /**
     * The core's view of the same blocks: the states as the client is sent them, air elsewhere; the world border as
     * {@link ClientBorder} follows it from the {@code S44} and the positions (as {@code BukkitPredictionWorld}).
     */
    static final class States implements BlockStates {
        final Map<Long, Integer> set = new HashMap<>();
        ClientBorder border;
        int inside = ClientBorder.OUTSIDE;
        final double[] bounds = new double[8];
        /** Sabotage: 1 the wall's stone read by every query (not only collision), 2 no wall. */
        int wrongBorder;

        static long key(int x, int y, int z) {
            return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (long) y & 0xFFF;
        }

        @Override
        public int state(int x, int y, int z) {
            if (wrongBorder == 1 && borderWall(x, z) == 1) {
                return 1 << 4;
            }
            Integer s = set.get(key(x, y, z));
            return s == null ? 0 : s;
        }

        @Override
        public int borderWall(int x, int z) {
            if (wrongBorder == 2) {
                return 0;
            }
            return inside == ClientBorder.NOT_KNOWN ? -1 : ClientBorder.wall(inside, bounds, x, z);
        }

        /** The client tick {@code t} starting at {@code x, z}. */
        void tick(int t, double x, double z) {
            if (border != null) {
                long nanos = (t + 1) * 50_000_000L;
                border.tick(nanos, 1L, true, x, z, false);
                inside = border.at(nanos, bounds);
            }
        }
    }

    static final class Result {
        final String name;
        int ticks;
        int exact;
        int mismatches;
        int uncertain;
        double maxPos;
        double maxMotion;
        /** Ticks that exercised each feature (vanilla's state): {@link #FEATURES}. */
        final int[] covered = new int[FEATURES.length];
        final List<String> examples = new ArrayList<>();

        Result(String name) {
            this.name = name;
        }

        String first() {
            return examples.isEmpty() ? "" : examples.get(0);
        }
    }

    /**
     * The oracle must be able to fail: a model with a walk speed 1E-6 too high, an ice slipperiness one float step
     * off, or no web slowdown has to be caught on the scenarios that exercise them.
     */
    @TestFactory
    Stream<DynamicTest> wrongModelsAreCaught() {
        Map<String, java.util.function.Consumer<PlayerPhysics>> wrong = new LinkedHashMap<>();
        wrong.put("stone", p -> p.moveSpeed += 1.0E-6F);
        wrong.put("flying", p -> p.flySpeed = Math.nextUp(p.flySpeed));
        wrong.put("slime", p -> p.jumpBoost = 1);
        wrong.put("ladder-shaft", p -> p.sneaking = !p.sneaking);
        return wrong.entrySet().stream().map(e -> DynamicTest.dynamicTest(e.getKey(), () -> {
            Scenario s = Scenario.all().stream().filter(x -> x.name.equals(e.getKey())).findFirst()
                    .orElseThrow(IllegalStateException::new);
            Result r = new Result(s.name);
            for (int seed = 0; seed < 2; seed++) {
                run(s, seed, 600, r, e.getValue());
            }
            if (r.mismatches == 0) {
                fail("a wrong model passed " + s.name);
            }
        }));
    }

    /**
     * The border's wall must matter, and only to collision: a model without it, or with its stone read by every query
     * (fluids, ladders, a fence's neighbours along it), is caught.
     */
    @TestFactory
    Stream<DynamicTest> wrongBordersAreCaught() {
        return Stream.of(new Object[]{"world-border", 2}, new Object[]{"world-border-outside", 2},
                new Object[]{"world-border", 1}, new Object[]{"world-border-fluids", 1}).map(c -> DynamicTest.dynamicTest(
                c[0] + (((Integer) c[1]) == 1 ? " (stone to every query)" : " (no wall)"), () -> {
                    Scenario s = Scenario.all().stream().filter(x -> x.name.equals(c[0])).findFirst()
                            .orElseThrow(IllegalStateException::new);
                    Result r = new Result(s.name);
                    for (int seed = 0; seed < 4; seed++) {
                        run(s, seed, 600, r, null, (Integer) c[1]);
                    }
                    System.out.println("wrong border " + c[1] + " on " + s.name + ": " + r.mismatches + " mismatches");
                    if (r.mismatches == 0) {
                        fail("a wrong border passed " + s.name);
                    }
                }));
    }

    static void run(Scenario s, int seed, int ticks, Result result,
                    java.util.function.Consumer<PlayerPhysics> sabotage) {
        run(s, seed, ticks, result, sabotage, 0);
    }

    static void run(Scenario s, int seed, int ticks, Result result,
                    java.util.function.Consumer<PlayerPhysics> sabotage, int wrongBorder) {
        Random r = new Random(s.name.hashCode() * 31L + seed);
        VanillaWorld world = new VanillaWorld();
        States states = new States();
        states.wrongBorder = wrongBorder;
        VanillaPlayer v = setUp(s, r, world, states);
        Scenario.Keys keys = s.new Keys(r);

        PlayerPhysics p = new PlayerPhysics();
        p.x = v.locX;
        p.y = v.locY;
        p.z = v.locZ;
        p.flying = s.flying;
        p.flySpeed = v.abilities.a();
        p.jumpBoost = s.jumpBoost >= 0 ? s.jumpBoost + 1 : 0;
        p.depthStrider = s.depthStrider;
        boolean lastSprint = false;
        StringBuilder trail = new StringBuilder();
        for (int t = 0; t < ticks; t++) {
            Scenario.Input in = keys.next(v.locX, v.locZ);
            v.yaw = in.yaw;
            v.forwardKey = in.forward;
            v.strafeKey = in.strafe;
            v.jumpKey = in.jump;
            v.sneakKey = in.sneak;
            v.usingItem = in.using;
            v.sprintKey = in.sprint;
            String before = state(v);
            double y0 = v.locY;
            double motY0 = v.motY;
            boolean ground0 = v.onGround;

            v.tick();
            // The sprint the client's onLivingUpdate decided before its move, and the speed it gave.
            p.yaw = in.yaw;
            p.sprinting = v.isSprinting();
            p.airSprinting = lastSprint;
            p.sneaking = in.sneak;
            p.moveSpeed = (float) v.getAttributeInstance(GenericAttributes.MOVEMENT_SPEED).getValue();
            if (sabotage != null) {
                sabotage.accept(p);
            }
            states.tick(t, p.x, p.z);
            p.tick(states, in.forward, in.strafe, in.jump, in.using);
            cover(result.covered, world, v, in, y0, motY0, ground0, p);
            result.covered[FEATURES.length - 1] += againstBorder(states, v) ? 1 : 0;
            lastSprint = v.isSprinting();

            result.ticks++;
            double dPos = Math.max(Math.abs(v.locX - p.x), Math.max(Math.abs(v.locY - p.y), Math.abs(v.locZ - p.z)));
            double dMot = Math.max(Math.abs(v.motX - p.motionX),
                    Math.max(Math.abs(v.motY - p.motionY), Math.abs(v.motZ - p.motionZ)));
            // The flags the next tick starts from count too: a cobweb or water the model alone saw changes nothing
            // until a later tick.
            boolean same = dPos <= TOLERANCE && dMot <= TOLERANCE && v.onGround == p.onGround
                    && v.inWeb() == p.inWeb && v.inWater() == p.inWater;
            if (p.uncertain) {
                result.uncertain++;
            } else {
                result.maxPos = Math.max(result.maxPos, dPos);
                result.maxMotion = Math.max(result.maxMotion, dMot);
                if (dPos == 0.0D && dMot == 0.0D && v.onGround == p.onGround) {
                    result.exact++;
                }
                if (!same) {
                    result.mismatches++;
                    if (result.examples.size() < 5) {
                        result.examples.add(String.format(Locale.ROOT,
                                "seed %d tick %d, %s%n  before  %s%n  vanilla %s%n  model   %s%n  blocks  %s%n  last    %s",
                                seed, t, in, before, state(v), state(p), around(world, states, v), trail));
                    }
                }
            }
            if (!same) {
                resync(p, v);
            }
            trail.setLength(0);
            trail.append(in);
        }
    }

    /** Counts which features vanilla's tick exercised ({@link #FEATURES}). */
    static void cover(int[] c, VanillaWorld w, VanillaPlayer v, Scenario.Input in, double y0, double motY0,
                      boolean ground0, PlayerPhysics p) {
        int i = 0;
        c[i++] += v.inWater() ? 1 : 0;
        c[i++] += v.ab() ? 1 : 0;
        c[i++] += v.k_() ? 1 : 0;
        c[i++] += v.inWeb() ? 1 : 0;
        c[i++] += v.positionChanged ? 1 : 0;
        c[i++] += ground0 && v.onGround && v.locY > y0 + 1.0E-9 ? 1 : 0;
        c[i++] += p.edged ? 1 : 0;
        net.minecraft.server.Block below = w.getType(new net.minecraft.server.BlockPosition(
                (int) Math.floor(v.locX), (int) Math.floor(v.getBoundingBox().b) - 1, (int) Math.floor(v.locZ)))
                .getBlock();
        // A slime bounce: falling before, rising after, on slime (a ladder or a wall climb turns the fall too).
        c[i++] += motY0 < 0.0D && v.motY > 0.0D && !in.jump && below instanceof net.minecraft.server.BlockSlime ? 1 : 0;
        c[i++] += v.onGround && below.frictionFactor != 0.6F ? 1 : 0;
        c[i++] += below == net.minecraft.server.Blocks.SOUL_SAND || w.getType(new net.minecraft.server.BlockPosition(
                (int) Math.floor(v.locX), (int) Math.floor(v.locY), (int) Math.floor(v.locZ))).getBlock()
                == net.minecraft.server.Blocks.SOUL_SAND ? 1 : 0;
        c[i] += !v.onGround && !v.inWater() && !v.ab() && !v.k_() ? 1 : 0;
    }

    /** Vanilla's player counted inside the border, its box against the border's wall. */
    static boolean againstBorder(States states, VanillaPlayer v) {
        if (states.border == null || v.aT()) {
            return false;
        }
        double e = 1.0E-7D;
        int x0 = PlayerPhysics.floor(v.locX - 0.3D - e);
        int x1 = PlayerPhysics.floor(v.locX + 0.3D + e);
        int z0 = PlayerPhysics.floor(v.locZ - 0.3D - e);
        int z1 = PlayerPhysics.floor(v.locZ + 0.3D + e);
        return states.borderWall(x0, z0) == 1 || states.borderWall(x0, z1) == 1 || states.borderWall(x1, z0) == 1
                || states.borderWall(x1, z1) == 1;
    }

    /**
     * Builds the scenario's blocks into both worlds and places vanilla's player at the start, at rest, with the
     * scenario's flight, speed attributes (as the client applies {@code S20}: addEffect changes attributes only on a
     * server), Jump Boost and Depth Strider boots. Draws the layout from {@code r} first, then the keys may follow.
     */
    static VanillaPlayer setUp(Scenario s, Random r, VanillaWorld world, States states) {
        s.layout.build((x, y, z, id, data) -> {
            int st = world.set(x, y, z, id, data);
            if (st >= 0) {
                states.set.put(States.key(x, y, z), st);
            }
        }, r);
        if (s.borderSize > 0.0D) {
            world.getWorldBorder().setCenter(s.borderX, s.borderZ);
            world.getWorldBorder().setSize(s.borderSize);
            states.border = new ClientBorder();
            states.border.border(ClientBorder.INITIALIZE, s.borderX, s.borderZ, s.borderSize, s.borderSize, 0L,
                    29999984, 0L, 0L);
        }
        VanillaPlayer v = new VanillaPlayer(world);
        v.setPositionRotation(s.startX, s.startY, s.startZ, 0.0F, 0.0F);
        v.motX = 0.0D;
        v.motY = 0.0D;
        v.motZ = 0.0D;
        v.onGround = false;
        v.abilities.isFlying = s.flying;
        v.abilities.canFly = s.flying;
        if (s.speed >= 0) {
            MobEffectList.FASTER_MOVEMENT.b(v, v.getAttributeMap(), s.speed);
        }
        if (s.slowness >= 0) {
            MobEffectList.SLOWER_MOVEMENT.b(v, v.getAttributeMap(), s.slowness);
        }
        if (s.jumpBoost >= 0) {
            v.addEffect(new MobEffect(MobEffectList.JUMP.id, 1_000_000, s.jumpBoost));
        }
        if (s.depthStrider > 0) {
            ItemStack boots = new ItemStack(Items.DIAMOND_BOOTS);
            boots.addEnchantment(Enchantment.DEPTH_STRIDER, s.depthStrider);
            v.inventory.armor[0] = boots;
        }
        return v;
    }

    /** Puts the model on vanilla's state after a difference. */
    static void resync(PlayerPhysics p, VanillaPlayer v) {
        p.x = v.locX;
        p.y = v.locY;
        p.z = v.locZ;
        p.motionX = v.motX;
        p.motionY = v.motY;
        p.motionZ = v.motZ;
        p.onGround = v.onGround;
        p.collidedHorizontally = v.positionChanged;
        p.inWeb = v.inWeb();
        p.jumpTicks = v.jumpTicks();
        p.inWater = v.inWater();
    }

    static String state(VanillaPlayer v) {
        return String.format(Locale.ROOT, "pos %s %s %s mot %s %s %s ground %b web %b water %b",
                v.locX, v.locY, v.locZ, v.motX, v.motY, v.motZ, v.onGround, v.inWeb(), v.inWater());
    }

    static String state(PlayerPhysics p) {
        return String.format(Locale.ROOT, "pos %s %s %s mot %s %s %s ground %b web %b water %b lava %b ladder %b",
                p.x, p.y, p.z, p.motionX, p.motionY, p.motionZ, p.onGround, p.inWeb, p.inWater, p.inLava, p.onLadder);
    }

    /** The non-air blocks within one block of the player's box, as {@code x,y,z=id:data}. */
    static String around(VanillaWorld w, States s, VanillaPlayer v) {
        StringBuilder sb = new StringBuilder();
        int x0 = (int) Math.floor(v.locX - 1.3);
        int y0 = (int) Math.floor(v.locY - 1.0);
        int z0 = (int) Math.floor(v.locZ - 1.3);
        for (int x = x0; x <= x0 + 3; x++) {
            for (int y = y0; y <= y0 + 3; y++) {
                for (int z = z0; z <= z0 + 3; z++) {
                    int st = s.state(x, y, z);
                    if (st != 0) {
                        sb.append(x).append(',').append(y).append(',').append(z).append('=')
                                .append(st >> 4).append(':').append(st & 15).append(' ');
                    }
                }
            }
        }
        return sb.toString();
    }

    @AfterAll
    static void report() throws IOException {
        Map<String, Result> byName = new LinkedHashMap<>();
        for (Scenario s : Scenario.all()) {
            for (Result r : RESULTS) {
                if (r.name.equals(s.name)) {
                    byName.put(s.name, r);
                }
            }
        }
        StringBuilder md = new StringBuilder();
        md.append("# Physics oracle\n\n")
                .append(String.format(Locale.ROOT, "Vanilla 1.8.8 movement vs `PlayerPhysics`, %d seeds x %d ticks "
                        + "per scenario, tolerance %.0e.%n%n", SEEDS, TICKS, TOLERANCE))
                .append("| Scenario | Ticks | Exact | Mismatches | Uncertain | Max pos error | Max motion error "
                        + "| Ticks that exercised |\n")
                .append("|---|---:|---:|---:|---:|---:|---:|---|\n");
        for (Result r : byName.values()) {
            StringBuilder cov = new StringBuilder();
            for (int i = 0; i < FEATURES.length; i++) {
                if (r.covered[i] > 0) {
                    cov.append(cov.length() == 0 ? "" : ", ").append(FEATURES[i]).append(' ').append(r.covered[i]);
                }
            }
            md.append(String.format(Locale.ROOT, "| %s%s | %d | %d | %d | %d | %.3g | %.3g | %s |%n", r.name,
                    KNOWN.containsKey(r.name) ? " (known)" : "", r.ticks, r.exact, r.mismatches, r.uncertain,
                    r.maxPos, r.maxMotion, cov));
        }
        for (Result r : byName.values()) {
            if (!r.examples.isEmpty()) {
                md.append("\n## ").append(r.name).append('\n');
                if (KNOWN.containsKey(r.name)) {
                    md.append('\n').append(KNOWN.get(r.name)).append('\n');
                }
                for (String e : r.examples) {
                    md.append("\n```\n").append(e).append("\n```\n");
                }
            }
        }
        System.out.println(md);
        String out = System.getProperty("oracle.report");
        if (out != null) {
            Path f = Paths.get(out);
            Files.createDirectories(f.getParent());
            Files.write(f, md.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
}
