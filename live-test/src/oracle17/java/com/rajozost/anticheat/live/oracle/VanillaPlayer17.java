package com.rajozost.anticheat.live.oracle;

import com.mojang.authlib.GameProfile;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.SharedMonsterAttributes;
import net.minecraft.entity.ai.attributes.AttributeModifier;
import net.minecraft.entity.ai.attributes.IAttributeInstance;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.potion.Potion;
import net.minecraft.util.ChunkCoordinates;
import net.minecraft.util.IChatComponent;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Vanilla 1.7.10's player ({@code EntityPlayer}) with the lines of the 1.7.10 {@code EntityPlayerSP} that touch
 * movement and are not in the server jar: the keys become the move inputs ({@code MovementInputFromOptions}: sneak
 * x0.3), an item in use x0.2, the sneak's {@code ySize} 0.2, {@code func_145771_j} (push out of normal cubes), the
 * sprint (double tap or the sprint key, stopped below 0.8 forward, by a wall, by hunger or after 600 ticks),
 * flying up and down by the keys, {@code isSneaking} from the key and {@code isClientWorld} true.
 *
 * <p>1.7's {@code posY} is the eye ({@code boundingBox.minY + yOffset - ySize}); the feet are {@link #feet()}.
 */
final class VanillaPlayer17 extends EntityPlayer {

    private static final Field JUMP_TICKS;

    static {
        try {
            JUMP_TICKS = EntityLivingBase.class.getDeclaredField("jumpTicks");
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
    /** The food level the client holds ({@code S06}): 6 or less stops a sprint and lets none start. */
    int food = 20;
    /**
     * The client's own flight changes: with {@code allowFlying} a double tap of the jump key within 7 ticks toggles it,
     * and landing ends it, each sending {@code C13}. Off in the physics oracle, which compares a flight held by force.
     */
    boolean clientFlight;
    /** The {@code C13}s of the last tick: {@code toggled} a double tap (to {@code toggledTo}), then a landing. */
    boolean toggled;
    boolean toggledTo;
    boolean landedFlying;
    private boolean inputJump;
    /** {@code MovementInput}: kept between ticks (the sprint's double tap reads last tick's forward). */
    private float inputStrafe;
    private float inputForward;
    private int sprintTicksLeft;
    private int sprintToggleTimer;

    VanillaPlayer17(World world) {
        super(world, new GameProfile(new UUID(0L, 1L), "oracle"));
    }

    /**
     * Places the feet at {@code x, y, z}: {@code setPosition}'s box (half width {@code 0.3F}, height {@code 1.8F}),
     * but from the feet, as 1.7's {@code setPosition} takes the eye and {@code y + 1.62F - 1.62F} is not always y.
     */
    void place(double x, double y, double z) {
        setPositionAndRotation(x, y + (double) yOffset, z, 0.0F, 0.0F);
        float half = width / 2.0F;
        boundingBox.setBounds(x - (double) half, y, z - (double) half, x + (double) half, y + (double) height,
                z + (double) half);
    }

    /**
     * {@code NetHandlerPlayClient.handlePlayerPosLook}: ySize and motion cleared, then {@code setPositionAndRotation}
     * with the packet's y, which is the eye (ViaRewind sends {@code y + 1.62F}).
     */
    void teleport(double x, double eyeY, double z) {
        ySize = 0.0F;
        motionX = 0.0D;
        motionY = 0.0D;
        motionZ = 0.0D;
        setPositionAndRotation(x, eyeY, z, 0.0F, 0.0F);
    }

    /** The same from the look it has: the position of an {@code S08} whose rotation is the client's own. */
    void teleportKeepingLook(double x, double eyeY, double z) {
        float yaw = rotationYaw;
        float pitch = rotationPitch;
        teleport(x, eyeY, z);
        rotationYaw = yaw;
        rotationPitch = pitch;
    }

    /** {@code S1C} of the own player: the flag byte sets the sprint flag, not the sprint modifier. */
    void serverFlags(boolean sprint) {
        setFlag(3, sprint);
    }

    /** {@code NetHandlerPlayClient.handleEntityProperties} for the movement speed: the packet's modifiers only. */
    void serverMovementSpeed(List<AttributeModifier> modifiers) {
        IAttributeInstance speed = getEntityAttribute(SharedMonsterAttributes.movementSpeed);
        for (Object m : new ArrayList<Object>(speed.func_111122_c())) {
            speed.removeModifier((AttributeModifier) m);
        }
        for (AttributeModifier m : modifiers) {
            speed.applyModifier(m);
        }
    }

    /**
     * {@code EntityPlayer.attackTargetEntityWithCurrentItem} on another player without a Knockback item: a sprinting
     * client slows to 0.6 and stops its sprint, before its tick.
     */
    void hit() {
        if (isSprinting()) {
            motionX *= 0.6D;
            motionZ *= 0.6D;
            setSprinting(false);
        }
    }

    double feet() {
        return boundingBox.minY;
    }

    /** One client tick ({@code EntityClientPlayerMP.onUpdate} without the packets). */
    void tick() {
        onUpdate();
    }

    @Override
    public boolean isSneaking() {
        return sneakKey;
    }

    @Override
    public boolean isUsingItem() {
        return usingItem;
    }

    @Override
    public boolean isClientWorld() {
        return true;
    }

    /** {@code EntityPlayerSP.updateEntityActionState}. */
    @Override
    protected void updateEntityActionState() {
        super.updateEntityActionState();
        moveStrafing = inputStrafe;
        moveForward = inputForward;
        isJumping = jumpKey;
    }

    /** {@code EntityPlayerSP.onLivingUpdate}. */
    @Override
    public void onLivingUpdate() {
        if (sprintTicksLeft > 0 && --sprintTicksLeft == 0) {
            setSprinting(false);
        }
        if (sprintToggleTimer > 0) {
            --sprintToggleTimer;
        }
        boolean wasJump = inputJump;
        float f = 0.8F;
        boolean wasForward = inputForward >= f;
        // MovementInputFromOptions.updatePlayerMoveState.
        inputStrafe = strafeKey;
        inputForward = forwardKey;
        inputJump = jumpKey;
        if (sneakKey) {
            inputStrafe = (float) ((double) inputStrafe * 0.3D);
            inputForward = (float) ((double) inputForward * 0.3D);
        }
        if (isUsingItem() && !isRiding()) {
            inputStrafe *= 0.2F;
            inputForward *= 0.2F;
            sprintToggleTimer = 0;
        }
        if (sneakKey && ySize < 0.2F) {
            ySize = 0.2F;
        }
        pushOut(posX - (double) width * 0.35D, boundingBox.minY + 0.5D, posZ + (double) width * 0.35D);
        pushOut(posX - (double) width * 0.35D, boundingBox.minY + 0.5D, posZ - (double) width * 0.35D);
        pushOut(posX + (double) width * 0.35D, boundingBox.minY + 0.5D, posZ - (double) width * 0.35D);
        pushOut(posX + (double) width * 0.35D, boundingBox.minY + 0.5D, posZ + (double) width * 0.35D);
        boolean fed = (float) food > 6.0F || capabilities.allowFlying;
        boolean blind = isPotionActive(Potion.blindness);
        if (onGround && !wasForward && inputForward >= f && !isSprinting() && fed && !isUsingItem() && !blind) {
            if (sprintToggleTimer > 0 || sprintKey) {
                setSprinting(true);
            } else {
                sprintToggleTimer = 7;
            }
        }
        if (!isSprinting() && inputForward >= f && fed && !isUsingItem() && !blind && sprintKey) {
            setSprinting(true);
        }
        if (isSprinting() && (inputForward < f || isCollidedHorizontally || !fed)) {
            setSprinting(false);
        }
        toggled = false;
        landedFlying = false;
        if (clientFlight && capabilities.allowFlying && !wasJump && inputJump) {
            if (flyToggleTimer == 0) {
                flyToggleTimer = 7;
            } else {
                capabilities.isFlying = !capabilities.isFlying;
                toggled = true;
                toggledTo = capabilities.isFlying;
                flyToggleTimer = 0;
            }
        }
        if (capabilities.isFlying) {
            if (sneakKey) {
                motionY -= 0.15D;
            }
            if (jumpKey) {
                motionY += 0.15D;
            }
        }
        super.onLivingUpdate();
        if (clientFlight && onGround && capabilities.isFlying) {
            capabilities.isFlying = false;
            landedFlying = true;
        }
    }

    /** {@code EntityPlayerSP.isBlockTranslucent} (named so in MCP 1.7.10, it is {@code isNormalCube}). */
    private boolean normalCube(int x, int y, int z) {
        return worldObj.getBlock(x, y, z).isNormalCube();
    }

    /** {@code EntityPlayerSP.func_145771_j}: pushes the player out of normal cubes. */
    private void pushOut(double px, double py, double pz) {
        int x = MathHelper.floor_double(px);
        int y = MathHelper.floor_double(py);
        int z = MathHelper.floor_double(pz);
        double dx = px - (double) x;
        double dz = pz - (double) z;
        if (normalCube(x, y, z) || normalCube(x, y + 1, z)) {
            boolean west = !normalCube(x - 1, y, z) && !normalCube(x - 1, y + 1, z);
            boolean east = !normalCube(x + 1, y, z) && !normalCube(x + 1, y + 1, z);
            boolean north = !normalCube(x, y, z - 1) && !normalCube(x, y + 1, z - 1);
            boolean south = !normalCube(x, y, z + 1) && !normalCube(x, y + 1, z + 1);
            int side = -1;
            double best = 9999.0D;
            if (west && dx < best) {
                best = dx;
                side = 0;
            }
            if (east && 1.0D - dx < best) {
                best = 1.0D - dx;
                side = 1;
            }
            if (north && dz < best) {
                best = dz;
                side = 4;
            }
            if (south && 1.0D - dz < best) {
                side = 5;
            }
            float f = 0.1F;
            if (side == 0) {
                motionX = (double) (-f);
            }
            if (side == 1) {
                motionX = (double) f;
            }
            if (side == 4) {
                motionZ = (double) (-f);
            }
            if (side == 5) {
                motionZ = (double) f;
            }
        }
    }

    /** {@code EntityPlayerSP.setSprinting}: a sprint lasts 600 ticks unless restarted. */
    @Override
    public void setSprinting(boolean sprinting) {
        super.setSprinting(sprinting);
        sprintTicksLeft = sprinting ? 600 : 0;
    }

    boolean inWater() {
        return inWater;
    }

    boolean inWeb() {
        return isInWeb;
    }

    int jumpTicks() {
        try {
            return JUMP_TICKS.getInt(this);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void addChatMessage(IChatComponent c) {
    }

    @Override
    public boolean canCommandSenderUseCommand(int level, String command) {
        return false;
    }

    @Override
    public ChunkCoordinates getPlayerCoordinates() {
        return new ChunkCoordinates(0, 0, 0);
    }
}
