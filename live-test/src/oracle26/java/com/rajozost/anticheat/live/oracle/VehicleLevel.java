package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.check.vehicle.VehicleWorld;
import com.rajozost.anticheat.core.movement.vehicle.VehiclePhysics;
import com.mojang.serialization.Lifecycle;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.particles.ExplosionParticleInfo;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.clock.ClockManager;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageSources;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.pig.PigSoundVariant;
import net.minecraft.world.entity.animal.pig.PigSoundVariants;
import net.minecraft.world.entity.animal.pig.PigVariant;
import net.minecraft.world.entity.animal.pig.PigVariants;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.crafting.RecipeAccess;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.level.storage.LevelData;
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

    private static final int LOWEST = -64;
    private static final int SECTIONS = 24;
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
    private DamageSources damage;
    private Scoreboard scoreboard;
    private TickRateManager rate;
    private EnvironmentAttributeSystem attributes;
    private RegistryAccess registries;
    private ChunkAccess chunk;
    private double slip;

    /** Never runs: see {@link #create}. */
    private VehicleLevel() {
        super(null, null, null, null, true, 0);
    }

    static VehicleLevel create(Terrain terrain, long seed) {
        try {
            VehicleLevel level = (VehicleLevel) UNSAFE.allocateInstance(VehicleLevel.class);
            level.terrain = terrain;
            level.border = new WorldBorder();
            level.scoreboard = new Scoreboard();
            level.rate = new TickRateManager();
            level.attributes = EnvironmentAttributeSystem.builder().build();
            level.registries = new RegistryAccess.ImmutableRegistryAccess(List.of(
                    one(Registries.PIG_VARIANT, PigVariants.DEFAULT, PigVariant.class),
                    one(Registries.PIG_SOUND_VARIANT, PigSoundVariants.CLASSIC, PigSoundVariant.class)));
            // Entities ask their chunk's sections only whether there is any fluid.
            LevelChunkSection wet = (LevelChunkSection) UNSAFE.allocateInstance(LevelChunkSection.class);
            UNSAFE.putShort(wet, UNSAFE.objectFieldOffset(LevelChunkSection.class.getDeclaredField("fluidCount")),
                    (short) 1);
            LevelChunkSection[] sections = new LevelChunkSection[SECTIONS];
            Arrays.fill(sections, wet);
            level.chunk = (ChunkAccess) UNSAFE.allocateInstance(LevelChunk.class);
            UNSAFE.putObject(level.chunk, UNSAFE.objectFieldOffset(ChunkAccess.class.getDeclaredField("sections")),
                    sections);
            UNSAFE.putObject(level.chunk, UNSAFE.objectFieldOffset(
                    ChunkAccess.class.getDeclaredField("levelHeightAccessor")), level);
            level.damage = (DamageSources) UNSAFE.allocateInstance(DamageSources.class);
            DamageSource harmless = new DamageSource(Holder.direct(new DamageType("test", 0.0F)));
            for (Field f : DamageSources.class.getDeclaredFields()) {
                if (f.getType() == DamageSource.class) {
                    UNSAFE.putObject(level.damage, UNSAFE.objectFieldOffset(f), harmless);
                }
            }
            put(level, "random", RandomSource.create(seed));
            put(level, "soundSeedGenerator", RandomSource.create(seed));
            Field client = Level.class.getDeclaredField("isClientSide");
            UNSAFE.putBoolean(level, UNSAFE.objectFieldOffset(client), true);
            return level;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A pig asks for its look and voice when it is made; what they are does not matter here. */
    private static <T> Registry<T> one(ResourceKey<? extends Registry<T>> name, ResourceKey<T> key, Class<T> type)
            throws InstantiationException {
        MappedRegistry<T> registry = new MappedRegistry<>(name, Lifecycle.stable());
        registry.register(key, type.cast(UNSAFE.allocateInstance(type)), RegistrationInfo.BUILT_IN);
        return registry.freeze();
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
    public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load) {
        return chunk;
    }

    @Override
    public boolean hasChunk(int x, int z) {
        return true;
    }

    @Override
    public int getMinY() {
        return LOWEST;
    }

    @Override
    public int getHeight() {
        return SECTIONS * 16;
    }

    @Override
    public List<VoxelShape> getEntityCollisions(Entity entity, AABB box) {
        return List.of();
    }

    @Override
    public List<Entity> getEntities(Entity except, AABB box, Predicate<? super Entity> filter) {
        return List.of();
    }

    @Override
    public <T extends Entity> List<T> getEntities(EntityTypeTest<Entity, T> test, AABB box,
                                                  Predicate<? super T> filter) {
        return List.of();
    }

    @Override
    public WorldBorder getWorldBorder() {
        return border;
    }

    @Override
    public DamageSources damageSources() {
        return damage;
    }

    /** Every attribute at its default: lava flows as in the overworld. */
    @Override
    public EnvironmentAttributeSystem environmentAttributes() {
        return attributes;
    }

    @Override
    public RegistryAccess registryAccess() {
        return registries;
    }

    @Override
    public boolean containsAnyLiquid(AABB box) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = (int) Math.floor(box.minX); x < Math.ceil(box.maxX); x++) {
            for (int y = (int) Math.floor(box.minY); y < Math.ceil(box.maxY); y++) {
                for (int z = (int) Math.floor(box.minZ); z < Math.ceil(box.maxZ); z++) {
                    if (!getFluidState(pos.set(x, y, z)).isEmpty()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Override
    public TickRateManager tickRateManager() {
        return rate;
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
    public void playSeededSound(Entity except, double x, double y, double z, Holder<SoundEvent> sound,
                                SoundSource source, float volume, float pitch, long seed) {
    }

    @Override
    public void playSeededSound(Entity except, Entity entity, Holder<SoundEvent> sound, SoundSource source,
                                float volume, float pitch, long seed) {
    }

    @Override
    public void addParticle(ParticleOptions particle, double x, double y, double z, double dx, double dy, double dz) {
    }

    @Override
    public void gameEvent(Holder<GameEvent> event, Vec3 pos, GameEvent.Context context) {
    }

    @Override
    public void levelEvent(Entity source, int type, BlockPos pos, int data) {
    }

    @Override
    public Scoreboard getScoreboard() {
        return scoreboard;
    }

    // ---- never asked ------------------------------------------------------------------------------------------------

    private static UnsupportedOperationException unused() {
        return new UnsupportedOperationException("not part of a vehicle's tick");
    }

    @Override
    public void sendBlockUpdated(BlockPos pos, BlockState before, BlockState after, int flags) {
    }

    @Override
    public Entity getEntity(int id) {
        return null;
    }

    @Override
    public MapItemSavedData getMapData(MapId id) {
        return null;
    }

    @Override
    public void destroyBlockProgress(int breaker, BlockPos pos, int progress) {
    }

    @Override
    public List<? extends Player> players() {
        return List.of();
    }

    @Override
    public Collection<EnderDragonPart> dragonParts() {
        return List.of();
    }

    @Override
    public int getSeaLevel() {
        return 0;
    }

    @Override
    public RecipeAccess recipeAccess() {
        throw unused();
    }

    @Override
    protected LevelEntityGetter<Entity> getEntities() {
        throw unused();
    }

    @Override
    public LevelTickAccess<Block> getBlockTicks() {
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
    public Holder<Biome> getUncachedBiome(int x, int y, int z) {
        throw unused();
    }

    @Override
    public ClockManager clockManager() {
        throw unused();
    }

    @Override
    public void setRespawnData(LevelData.RespawnData data) {
        throw unused();
    }

    @Override
    public LevelData.RespawnData getRespawnData() {
        throw unused();
    }

    @Override
    public void explode(Entity source, DamageSource damage, ExplosionDamageCalculator calculator, double x, double y,
                        double z, float radius, boolean fire, ExplosionInteraction interaction, ParticleOptions small,
                        ParticleOptions large, WeightedList<ExplosionParticleInfo> blocks, Holder<SoundEvent> sound) {
        throw unused();
    }
}
