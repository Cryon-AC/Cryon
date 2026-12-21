package com.rajozost.anticheat.live.oracle;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.AttributeInstance;
import net.minecraft.server.AttributeModifier;
import net.minecraft.server.BlockPosition;
import net.minecraft.server.EntityHuman;
import net.minecraft.server.EntityLiving;
import net.minecraft.server.GenericAttributes;
import net.minecraft.server.World;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.UUID;

/**
 * Vanilla's player ({@code EntityHuman}, the client's {@code EntityPlayer}) with the few lines of the 1.8.9
 * {@code EntityPlayerSP} that touch movement and are not in the server jar: the keys become the move inputs
 * ({@code MovementInputFromOptions}: sneak x0.3), an item in use x0.2, the sprint (started by the sprint key, kept when
 * it is let go, stopped below 0.8 forward, by a wall or after 600 ticks; food is always full), flying up and down by
 * the keys, {@code pushOutOfBlocks} (a piston can move a full cube into the player), and {@code isServerWorld} true so
 * the client player runs its own movement.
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
        // EntityPlayerSP.onLivingUpdate pushes the player out of normal cubes at four points.
        double w = (double) width * 0.35D;
        double feet = getBoundingBox().b + 0.5D;
        pushOutOfBlocks(locX - w, feet, locZ + w);
        pushOutOfBlocks(locX - w, feet, locZ - w);
        pushOutOfBlocks(locX + w, feet, locZ - w);
        pushOutOfBlocks(locX + w, feet, locZ + w);
        // The sprint key (no double tap); the food is full, so only the forward input, an item and a wall decide.
        if (!isSprinting() && moveForward >= 0.8F && !usingItem && sprintKey) {
            setSprinting(true);
        }
        if (isSprinting() && (moveForward < 0.8F || positionChanged)) {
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

    /** {@code EntityPlayerSP.pushOutOfBlocks}. */
    private void pushOutOfBlocks(double px, double py, double pz) {
        if (noclip) {
            return;
        }
        BlockPosition pos = new BlockPosition(px, py, pz);
        double d0 = px - (double) pos.getX();
        double d1 = pz - (double) pos.getZ();
        if (!openBlockSpace(pos)) {
            int side = -1;
            double d2 = 9999.0D;
            if (openBlockSpace(pos.west()) && d0 < d2) {
                d2 = d0;
                side = 0;
            }
            if (openBlockSpace(pos.east()) && 1.0D - d0 < d2) {
                d2 = 1.0D - d0;
                side = 1;
            }
            if (openBlockSpace(pos.north()) && d1 < d2) {
                d2 = d1;
                side = 4;
            }
            if (openBlockSpace(pos.south()) && 1.0D - d1 < d2) {
                side = 5;
            }
            float f = 0.1F;
            if (side == 0) {
                motX = (double) (-f);
            } else if (side == 1) {
                motX = (double) f;
            } else if (side == 4) {
                motZ = (double) (-f);
            } else if (side == 5) {
                motZ = (double) f;
            }
        }
    }

    /** {@code EntityPlayerSP.isOpenBlockSpace}. */
    private boolean openBlockSpace(BlockPosition pos) {
        return !world.getType(pos).getBlock().isOccluding() && !world.getType(pos.up()).getBlock().isOccluding();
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
