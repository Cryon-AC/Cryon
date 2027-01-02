package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.FastMath;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.ModernFastMath;

/**
 * From the keys to the motion they give {@link PlayerPhysics}: slowed by sneaking and an item in use, turned along the
 * look with the client's sine table.
 */
final class KeyMotion {

    private static final float SPEED_IN_AIR = 0.02F;

    private final PlayerPhysics p;
    /** The input of this tick. */
    float strafe;
    float forward;

    KeyMotion(PlayerPhysics p) {
        this.p = p;
    }

    /** The sprint before the tick. */
    void copyFrom(PlayerPhysics o) {
        p.airSprinting = o.airSprinting;
        p.turnedSprint = o.turnedSprint;
        p.struck = o.struck;
    }

    /**
     * {@code MovementInputFromOptions} and {@code EntityPlayerSP.onLivingUpdate}: sneaking x0.3, an item in use x0.2.
     * {@code slow}: the sneak key, from 1.14 the last tick's pose; up to 1.14.4 the key it just read, too.
     */
    void press(int strafe, int forward, boolean usingItem, boolean slow) {
        p.uncertain |= slow && p.own.unsure(Worn.SNEAK);
        if (Protocols.squareInput(p.protocol)) {
            squareInput(strafe, forward, usingItem, slow);
            return;
        }
        this.strafe = strafe;
        this.forward = forward;
        if (slow && p.protocol >= Protocols.V1_19) {
            this.strafe *= p.own.sneakSpeed;
            this.forward *= p.own.sneakSpeed;
        } else if (slow || p.sneaking && p.protocol < Protocols.V1_15) {
            this.strafe = (float) ((double) this.strafe * 0.3D);
            this.forward = (float) ((double) this.forward * 0.3D);
        }
        if (usingItem) {
            this.strafe *= p.own.usePace;
            this.forward *= p.own.usePace;
        }
    }

    /** {@code EntityLivingBase.onLivingUpdate}: x0.98 before the move ({@link #squareInput} has it already). */
    void damp() {
        if (!Protocols.squareInput(p.protocol)) {
            strafe *= 0.98F;
            forward *= 0.98F;
        }
    }

    float sin(float f) {
        if (p.trig == PlayerPhysics.TRIG_VANILLA) {
            return LookVector.tableSin(Protocols.lookFormula(p.protocol), f);
        }
        return p.trig == PlayerPhysics.TRIG_FAST ? FastMath.sin(f) : ModernFastMath.sin(f);
    }

    float cos(float f) {
        if (p.trig == PlayerPhysics.TRIG_VANILLA) {
            return LookVector.tableCos(Protocols.lookFormula(p.protocol), f);
        }
        return p.trig == PlayerPhysics.TRIG_FAST ? FastMath.cos(f) : ModernFastMath.cos(f);
    }

    /** {@code jumpMovementFactor}: how fast keys accelerate the player in the air. */
    float airSpeed() {
        if (p.flying) {
            // EntityPlayer.moveEntityWithHeading: the fly speed, doubled by this tick's sprint (1.7.10: not doubled).
            return p.legacy ? p.flySpeed : p.flySpeed * (float) (p.sprinting ? 2 : 1);
        }
        if (Protocols.newerThan18(p.protocol)) {
            return Protocols.airSpeed(p.protocol, p.sprinting, p.airSprinting != p.turnedSprint);
        }
        float f = SPEED_IN_AIR;
        if (p.airSprinting) {
            f = (float) ((double) f + (double) SPEED_IN_AIR * 0.3D);
        }
        return f;
    }

    /** {@code Entity.moveFlying}: adds the keys' push along the look to the motion. */
    void push(float strafe, float forward, float friction) {
        if (Protocols.doubleInput(p.protocol)) {
            // 1.14+ Entity.getInputVector: doubles, normalised only past length 1 (before 1.17 by a float length).
            double s = strafe;
            double fw = forward;
            double lsq = s * s + fw * fw;
            if (lsq < 1.0E-7D) {
                return;
            }
            if (lsq > 1.0D) {
                double len = p.protocol >= Protocols.V1_17 ? Math.sqrt(lsq) : (double) (float) Math.sqrt(lsq);
                if (len < 1.0E-4D) {
                    return;
                }
                s /= len;
                fw /= len;
            }
            s *= (double) friction;
            fw *= (double) friction;
            float rad = p.yaw * 0.017453292F;
            float f1 = sin(rad);
            float f2 = cos(rad);
            p.motionX += s * (double) f2 - fw * (double) f1;
            p.motionZ += fw * (double) f2 + s * (double) f1;
            return;
        }
        float f = strafe * strafe + forward * forward;
        if (f >= 1.0E-4F) {
            f = (float) Math.sqrt((double) f);
            if (f < 1.0F) {
                f = 1.0F;
            }
            f = friction / f;
            strafe *= f;
            forward *= f;
            // 1.9+: Mth.DEG_TO_RAD (0.017453292F) instead of (float) PI / 180.
            float rad = Protocols.newerThan18(p.protocol) ? p.yaw * 0.017453292F : p.yaw * (float) Math.PI / 180.0F;
            float f1 = sin(rad);
            float f2 = cos(rad);
            p.motionX += (double) (strafe * f2 - forward * f1);
            p.motionZ += (double) (forward * f2 + strafe * f1);
        }
    }

    /**
     * 1.21.5+ {@code ClientInput}: the keys normalised ({@code Vec2.normalized}), x0.98, the item (x0.2) and the
     * crouching pose (x0.3), then scaled for square movement ({@code modifyInputSpeedForSquareMovement}).
     */
    private void squareInput(int strafe, int forward, boolean usingItem, boolean slow) {
        float sx = (float) strafe;
        float sz = (float) forward;
        float len = (float) Math.sqrt((double) (sx * sx + sz * sz));
        if (len < 1.0E-4F) {
            this.strafe = 0.0F;
            this.forward = 0.0F;
            return;
        }
        sx /= len;
        sz /= len;
        sx *= 0.98F;
        sz *= 0.98F;
        if (usingItem) {
            sx *= p.own.usePace;
            sz *= p.own.usePace;
        }
        if (slow) {
            sx *= p.own.sneakSpeed;
            sz *= p.own.sneakSpeed;
        }
        float length = (float) Math.sqrt((double) (sx * sx + sz * sz));
        if (length <= 0.0F) {
            this.strafe = sx;
            this.forward = sz;
            return;
        }
        float scale = 1.0F / length;
        float ux = sx * scale;
        float uz = sz * scale;
        float ax = Math.abs(ux);
        float az = Math.abs(uz);
        float extra = az > ax ? ax / az : az / ax;
        float distance = (float) Math.sqrt((double) (1.0F + extra * extra));
        float m = Math.min(length * distance, 1.0F);
        this.strafe = ux * m;
        this.forward = uz * m;
    }

    /** {@code EntityLivingBase.onLivingUpdate}: a motion too small to matter is none. */
    void cutSmall(boolean modern) {
        if (!modern) {
            if (Math.abs(p.motionX) < 0.005D) {
                p.motionX = 0.0D;
            }
            if (Math.abs(p.motionY) < 0.005D) {
                p.motionY = 0.0D;
            }
            if (Math.abs(p.motionZ) < 0.005D) {
                p.motionZ = 0.0D;
            }
        } else {
            // LivingEntity.aiStep: 0.003 per axis; 1.21.5+ zeroes x and z together by the horizontal length.
            if (Protocols.horizontalCutoffByLength(p.protocol)) {
                if (p.motionX * p.motionX + p.motionZ * p.motionZ < 9.0E-6D) {
                    p.motionX = 0.0D;
                    p.motionZ = 0.0D;
                }
            } else {
                if (Math.abs(p.motionX) < 0.003D) {
                    p.motionX = 0.0D;
                }
                if (Math.abs(p.motionZ) < 0.003D) {
                    p.motionZ = 0.0D;
                }
            }
            if (Math.abs(p.motionY) < 0.003D) {
                p.motionY = 0.0D;
            }
        }
    }
}
