package com.rajozost.anticheat.live.oracle;

import com.google.common.collect.ImmutableList;
import com.mojang.authlib.GameProfile;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.vehicle.VehicleChecks;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.monster.Strider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * A 1.20.1 client steering a vehicle through a connection with latency, and the server's view of it. The vehicle is
 * Mojang's own; only its keys, the packets around it ({@code LocalPlayer.tick}, {@code handleMoveVehicle}) and the
 * cheats are written here.
 */
final class VehicleRide {

    enum Mount {
        BOAT, HORSE, PIG, STRIDER
    }

    private static final int SELF = 1;
    private static final int VEHICLE = 7;
    private static final long TICK = 50_000_000L;

    private static final class Rider extends Player {
        Rider(VehicleLevel level) {
            super(level, BlockPos.ZERO, 0.0F, new GameProfile(new UUID(0L, 1L), "rider"));
        }

        @Override
        public boolean isSpectator() {
            return false;
        }

        @Override
        public boolean isCreative() {
            return false;
        }

        @Override
        public boolean isLocalPlayer() {
            return true;
        }
    }

    final Entity vehicle;
    private final Rider rider;
    private final VehicleLevel level;
    private final Random random;
    private final int delay;

    final List<Violation> violations = new ArrayList<>();
    final PlayerContext player = new PlayerContext(new UUID(0L, 1L), "rider");
    final VehicleChecks checks = new VehicleChecks(CheckConfig::defaults, violations::add);

    /** What is on its way, one entry per tick. */
    private final Deque<List<Runnable>> toClient = new ArrayDeque<>();
    private final Deque<List<Runnable>> toServer = new ArrayDeque<>();
    private List<Runnable> clientOut;
    private List<Runnable> serverOut;
    private long now = 1_000_000_000L;
    private short action;

    /** What the keys do, for a scenario that holds them. */
    boolean randomKeys = true;
    boolean forward;
    boolean randomServer = true;
    /** What a cheat does to the vehicle right before its tick. */
    Consumer<Entity> cheat = v -> { };
    /** Vehicle ticks and moves for one of the player's own. */
    int movesPerTick = 1;
    /** The server corrects the next tick. */
    boolean putsBack;
    /** Drops {@link #putBack} instead of handling it. */
    boolean ignoresServer;

    VehicleRide(Mount mount, VehicleLevel level, double x, double y, double z, int delay, Random random) {
        this.level = level;
        this.random = random;
        this.delay = delay;
        rider = new Rider(level);
        vehicle = switch (mount) {
            case BOAT -> new Boat(level, x, y, z);
            case HORSE -> EntityType.HORSE.create(level);
            case PIG -> EntityType.PIG.create(level);
            case STRIDER -> EntityType.STRIDER.create(level);
        };
        vehicle.setPos(x, y, z);
        vehicle.setOldPosAndRot();
        try {
            if (vehicle instanceof AbstractHorse horse) {
                horse.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0.1125D + random.nextDouble() * 0.225D);
                horse.getAttribute(Attributes.JUMP_STRENGTH).setBaseValue(0.4D + random.nextDouble() * 0.6D);
                Method flag = AbstractHorse.class.getDeclaredMethod("setFlag", int.class, boolean.class);
                flag.setAccessible(true);
                flag.invoke(horse, 4, true);
            } else if (vehicle instanceof Pig pig) {
                pig.equipSaddle(null);
                rider.getInventory().setItem(0, new ItemStack(Items.CARROT_ON_A_STICK));
            } else if (vehicle instanceof Strider strider) {
                strider.equipSaddle(null);
                rider.getInventory().setItem(0, new ItemStack(Items.WARPED_FUNGUS_ON_A_STICK));
            }
            field("passengers").set(vehicle, ImmutableList.of(rider));
            field("vehicle").set(rider, vehicle);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        if (vehicle.getControllingPassenger() != rider || !vehicle.isControlledByLocalInstance()) {
            throw new IllegalStateException(mount + " is not steered");
        }
        for (int i = 0; i < delay; i++) {
            toClient.add(new ArrayList<>());
            toServer.add(new ArrayList<>());
        }
        player.addVehicleListener(checks);
        player.addTickListener(checks);
        player.clientVersion(now, 763);
        player.serverJoinGame(now, SELF);
        facts();
    }

    private static Field field(String name) throws NoSuchFieldException {
        Field f = Entity.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private void facts() {
        if (vehicle instanceof Boat) {
            player.serverVehicle(now, VEHICLE, ConnectionEvents.VEHICLE_BOAT, vehicle.getBbWidth(),
                    vehicle.getBbHeight(), 0.0F, 0.04D);
            return;
        }
        double speed = ((LivingEntity) vehicle).getAttributeValue(Attributes.MOVEMENT_SPEED);
        if (vehicle instanceof Pig) {
            speed *= 0.225D * 2.15D;
        } else if (vehicle instanceof Strider) {
            speed *= 0.55D * 2.15D;
        }
        player.serverVehicle(now, VEHICLE, vehicle instanceof Strider ? ConnectionEvents.VEHICLE_STRIDER
                : ConnectionEvents.VEHICLE_LIVING, vehicle.getBbWidth(), vehicle.getBbHeight(), (float) speed, 0.08D);
    }

    /** One tick of the client, and what the server reads and answers in it. */
    void tick() {
        now += TICK;
        serverOut = new ArrayList<>();
        clientOut = new ArrayList<>();
        serverTick();
        toClient.add(serverOut);
        for (Runnable packet : toClient.remove()) {
            packet.run();
        }
        clientTick();
        toServer.add(clientOut);
        for (Runnable packet : toServer.remove()) {
            packet.run();
        }
        checks.drain(level);
    }

    private void serverTick() {
        if (randomServer && random.nextInt(60) == 0) {
            hit(new Vec3(random.nextGaussian() * 0.4D, random.nextDouble() * 0.5D, random.nextGaussian() * 0.4D));
        }
        if (putsBack || randomServer && random.nextInt(80) == 0) {
            putsBack = false;
            putBack();
        }
        short id = --action;
        player.serverTransaction(now, 0, id, false);
        serverOut.add(() -> clientOut.add(() -> player.clientTransaction(now, 0, id, false)));
    }

    /** {@code ClientboundSetEntityMotionPacket}, with its precision. */
    private void hit(Vec3 v) {
        Vec3 sent = new Vec3((int) (v.x * 8000.0D) / 8000.0D, (int) (v.y * 8000.0D) / 8000.0D,
                (int) (v.z * 8000.0D) / 8000.0D);
        player.serverVehicleMotion(now, VEHICLE, sent.x, sent.y, sent.z);
        serverOut.add(() -> vehicle.setDeltaMovement(sent));
    }

    /** {@code ClientboundMoveVehiclePacket} to where the server has the vehicle: a little behind the client. */
    private void putBack() {
        double x = vehicle.xOld;
        double y = vehicle.yOld;
        double z = vehicle.zOld;
        player.serverVehicleMove(now, x, y, z, vehicle.getYRot(), vehicle.getXRot());
        serverOut.add(() -> {
            if (ignoresServer) {
                return;
            }
            vehicle.absMoveTo(x, y, z, vehicle.getYRot(), vehicle.getXRot());
            sendMove();
        });
    }

    private void clientTick() {
        if (randomKeys) {
            keys();
        } else if (vehicle instanceof Boat boat) {
            boat.setInput(false, false, forward, false);
        } else {
            rider.zza = forward ? 0.98F : 0.0F;
        }
        // LocalPlayer.tick of a passenger sends the look and the vehicle's place, after the vehicle has moved.
        float yaw = rider.getYRot();
        clientOut.add(() -> player.clientFlying(now, false, 0.0D, 0.0D, 0.0D, true, yaw, 0.0F, true));
        for (int i = 0; i < movesPerTick; i++) {
            vehicle.setOldPosAndRot();
            vehicle.tickCount++;
            cheat.accept(vehicle);
            vehicle.tick();
            sendMove();
        }
    }

    private void sendMove() {
        double x = vehicle.getX();
        double y = vehicle.getY();
        double z = vehicle.getZ();
        float yaw = vehicle.getYRot();
        float pitch = vehicle.getXRot();
        clientOut.add(() -> player.clientVehicleMove(now, x, y, z, yaw, pitch));
    }

    private boolean left;
    private boolean right;
    private boolean up;
    private boolean down;
    private int jumpIn;

    private void keys() {
        if (random.nextInt(12) == 0) {
            left = random.nextInt(4) == 0;
            right = random.nextInt(4) == 0;
            up = random.nextInt(4) != 0;
            down = random.nextInt(6) == 0;
        }
        if (vehicle instanceof Boat boat) {
            boat.setInput(left, right, up, down);
            return;
        }
        rider.setYRot(rider.getYRot() + (float) random.nextGaussian() * 6.0F);
        rider.xxa = ((left ? 1 : 0) - (right ? 1 : 0)) * 0.98F;
        rider.zza = ((up ? 1 : 0) - (down ? 1 : 0)) * 0.98F;
        if (vehicle instanceof AbstractHorse horse && --jumpIn <= 0) {
            jumpIn = 11 + random.nextInt(40);
            int power = random.nextInt(101);
            horse.onPlayerJump(power);
            clientOut.add(() -> player.clientRidingJump(now, power));
        } else if (vehicle instanceof Pig pig && random.nextInt(100) == 0) {
            pig.boost();
        } else if (vehicle instanceof Strider strider && random.nextInt(100) == 0) {
            strider.boost();
        }
    }
}
