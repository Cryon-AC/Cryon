package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.version.Protocols;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Mojang's own {@code LocalPlayer}, as it ships, on {@link SharedBlocks} and with the keys a test holds down. What it
 * asks of the game around it (its options, its level, its connection) is answered here; what it sends goes to
 * {@link #packets}. One per JVM.
 */
final class RealClient {

    /** Its key bindings, as {@code Options.key<name>}. */
    static final String[] KEYS = {"Up", "Down", "Left", "Right", "Jump", "Shift", "Sprint"};

    private static final String[] HOLLOW = {"client/Minecraft", "client/gui/Gui", "client/Options",
        "client/OptionInstance", "client/tutorial/Tutorial", "client/sounds/SoundManager",
        "client/multiplayer/ClientPacketListener", "client/multiplayer/ClientCommonPacketListenerImpl",
        "client/multiplayer/ClientLevel", "client/multiplayer/MultiPlayerGameMode", "client/multiplayer/PlayerInfo",
        "client/player/FirstPersonHandsAndItems", "client/player/LocalPlayer.crit", "client/player/LocalPlayer.magicCrit",
        "client/player/ItemActivation", "client/KeyMapping",
        "client/resources/sounds/UnderwaterAmbientSoundHandler",
        "client/resources/sounds/BubbleColumnAmbientSoundHandler",
        "client/resources/sounds/BiomeAmbientSoundsHandler", "client/ClientRecipeBook", "stats/StatsCounter",
        "world/level/Level", "world/level/EntityGetter.getEntityCollisions",
        "world/level/chunk/LevelChunk.getBlockState", "world/damagesource/DamageSources",
        "world/attribute/EnvironmentAttributeSystem",
        // 26.x reads a block's sounds from data packs.
        "world/entity/player/Player.playStepSound", "world/entity/Entity.playMuffledStepSound",
        "world/entity/animal/equine/AbstractHorse.playStepSound", "world/entity/LivingEntity.playStepSound",
        "world/entity/LivingEntity.playBlockFallSound", "world/level/block/TurtleEggBlock.destroyEgg", "world/level/block/HoneyBlock.fallOn",
        // 26.x first asks the chunks if there is any water or lava near.
        "world/level/block/PowderSnowBlock.canEntityWalkOnPowderSnow",
        "world/entity/EntityFluidInteraction.hasFluidAndLoaded", "world/level/blockscan/BlockScanUtils.sectionBasedScan",
        "client/multiplayer/prediction/BlockStatePredictionHandler", "network/Connection.send",
        "client/multiplayer/ProfileKeyPairManager",
        // What a server says of a mount.
        "world/entity/Mob.isSaddled", "world/entity/Mob.isWearingBodyArmor", "world/entity/animal/horse/AbstractHorse.isSaddled",
        "world/entity/Entity.isInvulnerableTo", "world/entity/animal/Pig.isSaddled", "world/entity/monster/Strider.isSaddled",
        "network/protocol/PacketUtils.ensureRunningOnSameThread", "world/entity/LivingEntity.canGlideUsing",
        "world/entity/projectile/ProjectileUtil.getHitResultOnMoveVector",
        "world/item/enchantment/EnchantmentHelper.getTridentSpinAttackStrength",
        "world/item/enchantment/EnchantmentHelper.getRiptide",
        "world/item/enchantment/EnchantmentHelper.getEnchantmentLevel",
        "world/item/enchantment/EnchantmentHelper.getDepthStrider",
        "world/item/enchantment/EnchantmentHelper.getSneakingSpeedBonus",
        "world/item/enchantment/EnchantmentHelper.pickHighestLevel"};
    /** The age of the world: in its first ticks a camel is still standing up. */
    private static final long AWAKE = 1000L;
    /** How it handles the server's packets that move it. */
    private static final String[] REAL = {"client/multiplayer/ClientPacketListener.handleMovePlayer",
        "client/multiplayer/ClientPacketListener.handleRotatePlayer",
        "client/multiplayer/ClientPacketListener.handleMoveVehicle",
        "client/multiplayer/ClientPacketListener.handleTeleportEntity",
        "client/multiplayer/ClientPacketListener.setValuesFromPositionPacket"};

    final Reach reach;
    final SharedBlocks blocks;
    final int protocol;
    Consumer<Object> packets = packet -> { };
    /** The boxes of entities that stop the player's moves within a box. */
    Function<double[], List<double[]>> solids = box -> List.of();
    /** The entities within a box. */
    Function<double[], List<Object>> entities = box -> List.of();

    private final Object game;
    final Object level;
    final Object connection;
    private final Object options;
    private final Map<Object, String> keys = new IdentityHashMap<>();
    private final Set<String> down = new HashSet<>();
    final Map<String, Object> answers = new HashMap<>();
    /** On its boots. */
    private int soulSpeed;
    /** What it wears to glide, its rockets and its trident. */
    final Gear gear = new Gear(this);
    final Geysers geysers = new Geysers(this);
    /** What was asked that has no answer here (so null, 0 or false), once each. */
    final Set<String> unanswered = new HashSet<>();
    private final Object off;
    private final Object window;
    private final Object survival;
    /** {@code FluidTags.WATER}. */
    final Object water;
    Object player;

    RealClient(ClientRelease release, Path dir) throws IOException, ReflectiveOperationException {
        List<Path> jars = ClientRelease.jars(dir);
        Path names = release.names(dir);
        ClientLoader loader = new ClientLoader(jars, names == null ? null : new MojangNames(names, jars.get(0)),
                paths(HOLLOW), paths(REAL), Set.of(SharedBlocks.LOADED_WITH_THE_CLIENT));
        Thread.currentThread().setContextClassLoader(loader);
        reach = new Reach(loader);
        Class<?> shared = reach.type("SharedConstants");
        if (reach.method(shared, "tryDetectVersion", 0) != null) {
            reach.callStatic(shared, "tryDetectVersion");
        } // else it looks when it is asked for
        reach.callStatic(reach.type("server.Bootstrap"), "bootStrap");
        ClientTags tags = new ClientTags(reach, jars.get(0));
        tags.bind("BLOCK", "block");
        tags.bind("FLUID", "fluid");
        tags.bind("ENTITY_TYPE", "entity_type");
        tags.bind("ITEM", "item");
        protocol = Protocols.rules((Integer) (reach.method(shared, "getProtocolVersion", 0) != null
                ? reach.callStatic(shared, "getProtocolVersion")
                : reach.call(reach.callStatic(shared, "getCurrentVersion"), "getProtocolVersion"))); // up to 1.16.1
        blocks = new SharedBlocks(reach, loader, protocol);
        game = hollow("client.Minecraft");
        level = hollow("client.multiplayer.ClientLevel");
        connection = hollow("client.multiplayer.ClientPacketListener");
        options = hollow("client.Options");
        off = known("client.OptionInstance");
        window = known("client.OptionInstance");
        water = reach.constant("tags.FluidTags", "WATER");
        survival = reach.constant("world.level.GameType", "SURVIVAL");
        world(loader);
        Answers.from(this::answer);
    }

    private static Set<String> paths(String[] names) {
        Set<String> paths = new HashSet<>();
        for (String name : names) {
            paths.add("net/minecraft/" + name);
        }
        return paths;
    }

    private Object hollow(String type) throws ReflectiveOperationException {
        return reach.hollow(reach.type(type));
    }

    /** The same of a class that not every release here has; null for the others. */
    private Object known(String type) throws ReflectiveOperationException {
        return reach.has(type) && !reach.type(type).isInterface() ? hollow(type) : null;
    }

    /** The game around the player, as far as anything asks. */
    private void world(ClassLoader loader) throws ReflectiveOperationException {
        for (String key : KEYS) {
            Object mapping = hollow("client.KeyMapping");
            keys.put(mapping, key);
            Reach.set(options, "key" + key, mapping);
        }
        Object random = reach.has("util.RandomSource") ? reach.callStatic(reach.type("util.RandomSource"), "create", 1L)
                : new Random(1L);
        Reach.set(game, "options", options);
        Reach.set(game, "gui", hollow("client.gui.Gui"));
        Reach.set(game, "gameMode", hollow("client.multiplayer.MultiPlayerGameMode"));
        Reach.set(game, "level", level);
        Reach.set(connection, "minecraft", game);
        Reach.set(connection, "level", level);
        Reach.set(connection, "connection", hollow("network.Connection"));
        Reach.set(level, "random", random);
        if (Reach.field(level.getClass(), "isClientSide") != null) {
            Reach.flag(level, "isClientSide", true);
        }
        answers.put("Minecraft.getInstance", game);
        answers.put("Minecraft.getConnection", connection);
        answers.put("Minecraft.getSoundManager", hollow("client.sounds.SoundManager"));
        answers.put("Minecraft.getTutorial", hollow("client.tutorial.Tutorial"));
        answers.put("ClientPacketListener.getLocalGameProfile", Class.forName("com.mojang.authlib.GameProfile", true,
                loader).getConstructor(UUID.class, String.class).newInstance(new UUID(1L, 2L), "oracle"));
        answers.put("ClientPacketListener.hasClientLoaded", true);
        answers.put("ClientLevel.getBlockStatePredictionHandler",
                known("client.multiplayer.prediction.BlockStatePredictionHandler"));
        answers.put("Minecraft.getProfileKeyPairManager", known("client.multiplayer.ProfileKeyPairManager"));
        answers.put("ProfileKeyPairManager.profilePublicKey", Optional.empty());
        answers.put("ClientLevel.toString", "level");
        answers.put("EntityFluidInteraction.hasFluidAndLoaded", true);
        answers.put("ClientLevel.hasChunk", true);
        answers.put("ClientLevel.getScoreboard", reach.type("world.scores.Scoreboard").getConstructor().newInstance());
        Object levelData = hollow("client.multiplayer.ClientLevel$ClientLevelData");
        Reach.set(levelData, "difficulty", reach.constant("world.Difficulty", "NORMAL"));
        Reach.set(levelData, "gameTime", AWAKE);
        answers.put("Level.getGameTime", AWAKE);
        answers.put("ClientLevel.getLevelData", levelData);
        answers.put("Level.getLevelData", levelData);
        Object border = reach.type("world.level.border.WorldBorder").getConstructor().newInstance();
        answers.put("ClientLevel.getWorldBorder", border);
        answers.put("Level.getWorldBorder", border);
        answers.put("Level.isClientSide", true);
        if (reach.has("world.flag.FeatureFlags")) {
            Object features = reach.constant("world.flag.FeatureFlags", "VANILLA_SET");
            answers.put("Level.enabledFeatures", features);
            answers.put("ClientLevel.enabledFeatures", features);
        }
        answers.put("Entity.isInvulnerableTo", true); // up to 1.21.1 a fall hurts a mount on the client too
        answers.put("Level.setBlock", true);
        answers.put("ClientLevel.getRelativeTickSpeed", 1.0F); // 26.4+: how fast an entity glides to where the server has it
        answers.put("ClientLevel.setBlock", true);
        answers.put("Level.setBlockAndUpdate", true);
        answers.put("Level.getRandom", random);
        answers.put("Level.damageSources", known("world.damagesource.DamageSources"));
        answers.put("Level.getSharedSpawnPos", reach.constant("core.BlockPos", "ZERO"));
        answers.put("ClientLevel.getSharedSpawnPos", reach.constant("core.BlockPos", "ZERO"));
        answers.put("Level.dimensionType", Reach.record(reach.type("world.level.dimension.DimensionType"),
                "minY", -64, "height", 384, "logicalHeight", 384));
        if (protocol < Protocols.V1_15) {
            answers.put("Level.getChunk", hollow("world.level.chunk.LevelChunk")); // of which a move asks the blocks
        }
        if (reach.has("world.level.dimension.NormalDimension")) { // up to 1.15.2
            Object overworld = reach.constant("world.level.dimension.DimensionType", "OVERWORLD");
            Reach.set(level, "dimension", reach.type("world.level.dimension.NormalDimension").getConstructors()[0]
                    .newInstance(level, overworld));
        }
        if (reach.has("world.attribute.EnvironmentAttributeSystem")) {
            answers.put("ClientLevel.environmentAttributes", hollow("world.attribute.EnvironmentAttributeSystem"));
        }
        if (reach.has("util.profiling.InactiveProfiler")) {
            answers.put("Level.getProfiler", reach.constant("util.profiling.InactiveProfiler", "INSTANCE", "INACTIVE"));
        }
    }

    private Object answer(String question, Object[] arguments) throws ReflectiveOperationException {
        switch (question) {
            case "Level.getBlockState":
            case "LevelChunk.getBlockState":
                return blocks.state(arguments[1]);
            case "Level.getFluidState":
                return blocks.fluid(arguments[1]);
            case "BlockScanUtils.sectionBasedScan":
                return blocks.scan(arguments);
            case "Level.getChunkForCollisions":
                return level;
            case "ClientCommonPacketListenerImpl.send":
            case "ClientPacketListener.send":
            case "Connection.send":
                packets.accept(arguments[1]);
                return null;
            case "KeyMapping.isDown":
                return down.contains(keys.get(arguments[0]));
            case "Options.sprintWindow":
                return window;
            case "Options.autoJump":
            case "Options.toggleCrouch":
            case "Options.toggleSprint":
                return off;
            case "OptionInstance.get":
                return arguments[0] == window ? (Object) 7 : (Object) false;
            case "EnchantmentHelper.getEnchantmentLevel":
                return soulSpeed > 0
                        && arguments[0] == reach.constant("world.item.enchantment.Enchantments", "SOUL_SPEED") ? soulSpeed : 0;
            case "PlayerInfo.getGameMode":
                return survival;
            case "Minecraft.getCameraEntity":
                return player;
            default:
                break;
        }
        if (question.endsWith("getEntityCollisions")) {
            List<Object> met = shapes(solids.apply(box(arguments[2])));
            return protocol <= Protocols.V1_17_1 ? met.stream() : met;
        }
        if (question.endsWith(".hasEntities")) {
            return !entities.apply(box(arguments[2])).isEmpty();
        }
        if (question.endsWith("Entities") || question.endsWith("EntitiesOfClass")) {
            return arguments.length > 2 && arguments[2].getClass().getSimpleName().equals("AABB")
                    ? new ArrayList<>(entities.apply(box(arguments[2]))) : new ArrayList<>();
        }
        if (question.startsWith("EnvironmentAttributeSystem.get")) {
            return reach.call(arguments[1], "defaultValue");
        }
        if (!answers.containsKey(question)) {
            unanswered.add(question);
        }
        return answers.get(question);
    }

    /** A new player entity, standing still at this place, its keys up. */
    void spawn(double x, double y, double z) throws ReflectiveOperationException {
        down.clear();
        Constructor<?> constructor = reach.type("client.player.LocalPlayer").getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        Object[] arguments = new Object[constructor.getParameterCount()];
        for (int i = 0; i < arguments.length; i++) {
            Class<?> type = constructor.getParameterTypes()[i];
            arguments[i] = switch (type.getSimpleName()) {
                case "Minecraft" -> game;
                case "ClientLevel" -> level;
                case "ClientPacketListener" -> connection;
                case "Input" -> reach.constant("world.entity.player.Input", "EMPTY");
                case "boolean" -> false;
                default -> reach.hollow(type);
            };
        }
        try {
            player = constructor.newInstance(arguments);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("the player's constructor", e.getCause());
        }
        Reach.set(player, "playerInfo", hollow("client.multiplayer.PlayerInfo"));
        Reach.set(player, "input", reach.type("client.player.KeyboardInput").getConstructor(options.getClass())
                .newInstance(options));
        if (Reach.field(player.getClass(), "clientLoaded") != null) {
            Reach.flag(player, "clientLoaded", true);
        }
        Reach.set(game, "player", player);
        call("setId", 1);
        call("setPos", x, y, z);
        call("setOldPosAndRot");
    }

    Object call(String method, Object... arguments) throws ReflectiveOperationException {
        return reach.call(player, method, arguments);
    }

    Object field(String name) throws ReflectiveOperationException {
        return Reach.get(player, name);
    }

    void key(String key, boolean held) {
        if (held) {
            down.add(key);
        } else {
            down.remove(key);
        }
    }

    /** The keys and the look of one tick, but not the use key ({@link #use}). */
    void press(Scene.Input in) throws ReflectiveOperationException {
        key("Up", in.forward > 0);
        key("Down", in.forward < 0);
        key("Left", in.strafe > 0);
        key("Right", in.strafe < 0);
        key("Jump", in.jump);
        key("Shift", in.sneak);
        key("Sprint", in.sprint);
        look(in.yaw, in.pitch);
    }

    /** A new player in the scene's world, dressed for it. */
    void enter(Scene scene, Random r) throws ReflectiveOperationException {
        blocks.clear();
        solids = box -> List.of();
        scene.layout.build((x, y, z, block) -> {
            try {
                blocks.put(x, y, z, Scene.choose(block, r));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(block, e);
            }
        }, r);
        spawn(scene.startX, scene.startY, scene.startZ);
        dress(scene);
        gear.wear(scene);
    }

    void look(float yaw, float pitch) throws ReflectiveOperationException {
        call("setYRot", yaw);
        call("setXRot", pitch);
    }

    /** {@code ClientPacketListener.handleSetEntityMotion}. */
    void push(double x, double y, double z) throws ReflectiveOperationException {
        call("setDeltaMovement", x, y, z);
    }

    /** Another entity, of which only its place matters: {@link #pushedBy}. */
    Object stranger() throws ReflectiveOperationException {
        Object stranger = hollow("world.entity.item.ItemEntity");
        Reach.set(stranger, "passengers", field("passengers"));
        Reach.set(stranger, "deltaMovement", vector(new double[3]));
        return stranger;
    }

    /** Another player, whom this one can hit. */
    Object rival() throws ReflectiveOperationException {
        Constructor<?> constructor = reach.type("client.player.RemotePlayer").getConstructors()[0];
        Object[] arguments = new Object[constructor.getParameterCount()]; // 1.19 to 1.19.2: and the key of its chat
        arguments[0] = level;
        arguments[1] = answers.get("ClientPacketListener.getLocalGameProfile");
        return constructor.newInstance(arguments);
    }

    /** {@code MultiPlayerGameMode.attack}, but for its packet. */
    void attack(Object rival) throws ReflectiveOperationException {
        call("attack", rival);
        call("resetAttackStrengthTicker");
    }

    /** {@code Entity.push(Entity)}. */
    void pushedBy(Object stranger, double[] at) throws ReflectiveOperationException {
        if (Reach.field(stranger.getClass(), "position") != null) {
            Reach.set(stranger, "position", vector(at));
        } else { // up to 1.15.2
            for (int axis = 0; axis < 3; axis++) {
                Reach.field(stranger.getClass(), new String[] {"x", "y", "z"}[axis]).setDouble(stranger, at[axis]);
            }
        }
        call("push", stranger);
    }

    private List<Object> shapes(List<double[]> boxes) throws ReflectiveOperationException {
        List<Object> shapes = new ArrayList<>();
        for (double[] b : boxes) {
            shapes.add(reach.callStatic(reach.type("world.phys.shapes.Shapes"), "box", b[0], b[1], b[2], b[3], b[4],
                    b[5]));
        }
        return shapes;
    }

    /** The player's: min x, y, z, max x, y, z. */
    double[] box() throws ReflectiveOperationException {
        return box(call("getBoundingBox"));
    }

    static double[] box(Object box) throws ReflectiveOperationException {
        return new double[] {(Double) Reach.get(box, "minX"), (Double) Reach.get(box, "minY"), (Double) Reach.get(box, "minZ"),
            (Double) Reach.get(box, "maxX"), (Double) Reach.get(box, "maxY"), (Double) Reach.get(box, "maxZ")};
    }

    /** Out of the cobweb it was in. */
    void unstick() throws ReflectiveOperationException {
        Reach.set(player, "stuckSpeedMultiplier", vector(new double[3]));
    }

    /** The server's {@code ClientboundPlayerPositionPacket}, its relative axes as the protocol's bits. */
    void teleport(int id, double[] to, double[] motion, float yaw, float pitch, int relative)
            throws ReflectiveOperationException {
        Class<?> type = reach.type("network.protocol.game.ClientboundPlayerPositionPacket");
        Object axes = reach.callStatic(reach.anyType("world.entity.Relative", "world.entity.RelativeMovement",
                "network.protocol.game.ClientboundPlayerPositionPacket$RelativeArgument"), "unpack", relative);
        Object packet;
        if (type.isRecord()) {
            Object change = Reach.record(reach.type("world.entity.PositionMoveRotation"), "position", vector(to),
                    "deltaMovement", vector(motion), "yRot", yaw, "xRot", pitch);
            packet = Reach.record(type, "id", id, "change", change, "relatives", axes);
        } else if (protocol >= Protocols.V1_17 && protocol < Protocols.V1_19_4) {
            packet = type.getConstructor(double.class, double.class, double.class, float.class, float.class, Set.class,
                    int.class, boolean.class).newInstance(to[0], to[1], to[2], yaw, pitch, axes, id, false);
        } else {
            packet = type.getConstructor(double.class, double.class, double.class, float.class, float.class, Set.class,
                    int.class).newInstance(to[0], to[1], to[2], yaw, pitch, axes, id);
        }
        reach.call(connection, "handleMovePlayer", packet);
    }

    /** {@code ClientboundSetEntityDataPacket} for its own player: its flag byte if not -1, its pose if not null. */
    void told(int flags, Object pose) throws ReflectiveOperationException {
        if (flags >= 0) {
            data("DATA_SHARED_FLAGS_ID", flags);
        }
        if (pose != null) {
            call("setPose", pose);
        }
    }

    /** The server ended its glide, or began it: the flag byte with all else as it is. */
    void glides(boolean glides) throws ReflectiveOperationException {
        byte flags = (byte) reach.call(call("getEntityData"), "get", field("DATA_SHARED_FLAGS_ID"));
        data("DATA_SHARED_FLAGS_ID", flags & 0x7F | (glides ? Gear.GLIDES : 0));
    }

    /** One byte of its {@code SynchedEntityData}. */
    void data(String name, int value) throws ReflectiveOperationException {
        reach.call(call("getEntityData"), "set", field(name), (byte) value);
    }

    /** {@code ClientboundUpdateAttributesPacket} with the movement speed: the sprint's modifier in it, or not. */
    void sprintSpeed(boolean sprints) throws ReflectiveOperationException {
        Object speed = call("getAttribute", reach.constant("world.entity.ai.attributes.Attributes", "MOVEMENT_SPEED"));
        Object modifier = field("SPEED_MODIFIER_SPRINTING");
        reach.call(speed, "removeModifier", modifier);
        if (sprints) {
            reach.call(speed, "addTransientModifier", modifier);
        }
    }

    /** The server's {@code ClientboundPlayerRotationPacket}, 1.21.2+. */
    void rotate(float yaw, float pitch) throws ReflectiveOperationException {
        reach.call(connection, "handleRotatePlayer", Reach.record(
                reach.type("network.protocol.game.ClientboundPlayerRotationPacket"), "yRot", yaw, "xRot", pitch));
    }

    Object vector(double[] numbers) throws ReflectiveOperationException {
        return reach.type("world.phys.Vec3").getConstructor(double.class, double.class, double.class)
                .newInstance(numbers[0], numbers[1], numbers[2]);
    }

    /** One tick of the client's level: {@code ClientLevel.tickNonPassenger}. */
    void tick() throws ReflectiveOperationException {
        call("setOldPosAndRot");
        Reach.field(player.getClass(), "tickCount").set(player, (Integer) field("tickCount") + 1);
        call("tick");
        geysers.tick(player);
        if (reach.method(player.getClass(), "sendChanges", 0) != null) {
            call("sendChanges");
        }
        gear.tick();
    }

    /** Whether a player of this release has {@code Attributes.<name>}. */
    boolean knows(String attribute) throws ReflectiveOperationException {
        // Up to 1.20.4 a horse's.
        return (protocol >= Protocols.V1_20_5 || !attribute.equals("JUMP_STRENGTH"))
                && Reach.field(reach.type("world.entity.ai.attributes.Attributes"), attribute) != null;
    }

    /** This release has every attribute and effect of the scene. */
    boolean canWear(Scene scene) throws ReflectiveOperationException {
        if (protocol < scene.since) {
            return false;
        }
        for (String attribute : scene.attributes.keySet()) {
            if (!knows(attribute)) {
                return false;
            }
        }
        if (protocol < Protocols.V1_20_5 && scene.effects.containsKey("WEAVING")
                || protocol < Protocols.V1_16 && scene.enchanted != null && scene.enchanted[0] > 0) {
            return false;
        }
        return scene.enchanted == null && !scene.aquaAffinity || !knows("SNEAKING_SPEED");
    }

    /** The base value of {@code Attributes.<name>}. */
    void attribute(String name, double value) throws ReflectiveOperationException {
        reach.call(call("getAttribute", reach.constant("world.entity.ai.attributes.Attributes", name)), "setBaseValue",
                value);
    }

    /** What the scene says it wears: attributes and effects, as the server's packets give them. */
    void dress(Scene scene) throws ReflectiveOperationException {
        answers.put("PowderSnowBlock.canEntityWalkOnPowderSnow", scene.boots);
        int[] enchanted = scene.enchanted == null ? new int[3] : scene.enchanted;
        soulSpeed = enchanted[0];
        answers.put("EnchantmentHelper.getDepthStrider", enchanted[1]);
        answers.put("EnchantmentHelper.getSneakingSpeedBonus", (float) enchanted[2] * 0.15F);
        answers.put("EnchantmentHelper.hasAquaAffinity", scene.aquaAffinity);
        for (Map.Entry<String, Double> a : scene.attributes.entrySet()) {
            attribute(a.getKey(), a.getValue());
        }
        for (Map.Entry<String, Integer> e : scene.effects.entrySet()) {
            effect(e.getKey(), e.getValue());
            // A client's effects change no attribute: the server sends those.
            if (e.getKey().equals("SPEED")) {
                attribute("MOVEMENT_SPEED", 0.1F * (1.0D + 0.2F * (e.getValue() + 1)));
            } else if (e.getKey().equals("SLOWNESS")) {
                attribute("MOVEMENT_SPEED", 0.1F * (1.0D - 0.15F * (e.getValue() + 1)));
            }
        }
    }

    /** Gives an effect, or takes it with {@code amplifier} -1. */
    void effect(String name, int amplifier) throws ReflectiveOperationException {
        // Renamed in 1.21.5.
        String old = switch (name) {
            case "SPEED" -> "MOVEMENT_SPEED";
            case "SLOWNESS" -> "MOVEMENT_SLOWDOWN";
            case "JUMP_BOOST" -> "JUMP";
            case "HASTE" -> "DIG_SPEED";
            case "MINING_FATIGUE" -> "DIG_SLOWDOWN";
            default -> name;
        };
        Class<?> effects = reach.type("world.effect.MobEffects");
        Object effect = Reach.field(effects, Reach.field(effects, name) != null ? name : old).get(null);
        if (amplifier < 0) {
            call("removeEffectNoUpdate", effect);
            return;
        }
        // Before 1.20.5 the effect itself.
        Object instance = reach.type("world.effect.MobEffectInstance").getConstructor(protocol < Protocols.V1_20_5
                ? reach.type("world.effect.MobEffect") : reach.type("core.Holder"), int.class, int.class)
                .newInstance(effect, 1_000_000, amplifier);
        Method add = reach.method(player.getClass(), "forceAddEffect", 2);
        if (add == null) {
            call("forceAddEffect", instance); // up to 1.16.5
        } else {
            add.invoke(player, instance, null);
        }
    }

    /** An item of that name, before 1.21 with that level of Efficiency; from 1.21 on an attribute has it. */
    Object item(String name, int efficiency) throws ReflectiveOperationException {
        Object item = reach.constant("world.item.Items", name, name.replace("NETHERITE", "DIAMOND")); // up to 1.15.2
        bind(item);
        Object stack = reach.call(item, "getDefaultInstance");
        if (efficiency > 0) {
            reach.call(stack, "enchant", reach.constant("world.item.enchantment.Enchantments", "EFFICIENCY",
                    "BLOCK_EFFICIENCY"), efficiency);
        }
        return stack;
    }

    /** 26.x: an item's components come with the data packs; here it has none. */
    void bind(Object item) throws ReflectiveOperationException {
        if (!reach.has("core.component.DataComponentMap")) {
            return;
        }
        Object holder = reach.call(item, "builtInRegistryHolder");
        if (reach.method(holder.getClass(), "bindComponents", 1) != null) {
            reach.call(holder, "bindComponents", reach.constant("core.component.DataComponentMap", "EMPTY"));
        }
    }

    void hold(Object stack) throws ReflectiveOperationException {
        call("setItemInHand", reach.constant("world.InteractionHand", "MAIN_HAND"), stack);
    }

    private Object position(Pick at) throws ReflectiveOperationException {
        return reach.type("core.BlockPos").getConstructor(int.class, int.class, int.class).newInstance(at.x, at.y, at.z);
    }

    /** The block state there. */
    Object state(Pick at) throws ReflectiveOperationException {
        return blocks.state(position(at));
    }

    float hardness(Pick at) throws ReflectiveOperationException {
        return (Float) reach.call(state(at), "getDestroySpeed", level, position(at));
    }

    /** {@code BlockState.getDestroyProgress}: what one tick of digging does to the block. */
    float digging(Pick at) throws ReflectiveOperationException {
        return (Float) reach.call(state(at), "getDestroyProgress", player, level, position(at));
    }

    /** Holds the use key on the bow in its hand, or lets go. */
    void use(boolean held) throws ReflectiveOperationException {
        if (held == is("isUsingItem")) {
            return;
        }
        if (held) {
            gear.use("BOW");
        } else {
            call("stopUsingItem");
        }
    }

    double attribute(String name) throws ReflectiveOperationException {
        Object of = call("getAttribute", reach.constant("world.entity.ai.attributes.Attributes", name));
        return (Double) reach.call(of, "getValue");
    }

    double number(String getter) throws ReflectiveOperationException {
        return ((Number) call(getter)).doubleValue();
    }

    boolean is(String getter) throws ReflectiveOperationException {
        return (Boolean) call(getter);
    }

    boolean climbs() throws ReflectiveOperationException {
        return is(protocol < Protocols.V1_16 ? "onLadder" : "onClimbable");
    }

    /** {@code getDeltaMovement} and other vectors. */
    double[] vector(String getter) throws ReflectiveOperationException {
        return numbers(call(getter));
    }

    /** A block, its side and the point there. */
    record Pick(int x, int y, int z, int side, double atX, double atY, double atZ) {
    }

    /** {@code Entity.pick} as {@code GameRenderer.pick(1.0F)} calls it, or null. */
    Pick pick(double range) throws ReflectiveOperationException {
        Object hit = call("pick", range, 1.0F, false);
        if (!reach.call(hit, "getType").toString().equals("BLOCK")) {
            return null;
        }
        Object block = reach.call(hit, "getBlockPos");
        double[] at = numbers(reach.call(hit, "getLocation"));
        return new Pick((Integer) reach.call(block, "getX"), (Integer) reach.call(block, "getY"),
                (Integer) reach.call(block, "getZ"), ((Enum<?>) reach.call(hit, "getDirection")).ordinal(), at[0], at[1],
                at[2]);
    }

    static double[] numbers(Object vector) throws ReflectiveOperationException {
        return new double[] {(Double) Reach.get(vector, "x"), (Double) Reach.get(vector, "y"),
            (Double) Reach.get(vector, "z")};
    }

    List<String> held() {
        List<String> held = new ArrayList<>(down);
        Collections.sort(held);
        return held;
    }
}
