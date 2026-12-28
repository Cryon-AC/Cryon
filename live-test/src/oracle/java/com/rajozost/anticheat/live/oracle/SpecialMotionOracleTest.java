package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.movement.SpecialMotion;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * {@link SpecialMotion} against Mojang's own code ({@link RehostedCode}), bit by bit: a glide with the gravity
 * attribute and Slow Falling, a rocket's boost and a Riptide throw, on random motions and looks.
 */
class SpecialMotionOracleTest {

    private static final int RUNS = 20_000;
    private static final String LIVING = "net/minecraft/world/entity/LivingEntity";
    private static final String ENTITY = "net/minecraft/world/entity/Entity";
    private static final String TRIDENT = "net/minecraft/world/item/TridentItem";
    private static final Object PLAYER = "player";

    private RehostedCode code;
    private Object motion;
    private Object moved;
    private float yaw;
    private float pitch;
    private double gravity;
    private boolean slowFalling;
    private boolean ground;
    private int level;
    private float strength;

    @ParameterizedTest(name = "{0}")
    @CsvSource({"1.20.6, 766", "1.21.1, 767", "1.21.4, 769", "1.21.11, 774", "26.4.1, 779"})
    void motionIsMojangs(String release, int protocol) throws IOException, ReflectiveOperationException {
        URL[] jars = ModernJars.of(release);
        String rocket = ModernJars.has(jars, "net/minecraft/world/entity/projectile/FireworkRocketEntity")
                ? "net/minecraft/world/entity/projectile/FireworkRocketEntity"
                : "net/minecraft/world/entity/projectile/projectile/FireworkRocketEntity";
        Set<String> living = new HashSet<>(Arrays.asList(LIVING + ".travel", ENTITY + ".getLookAngle",
                ENTITY + ".calculateViewVector"));
        if (protocol >= Protocols.V1_21_2) {
            living.addAll(Arrays.asList(LIVING + ".travelFallFlying", LIVING + ".updateFallFlyingMovement",
                    LIVING + ".getEffectiveGravity"));
        }
        glide(protocol, new RehostedCode(jars, living, this::answer));
        rocket(protocol, new RehostedCode(jars, new HashSet<>(Arrays.asList(rocket + ".tick",
                ENTITY + ".getLookAngle", ENTITY + ".calculateViewVector")), this::answer));
        riptide(protocol, new RehostedCode(jars, new HashSet<>(Arrays.asList(TRIDENT + ".releaseUsing")), this::answer));
    }

    private void glide(int protocol, RehostedCode code) throws ReflectiveOperationException {
        this.code = code;
        Random random = new Random(protocol);
        SpecialMotion own = new SpecialMotion();
        for (int i = 0; i < RUNS; i++) {
            double[] m = start(random);
            gravity = random.nextInt(4) == 0 ? random.nextDouble() * 0.2D : SpecialMotion.GRAVITY;
            slowFalling = random.nextInt(4) == 0;
            moved = null;
            code.run("travel", PLAYER, code.vec(0.0D, 0.0D, 0.0D));
            assertNotNull(moved, "the glide moved the player");
            own.set(m[0], m[1], m[2]).glide(protocol, 0, yaw, pitch,
                    SpecialMotion.gravity(protocol, gravity, slowFalling, m[1]));
            check(own, code.xyz(moved), "glide", m);
        }
    }

    private void rocket(int protocol, RehostedCode code) throws ReflectiveOperationException {
        this.code = code;
        Random random = new Random(protocol + 1);
        SpecialMotion own = new SpecialMotion();
        for (int i = 0; i < RUNS; i++) {
            double[] m = start(random);
            code.run("tick", "rocket");
            own.set(m[0], m[1], m[2]).firework(protocol, 0, yaw, pitch);
            check(own, code.xyz(motion), "rocket", m);
        }
    }

    private void riptide(int protocol, RehostedCode code) throws ReflectiveOperationException {
        this.code = code;
        Random random = new Random(protocol + 2);
        SpecialMotion own = new SpecialMotion();
        for (int i = 0; i < RUNS; i++) {
            double[] m = start(random);
            level = 1 + random.nextInt(3);
            strength = SpecialMotion.riptideStrength(protocol, level); // 1.21+: the enchantment's data
            ground = random.nextBoolean();
            moved = null;
            code.run("releaseUsing", "item", "stack", "level", PLAYER, 0);
            own.set(m[0], m[1], m[2]).riptide(protocol, 0, yaw, pitch, strength);
            check(own, code.xyz(motion), "riptide", m);
            assertEquals(ground, moved != null, "only from the ground it lifts first");
            if (ground) {
                assertArrayEquals(new double[] {0.0D, SpecialMotion.RIPTIDE_GROUND_LIFT, 0.0D}, code.xyz(moved));
            }
        }
    }

    private double[] start(Random random) {
        double scale = random.nextInt(3) == 0 ? 0.01D : 3.0D;
        double[] m = {random.nextGaussian() * scale, random.nextGaussian() * scale, random.nextGaussian() * scale};
        if (random.nextInt(20) == 0) {
            Arrays.fill(m, 0.0D);
        }
        yaw = (random.nextFloat() - 0.5F) * 2000.0F;
        int edge = random.nextInt(20);
        pitch = edge == 0 ? 90.0F : edge == 1 ? -90.0F : edge == 2 ? 0.0F : (random.nextFloat() - 0.5F) * 180.0F;
        motion = code.vec(m[0], m[1], m[2]);
        return m;
    }

    private void check(SpecialMotion own, double[] vanilla, String what, double[] start) {
        assertArrayEquals(vanilla, new double[] {own.motionX, own.motionY, own.motionZ},
                () -> what + " yaw " + yaw + " pitch " + pitch + " from " + Arrays.toString(start));
    }

    /** What the player and the world around Mojang's method are. */
    private Object answer(String name, Object[] args) {
        switch (name) {
            case "getDeltaMovement":
                return motion;
            case "setDeltaMovement":
                motion = args.length == 2 ? args[1] : code.vec((Double) args[1], (Double) args[2], (Double) args[3]);
                return null;
            case "addDeltaMovement":
            case "push":
                add(args);
                return null;
            case "move":
                moved = args[args.length - 1];
                return null;
            case "getXRot":
                return pitch;
            case "getYRot":
                return yaw;
            case "getGravity":
                return gravity;
            case "hasEffect":
                return slowFalling;
            case "onGround":
                return ground;
            case "getHandHoldingItemAngle":
                return code.vec(0.0D, 0.0D, 0.0D);
            case "get_attachedToEntity":
                return PLAYER;
            case "pickHighestLevel":
                return Optional.empty();
            case "getUseDuration":
                return 72000;
            case "getRiptide":
                return level;
            case "getTridentSpinAttackStrength":
                return strength;
            case "isControlledByLocalInstance":
            case "isFallFlying":
            case "isAttachedToEntity":
            case "get_noPhysics":
            case "isInWaterOrRain":
            case "is_Player":
            case "isClientSide":
            case "get_isClientSide":
            case "callPlayerRiptideEvent":
                return true;
            default:
                return null;
        }
    }

    private void add(Object[] args) {
        double[] m = code.xyz(motion);
        double[] d = args.length == 2 ? code.xyz(args[1])
                : new double[] {(Double) args[1], (Double) args[2], (Double) args[3]};
        motion = code.vec(m[0] + d[0], m[1] + d[1], m[2] + d[2]);
    }
}
