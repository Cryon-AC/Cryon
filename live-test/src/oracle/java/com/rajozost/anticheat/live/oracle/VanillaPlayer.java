package com.rajozost.anticheat.live.oracle;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.EntityHuman;
import net.minecraft.server.EntityLiving;
import net.minecraft.server.World;

import java.lang.reflect.Field;
import java.util.UUID;

/**
 * Vanilla's player ({@code EntityHuman}, the client's {@code EntityPlayer}) with the few lines of the 1.8.9
 * {@code EntityPlayerSP} that touch movement and are not in the server jar: the keys become the move inputs
 * ({@code MovementInputFromOptions}: sneak x0.3), an item in use x0.2, flying up and down by the keys, and
 * {@code isServerWorld} true so the client player runs its own movement. {@code pushOutOfBlocks} is left out: the
 * scenarios never put the player inside a full cube (the model marks those ticks uncertain).
 */
final class VanillaPlayer extends EntityHuman {

    private static final Field JUMP_TICKS;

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
        if (abilities.isFlying) {
            if (sneakKey) {
                motY -= (double) (abilities.a() * 3.0F);
            }
            if (jumpKey) {
                motY += (double) (abilities.a() * 3.0F);
            }
        }
        super.recalcPosition();
    }

    /** {@code EntityPlayerSP.updateEntityActionState}: the inputs of this tick. */
    @Override
    protected void doTick() {
        super.doTick();
        aZ = moveStrafe;
        ba = moveForward;
        aY = jumpKey;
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
