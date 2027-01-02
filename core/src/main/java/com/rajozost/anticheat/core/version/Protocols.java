package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.ConnectionEvents;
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
    /** 1.10-1.10.2 (one protocol number for releases whose farmland boxes differ, see {@code BlockShapes}). */
    public static final int V1_10 = 210;
    public static final int V1_11 = 315;
    public static final int V1_12 = 335;
    public static final int V1_13 = 393;
    public static final int V1_14 = 477;
    public static final int V1_14_4 = 498;
    public static final int V1_15 = 573;
    public static final int V1_16 = 735;
    /** 1.16.4 and 1.16.5. */
    public static final int V1_16_4 = 754;
    public static final int V1_16_2 = 751;
    public static final int V1_17 = 755;
    public static final int V1_17_1 = 756;
    public static final int V1_18 = 757;
    public static final int V1_18_2 = 758;
    public static final int V1_19 = 759;
    public static final int V1_19_1 = 760;
    public static final int V1_19_3 = 761;
    public static final int V1_19_4 = 762;
    public static final int V1_20 = 763;
    public static final int V1_20_2 = 764;
    /** 1.20.3 and 1.20.4. */
    public static final int V1_20_3 = 765;
    public static final int V1_20_5 = 766;
    public static final int V1_21 = 767;
    public static final int V1_21_2 = 768;
    public static final int V1_21_4 = 769;
    public static final int V1_21_5 = 770;
    /** 1.21.6: sneaking is reported by {@code PLAYER_INPUT} alone. */
    public static final int V1_21_6 = 771;
    /** 1.21.9/1.21.10: a screen also lets go of toggled sprint and sneak ({@code ToggleKeyMapping.release}). */
    public static final int V1_21_9 = 773;
    public static final int V1_21_11 = 774;
    public static final int V26_1 = 775;
    public static final int V26_2 = 776;
    public static final int V26_3 = 777;
    public static final int V26_4 = 778;
    private static final int V26_4_1 = 779;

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

    /**
     * The release whose rules {@code protocol} plays by: 26.4.1 has a number of its own for its game rule and mod list
     * packets alone, so its players and servers are 26.4's.
     */
    public static int rules(int protocol) {
        return protocol == V26_4_1 ? V26_4 : protocol;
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

    /**
     * A right click whose pick eye lies inside the target's box sends the eye as its hit point. Up to 1.12.2 the box's
     * {@code calculateIntercept} tries all six faces, so from inside it returns the exit face and that is the hit point;
     * from 1.13 ({@code AABB.clip}) only the faces the ray enters through are tried, nothing is found from inside, and
     * the pick keeps the eye ({@code raytraceresult == null ? eye : hitVec}; 1.14+ {@code ProjectileUtil
     * .getEntityHitResult}: {@code clip.orElse(from)}).
     */
    public static boolean hitPointAtEyeInside(int protocol) {
        return protocol >= V1_13;
    }

    /** Eye height while sneaking: 1.62F - 0.08F up to 1.13.2, the crouching pose's 1.27F from 1.14. */
    public static double sneakEyeHeight(int protocol) {
        return protocol >= V1_14 ? (double) 1.27F : (double) (1.62F - 0.08F);
    }

    /**
     * The lowest box the client may move with (width 0.6F always): 1.8F up to 1.8.9; 1.9-1.12.2 1.65F while sneaking
     * ({@code EntityPlayer.updateSize}, kept under a low ceiling until the standing box fits); 1.13 0.6F while swimming
     * (kept likewise out of the water), 1.14+ also crawling ({@code Pose.SWIMMING}, when neither the standing nor the
     * crouching 1.5F box fits).
     */
    public static double lowestBox(int protocol) {
        return protocol >= V1_13 ? (double) 0.6F : protocol >= V1_9 ? (double) 1.65F : (double) 1.8F;
    }

    /** 1.13+: sprinting in water swims, with the swimming pose's eye height 0.4F. */
    public static boolean swims(int protocol) {
        return protocol >= V1_13;
    }

    /**
     * 1.14+ ({@code Player.updatePlayerPose}): without room for the box of its pose the client crouches, or lies down where
     * the crouching box has none either, whatever its shift key. A 1.9-1.13.2 client only stays as low as it was
     * ({@link #lowestBox}), with the eye of that box.
     */
    public static boolean crouchesUnderBlocks(int protocol) {
        return protocol >= V1_14;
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
     * 1.9-1.13.2: every player whose sneak flag is set has a 1.65-high box ({@code EntityPlayer.updateSize}, run at the
     * end of each of its updates), others too; 1.8.9 keeps it 1.8 high.
     */
    public static boolean othersShrink(int protocol) {
        return newerThan18(protocol) && protocol < V1_14;
    }

    /**
     * Up to 1.10 the pick aims with the head yaw, one tick behind ({@code EntityLivingBase.getLook(1.0F)}, MC-67665),
     * and the current pitch; from 1.11 the client's own player picks with its current rotation.
     */
    public static boolean picksWithHeadYaw(int protocol) {
        return protocol < V1_11;
    }

    /**
     * 1.21.11+: ViaVersion 5.7.0+ ({@code use-1_8-hitbox-margin}, on by default) gives every item such a client holds
     * on a 1.8 server an {@code attack_range} component (reach 3, creative 4, margin 0.1), and with one in its hand the
     * client picks with it first ({@code LocalPlayer.raycastHitResult}): the head yaw, the box grown by the margin, the
     * hit point on the real box within 3.1 ({@code AttackRange.isInRange}). Fists have no component and keep the normal
     * pick. Assumed on: a server that turned the option off only makes this lenient.
     */
    public static boolean picksWithItemRange(int protocol) {
        return protocol >= V1_21_11;
    }

    /** The {@link LookVector} formula of the client's look vector. */
    public static int lookFormula(int protocol) {
        return protocol >= V26_4 ? LookVector.FORMULA_NEAREST_INDEX
                : protocol >= V1_21_11 ? LookVector.FORMULA_DOUBLE_INDEX
                : protocol >= V1_13 ? LookVector.FORMULA_MODERN : LookVector.FORMULA_LEGACY;
    }

    /** Smallest move the client reports: {@code sqrt(9.0E-4) = 0.03} up to 1.18.1, {@code 2.0E-4} from 1.18.2. */
    public static double movementThreshold(int protocol) {
        return protocol >= V1_18_2 ? 2.0E-4D : 0.03D;
    }

    /**
     * Whether the client has the {@code ConnectionEvents.ATTRIBUTE_*}: 1.21 brought those of Efficiency, Swift Sneak,
     * Depth Strider, Soul Speed and Aqua Affinity, which a client before reads off its items, and 26.2 those of the
     * air, the ground and slime. One it does not have is not sent to it.
     */
    public static boolean hasAttribute(int protocol, int attribute) {
        switch (attribute) {
            case ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY:
            case ConnectionEvents.ATTRIBUTE_SNEAKING_SPEED:
            case ConnectionEvents.ATTRIBUTE_WATER_EFFICIENCY:
            case ConnectionEvents.ATTRIBUTE_MOVEMENT_EFFICIENCY:
            case ConnectionEvents.ATTRIBUTE_SUBMERGED_MINING_SPEED:
                return protocol >= V1_21;
            case ConnectionEvents.ATTRIBUTE_AIR_DRAG:
            case ConnectionEvents.ATTRIBUTE_FRICTION:
            case ConnectionEvents.ATTRIBUTE_BOUNCINESS:
                return protocol >= V26_2;
            case ConnectionEvents.ATTRIBUTE_ATTACK_SPEED:
                return true;
            default:
                return protocol >= V1_20_5; // the others are its own numbers before: its reach, size, steps, falls, jumps
        }
    }

    /** 1.21.9+: an entity velocity arrives rounded to 15 bits of the vector's scale ({@link LowPrecisionVelocity}). */
    public static boolean lowPrecisionVelocity(int protocol) {
        return protocol >= V1_21_9;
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

    /** The server gets that rotation as the client sent it: no movement packet stands in for it. */
    public static boolean useNamesRotation(int client, int server) {
        return Math.min(client, server) >= V1_21;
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
     * 1.21.5+: the horizontal motion is zeroed as a whole when its length is under the cutoff ({@code
     * horizontalDistanceSqr() < 9.0E-6}), not each of x and z on its own; y keeps the per-axis rule.
     */
    public static boolean horizontalCutoffByLength(int protocol) {
        return protocol >= V1_21_5;
    }

    /**
     * 1.21.5+: the tick that lands counts for the fall too, and the damage is what is over three blocks, rounded down
     * ({@code Entity.checkFallDamage}, {@code LivingEntity.calculateFallDamage}); before, that tick does not count and
     * the damage is rounded up.
     */
    public static boolean landingCounts(int server) {
        return server >= V1_21_5;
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

    /**
     * Whether the client is judged on a modern server as the server's own release is, through ViaBackwards.
     */
    public static boolean followedOnModern(int client) {
        return client >= V1_14;
    }

    /**
     * Whether what the server has at height {@code y} is what the client has there: the world of one before 1.17 goes from 0
     * up to 255, and ViaBackwards may put bedrock at its bottom ({@code bedrock-at-y-0}).
     */
    public static boolean seesHeight(int client, int y) {
        return client >= V1_17 || y > 0 && y < 256;
    }

    /**
     * Whether ViaBackwards answers a modern server's transactions in the client's place, unless it is told to send them on
     * as the ones that such a client knows ({@code handlePingsAsInvAcknowledgements}).
     */
    public static boolean viaMayAnswer(int client) {
        return client < V1_17;
    }

    /**
     * 1.19+: the client puts a player inside a block back where it stood when it changed that block itself, once the
     * server's answer brings the block back ({@code ClientLevel.syncBlockState}).
     */
    public static boolean putsBack(int protocol) {
        return protocol >= V1_19;
    }

    /** 1.19+: no sneak edge while the move goes up ({@code maybeBackOffFromEdge}: {@code y <= 0}). */
    public static boolean sneakEdgeOnlyDown(int protocol) {
        return protocol >= V1_19;
    }

    /**
     * 1.21.4 counts no fall distance on the client ({@code Entity.move}: {@code !isControlledByClient()}), so its sneak
     * edge in the air holds however far it fell ({@link #sneakEdgeInAir}).
     */
    public static boolean countsFall(int protocol) {
        return protocol != V1_21_4;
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

    /** 1.14+: the pose of the end of the last tick slows ({@code isMovingSlowly}); up to 1.14.4 the key itself, too. */
    public static boolean sneakSlowsByPose(int protocol) {
        return protocol >= V1_14;
    }

    /**
     * Sneaking stops a running sprint before the move: up to 1.13.2 the shift key scales {@code moveForward} below the
     * 0.8 the sprint needs; 1.21.4 stops it for the crouching pose ({@code shouldStopSprinting}: {@code isMovingSlowly}).
     * 1.14-1.21.3 and 1.21.5+ keep it while any forward impulse is left ({@code hasForwardImpulse}) and only refuse to
     * start it crouched ({@code forwardImpulse >= 0.8} after the 0.3, 1.21.5+ {@code canStartSprinting}).
     */
    public static boolean sneakStopsSprint(int protocol) {
        return protocol < V1_14 || protocol == V1_21_4;
    }

    /**
     * 1.18+: a wall stops the sprint only if the move it left is more than 8 degrees off the keys' direction
     * ({@code LocalPlayer.isHorizontalCollisionMinor}: {@code acos < 0.13962634F}); before, any wall did.
     */
    public static boolean minorWallKeepsSprint(int protocol) {
        return protocol >= V1_18;
    }

    /**
     * 1.14-1.18.1: a move stopped on both axes in a corner loses only its z motion ({@code Entity.move} puts back the
     * x motion it had read before zeroing it), so the x motion builds up against the wall.
     */
    public static boolean cornerKeepsX(int protocol) {
        return protocol >= V1_14 && protocol < V1_18_2;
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

    /**
     * 1.14-1.20.6: after a step the box goes down by its lift and by the move's own fall ({@code Entity.collide}:
     * {@code -vec3.y + movement.y}), so a step across a corner and off the edge ends lower than it began, and a jump or a
     * knockback first passes under a low ceiling and then rises. Before, it goes down by the lift alone; from 1.21 it does
     * not go down again.
     */
    public static boolean stepFalls(int protocol) {
        return protocol >= V1_14 && !candidateStep(protocol);
    }

    /** 1.21+: the step tries the candidate heights of the boxes it meets, lowest first. */
    public static boolean candidateStep(int protocol) {
        return protocol >= V1_21;
    }

    /** 1.18.2+: an axis stops (its motion) only if it lost at least {@code 1.0E-5F} ({@code Mth.equal}). */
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
     * 1.21.2+: the keys are sent when one changes, not with every riding tick; ViaVersion repeats the last ones it saw
     * since the player mounted after each rotation packet ({@code ClientVehicleStorage}).
     */
    public static boolean sendsKeysOnChange(int protocol) {
        return protocol >= V1_21_2;
    }

    /**
     * 1.9+: the combat event that names the own player dead ({@code S42} ENTITY_DIED) opens the death screen; 1.8.9
     * opens it only in a tick with the health at 0.
     */
    public static boolean combatEventKills(int protocol) {
        return newerThan18(protocol);
    }

    /**
     * Whether a frame also handles the packets that arrive while it works on others, before ticks that were due when it
     * began: 1.14+ until none is left ({@code BlockableEventLoop.runAllTasks}), 1.7 the same in every tick
     * ({@code NetworkManager.processReceivedPackets}). 1.8-1.13 leaves them for the next frame.
     */
    public static boolean handlesPacketsAsTheyCome(int protocol) {
        return legacy(protocol) || protocol >= V1_14;
    }

    /**
     * 1.12.2+ (1.12.2, 1.14.4, 1.20.5 and 1.21.11 read): the client's timer only divides elapsed time by the tick length
     * ({@code Timer.updateTimer}, later {@code advanceTime}), without 1.8's {@code timeSyncAdjustment}, so no freeze makes
     * it run slow afterwards.
     */
    public static boolean steadyTimer(int protocol) {
        return protocol >= 340;
    }

    /**
     * 1.21.4+: for at most how many ticks after a join or respawn the client does not tick its player ({@code
     * LocalPlayer.tick}: only once {@code hasClientLoaded}), 0 for the releases that always do. Up to 1.21.8 the player
     * counts them ({@code clientLoadedTimeoutTimer} 60: the 60th tick runs), from 1.21.9 the wait ends after 30 s
     * ({@code LevelLoadTracker.CLIENT_WAIT_TIMEOUT_MS}, a close delay of 0.5 s at most).
     */
    public static int worldLoadTicks(int protocol) {
        return protocol < V1_21_4 ? 0 : protocol < V1_21_9 ? 60 : 620;
    }

    /**
     * The id of the serverbound {@code PLAYER_INPUT} packet (keys, one byte) in the client's own protocol, or -1 before
     * 1.21.2 and for a number not listed (ViaVersion's {@code ServerboundPackets1_21_2}, {@code 1_21_4},
     * {@code 1_21_5}, {@code 1_21_6} and {@code 26_1}/{@code 26_3}; the same packet in each).
     */
    public static int playerInputPacketId(int protocol) {
        if (protocol < V1_21_2 || protocol > 779) {
            return -1;
        }
        if (protocol == V1_21_2) {
            return 0x28;
        }
        if (protocol <= V1_21_5) {
            return 0x29;
        }
        return protocol <= V1_21_11 ? 0x2A : 0x2B;
    }

    /**
     * The id of the serverbound {@code CLIENT_TICK_END} packet (no payload) in the client's own protocol, or -1 where
     * {@link #playerInputPacketId} has none either.
     */
    public static int tickEndPacketId(int protocol) {
        if (playerInputPacketId(protocol) < 0) {
            return -1;
        }
        return protocol <= V1_21_5 ? 0x0B : protocol <= V1_21_11 ? 0x0C : 0x0D;
    }

    /**
     * The id of the clientbound {@code UPDATE_ATTRIBUTES} packet in the protocol of a 1.20.5+ client, or -1 before that
     * and for a number not listed (ViaVersion's {@code ClientboundPackets1_20_5} to {@code 26_4}).
     */
    public static int attributesPacketId(int protocol) {
        if (protocol < V1_20_5 || protocol > V26_4) {
            return -1;
        }
        if (protocol < V1_21_9) {
            return protocol < V1_21_2 ? 0x75 : 0x7C;
        }
        return protocol < V26_1 ? 0x81 : protocol < V26_3 ? 0x83 : protocol < V26_4 ? 0x86 : 0x87;
    }

    /**
     * The id of the serverbound {@code PLAYER_COMMAND} packet in the protocol of a client that says there when it
     * sneaks, known for 1.14 to 1.21.1, whose word ViaBackwards passes on late ({@code ViaInputTap}); otherwise -1.
     */
    public static int sneakPacketId(int protocol) {
        if (protocol < V1_14 || protocol >= V1_21_2) {
            return -1;
        }
        if (protocol < V1_19) {
            return protocol >= V1_16 && protocol < V1_17 ? 0x1C : 0x1B;
        }
        if (protocol < V1_19_4) {
            return protocol == V1_19_1 ? 0x1E : 0x1D;
        }
        return protocol < V1_20_2 ? 0x1E : protocol < V1_20_3 ? 0x21 : protocol < V1_20_5 ? 0x22 : 0x25;
    }

    /**
     * Whether ViaBackwards tells the server when the client sneaks on a timer of its own ({@code
     * PlayerPacketsTickTask}): up to 50 ms late, and not at all when it stops again before that.
     */
    public static boolean sneaksLate(int client, int server) {
        return server >= V1_21_6 && client < V1_21_2;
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
     * 1.19.4+: a keep-alive that arrives while the game has been inside {@code glfwPollEvents} for over 200 ms (a window
     * dragged or resized) is answered in the first client tick after it, not at once on the network thread
     * ({@code handleKeepAlive}: {@code sendWhen(..., () -> !RenderSystem.isFrozenAtPollEvents(), 1 min)}; the deferred
     * answers go in {@code ClientPacketListener.tick} from {@code MultiPlayerGameMode.tick}, after the frame's own
     * transaction answers). 1.19-1.19.3 and older answer at once.
     */
    public static boolean defersKeepAliveWhileFrozen(int protocol) {
        return protocol >= V1_19_4;
    }

    /**
     * Whether a double tap of the forward key starts the sprint only on the ground (from 1.13 also with the eyes in
     * water). 1.21.5+ {@code LocalPlayer.aiStep} asks only {@code canStartSprinting}: in the air too.
     */
    public static boolean doubleTapNeedsGround(int protocol) {
        return protocol < V1_21_5;
    }

    /**
     * Whether the client may abort its dig ({@code ABORT}) between two ticks: a teleport from the packet handler ({@code
     * ClientPacketListener.handleMovePlayer}) and the pause menu ({@code Minecraft.pauseGame}) since 26.3, and since 26.4
     * every screen that opens ({@code Gui.setScreen}). Before, only the click code aborts, after the attacks.
     */
    public static boolean abortsBetweenTicks(int protocol) {
        return protocol >= V26_3;
    }

    /**
     * The most ticks a double tap of the forward key may take ({@code sprintTriggerTime}): 7, from 1.21.9 the
     * {@code sprintWindow} option (0 to 10, default 7).
     */
    public static int doubleTapTicks(int protocol) {
        return protocol >= V1_21_9 ? 10 : 7;
    }

    /**
     * {@link #respawnKeepsKeys(int)} for a respawn packet that says what it keeps
     * ({@code ConnectionEvents.serverRespawnKeeps}): 1.20+ carry the keys over only with the player's data
     * ({@code shouldKeep(KEEP_ENTITY_DATA)}; 1.19.3-1.20.2, 1.20.5, 1.21, 1.21.2, 1.21.5, 1.21.6 and 1.21.11 read).
     */
    public static boolean respawnKeepsKeys(int protocol, int kept) {
        return protocol >= V1_16 && (protocol < V1_20 || (kept & ConnectionEvents.RESPAWN_KEEPS_DATA) != 0);
    }

    /**
     * The new player of a respawn has the old one's last sent {@code PLAYER_INPUT}: 1.21.6+ hand it over with the
     * player's data ({@code getLastSentInput}); 1.21.2-1.21.5 start from no keys every time (1.21.2, 1.21.5 and 1.21.6
     * read).
     */
    public static boolean respawnKeepsInput(int protocol, int kept) {
        return protocol >= V1_21_6 && (kept & ConnectionEvents.RESPAWN_KEEPS_DATA) != 0;
    }

    /** 1.21.9+: blindness stops a running sprint ({@code isMobilityRestricted}); before, it only kept one from starting. */
    public static boolean blindnessStopsSprint(int protocol) {
        return protocol >= V1_21_9;
    }

    /**
     * 1.9+: a click on an entity sends the attack, then its swing ({@code Minecraft.startAttack}: {@code attack}, then
     * {@code player.swing}); 1.8 swings first ({@code clickMouse}: {@code swingItem}, then {@code attackEntity}).
     */
    public static boolean swingsAfterAttack(int protocol) {
        return newerThan18(protocol);
    }

    /**
     * Up to 1.12.2 the camera turns once per frame by {@code (float) counts * f1} degrees times 0.15 in double, rounded
     * to float ({@code EntityRenderer.updateCameraAndRender}, {@code Entity.turn}/{@code setAngles}), with
     * {@code f1 = f * f * f * 8.0F} and {@code f = sensitivity * 0.6F + 0.2F} in float, as 1.8.9.
     */
    public static final int MOUSE_FRAME_FLOAT_F1 = 0;
    /**
     * 1.13-1.16.5: on every cursor event of GLFW ({@code MouseHandler.onMove} calls {@code turnPlayer}) and once per
     * frame, by {@code counts * d1 * 0.15} in double, rounded to float on the sum ({@code Entity.turn(double, double)}),
     * with {@code d1 = d * d * d * 8.0} and {@code d = sensitivity * 0.6F + 0.2F} in double; the counts are the
     * cursor's double positions.
     */
    public static final int MOUSE_EVENT_DOUBLE = 1;
    /** 1.17-1.20.4: on every cursor event, by {@code (float) (counts * d1) * 0.15F} added in float. */
    public static final int MOUSE_EVENT_FLOAT = 2;
    /** 1.20.5+: once per frame ({@code MouseHandler.handleAccumulatedMovement}), by the same float arithmetic. */
    public static final int MOUSE_FRAME_FLOAT = 3;

    /** How the release turns the camera with the mouse (decompiled clients, docs/CLIENT-1.9.md). */
    public static int mouseTurn(int protocol) {
        return protocol >= V1_20_5 ? MOUSE_FRAME_FLOAT : protocol >= V1_17 ? MOUSE_EVENT_FLOAT
                : protocol >= V1_13 ? MOUSE_EVENT_DOUBLE : MOUSE_FRAME_FLOAT_F1;
    }

    /**
     * 1.13-1.20.4 turn the camera on every cursor event, so a tick's turn is the sum of one rounded turn per event: with
     * a mouse that reports one count at a time, every count of a tick adds the same float increment (within one binade
     * of the angle), and turns of the same count total are the same float whatever the frames.
     */
    public static boolean turnsPerCursorEvent(int protocol) {
        int m = mouseTurn(protocol);
        return m == MOUSE_EVENT_DOUBLE || m == MOUSE_EVENT_FLOAT;
    }

    /**
     * Up to 26.2 a use, placement or interaction that succeeds swings right after it; from 26.3 it swings on the
     * client's own screen only ({@code Minecraft.startUseItem}: {@code swing(hand, animation, false)}).
     */
    public static boolean useSwings(int protocol) {
        return protocol < V26_3;
    }

    /** 1.21.11+: a spectator's attack comes without a swing. */
    public static boolean spectatorAttacksWithoutSwing(int protocol) {
        return protocol >= V1_21_11;
    }

    // Block picks (place and dig checks, BlockPick).

    /**
     * 1.14+: a block pick that starts inside the block's outline hits it there ({@code VoxelShape.clip}: the start plus
     * 0.001 of the ray, the face opposite the ray's nearest direction, {@code inside}). Up to 1.12 the ray leaves
     * through a face ({@code calculateIntercept} takes both planes of each axis); 1.13 only enters (no hit).
     */
    public static boolean insideHits(int protocol) {
        return protocol >= V1_14;
    }

    /**
     * 1.16+: fire has an outline ({@code BaseFireBlock}: a 1/16 layer on the floor, or on the faces it burns on), so the
     * block pick stops at it and a click or dig can name it. Up to 1.15.2 its shape is empty, as 1.8's
     * {@code canCollideCheck}.
     */
    public static boolean picksFire(int protocol) {
        return protocol >= V1_16;
    }

    /**
     * From 1.14 the client keeps the block it dug after a break ({@code destroyBlockPos}); up to 1.13.2
     * {@code onPlayerDestroyBlock} sets its y to -1. With the button held, a block that comes back (a refused break, a
     * cobblestone generator) is then dug on without a new START.
     */
    public static boolean keepsBrokenBlock(int protocol) {
        return protocol >= V1_14;
    }

    // Packet facts per release for the packet checks (BadPackets, PacketOrder), from the decompiled clients and
    // ViaVersion 5.13's rewriters (docs/CLIENT-1.9.md, "BadPackets and PacketOrder").

    /**
     * Up to 1.12.2 the open screen's mouse and keys are handled inside the tick ({@code runTick}:
     * {@code currentScreen.handleInput()}), so a window click ({@code C0E}) belongs to a tick. From 1.13 they come from
     * GLFW callbacks ({@code MouseHandler.onPress}, {@code KeyboardHandler.keyPress}) while the frame polls its events,
     * after the frame's ticks: a window click belongs to no tick.
     */
    public static boolean windowClicksInTick(int protocol) {
        return protocol < V1_13;
    }

    /**
     * Up to 1.12.2 the wheel turns the hotbar inside the tick, before its clicks, like the slot keys ({@code runTick}:
     * {@code updateController} sends the slot, then {@code Mouse.next}, then the keys and clicks). From 1.13 it is
     * {@code MouseHandler.onScroll}, between the ticks.
     */
    public static boolean wheelInTick(int protocol) {
        return protocol < V1_13;
    }

    /**
     * Up to 1.11.2 the inventory key sends {@code C16 OPEN_INVENTORY_ACHIEVEMENT} right before it shows the own
     * inventory ({@code Minecraft.processKeyBinds}, as 1.8.9's {@code runTick}). 1.12 made the achievement an
     * advancement and dropped the action ({@code CPacketClientStatus.State}: respawn and stats only): the own inventory
     * opens without a packet.
     */
    public static boolean announcesInventory(int protocol) {
        return protocol < V1_12;
    }

    /**
     * The click number of a {@code C0E} is the container's own counter ({@code AbstractContainerMenu.backup}:
     * {@code ++changeUid}) up to 1.16.5. From 1.17 the click carries a state id instead and ViaVersion writes 0
     * ({@code ItemPacketRewriter1_17}: "doesn't matter").
     */
    public static boolean clickCarriesCounter(int protocol) {
        return protocol < V1_17;
    }

    /**
     * 1.14-1.16.5: for every trade a client selects ({@code SELECT_TRADE}), ViaVersion writes a window click of its own
     * to resync the merchant window ({@code ItemPacketRewriter1_14}): slot -999, button 2, mode 5 (the end of a left
     * drag) with a random click number. From 1.17 no click carries a number ({@link #clickCarriesCounter}).
     */
    public static boolean translatorClicksForTrades(int protocol) {
        return protocol >= V1_14 && protocol < V1_17;
    }

    /**
     * 1.20.5-1.21.4 with ViaVersion's {@code ignore-1_20_5-1_21_4-click-items} (on by default): right after every
     * window click ViaVersion writes its own transaction answer for that window with number 0
     * ({@code ItemPacketRewriter1_17}), which the client never sent.
     */
    public static boolean translatorAnswersClicks(int protocol) {
        return protocol >= V1_20_5 && protocol < V1_21_5;
    }

    /**
     * A 1.9+ client on a 1.8 server: ViaVersion passes 20 movement packets of a dead player on, the ones it makes up
     * for idle ticks among them, and drops the rest until the respawn ({@code MovementTracker.countMovement}), answers
     * to teleports too.
     */
    public static boolean translatorDropsDeadMoves(int protocol, int serverProtocol) {
        return protocol >= V1_9 && serverProtocol < V1_9;
    }

    /**
     * The client answers an {@code S32} that is not accepted and ignores an accepted one
     * ({@code handleConfirmTransaction}, 1.9-1.16.5 {@code handleContainerAck}: the same rule). From 1.17 ViaVersion
     * turns only the unaccepted ones into pings and drops the accepted ones, so they never reach the client.
     */
    public static boolean readsAcceptedTransactions(int protocol) {
        return protocol < V1_17;
    }

    /**
     * Using an item scales the forward impulse by 0.2 and running sprint stops below 0.8 up to 1.13.2
     * ({@code moveForward < 0.8F}); from 1.14 it stops only without any forward impulse ({@code hasForwardImpulse}),
     * so a 1.14+ client keeps sprinting while it uses an item.
     */
    public static boolean itemUseStopsSprint(int protocol) {
        return protocol < V1_14;
    }

    /**
     * 1.16-26.2: an item thrown out of an open window swings the arm behind the screen, once for each stack and right
     * before the packet of the click ({@code Player.drop(ItemStack, boolean, boolean)}; from 26.3 on the client's own
     * screen only).
     */
    public static boolean menuDropsSwing(int protocol) {
        return protocol >= V1_16 && protocol < V26_3;
    }

    /**
     * 1.16+ with ViaVersion's {@code cancel-swing-in-inventory} (on by default): an arm swing sent while a window the
     * server opened is open (from the {@code S2D} ViaVersion passed on until a close either way) is dropped.
     */
    public static boolean swingDroppedInWindow(int protocol) {
        return protocol >= V1_16;
    }

    /**
     * The yaw a client answers an absolute teleport rotation with: 1.8.9 {@code setPositionAndRotation} and 1.9-1.19.2
     * {@code Entity.absMoveTo} store {@code yaw % 360}; from 1.19.3 {@code handleMovePlayer} sets it as sent
     * ({@code setYRot}). 1.7.10 (ViaRewind) answers with the S08's own value.
     */
    public static float teleportYaw(int protocol, float yaw) {
        return legacy(protocol) || protocol >= V1_19_3 ? yaw : yaw % 360.0F;
    }

    /**
     * The pitch a client answers an absolute teleport rotation with: 1.8.9 {@code pitch % 360}; 1.9-1.19.2
     * {@code Mth.clamp(pitch, -90, 90) % 360} ({@code absMoveTo}); 1.19.3-1.21.1 as sent ({@code setXRot}); from 1.21.2
     * {@code setXRot} clamps {@code pitch % 360} to +-90. 1.7.10 (ViaRewind) answers with the S08's own value.
     */
    public static float teleportPitch(int protocol, float pitch) {
        if (legacy(protocol)) {
            return pitch;
        }
        if (protocol >= V1_21_2) {
            return Math.max(-90.0F, Math.min(90.0F, pitch % 360.0F));
        }
        if (protocol >= V1_19_3) {
            return pitch;
        }
        if (newerThan18(protocol)) {
            return Math.max(-90.0F, Math.min(90.0F, pitch)) % 360.0F;
        }
        return pitch % 360.0F;
    }

    /**
     * 1.21.2+: a client riding something does not apply a teleport and answers at its own seat
     * ({@code handleMovePlayer}: {@code if (!player.isPassenger())}); ViaVersion 5.13.1+ ({@code TeleportPositionStorage})
     * confirms the target itself with a position packet ({@code C04}, onGround false) and drops the client's answer.
     */
    public static boolean ridingTeleportConfirmedByTranslator(int protocol) {
        return protocol >= V1_21_2;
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

    /** {@link #fireballFlight}: moves, then adds its constant acceleration to the motion. */
    public static final int FIREBALL_ACCELERATED = 0;
    /** Moves, then speeds up along the motion. */
    public static final int FIREBALL_MOVED_THEN_FASTER = 1;
    /** Speeds up along the motion, then moves, no further than the first block or entity in its way. */
    public static final int FIREBALL_FASTER_THEN_MOVED = 2;

    /**
     * How the client flies a fireball ({@code EntityFireball.onUpdate}, {@code AbstractHurtingProjectile.tick}). Up to
     * 1.20.6 the spawn packet's speed gives the direction of a constant acceleration of 0.1 and the motion starts at
     * zero. From 1.21 that speed is the motion, and each tick adds 0.1 along it ({@code accelerationPower}); 1.21.2+
     * does so before it moves instead of after, and clips the move ({@code getHitResultOnMoveVector}). The factor is
     * 0.95F in all.
     */
    public static int fireballFlight(int protocol) {
        return protocol >= V1_21_2 ? FIREBALL_FASTER_THEN_MOVED
                : protocol >= V1_21 ? FIREBALL_MOVED_THEN_FASTER : FIREBALL_ACCELERATED;
    }

    /**
     * Whether {@code ClientboundProjectilePowerPacket} (1.20.5+) reaches the client: ViaBackwards drops it before a
     * client of up to 1.20.6 on a newer server, and before one of up to 1.20.4 on any.
     */
    public static boolean hearsFireballPower(int protocol, int serverProtocol) {
        return serverProtocol >= V1_20_5 && protocol >= (serverProtocol >= V1_21 ? V1_21 : V1_20_5);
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
     * steps instead ({@link #queuedInterpolation}), and 26.4 does on a server that states them ({@link #statesSteps},
     * {@code tracking/WeightRows}).
     */
    public static boolean steppedInterpolation(int protocol) {
        return protocol >= V26_4;
    }

    /**
     * 26.3: {@code SteppedInterpolationHandler} without {@code startImmediately}: every update adds a step behind those
     * not walked yet, and the entity walks them faster the more are left ({@code tracking/StepRows}). ViaVersion gives
     * an older server's moves 3 ticks each; a server's own say how many ({@link #statesSteps}).
     */
    public static boolean queuedInterpolation(int protocol) {
        return protocol >= V26_3 && protocol < V26_4;
    }

    /**
     * 26.3+ servers get a teleport's answer as one packet: {@code ACCEPT_TELEPORTATION} with the position and rotation
     * the client has now, and no {@code MOVE_PLAYER_POS_ROT} after it ({@code ClientPacketListener.handleMovePlayer}).
     */
    public static boolean confirmsWithPosition(int serverProtocol) {
        return serverProtocol >= V26_3;
    }

    /**
     * A 1.21.2/1.21.3 client on such a server: it writes its position before {@code ACCEPT_TELEPORTATION}, where every
     * later one writes it after. ViaBackwards 5.13.3+ keeps the position for the answer and makes a rotation of the first
     * {@code MOVE_PLAYER_POS_ROT} after the teleport was sent, which may be a tick's own ({@code
     * EntityPacketRewriter26_3}). Before that the server kicked such a client as it joined.
     */
    public static boolean answersApart(int client, int server) {
        return client == V1_21_2 && confirmsWithPosition(server);
    }

    /** 26.3+ servers give every move and position sync of an entity as steps with their ticks ({@code VecDelta}). */
    public static boolean statesSteps(int serverProtocol) {
        return serverProtocol >= V26_3;
    }

    /** 26.4+ servers also say whether those steps start at once ({@code startImmediately}). */
    public static boolean statesStart(int serverProtocol) {
        return serverProtocol >= V26_4;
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

    /**
     * How far into a block the player's box must reach before the block does something to it (cobweb, lava;
     * {@code Entity.checkInsideBlocks}): 0.001 up to 1.19.2, {@code 1.0E-7} from 1.19.3 and {@code 1.0E-5F} from 1.21.2.
     */
    public static double insideMargin(int protocol) {
        return protocol >= V1_21_2 ? (double) 1.0E-5F : protocol >= V1_19_3 ? 1.0E-7D : 0.001D;
    }

    /**
     * With a screen open, a press of the debug modifier key ({@code key.debug.modifier}, 1.21.9+) presses every binding on
     * that key; from 26.2 on only the modifier. {@code KeyboardHandler.keyPress}.
     */
    public static boolean debugKeyMoves(int protocol) {
        return protocol >= V1_21_9 && protocol < V26_2;
    }
}
