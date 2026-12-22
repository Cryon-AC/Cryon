package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.check.vehicle.VehicleWorld;
import com.rajozost.anticheat.core.movement.vehicle.VehiclePhysics;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.network.protocol.Packet;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageSources;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.ticks.LevelTickAccess;
import sun.misc.Unsafe;

/**
 * A client's level as far as a ridden vehicle asks for one: blocks from {@link Terrain}, no other entities. Made without
 * its constructor, which wants registries that only a running game loads. The same blocks answer {@link VehicleWorld}.
 */
public final class VehicleLevel extends Level implements VehicleWorld {

    /** The blocks of a test world. */
    interface Terrain {
        BlockState at(int x, int y, int z);
    }

    private static final Unsafe UNSAFE;

    static {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            UNSAFE = (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private Terrain terrain;
    private WorldBorder border;
    private DimensionType type;
    private DamageSources damage;
    private Scoreboard scoreboard;
    private double slip;

    /** Never runs: see {@link #create}. */
    private VehicleLevel() {
        super(null, null, null, null, null, true, false, 0L, 0);
    }

    static VehicleLevel create(Terrain terrain, long seed) {
        try {
            VehicleLevel level = (VehicleLevel) UNSAFE.allocateInstance(VehicleLevel.class);
            level.terrain = terrain;
            level.border = new WorldBorder();
            level.scoreboard = new Scoreboard();
            level.type = new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0D, true, false, -64, 384,
                    384, BlockTags.INFINIBURN_OVERWORLD, null, 0.0F,
                    new DimensionType.MonsterSettings(false, false, ConstantInt.of(0), 0));
            level.damage = (DamageSources) UNSAFE.allocateInstance(DamageSources.class);
            DamageSource harmless = new DamageSource(Holder.direct(new DamageType("test", 0.0F)));
            for (Field f : DamageSources.class.getDeclaredFields()) {
                if (f.getType() == DamageSource.class) {
                    UNSAFE.putObject(level.damage, UNSAFE.objectFieldOffset(f), harmless);
                }
            }
            put(level, "random", RandomSource.create(seed));
            put(level, "threadSafeRandom", RandomSource.create(seed));
            Field client = Level.class.getDeclaredField("isClientSide");
            UNSAFE.putBoolean(level, UNSAFE.objectFieldOffset(client), true);
            return level;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void put(VehicleLevel level, String field, Object value) throws ReflectiveOperationException {
        UNSAFE.putObject(level, UNSAFE.objectFieldOffset(Level.class.getDeclaredField(field)), value);
    }

    // ---- what VehicleChecks asks ------------------------------------------------------------------------------------

    @Override
    public int look(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long acked) {
        int flags = 0;
        slip = 0.0D;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = (int) Math.floor(minX); x <= (int) Math.floor(maxX); x++) {
            for (int y = (int) Math.floor(minY); y <= (int) Math.floor(maxY); y++) {
                for (int z = (int) Math.floor(minZ); z <= (int) Math.floor(maxZ); z++) {
                    BlockState state = getBlockState(pos.set(x, y, z));
                    if (state.isAir()) {
                        continue;
                    }
                    if (!state.getFluidState().isEmpty()) {
                        flags |= state.getFluidState().is(FluidTags.LAVA) ? LAVA : WATER;
                    }
                    if (state.is(Blocks.SLIME_BLOCK) || state.is(Blocks.HONEY_BLOCK) || state.is(Blocks.COBWEB)) {
                        flags |= ODD;
                    }
                    if (!state.getCollisionShape(this, pos).isEmpty()) {
                        flags |= SOLID;
                        slip = Math.max(slip, state.getBlock().getFriction());
                    }
                }
            }
        }
        slip = Math.max(slip, VehiclePhysics.PLAIN_SLIP);
        return flags;
    }

    @Override
    public double slip() {
        return slip;
    }

    // ---- what the vehicle asks --------------------------------------------------------------------------------------

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return terrain.at(pos.getX(), pos.getY(), pos.getZ());
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public BlockGetter getChunkForCollisions(int x, int z) {
        return this;
    }

    @Override
    public boolean hasChunk(int x, int z) {
        return true;
    }

    @Override
    public List<VoxelShape> getEntityCollisions(Entity entity, AABB box) {
        return Collections.emptyList();
    }

    @Override
    public List<Entity> getEntities(Entity except, AABB box, Predicate<? super Entity> filter) {
        return Collections.emptyList();
    }

    @Override
    public <T extends Entity> List<T> getEntities(EntityTypeTest<Entity, T> test, AABB box,
                                                  Predicate<? super T> filter) {
        return Collections.emptyList();
    }

    @Override
    public WorldBorder getWorldBorder() {
        return border;
    }

    @Override
    public DimensionType dimensionType() {
        return type;
    }

    @Override
    public DamageSources damageSources() {
        return damage;
    }

    @Override
    public ProfilerFiller getProfiler() {
        return InactiveProfiler.INSTANCE;
    }

    @Override
    public long getGameTime() {
        return 0L;
    }

    @Override
    public boolean isRainingAt(BlockPos pos) {
        return false;
    }

    @Override
    public FeatureFlagSet enabledFeatures() {
        return FeatureFlags.DEFAULT_FLAGS;
    }

    @Override
    public void sendPacketToServer(Packet<?> packet) {
    }

    @Override
    public void playSeededSound(Player player, double x, double y, double z, Holder<SoundEvent> sound,
                                SoundSource source, float volume, float pitch, long seed) {
    }

    @Override
    public void playSeededSound(Player player, Entity entity, Holder<SoundEvent> sound, SoundSource source,
                                float volume, float pitch, long seed) {
    }

    @Override
    public void addParticle(ParticleOptions particle, double x, double y, double z, double dx, double dy, double dz) {
    }

    @Override
    public void gameEvent(GameEvent event, Vec3 pos, GameEvent.Context context) {
    }

    @Override
    public void levelEvent(Player player, int type, BlockPos pos, int data) {
    }

    // ---- never asked ------------------------------------------------------------------------------------------------

    private static UnsupportedOperationException unused() {
        return new UnsupportedOperationException("not part of a vehicle's tick");
    }

    @Override
    public void sendBlockUpdated(BlockPos pos, BlockState before, BlockState after, int flags) {
    }

    @Override
    public String gatherChunkSourceStats() {
        return "";
    }

    @Override
    public Entity getEntity(int id) {
        return null;
    }

    @Override
    public MapItemSavedData getMapData(String name) {
        return null;
    }

    @Override
    public void setMapData(String name, MapItemSavedData data) {
    }

    @Override
    public int getFreeMapId() {
        return 0;
    }

    @Override
    public void destroyBlockProgress(int breaker, BlockPos pos, int progress) {
    }

    @Override
    public Scoreboard getScoreboard() {
        return scoreboard;
    }

    @Override
    public RecipeManager getRecipeManager() {
        throw unused();
    }

    @Override
    protected LevelEntityGetter<Entity> getEntities() {
        throw unused();
    }

    @Override
    public LevelTickAccess<net.minecraft.world.level.block.Block> getBlockTicks() {
        throw unused();
    }

    @Override
    public LevelTickAccess<Fluid> getFluidTicks() {
        throw unused();
    }

    @Override
    public ChunkSource getChunkSource() {
        throw unused();
    }

    @Override
    public List<? extends Player> players() {
        return Collections.emptyList();
    }

    @Override
    public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) {
        throw unused();
    }

    @Override
    public float getShade(Direction direction, boolean shade) {
        return 1.0F;
    }
}
