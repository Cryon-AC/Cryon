package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.geometry.LookVector;

import java.util.Arrays;

/**
 * Minecraft protocol numbers of the releases a client can join with (through ViaVersion/ViaRewind on the 1.8.8
 * server), and their names. Facts of the protocol, one number per range of releases that share it.
 */
public final class Protocols {

    /** Not known (PacketEvents' {@code UNKNOWN}, or nothing reported). */
    public static final int UNKNOWN = -1;
    public static final int V1_7_2 = 4;
    public static final int V1_7_6 = 5;
    public static final int V1_8 = 47;
    public static final int V1_9 = 107;
    public static final int V1_11 = 315;
    public static final int V1_13 = 393;
    public static final int V1_14 = 477;
    public static final int V1_15 = 573;
    public static final int V1_16_2 = 751;
    public static final int V1_17 = 755;
    public static final int V1_18_2 = 758;
    public static final int V1_19_4 = 762;
    public static final int V1_20 = 763;
    public static final int V1_20_2 = 764;
    public static final int V1_20_5 = 766;
    public static final int V1_21 = 767;
    public static final int V1_21_2 = 768;
    public static final int V1_21_4 = 769;
    public static final int V1_21_5 = 770;
    public static final int V1_21_9 = 773;
    public static final int V1_21_11 = 774;
    public static final int V26_1 = 775;
    public static final int V26_3 = 777;
    public static final int V26_4 = 778;

    private static final int[] NUMBERS = {
            4, 5, 47, 107, 108, 109, 110, 210, 315, 316, 335, 338, 340, 393, 401, 404, 477, 480, 485, 490, 498, 573,
            575, 578, 735, 736, 751, 753, 754, 755, 756, 757, 758, 759, 760, 761, 762, 763, 764, 765, 766, 767, 768,
            769, 770, 771, 772, 773, 774, 775, 776, 777, 778, 779};
    private static final String[] NAMES = {
            "1.7.2-1.7.5", "1.7.6-1.7.10", "1.8.x", "1.9", "1.9.1", "1.9.2", "1.9.3-1.9.4", "1.10.x", "1.11",
            "1.11.1-1.11.2", "1.12", "1.12.1", "1.12.2", "1.13", "1.13.1", "1.13.2", "1.14", "1.14.1", "1.14.2",
            "1.14.3", "1.14.4", "1.15", "1.15.1", "1.15.2", "1.16", "1.16.1", "1.16.2", "1.16.3", "1.16.4-1.16.5",
            "1.17", "1.17.1", "1.18-1.18.1", "1.18.2", "1.19", "1.19.1-1.19.2", "1.19.3", "1.19.4", "1.20-1.20.1",
            "1.20.2", "1.20.3-1.20.4", "1.20.5-1.20.6", "1.21-1.21.1", "1.21.2-1.21.3", "1.21.4", "1.21.5",
            "1.21.6", "1.21.7-1.21.8", "1.21.9-1.21.10", "1.21.11", "26.1-26.1.2", "26.2", "26.3", "26.4",
            "26.4.1"};

    private Protocols() {
    }

    /** The releases that use {@code protocol} ("1.21.4"), or {@code "protocol <n>"} for a number not listed. */
    public static String name(int protocol) {
        int i = Arrays.binarySearch(NUMBERS, protocol);
        return i >= 0 ? NAMES[i] : protocol == UNKNOWN ? "an unknown version" : "protocol " + protocol;
    }

    /** True for a protocol number of a release (listed here). */
    public static boolean known(int protocol) {
        return Arrays.binarySearch(NUMBERS, protocol) >= 0;
    }

    /** 1.7.2-1.7.10 (ViaRewind). */
    public static boolean legacy(int protocol) {
        return protocol == V1_7_2 || protocol == V1_7_6;
    }

    /** 1.9 or newer (ViaVersion), including numbers newer than any listed. */
    public static boolean newerThan18(int protocol) {
        return protocol > V1_8;
    }

    // Client facts per release, read from the decompiled vanilla clients (docs/CLIENT-1.9.md). An unknown number
    // (-1) counts as 1.8: such a client is not judged by these.

    /**
     * The pick ray hits a player's box grown by this: {@code getCollisionBorderSize()} 0.1F up to 1.8, 0 from 1.9
     * ({@code Entity.getPickRadius()}).
     */
    public static double pickBorder(int protocol) {
        return newerThan18(protocol) ? 0.0D : (double) 0.1F;
    }

    /** Eye height while sneaking: 1.62F - 0.08F up to 1.13.2, the crouching pose's 1.27F from 1.14. */
    public static double sneakEyeHeight(int protocol) {
        return protocol >= V1_14 ? (double) 1.27F : (double) (1.62F - 0.08F);
    }

    /** 1.13+: sprinting in water swims, with the swimming pose's eye height 0.4F. */
    public static boolean swims(int protocol) {
        return protocol >= V1_13;
    }

    /** 1.14+: shift while flying keeps the standing pose ({@code isShiftKeyDown() && !abilities.flying}). */
    public static boolean flyingShiftStands(int protocol) {
        return protocol >= V1_14;
    }

    /**
     * 1.14+: another player whose sneak flag is set has the crouching pose, a 1.5-high box. The client takes the pose
     * from the server ({@code RemotePlayer} does not compute it); ViaVersion adds it to the {@code S1C} that carries
     * the flag ({@code EntityPacketRewriter1_14.recalculatePlayerPose}), so it applies when that packet is processed.
     */
    public static boolean othersCrouch(int protocol) {
        return protocol >= V1_14;
    }

    /**
     * Up to 1.10 the pick aims with the head yaw, one tick behind ({@code EntityLivingBase.getLook(1.0F)}, MC-67665),
     * and the current pitch; from 1.11 the client's own player picks with its current rotation.
     */
    public static boolean picksWithHeadYaw(int protocol) {
        return protocol < V1_11;
    }

    /** The {@link LookVector} formula of the client's look vector. */
    public static int lookFormula(int protocol) {
        return protocol >= V1_21_11 ? LookVector.FORMULA_DOUBLE_INDEX
                : protocol >= V1_13 ? LookVector.FORMULA_MODERN : LookVector.FORMULA_LEGACY;
    }

    /** Smallest move the client reports: {@code sqrt(9.0E-4) = 0.03} up to 1.18.1, {@code 2.0E-4} from 1.18.2. */
    public static double movementThreshold(int protocol) {
        return protocol >= V1_18_2 ? 2.0E-4D : 0.03D;
    }

    /** The client's own test, on the squared move: {@code > 9.0E-4}, from 1.18.2 {@code > Mth.square(2.0E-4)}. */
    public static double movementThresholdSquared(int protocol) {
        return protocol >= V1_18_2 ? 2.0E-4D * 2.0E-4D : 9.0E-4D;
    }

    /**
     * 1.21+: the use-item packet carries the rotation, and ViaVersion ({@code fix-1_21-placement-rotation}, on by
     * default) writes a flying packet with the last position and that rotation right before it on older servers.
     */
    public static boolean useCarriesRotation(int protocol) {
        return protocol >= V1_21;
    }

    /**
     * 1.17-1.20.6: {@code MultiPlayerGameMode.useItem} sends a position-and-look packet (the current position, rotation
     * and onGround) before every use-item packet, also for a use that ViaVersion cancels (an off hand, a sword with
     * {@code shield-blocking}). It is not the tick's movement: {@code LocalPlayer}'s last sent position and rotation stay.
     */
    public static boolean useSendsPosition(int protocol) {
        return protocol >= V1_17 && protocol < V1_21;
    }

    /**
     * {@code EntityLivingBase.onLivingUpdate}: a motion component smaller than this is zeroed before the move, 0.005 up
     * to 1.8 and 0.003 from 1.9 ({@code LivingEntity.aiStep}).
     */
    public static double motionCutoff(int protocol) {
        return newerThan18(protocol) ? 0.003D : 0.005D;
    }

    /**
     * 1.21.5+: the horizontal motion is zeroed as a whole when its length is under the cutoff ({@code
     * horizontalDistanceSqr() < 9.0E-6}), not each of x and z on its own; y keeps the per-axis rule.
     */
    public static boolean horizontalCutoffByLength(int protocol) {
        return protocol >= V1_21_5;
    }

    /**
     * 1.14+: {@code Entity.collideBoundingBox} moves y first, then the larger of x and z ({@code Math.abs(x) <
     * Math.abs(z)}: z before x); up to 1.13 always y, x, z ({@code Entity.move}).
     */
    public static boolean collisionAxesByMagnitude(int protocol) {
        return protocol >= V1_14;
    }

    /**
     * 1.16.2+: a sneaking player is held back from an edge also in the air while its fall distance is under the step
     * height and ground is that close below ({@code Player.isAboveGround}, MC-2404); up to 1.16.1 only on the ground.
     */
    public static boolean sneakEdgeInAir(int protocol) {
        return protocol >= V1_16_2;
    }

    // Movement (PredictionA's version branches, PlayerPhysics). Facts from Grim's version branches and the
    // decompiled clients (docs/CLIENT-1.9.md, CREDITS.md).

    /**
     * Ground acceleration {@code speed * f / friction^3}: {@code 0.16277136F / (slipperiness * 0.91F)^3} up to 1.12.2,
     * {@code 0.16277137F} in 1.13 and {@code 0.21600002F / slipperiness^3} from 1.14
     * ({@code LivingEntity.getFrictionInfluencedSpeed}).
     */
    public static float groundAcceleration(int protocol, float slipperiness) {
        if (protocol >= V1_14) {
            return 0.21600002F / (slipperiness * slipperiness * slipperiness);
        }
        float f4 = slipperiness * 0.91F;
        return (protocol >= V1_13 ? 0.16277137F : 0.16277136F) / (f4 * f4 * f4);
    }

    /**
     * Speed in the air: up to 1.18.1 {@code 0.02F}, plus {@code 0.02F * 0.3D} (double) after a sprinting tick;
     * 1.18.2-1.19.3 {@code 0.02F + 0.006F} (float); from 1.19.4 {@code 0.025999999F} while sprinting now
     * ({@code Player.getFlyingSpeed}).
     */
    public static float airSpeed(int protocol, boolean sprinting, boolean sprintedBefore) {
        if (protocol >= V1_19_4) {
            return sprinting ? 0.025999999F : 0.02F;
        }
        if (!sprintedBefore) {
            return 0.02F;
        }
        return protocol >= V1_18_2 ? 0.02F + 0.006F : (float) ((double) 0.02F + (double) 0.02F * 0.3D);
    }

    /**
     * 1.14+: the input vector is doubles ({@code Entity.getInputVector}): scaled after normalising, rotated with float
     * sines in double; up to 1.13.2 floats ({@code moveFlying}).
     */
    public static boolean doubleInput(int protocol) {
        return protocol >= V1_14;
    }

    /** 1.21.5+: the keys are normalised first and scaled for square movement ({@code ClientInput}). */
    public static boolean squareInput(int protocol) {
        return protocol >= V1_21_5;
    }

    /** 1.14+: the sneak slowdown follows the pose of the end of the last tick ({@code isMovingSlowly}). */
    public static boolean sneakSlowsByPose(int protocol) {
        return protocol >= V1_14;
    }

    /** How far below the box the sneak edge looks for ground: 1.0 up to 1.10, the step height 0.6F from 1.11. */
    public static double sneakEdgeDrop(int protocol) {
        return protocol >= V1_11 ? (double) 0.6F : 1.0D;
    }

    /**
     * 1.20.5+: the sneak edge tests only the space under the feet ({@code Player.canFallAtLeast}), down by the drop plus
     * {@code 1.0E-5F} (from 1.21.5 {@code 1.0E-7}); before, the whole box moved down.
     */
    public static boolean sneakEdgeUnderFeet(int protocol) {
        return protocol >= V1_20_5;
    }

    /**
     * 1.14+: {@code Entity.collide} steps with three tries (up then across, the box grown along the move, then up
     * alone) and drops a move of {@code lengthSqr <= 1.0E-7}; from 1.21 the step tries each height of the boxes it
     * meets ({@code collectCandidateStepUpHeights}).
     */
    public static boolean modernCollision(int protocol) {
        return protocol >= V1_14;
    }

    /** 1.21+: the step tries the candidate heights of the boxes it meets, lowest first. */
    public static boolean candidateStep(int protocol) {
        return protocol >= V1_21;
    }

    /** 1.18.2+: an axis counts as clipped only if it lost at least {@code 1.0E-5F} ({@code Mth.equal}). */
    public static boolean clipByEpsilon(int protocol) {
        return protocol >= V1_18_2;
    }

    /**
     * Where friction is read: {@code floor(y) - 1} up to 1.14.4, {@code floor(y - 0.5000001)} from 1.15
     * ({@code getBlockPosBelowThatAffectsMyMovement}); from 1.20 at the supporting block's column.
     */
    public static int frictionY(int protocol, double y) {
        if (protocol >= V1_20) {
            return (int) Math.floor(y - 0.500001D);
        }
        return protocol >= V1_15 ? (int) Math.floor(y - 0.5000001D) : (int) Math.floor(y) - 1;
    }

    /** 1.21.2+: every tick ends with {@code CLIENT_TICK_END} (also a tick that sent no movement). */
    public static boolean sendsTickEnd(int protocol) {
        return protocol >= V1_21_2;
    }

    /**
     * 1.9+: a tick without movement or rotation sends no packet, so a flying packet does not end every tick. Not when
     * the translator turns the tick end into a flying packet for such a tick ({@code tickEnd}: ViaVersion 5.13+ on
     * this server for a 1.21.2+ client, {@code PlayerContext.clientTickEnd}).
     */
    public static boolean skipsTicks(int protocol, boolean tickEnd) {
        return newerThan18(protocol) && !(tickEnd && sendsTickEnd(protocol));
    }

    /**
     * 1.9+: a click on an entity sends the attack, then its swing ({@code Minecraft.startAttack}: {@code attack}, then
     * {@code player.swing}); 1.8 swings first ({@code clickMouse}: {@code swingItem}, then {@code attackEntity}).
     */
    public static boolean swingsAfterAttack(int protocol) {
        return newerThan18(protocol);
    }

    /** 1.21.11+: a spectator's attack comes without a swing. */
    public static boolean spectatorAttacksWithoutSwing(int protocol) {
        return protocol >= V1_21_11;
    }

    // Other entities: how a release applies the server's position updates to what it shows (docs/CLIENT-1.9.md, "Other
    // entities"), read from each release's packet listener and interpolation code. Used by TrackedPlayer.

    /** A rotation-only packet restarts the 3 steps towards the server position (as a move without delta). */
    public static final int ROTATION_TO_SERVER = 0;
    /** A rotation-only packet restarts the 3 steps towards the shown position: the entity stops where it is. */
    public static final int ROTATION_STOPS = 1;
    /** A rotation-only packet restarts the 3 steps towards the running target, or the shown position without one. */
    public static final int ROTATION_TO_TARGET = 2;
    /**
     * 26.4+ ({@code SteppedInterpolationHandler}): a rotation-only packet adds a step at the running target, weighted
     * with the entity type's update interval, and gives the whole rest 3 ticks again, so the entity gets there sooner.
     */
    public static final int ROTATION_STEPPED = 3;

    /**
     * How far above {@code y / 32} a teleport ({@code S18}) puts its target: 1.7.10's {@code handleEntityTeleport} adds
     * {@code 0.015625D} (1/64; ViaRewind passes the position on unchanged), 1.8+ adds nothing. Relative moves and spawns
     * add nothing in either.
     */
    public static double teleportLift(int protocol) {
        return legacy(protocol) ? 0.015625D : 0.0D;
    }

    /**
     * 1.8-1.16.1: a teleport whose target is within 1/32 (y: 1/64) of the shown position keeps the shown position
     * ({@code handleEntityTeleport}: 1.8 and 1.15-1.16.1 three steps towards it, 1.9-1.14.4 none). 1.7.10 and 1.16.2+
     * always interpolate to the target.
     */
    public static boolean nearTeleportStays(int protocol) {
        return !legacy(protocol) && protocol < V1_16_2;
    }

    /**
     * What a rotation-only packet ({@code S16}) does to the position: up to 1.14.4 {@link #ROTATION_TO_SERVER}
     * ({@code handleEntityMovement} with no delta), 1.15-1.20.1 {@link #ROTATION_STOPS} ({@code lerpTo(getX(), ...)}),
     * 1.20.2-1.21.4 {@link #ROTATION_TO_TARGET} ({@code lerpTargetX()}: the running target while steps are left),
     * 1.21.5-1.21.8 {@link #ROTATION_STOPS} again ({@code moveOrInterpolateTo(position(), ...)}), 1.21.9+
     * {@link #ROTATION_TO_TARGET} ({@code moveOrInterpolateTo} without a position: {@code InterpolationHandler.position()}),
     * 26.4+ {@link #ROTATION_STEPPED}.
     */
    public static int rotationOnly(int protocol) {
        if (protocol >= V26_4) {
            return ROTATION_STEPPED;
        }
        if (protocol < V1_15) {
            return ROTATION_TO_SERVER;
        }
        if (protocol < V1_20_2 || protocol >= V1_21_5 && protocol < V1_21_9) {
            return ROTATION_STOPS;
        }
        return ROTATION_TO_TARGET;
    }

    /**
     * 1.20.2+: an interpolation step is {@code Mth.lerp(1.0 / n, p, t)} ({@code lerpPositionAndRotationStep}, from
     * 1.21.5 {@code InterpolationHandler.interpolate}); up to 1.20.1 {@code p + (t - p) / n}. Only the first of the three
     * steps rounds differently (a half and a whole are exact in both).
     */
    public static boolean lerpsByFraction(int protocol) {
        return protocol >= V1_20_2;
    }

    /**
     * 26.4+: players and mobs interpolate with {@code SteppedInterpolationHandler}. ViaVersion sends every move and
     * position sync as one step of 3 ticks that starts at once ({@code startImmediately}, {@code
     * EntityPacketRewriter26_3}/{@code 26_4}: the server is older than 26.3), so a move restarts from the shown position
     * as before, with float fractions ({@code advanceByWeight / weight}: {@code 1F / 3F}, then a half) and a last step
     * that lands exactly on the target. Only a rotation-only packet differs ({@link #ROTATION_STEPPED}). 26.3 queues the
     * steps instead ({@link #queuedInterpolation}).
     */
    public static boolean steppedInterpolation(int protocol) {
        return protocol >= V26_4;
    }

    /**
     * 26.3: {@code SteppedInterpolationHandler} without {@code startImmediately}: every update adds a step behind those
     * not walked yet, and the entity walks them faster the more are left ({@code tracking/StepRows}).
     */
    public static boolean queuedInterpolation(int protocol) {
        return protocol >= V26_3 && protocol < V26_4;
    }

    /**
     * 1.21.2+: ViaVersion sends teleports as {@code ENTITY_POSITION_SYNC} ({@code EntityPacketRewriter1_21_2}), which the
     * client applies at once, without interpolation, when the shown position is more than 64 blocks from the target
     * ({@code distanceToSqr > 4096}).
     */
    public static boolean teleportSnapsFar(int protocol) {
        return protocol >= V1_21_2;
    }

    /**
     * 1.21.9+: an update that restates the running interpolation (its target position and rotation) changes nothing
     * ({@code InterpolationHandler.interpolateTo}); before, every update restarts the 3 steps.
     */
    public static boolean keepsRestatedTarget(int protocol) {
        return protocol >= V1_21_9;
    }

    /**
     * ViaVersion 5.13.0+ (#5149) follows every teleport of a living entity to a 1.9-1.14.4 client with a rotation-only
     * packet, which restarts the 3 steps towards the teleport's position: a near teleport then moves the entity after
     * all. Whether the translating ViaVersion (on this server or a proxy) does is not known, so both are kept.
     */
    public static boolean teleportMayAddRotation(int protocol) {
        return protocol >= V1_9 && protocol < V1_15;
    }
}
