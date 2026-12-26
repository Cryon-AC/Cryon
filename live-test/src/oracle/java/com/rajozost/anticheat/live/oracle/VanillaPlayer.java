package com.rajozost.anticheat.live.oracle;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.AttributeInstance;
import net.minecraft.server.AttributeModifier;
import net.minecraft.server.BlockPosition;
import net.minecraft.server.EntityHuman;
import net.minecraft.server.EntityLiving;
import net.minecraft.server.GenericAttributes;
import net.minecraft.server.MobEffectList;
import net.minecraft.server.World;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Vanilla's player ({@code EntityHuman}, the client's {@code EntityPlayer}) with the few lines of the 1.8.9
 * {@code EntityPlayerSP} that touch movement and are not in the server jar: the keys become the move inputs
 * ({@code MovementInputFromOptions}: sneak x0.3), an item in use x0.2, the sprint (started by the sprint key, kept when
 * it is let go, stopped below 0.8 forward, by a wall or after 600 ticks; food is always full), flying up and down by
 * the keys, {@code pushOutOfBlocks} (a piston can move a full cube into the player, a server setback can leave the box
 * an ulp inside a wall), and {@code isServerWorld} true so the client player runs its own movement.
 */
final class VanillaPlayer extends EntityHuman {

    private static final Field JUMP_TICKS;
    /** {@code EntityLivingBase.sprintingSpeedBoostModifierUUID} and the modifier ({@code 0.3}, op 2). */
    static final UUID SPRINT_ID = UUID.fromString("662A6B8D-DA3E-4C1C-8813-96EA6097278D");
    private static final AttributeModifier SPRINT_MODIFIER =
            new AttributeModifier(SPRINT_ID, "Sprinting speed boost", 0.30000001192092896D, 2);

    static {
        try {
            JUMP_TICKS = EntityLiving.class.getDeclaredField("bn");
            JUMP_TICKS.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    int forwardKey;
    int strafeKey;
    boolean jumpKey;
    boolean sneakKey;
    boolean usingItem;
    boolean sprintKey;
    /** The client's food level ({@code S06}): 6 or less stops a sprint and starts none. */
    int food = 20;
    /**
     * The client's own flight changes ({@code EntityPlayerSP.onLivingUpdate}): with {@code allowFlying} a double tap
     * of the jump key within 7 ticks toggles it, and landing ends it, each sending {@code C13}. Off in the physics
     * oracle, which compares a flight held by force.
     */
    boolean clientFlight;
    /**
     * The {@code C13}s of the last tick, sent before its flying packet: {@code toggled} a double tap (to
     * {@code toggledTo}), then {@code landedFlying} a landing that ended the flight.
     */
    boolean toggled;
    boolean toggledTo;
    boolean landedFlying;
    private boolean lastJumpKey;
    private int flyToggleTimer;
    private int sprintTicksLeft;
    private float moveStrafe;
    private float moveForward;

    VanillaPlayer(World world) {
        super(world, new GameProfile(new UUID(0L, 1L), "oracle"));
    }

    /** One client tick ({@code EntityPlayerSP.onUpdate} without the packets). */
    void tick() {
        setSneaking(sneakKey);
        t_();
    }

    @Override
    public boolean isSpectator() {
        return false;
    }

    /** {@code EntityPlayerSP.isServerWorld}: the client player moves itself. */
    @Override
    public boolean bM() {
        return true;
    }

    /**
     * {@code EntityPlayerSP.pushOutOfBlocks}: inside a normal cube (or under one), the motion towards the nearest
     * open neighbour becomes 0.1.
     */
    private void pushOutOfBlocks(double x, double y, double z) {
        BlockPosition pos = new BlockPosition(x, y, z);
        double dx = x - (double) pos.getX();
        double dz = z - (double) pos.getZ();
        if (open(pos)) {
            return;
        }
        int side = -1;
        double nearest = 9999.0D;
        if (open(pos.west()) && dx < nearest) {
            nearest = dx;
            side = 0;
        }
        if (open(pos.east()) && 1.0D - dx < nearest) {
            nearest = 1.0D - dx;
            side = 1;
        }
        if (open(pos.north()) && dz < nearest) {
            nearest = dz;
            side = 4;
        }
        if (open(pos.south()) && 1.0D - dz < nearest) {
            side = 5;
        }
        float f = 0.1F;
        if (side == 0) {
            motX = (double) (-f);
        }
        if (side == 1) {
            motX = (double) f;
        }
        if (side == 4) {
            motZ = (double) (-f);
        }
        if (side == 5) {
            motZ = (double) f;
        }
    }

    /** {@code EntityPlayerSP.isOpenBlockSpace}: neither the cell nor the one above is a normal cube. */
    private boolean open(BlockPosition pos) {
        return !world.getType(pos).getBlock().isOccluding() && !world.getType(pos.up()).getBlock().isOccluding();
    }

    /** {@code EntityPlayerSP.onLivingUpdate} (Spigot's mapping names {@code onLivingUpdate} this way). */
    @Override
    public void recalcPosition() {
        if (sprintTicksLeft > 0 && --sprintTicksLeft == 0) {
            setSprinting(false);
        }
        moveStrafe = strafeKey;
        moveForward = forwardKey;
        if (sneakKey) {
            moveStrafe = (float) ((double) moveStrafe * 0.3D);
            moveForward = (float) ((double) moveForward * 0.3D);
        }
        if (usingItem) {
            moveStrafe *= 0.2F;
            moveForward *= 0.2F;
        }
        double push = (double) width * 0.35D;
        double feet = getBoundingBox().b + 0.5D;
        pushOutOfBlocks(locX - push, feet, locZ + push);
        pushOutOfBlocks(locX - push, feet, locZ - push);
        pushOutOfBlocks(locX + push, feet, locZ - push);
        pushOutOfBlocks(locX + push, feet, locZ + push);
        // The sprint key (no double tap): the forward input, food, an item, blindness and a wall decide.
        boolean fed = (float) food > 6.0F || abilities.canFly;
        if (!isSprinting() && moveForward >= 0.8F && fed && !usingItem && !hasEffect(MobEffectList.BLINDNESS)
                && sprintKey) {
            setSprinting(true);
        }
        if (isSprinting() && (moveForward < 0.8F || positionChanged || !fed)) {
            setSprinting(false);
        }
        toggled = false;
        landedFlying = false;
        if (clientFlight && abilities.canFly && !lastJumpKey && jumpKey) {
            if (flyToggleTimer == 0) {
                flyToggleTimer = 7;
            } else {
                abilities.isFlying = !abilities.isFlying;
                toggled = true;
                toggledTo = abilities.isFlying;
                flyToggleTimer = 0;
            }
        }
        lastJumpKey = jumpKey;
        if (abilities.isFlying) {
            if (sneakKey) {
                motY -= (double) (abilities.a() * 3.0F);
            }
            if (jumpKey) {
                motY += (double) (abilities.a() * 3.0F);
            }
        }
        // EntityPlayer.onLivingUpdate counts the double-tap window down first.
        if (flyToggleTimer > 0) {
            flyToggleTimer--;
        }
        super.recalcPosition();
        if (clientFlight && onGround && abilities.isFlying) {
            abilities.isFlying = false;
            landedFlying = true;
        }
    }

    /** {@code EntityPlayerSP.updateEntityActionState}: the inputs of this tick. */
    @Override
    protected void doTick() {
        super.doTick();
        aZ = moveStrafe;
        ba = moveForward;
        aY = jumpKey;
    }

    /** {@code EntityPlayerSP.setSprinting}: a sprint lasts 600 ticks unless restarted. */
    @Override
    public void setSprinting(boolean sprinting) {
        super.setSprinting(sprinting);
        sprintTicksLeft = sprinting ? 600 : 0;
    }

    /**
     * {@code NetHandlerPlayClient.handleEntityMetadata} for the own player: the server's flag byte overwrites the sprint
     * flag (bit 3) without {@code setSprinting}, so the sprint modifier stays as it was. ({@code EntityPlayerSP}'s
     * sneaking and item use do not read the byte.)
     */
    void serverFlags(int flags) {
        b(3, (flags & 8) != 0);
    }

    /**
     * {@code NetHandlerPlayClient.handleEntityProperties} for the movement speed: every modifier removed, then the
     * server's list, which holds the sprint modifier while the server's player sprints.
     */
    void serverMovementSpeed(boolean sprintModifier) {
        AttributeInstance speed = getAttributeInstance(GenericAttributes.MOVEMENT_SPEED);
        for (AttributeModifier m : new ArrayList<>(speed.c())) {
            speed.c(m);
        }
        if (sprintModifier) {
            speed.b(SPRINT_MODIFIER);
        }
    }

    /**
     * {@code NetHandlerPlayClient.handleEntityProperties} with any list: every modifier removed, then the packet's.
     */
    void serverMovementSpeed(List<AttributeModifier> modifiers) {
        AttributeInstance speed = getAttributeInstance(GenericAttributes.MOVEMENT_SPEED);
        for (AttributeModifier m : new ArrayList<>(speed.c())) {
            speed.c(m);
        }
        for (AttributeModifier m : modifiers) {
            speed.b(m);
        }
    }

    /**
     * {@code EntityPlayer.attackTargetEntityWithCurrentItem} on another player: a client that sprints or has a Knockback
     * item in its hand slows to 0.6 and stops its sprint ({@code setSprinting(false)}), before its tick.
     */
    void hit(boolean knockbackItem) {
        if (knockbackItem || isSprinting()) {
            motX *= 0.6D;
            motZ *= 0.6D;
            setSprinting(false);
        }
    }

    /**
     * {@code handlePlayerPosLook} with relative coordinates ({@code /tp ~ ~1 ~}): added to the client's own position;
     * a relative axis keeps its motion, an absolute one loses it. The look stays (relative 0).
     */
    void serverTeleportRelative(double x, double y, double z, boolean relX, boolean relY, boolean relZ) {
        double nx = x;
        double ny = y;
        double nz = z;
        if (relX) {
            nx += locX;
        } else {
            motX = 0.0D;
        }
        if (relY) {
            ny += locY;
        } else {
            motY = 0.0D;
        }
        if (relZ) {
            nz += locZ;
        } else {
            motZ = 0.0D;
        }
        setLocation(nx, ny, nz, yaw, pitch);
    }

    /**
     * {@code NetHandlerPlayClient.handlePlayerPosLook} with absolute coordinates: the position and rotation set
     * ({@code setPositionAndRotation}, the rotation % 360), the motion cleared; {@code onGround} and the last reported
     * position and look ({@code EntityPlayerSP.onUpdateWalkingPlayer}'s) stay.
     */
    void serverTeleport(double x, double y, double z, float yaw, float pitch) {
        setLocation(x, y, z, yaw, pitch);
        motX = 0.0D;
        motY = 0.0D;
        motZ = 0.0D;
    }

    /** The client holds the sprint modifier ({@code EntityLivingBase.sprintingSpeedBoostModifier}). */
    boolean sprintModifier() {
        return getAttributeInstance(GenericAttributes.MOVEMENT_SPEED).a(SPRINT_ID) != null;
    }

    boolean inWater() {
        return inWater;
    }

    boolean inWeb() {
        return H;
    }

    int jumpTicks() {
        try {
            return JUMP_TICKS.getInt(this);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }
}
