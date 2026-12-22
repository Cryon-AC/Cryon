package com.rajozost.anticheat.live.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.live.oracle.VehicleRide.Mount;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Mojang's own boat, horse, pig and strider (1.20.1) with a player steering, against VehicleA-C: whatever the ground,
 * the keys, the latency, knockback and corrections, no move may fail. {@code docs/checks/vehicle.md}.
 */
class VehicleOracleTest {

    private static final int SEEDS = Integer.getInteger("oracle.seeds", 40);
    private static final int TICKS = Integer.getInteger("oracle.ticks", 3000);

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // Tags come from the data pack a server sends; without these water is no water to an entity.
        BuiltInRegistries.FLUID.bindTags(Map.of(
                FluidTags.WATER, List.of(holder(Fluids.WATER), holder(Fluids.FLOWING_WATER)),
                FluidTags.LAVA, List.of(holder(Fluids.LAVA), holder(Fluids.FLOWING_LAVA))));
    }

    private static Holder<Fluid> holder(Fluid fluid) {
        return BuiltInRegistries.FLUID.wrapAsHolder(fluid);
    }

    /** Patches of ground of every kind at changing heights, pools and streams, walls and cliffs. */
    private static VehicleLevel.Terrain terrain(long seed, boolean lava) {
        Block[] ground = {Blocks.STONE, Blocks.GRASS_BLOCK, Blocks.ICE, Blocks.PACKED_ICE, Blocks.BLUE_ICE,
                Blocks.SOUL_SAND, Blocks.STONE_SLAB, Blocks.OAK_FENCE, Blocks.SLIME_BLOCK, Blocks.HONEY_BLOCK};
        BlockState air = Blocks.AIR.defaultBlockState();
        Block fluid = lava ? Blocks.LAVA : Blocks.WATER;
        return (x, y, z) -> {
            int px = Math.floorDiv(x, 9);
            int pz = Math.floorDiv(z, 9);
            long h = (px * 341873128712L + pz * 132897987541L + seed) * 0x5DEECE66DL;
            h ^= h >>> 29;
            h *= 0x9E3779B97F4A7C15L;
            h ^= h >>> 32;
            int kind = (int) (h & 15);
            int rise = (int) (h >>> 8 & 7);
            int top = 60 + (seed % 3 == 2 ? 6 : 1) * (rise == 0 ? 12 : rise <= 2 ? 3 : rise <= 4 ? 1 : 0);
            if (kind >= ground.length) {
                // A pool or stream: level 0 is a source, 1 to 7 flow down along x.
                int depth = (int) (h >>> 12 & 3);
                if (y > 60 || y <= 60 - 1 - depth) {
                    return y > 60 ? air : Blocks.STONE.defaultBlockState();
                }
                int step = kind >= 13 && y == 60 ? Math.min(7, Math.floorMod(x, 9)) : 0;
                return fluid.defaultBlockState().setValue(LiquidBlock.LEVEL, step);
            }
            return y > top ? air : y == top ? ground[kind].defaultBlockState() : Blocks.STONE.defaultBlockState();
        };
    }

    /** One kind of ground without an obstacle: a boat takes no step. */
    private static VehicleLevel.Terrain plain(BlockState ground) {
        BlockState air = Blocks.AIR.defaultBlockState();
        return (x, y, z) -> y > 60 ? air : ground;
    }

    @ParameterizedTest
    @EnumSource(Mount.class)
    void vanillaNeverFails(Mount mount) {
        long judged = 0;
        long air = 0;
        for (int seed = 0; seed < SEEDS; seed++) {
            Random random = new Random(seed + 7777);
            VehicleLevel level = VehicleLevel.create(terrain(seed, mount == Mount.STRIDER && seed % 4 != 0), seed);
            VehicleRide ride = new VehicleRide(mount, level, random.nextInt(200), 75.0D, random.nextInt(200),
                    seed % 7, random);
            for (int t = 0; t < TICKS; t++) {
                ride.tick();
                for (CheckType type : new CheckType[]{CheckType.VEHICLE_A, CheckType.VEHICLE_B, CheckType.VEHICLE_C}) {
                    assertEquals(0, ride.checks.failures(type), type.id() + " failed a vanilla " + mount + ", seed "
                            + seed + " tick " + t + " " + ride.vehicle.position() + " " + ride.violations);
                }
            }
            judged += ride.checks.judged();
            air += ride.checks.judgedAir();
        }
        System.out.println("[vehicle-oracle] " + mount + ": " + judged + " moves judged, " + air + " in free air, 0 failed");
        assertTrue(judged > (long) SEEDS * TICKS / 4, "judged " + judged);
        assertTrue(air > SEEDS, "in free air " + air);
    }

    /** A vehicle cheat, as clients do it: the motion is written over before the vehicle's tick. */
    enum Cheat {
        BOAT_HOVER(Mount.BOAT, CheckType.VEHICLE_A, v -> v.setDeltaMovement(v.getDeltaMovement().x, 0.04D,
                v.getDeltaMovement().z)),
        BOAT_GLIDE(Mount.BOAT, CheckType.VEHICLE_A, v -> v.setDeltaMovement(v.getDeltaMovement().x, 0.02D,
                v.getDeltaMovement().z)),
        BOAT_UP(Mount.BOAT, CheckType.VEHICLE_A, v -> v.setDeltaMovement(v.getDeltaMovement().x, 0.34D,
                v.getDeltaMovement().z)),
        BOAT_SPEED(Mount.BOAT, CheckType.VEHICLE_B, v -> forward(v, 1.0D)),
        BOAT_SLOW_SPEED(Mount.BOAT, CheckType.VEHICLE_B, v -> forward(v, 0.6D)),
        HORSE_HOVER(Mount.HORSE, CheckType.VEHICLE_A, v -> v.setDeltaMovement(v.getDeltaMovement().x, 0.0D,
                v.getDeltaMovement().z)),
        HORSE_UP(Mount.HORSE, CheckType.VEHICLE_A, v -> v.setDeltaMovement(v.getDeltaMovement().x, 0.5D,
                v.getDeltaMovement().z)),
        HORSE_SPEED(Mount.HORSE, CheckType.VEHICLE_B, v -> forward(v, 1.5D)),
        HORSE_PUSH(Mount.HORSE, CheckType.VEHICLE_B, v -> v.setDeltaMovement(v.getDeltaMovement()
                .multiply(1.6D, 1.0D, 1.6D))),
        PIG_SPEED(Mount.PIG, CheckType.VEHICLE_B, v -> forward(v, 0.6D)),
        STRIDER_SPEED(Mount.STRIDER, CheckType.VEHICLE_B, v -> forward(v, 0.6D)),
        PIG_FLY(Mount.PIG, CheckType.VEHICLE_A, v -> v.setDeltaMovement(v.getDeltaMovement().x, 0.3D,
                v.getDeltaMovement().z)),
        SPLIT(Mount.BOAT, CheckType.VEHICLE_C, v -> { }),
        IGNORE(Mount.HORSE, CheckType.VEHICLE_C, v -> { });

        final Mount mount;
        final CheckType check;
        final Consumer<Entity> motion;

        Cheat(Mount mount, CheckType check, Consumer<Entity> motion) {
            this.mount = mount;
            this.check = check;
            this.motion = motion;
        }

        private static void forward(Entity v, double speed) {
            double rad = Math.toRadians(v.getYRot());
            v.setDeltaMovement(-Math.sin(rad) * speed, v.getDeltaMovement().y, Math.cos(rad) * speed);
        }
    }

    /** Each cheat, over the same ground with the same server, is reported within ten seconds in every world. */
    @ParameterizedTest
    @EnumSource(Cheat.class)
    void cheatIsCaught(Cheat cheat) {
        Block[] grounds = cheat.mount == Mount.BOAT ? new Block[]{Blocks.STONE, Blocks.WATER, Blocks.SOUL_SAND}
                : cheat.mount == Mount.STRIDER ? new Block[]{Blocks.LAVA, Blocks.NETHERRACK}
                : new Block[]{Blocks.STONE, Blocks.GRASS_BLOCK, Blocks.SOUL_SAND};
        int slowest = 0;
        for (int seed = 0; seed < 20; seed++) {
            Random random = new Random(seed);
            VehicleLevel level = VehicleLevel.create(plain(grounds[seed % grounds.length].defaultBlockState()), seed);
            // Those that fly start in the air, the others on the ground.
            boolean flies = cheat.check == CheckType.VEHICLE_A;
            VehicleRide ride = new VehicleRide(cheat.mount, level, random.nextInt(200), flies ? 90.0D : 60.9D,
                    random.nextInt(200), seed % 7, random);
            for (int t = 0; t < (flies ? 10 : 100); t++) {
                ride.tick();
            }
            assertEquals(0, ride.violations.size(), "before the cheat");
            ride.cheat = cheat.motion;
            ride.movesPerTick = cheat == Cheat.SPLIT ? 2 : 1;
            ride.ignoresServer = cheat == Cheat.IGNORE;
            int t = 0;
            while (ride.checks.violations(cheat.check) == 0) {
                assertTrue(++t <= 200, cheat + " not reported, seed " + seed + ": " + ride.violations);
                ride.putsBack = cheat == Cheat.IGNORE && t % 20 == 1;
                ride.tick();
            }
            slowest = Math.max(slowest, t);
        }
        System.out.println("[vehicle-oracle] " + cheat + ": " + cheat.check.id() + " after " + slowest
                + " ticks at most");
    }
}
