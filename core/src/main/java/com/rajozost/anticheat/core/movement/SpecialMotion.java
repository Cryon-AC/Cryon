package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.DoubleIndexMath;
import com.rajozost.anticheat.geometry.FastMath;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.ModernFastMath;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.geometry.VanillaMath;

/**
 * Motion of the 1.9+ mechanics a 1.8.9 client does not have, each by the code of the release that runs it (read in the
 * decompiled clients, {@code docs/CLIENT-1.9.md}): elytra gliding, firework boosts, riptide, levitation, slow falling,
 * bubble columns and the honey block's slide. The block rules (powder snow, scaffolding, honey, soul speed) are in
 * {@link SpecialBlocks}.
 *
 * <p>One instance per predictor: it holds the motion it works on and a scratch look vector, so no call allocates.
 * {@code trig} is a {@link LookVector} trig variant (0 vanilla table, 1 OptiFine fast math, 2 exact, 3 modern fast
 * math); the vanilla table is indexed in double from 1.21.11 ({@link DoubleIndexMath}).
 */
public final class SpecialMotion {

    /** {@code (float) (Math.PI / 180.0)}, the constant every release uses for degrees to radians. */
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0D);

    /** {@code 0.98F} as the client multiplies doubles by it. */
    static final double DRAG_Y = (double) 0.98F;

    /** Gravity of a living entity before 1.20.5 and the default of the 1.20.5+ {@code gravity} attribute. */
    public static final double GRAVITY = 0.08D;

    /** Gravity while slow falling and not rising (1.13+). */
    public static final double SLOW_FALL_GRAVITY = 0.01D;

    /** A riptide on the ground first moves the player this far up ({@code TridentItem.releaseUsing}). */
    public static final double RIPTIDE_GROUND_LIFT = (double) 1.1999999F;

    /** Ticks a riptide spin lasts unless it hits an entity or a wall ({@code startAutoSpinAttack(20)}). */
    public static final int RIPTIDE_SPIN_TICKS = 20;

    /** A riptide needs the trident held this many ticks. */
    public static final int RIPTIDE_MIN_USE_TICKS = 10;

    public double motionX;
    public double motionY;
    public double motionZ;

    private final Vec3 look = new Vec3();

    public SpecialMotion set(double x, double y, double z) {
        motionX = x;
        motionY = y;
        motionZ = z;
        return this;
    }

    /**
     * Gravity of this tick: 0.08 (from 1.20.5 the {@code gravity} attribute), and while slow falling (1.13+) at most
     * 0.01 when the motion at the start of the tick does not rise ({@code LivingEntity.getEffectiveGravity}).
     */
    public static double gravity(int protocol, double attribute, boolean slowFalling, double startMotionY) {
        double g = protocol >= Protocols.V1_20_5 ? attribute : GRAVITY;
        if (slowFalling && protocol >= Protocols.V1_13 && startMotionY <= 0.0D) {
            g = protocol >= Protocols.V1_20_5 ? Math.min(g, SLOW_FALL_GRAVITY) : SLOW_FALL_GRAVITY;
        }
        return g;
    }

    /**
     * The vertical motion in the air under Levitation (1.9+), in place of gravity and before the {@code 0.98F} drag:
     * {@code y + (0.05 * (amplifier + 1) - y) * 0.2}. Same in every release up to 26.x.
     */
    public static double levitation(double motionY, int amplifier) {
        return motionY + (0.05D * (double) (amplifier + 1) - motionY) * 0.2D;
    }

    /**
     * One tick of elytra gliding on the motion, before the move ({@code LivingEntity.travel} up to 1.21.1,
     * {@code updateFallFlyingMovement} from 1.21.2), drag included.
     */
    public void glide(int protocol, int trig, float yaw, float pitch, double gravity) {
        lookAt(protocol, trig, yaw, pitch);
        double lx = look.x;
        double ly = look.y;
        double lz = look.z;
        float pitchRad = pitch * DEG_TO_RAD;
        double hLook = Math.sqrt(lx * lx + lz * lz);
        double hSpeed = Math.sqrt(motionX * motionX + motionZ * motionZ);
        double lift;
        if (protocol >= Protocols.V1_21_2) {
            double c = Math.cos(pitchRad);
            lift = c * c;
        } else if (protocol >= Protocols.V1_18_2) {
            double c = Math.cos(pitchRad);
            lift = c * c * Math.min(1.0D, Math.sqrt(lx * lx + ly * ly + lz * lz) / 0.4D);
        } else {
            float c = cos(protocol, trig, pitchRad);
            lift = (double) (float) ((double) c * ((double) c * Math.min(1.0D,
                    Math.sqrt(lx * lx + ly * ly + lz * lz) / 0.4D)));
        }
        if (protocol >= Protocols.V1_13) {
            motionY += gravity * (-1.0D + lift * 0.75D);
        } else {
            motionY += -0.08D + lift * 0.06D;
        }
        boolean guarded = protocol >= Protocols.V1_13;
        if (motionY < 0.0D && hLook > 0.0D) {
            double d = motionY * -0.1D * lift;
            if (guarded) {
                motionX += lx * d / hLook;
                motionY += d;
                motionZ += lz * d / hLook;
            } else {
                motionY += d;
                motionX += lx * d / hLook;
                motionZ += lz * d / hLook;
            }
        }
        if (pitchRad < 0.0F && (!guarded || hLook > 0.0D)) {
            double d = hSpeed * (double) -sin(protocol, trig, pitchRad) * 0.04D;
            motionX += -lx * d / hLook;
            motionY += d * 3.2D;
            motionZ += -lz * d / hLook;
        }
        if (hLook > 0.0D) {
            motionX += (lx / hLook * hSpeed - motionX) * 0.1D;
            motionZ += (lz / hLook * hSpeed - motionZ) * 0.1D;
        }
        motionX *= (double) 0.99F;
        motionY *= DRAG_Y;
        motionZ *= (double) 0.99F;
    }

    /**
     * One firework rocket attached to a gliding player ({@code FireworkRocketEntity.tick}, 1.11.1+, same up to 26.x):
     * {@code m += look * 0.1 + (look * 1.5 - m) * 0.5} per axis.
     */
    public void firework(int protocol, int trig, float yaw, float pitch) {
        lookAt(protocol, trig, yaw, pitch);
        motionX += look.x * 0.1D + (look.x * 1.5D - motionX) * 0.5D;
        motionY += look.y * 0.1D + (look.y * 1.5D - motionY) * 0.5D;
        motionZ += look.z * 0.1D + (look.z * 1.5D - motionZ) * 0.5D;
    }

    /**
     * Strength of a riptide of the given level (1.13+): {@code 3.0F * ((1.0F + level) / 4.0F)} up to 1.20.6, from 1.21
     * the enchantment's {@code trident_spin_attack_strength} ({@code 1.5 + 0.75 * (level - 1)}, the same values).
     * 0 for level 0.
     */
    public static float riptideStrength(int protocol, int level) {
        if (level <= 0) {
            return 0.0F;
        }
        if (protocol >= Protocols.V1_21) {
            return 1.5F + 0.75F * (float) (level - 1);
        }
        return 3.0F * ((1.0F + (float) level) / 4.0F);
    }

    /**
     * The push of a riptide ({@code TridentItem.releaseUsing}, on the client when the use key is released, before the
     * tick that follows): the look direction by the trident's own float formula, scaled to {@code strength}.
     */
    public void riptide(int protocol, int trig, float yaw, float pitch, float strength) {
        float yawRad = yaw * DEG_TO_RAD;
        float pitchRad = pitch * DEG_TO_RAD;
        float x = -sin(protocol, trig, yawRad) * cos(protocol, trig, pitchRad);
        float y = -sin(protocol, trig, pitchRad);
        float z = cos(protocol, trig, yawRad) * cos(protocol, trig, pitchRad);
        float length = (float) Math.sqrt((double) (x * x + y * y + z * z));
        x *= strength / length;
        y *= strength / length;
        z *= strength / length;
        motionX += (double) x;
        motionY += (double) y;
        motionZ += (double) z;
    }

    /** A riptide spin that touches a living entity reverses the motion ({@code checkAutoSpinAttack}). */
    public void spinHit() {
        motionX *= -0.2D;
        motionY *= -0.2D;
        motionZ *= -0.2D;
    }

    /**
     * Vertical motion over the top block of a bubble column ({@code Entity.onAboveBubbleCol}): down to -0.9 by 0.03 a
     * tick over magma, up to 1.8 by 0.1 over soul sand.
     */
    public static double bubbleAbove(double motionY, boolean dragDown) {
        return dragDown ? Math.max(-0.9D, motionY - 0.03D) : Math.min(1.8D, motionY + 0.1D);
    }

    /** Vertical motion inside a bubble column ({@code onInsideBubbleColumn}): -0.3 by 0.03 or 0.7 by 0.06. */
    public static double bubbleInside(double motionY, boolean dragDown) {
        return dragDown ? Math.max(-0.3D, motionY - 0.03D) : Math.min(0.7D, motionY + 0.06D);
    }

    /**
     * Whether the top value applies: the block above the column is air, from 1.21.5 any block with an empty collision
     * shape and no fluid.
     */
    public static boolean bubbleColumnTop(int protocol, boolean aboveIsAir, boolean aboveHasNoCollisionAndNoFluid) {
        return protocol >= Protocols.V1_21_5 ? aboveHasNoCollisionAndNoFluid : aboveIsAir;
    }

    /**
     * Block effects (bubble columns, honey, powder snow, cobwebs) run inside the move up to 1.21.1, so the rest of the
     * tick's gravity and drag act on them; from 1.21.2 they run after the whole travel ({@code applyEffectsFromBlocks}).
     */
    public static boolean blockEffectsAfterTravel(int protocol) {
        return protocol >= Protocols.V1_21_2;
    }

    /**
     * Whether a falling entity slides down the side of a honey block ({@code HoneyBlock.isSlidingDown}): not on the
     * ground, its feet at most at the block's top, falling faster than 0.08 a tick, and sticking out over a side.
     */
    public static boolean honeySliding(int protocol, boolean onGround, double x, double y, double z, double motionY,
                                       int blockX, int blockY, int blockZ, float width) {
        if (onGround || y > (double) blockY + 0.9375D - 1.0E-7D || honeyOldY(protocol, motionY) >= -0.08D) {
            return false;
        }
        double dx = Math.abs((double) blockX + 0.5D - x);
        double dz = Math.abs((double) blockZ + 0.5D - z);
        double edge = 0.4375D + (double) (width / 2.0F);
        return dx + 1.0E-7D > edge || dz + 1.0E-7D > edge;
    }

    /** The slide itself ({@code HoneyBlock.doSlideMovement}): down at 0.05 a tick, sideways slowed in proportion. */
    public void honeySlide(int protocol) {
        double oldY = honeyOldY(protocol, motionY);
        if (oldY < -0.13D) {
            double k = -0.05D / oldY;
            motionX *= k;
            motionZ *= k;
        }
        motionY = honeyNewY(protocol, -0.05D);
    }

    /** From 1.21.2 the effect runs after gravity and drag, so the honey block undoes them first. */
    private static double honeyOldY(int protocol, double motionY) {
        return protocol >= Protocols.V1_21_2 ? motionY / (double) 0.98F + 0.08D : motionY;
    }

    private static double honeyNewY(int protocol, double motionY) {
        return protocol >= Protocols.V1_21_2 ? (motionY - 0.08D) * (double) 0.98F : motionY;
    }

    /** The player's look as {@code getLookAngle} of the release builds it. */
    private void lookAt(int protocol, int trig, float yaw, float pitch) {
        LookVector.variant(Protocols.lookFormula(protocol), trig, yaw, pitch, look);
    }

    static float sin(int protocol, int trig, float value) {
        switch (trig) {
            case 0:
                return protocol >= Protocols.V1_21_11 ? DoubleIndexMath.sin(value) : VanillaMath.sin(value);
            case 1:
                return FastMath.sin(value);
            case 2:
                return (float) Math.sin(value);
            default:
                return ModernFastMath.sin(value);
        }
    }

    static float cos(int protocol, int trig, float value) {
        switch (trig) {
            case 0:
                return protocol >= Protocols.V1_21_11 ? DoubleIndexMath.cos(value) : VanillaMath.cos(value);
            case 1:
                return FastMath.cos(value);
            case 2:
                return (float) Math.cos(value);
            default:
                return ModernFastMath.cos(value);
        }
    }
}
