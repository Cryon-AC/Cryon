package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.vehicle.VehicleChecks;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * A client steering a vehicle through a connection with latency, and the server's view of it. The vehicle is Mojang's
 * own, of the release {@link Vanilla} is written for; only its keys, the packets around it ({@code LocalPlayer.tick},
 * {@code handleMoveVehicle}, {@code handleTeleportEntity}) and the cheats are written here.
 */
final class VehicleRide {

    enum Mount {
        BOAT, HORSE, PIG, STRIDER
    }

    private static final int SELF = 1;
    private static final int VEHICLE = 7;
    private static final long TICK = 50_000_000L;

    final Entity vehicle;
    private final Mount mount;
    private final Player rider;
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
        this.mount = mount;
        rider = Vanilla.rider(level);
        vehicle = Vanilla.vehicle(mount, level, rider);
        vehicle.setPos(x, y, z);
        vehicle.setOldPosAndRot();
        if (mount == Mount.HORSE) {
            LivingEntity horse = (LivingEntity) vehicle;
            horse.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0.1125D + random.nextDouble() * 0.225D);
            horse.getAttribute(Attributes.JUMP_STRENGTH).setBaseValue(0.4D + random.nextDouble() * 0.6D);
        }
        Vanilla.board(vehicle, rider);
        // The server had it a little farther on when the ride began.
        Vanilla.glide(vehicle, new Vec3(x + random.nextGaussian(), y, z + random.nextGaussian()));
        for (int i = 0; i < delay; i++) {
            toClient.add(new ArrayList<>());
            toServer.add(new ArrayList<>());
        }
        player.addVehicleListener(checks);
        player.addTickListener(checks);
        player.clientVersion(now, Vanilla.PROTOCOL);
        player.serverJoinGame(now, SELF);
        facts();
    }

    private void facts() {
        if (mount == Mount.BOAT) {
            player.serverVehicle(now, VEHICLE, ConnectionEvents.VEHICLE_BOAT, vehicle.getBbWidth(),
                    vehicle.getBbHeight(), 0.0F, 0.04D);
            return;
        }
        double speed = ((LivingEntity) vehicle).getAttributeValue(Attributes.MOVEMENT_SPEED);
        if (mount == Mount.PIG) {
            speed *= 0.225D * 2.15D;
        } else if (mount == Mount.STRIDER) {
            speed *= 0.55D * 2.15D;
        }
        player.serverVehicle(now, VEHICLE, mount == Mount.STRIDER ? ConnectionEvents.VEHICLE_STRIDER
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
        if (Vanilla.GLIDES && randomServer && random.nextInt(150) == 0) {
            teleport();
        }
        short id = --action;
        player.serverTransaction(now, 0, id, false);
        serverOut.add(() -> clientOut.add(() -> player.clientTransaction(now, 0, id, false)));
    }

    /** {@code ClientboundSetEntityMotionPacket}, with its precision. */
    private void hit(Vec3 v) {
        Vec3 sent = Vanilla.sent(v);
        player.serverVehicleMotion(now, VEHICLE, sent.x, sent.y, sent.z);
        serverOut.add(() -> vehicle.setDeltaMovement(sent));
    }

    /** {@code ClientboundTeleportEntityPacket} (1.21.2+): near enough to glide there, or too far. */
    private void teleport() {
        double far = random.nextInt(4) == 0 ? 100.0D : 3.0D;
        Vec3 to = vehicle.position().add(random.nextGaussian() * far, random.nextInt(8), random.nextGaussian() * far);
        Vec3 motion = new Vec3(random.nextGaussian() * 0.2D, 0.0D, random.nextGaussian() * 0.2D);
        player.serverVehicleTeleport(now, VEHICLE);
        serverOut.add(() -> {
            vehicle.setDeltaMovement(motion);
            if (vehicle.position().distanceToSqr(to) > 4096.0D) {
                vehicle.setPos(to);
                sendMove();
            } else {
                Vanilla.glide(vehicle, to);
            }
        });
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
            Vanilla.place(vehicle, x, y, z);
            sendMove();
        });
    }

    private void clientTick() {
        if (randomKeys) {
            keys();
        } else if (mount == Mount.BOAT) {
            Vanilla.row(vehicle, false, false, forward, false);
        } else {
            rider.zza = forward ? 0.98F : 0.0F;
        }
        // LocalPlayer.tick of a passenger sends the look and the vehicle's place, after the vehicle has moved.
        float yaw = rider.getYRot();
        clientOut.add(() -> player.clientFlying(now, false, 0.0D, 0.0D, 0.0D, true, yaw, 0.0F, true));
        for (int i = 0; i < movesPerTick; i++) {
            Vanilla.beforeTick(vehicle);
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
        if (mount == Mount.BOAT) {
            Vanilla.row(vehicle, left, right, up, down);
            return;
        }
        rider.setYRot(rider.getYRot() + (float) random.nextGaussian() * 6.0F);
        rider.xxa = ((left ? 1 : 0) - (right ? 1 : 0)) * 0.98F;
        rider.zza = ((up ? 1 : 0) - (down ? 1 : 0)) * 0.98F;
        if (mount == Mount.HORSE && --jumpIn <= 0) {
            jumpIn = 11 + random.nextInt(40);
            int power = random.nextInt(101);
            Vanilla.jump(vehicle, power);
            clientOut.add(() -> player.clientRidingJump(now, power));
        } else if (mount != Mount.HORSE && random.nextInt(100) == 0) {
            Vanilla.boost(vehicle);
        }
    }
}
