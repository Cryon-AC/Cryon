package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.LegacyBlocks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import net.minecraft.entity.SharedMonsterAttributes;
import net.minecraft.init.Bootstrap;
import net.minecraft.potion.Potion;
import net.minecraft.potion.PotionEffect;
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
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * The 1.7.10 physics oracle ({@code docs/PHYSICS-ORACLE.md}): the scenarios of the 1.8.8 oracle, each 1.8 block sent
 * as ViaRewind sends it to a 1.7 client ({@link LegacyBlocks#map}), run through vanilla 1.7.10's own movement code
 * ({@link VanillaPlayer17} in a {@link VanillaWorld17}) and through {@link PlayerPhysics} with its 1.7 branch on the
 * same blocks. Feet position, motion and onGround are compared after every tick; a difference above
 * {@link #TOLERANCE} on a tick the model did not mark uncertain is a mismatch, and the model is put back on vanilla's
 * state. Depth Strider scenarios are left out: 1.7 has no such enchantment.
 */
class PhysicsOracle17Test {

    static final double TOLERANCE = 1.0E-9;
    static final int SEEDS = Integer.getInteger("oracle.seeds", 12);
    static final int TICKS = Integer.getInteger("oracle.ticks", 600);
    static final String ONLY = System.getProperty("oracle.only", "");

    /** Scenarios with a known, explained difference (name -> reason); they are reported but do not fail. */
    static final Map<String, String> KNOWN = new HashMap<>();

    private static final List<Result> RESULTS = Collections.synchronizedList(new ArrayList<>());

    @BeforeAll
    static void bootstrap() {
        Bootstrap.func_151354_b();
    }

    static Stream<Scenario> scenarios17() {
        return Scenario.all().stream().filter(s -> s.depthStrider == 0)
                .filter(s -> ONLY.isEmpty() || s.name.equals(ONLY));
    }

    @TestFactory
    Stream<DynamicTest> scenarios() {
        return scenarios17().map(s -> DynamicTest.dynamicTest(s.name, () -> {
            Result r = new Result(s.name);
            for (int seed = 0; seed < SEEDS; seed++) {
                run(s, seed, TICKS, r, null);
            }
            RESULTS.add(r);
            if (r.mismatches > 0 && !KNOWN.containsKey(s.name)) {
                fail(r.mismatches + " of " + r.ticks + " ticks differ from vanilla 1.7.10, first:\n" + r.first());
            }
        }));
    }

    /**
     * The oracle must be able to fail: the 1.8 model (no 1.7 branch: its step height, step variants and sneak gate,
     * its fly speed) has to be caught, and so must a walk speed 1E-6 too high.
     */
    @TestFactory
    Stream<DynamicTest> wrongModelsAreCaught() {
        Map<String, Consumer<PlayerPhysics>> wrong = new LinkedHashMap<>();
        for (String n : new String[]{"stairs-slabs", "flying", "water"}) {
            wrong.put(n, p -> p.legacy = false);
        }
        wrong.put("stone", p -> p.moveSpeed += 1.0E-6F);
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

    /** The core's view: the states ViaRewind sends a 1.7 client, air elsewhere, the 1.7 branch on. */
    static final class States implements BlockStates {
        final Map<Long, Integer> set = new HashMap<>();
        /** The 1.8 states the server holds (what ViaRewind maps), for a predictor that maps them itself. */
        final Map<Long, Integer> server = new HashMap<>();
        /** Set to drop the 1.7 branch (sabotage). */
        boolean legacy = true;

        static long key(int x, int y, int z) {
            return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (long) y & 0xFFF;
        }

        @Override
        public int state(int x, int y, int z) {
            Integer s = set.get(key(x, y, z));
            return s == null ? 0 : s;
        }

        @Override
        public boolean legacy() {
            return legacy;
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
        final List<String> examples = new ArrayList<>();

        Result(String name) {
            this.name = name;
        }

        String first() {
            return examples.isEmpty() ? "" : examples.get(0);
        }
    }

    static void run(Scenario s, int seed, int ticks, Result result, Consumer<PlayerPhysics> sabotage) {
        Random r = new Random(s.name.hashCode() * 31L + seed);
        VanillaWorld17 world = new VanillaWorld17();
        States states = new States();
        VanillaPlayer17 v = setUp(s, r, world, states);
        Scenario.Keys keys = s.new Keys(r);

        PlayerPhysics p = new PlayerPhysics();
        p.x = v.posX;
        p.y = v.feet();
        p.z = v.posZ;
        p.flying = s.flying;
        p.flySpeed = v.capabilities.getFlySpeed();
        p.jumpBoost = s.jumpBoost >= 0 ? s.jumpBoost + 1 : 0;
        boolean lastSprint = false;
        StringBuilder trail = new StringBuilder();
        for (int t = 0; t < ticks; t++) {
            Scenario.Input in = keys.next(v.posX, v.posZ);
            v.rotationYaw = in.yaw;
            v.forwardKey = in.forward;
            v.strafeKey = in.strafe;
            v.jumpKey = in.jump;
            v.sneakKey = in.sneak;
            v.usingItem = in.using;
            v.sprintKey = in.sprint;
            String before = state(v);

            v.tick();
            p.yaw = in.yaw;
            p.sprinting = v.isSprinting();
            p.airSprinting = lastSprint;
            p.sneaking = in.sneak;
            p.moveSpeed = (float) v.getEntityAttribute(SharedMonsterAttributes.movementSpeed).getAttributeValue();
            if (sabotage != null) {
                sabotage.accept(p);
            }
            states.legacy = p.legacy || sabotage == null;
            p.tick(states, in.forward, in.strafe, in.jump, in.using);
            lastSprint = v.isSprinting();

            result.ticks++;
            double dPos = Math.max(Math.abs(v.posX - p.x), Math.max(Math.abs(v.feet() - p.y), Math.abs(v.posZ - p.z)));
            double dMot = Math.max(Math.abs(v.motionX - p.motionX),
                    Math.max(Math.abs(v.motionY - p.motionY), Math.abs(v.motionZ - p.motionZ)));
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
                                seed, t, in, before, state(v), state(p), around(states, v), trail));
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

    /**
     * Builds the scenario's blocks (as ViaRewind maps them) into both worlds and places vanilla's player at the start,
     * at rest, with the scenario's flight, speed attributes and Jump Boost.
     */
    static VanillaPlayer17 setUp(Scenario s, Random r, VanillaWorld17 world, States states) {
        s.layout.build((x, y, z, id, data) -> {
            states.server.put(States.key(x, y, z), id << 4 | data & 15);
            int st = LegacyBlocks.map(id << 4 | data & 15);
            int placed = world.set(x, y, z, st >>> 4, st & 15);
            states.set.put(States.key(x, y, z), placed == st >>> 4 ? st : placed << 4);
        }, r);
        VanillaPlayer17 v = new VanillaPlayer17(world);
        v.place(s.startX, s.startY, s.startZ);
        v.motionX = 0.0D;
        v.motionY = 0.0D;
        v.motionZ = 0.0D;
        v.onGround = false;
        v.capabilities.isFlying = s.flying;
        v.capabilities.allowFlying = s.flying;
        if (s.speed >= 0) {
            Potion.moveSpeed.applyAttributesModifiersToEntity(v, v.getAttributeMap(), s.speed);
        }
        if (s.slowness >= 0) {
            Potion.moveSlowdown.applyAttributesModifiersToEntity(v, v.getAttributeMap(), s.slowness);
        }
        if (s.jumpBoost >= 0) {
            v.addPotionEffect(new PotionEffect(Potion.jump.id, 1_000_000, s.jumpBoost));
        }
        return v;
    }

    static void resync(PlayerPhysics p, VanillaPlayer17 v) {
        p.x = v.posX;
        p.y = v.feet();
        p.z = v.posZ;
        p.motionX = v.motionX;
        p.motionY = v.motionY;
        p.motionZ = v.motionZ;
        p.onGround = v.onGround;
        p.collidedHorizontally = v.isCollidedHorizontally;
        p.inWeb = v.inWeb();
        p.jumpTicks = v.jumpTicks();
        p.inWater = v.inWater();
        p.ySize = v.ySize;
    }

    static String state(VanillaPlayer17 v) {
        return String.format(Locale.ROOT, "feet %s %s %s mot %s %s %s ground %b web %b water %b ySize %s",
                v.posX, v.feet(), v.posZ, v.motionX, v.motionY, v.motionZ, v.onGround, v.inWeb(), v.inWater(), v.ySize);
    }

    static String state(PlayerPhysics p) {
        return String.format(Locale.ROOT, "feet %s %s %s mot %s %s %s ground %b web %b water %b lava %b ladder %b",
                p.x, p.y, p.z, p.motionX, p.motionY, p.motionZ, p.onGround, p.inWeb, p.inWater, p.inLava, p.onLadder);
    }

    static String around(States s, VanillaPlayer17 v) {
        StringBuilder sb = new StringBuilder();
        int x0 = (int) Math.floor(v.posX - 1.3);
        int y0 = (int) Math.floor(v.feet() - 1.0);
        int z0 = (int) Math.floor(v.posZ - 1.3);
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
        StringBuilder md = new StringBuilder();
        md.append("# Physics oracle, 1.7.10\n\n")
                .append(String.format(Locale.ROOT, "Vanilla 1.7.10 movement vs `PlayerPhysics` (1.7 branch, blocks as "
                        + "ViaRewind sends them), %d seeds x %d ticks per scenario, tolerance %.0e.%n%n", SEEDS, TICKS,
                        TOLERANCE))
                .append("| Scenario | Ticks | Exact | Mismatches | Uncertain | Max pos error | Max motion error |\n")
                .append("|---|---:|---:|---:|---:|---:|---:|\n");
        List<Result> sorted = new ArrayList<>();
        for (Scenario s : Scenario.all()) {
            for (Result r : RESULTS) {
                if (r.name.equals(s.name)) {
                    sorted.add(r);
                }
            }
        }
        for (Result r : sorted) {
            md.append(String.format(Locale.ROOT, "| %s%s | %d | %d | %d | %d | %.3g | %.3g |%n", r.name,
                    KNOWN.containsKey(r.name) ? " (known)" : "", r.ticks, r.exact, r.mismatches, r.uncertain,
                    r.maxPos, r.maxMotion));
        }
        for (Result r : sorted) {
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
