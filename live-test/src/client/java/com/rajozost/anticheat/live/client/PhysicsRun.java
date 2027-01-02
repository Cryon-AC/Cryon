package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.movement.Body;
import com.rajozost.anticheat.core.movement.OwnTraits;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.movement.SpecialMotion;
import com.rajozost.anticheat.core.movement.Worn;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.Consumer;

/**
 * The same keys through {@link RealClient} and through the core's {@link PlayerPhysics}, position, motion and what the
 * next tick starts from compared after every one. After a difference the model is put back on the client's state, so
 * one mistake counts once, not for every tick after it.
 */
final class PhysicsRun {

    static final double TOLERANCE = 1.0E-9D;
    private static final int EXAMPLES = 4;
    /** So many ticks in a row not vouched for: placed blocks shut the player in. */
    private static final int SHUT_IN = 20;

    private final RealClient client;
    private final Scene scene;
    /** Changes the model before every tick: a model made wrong on purpose has to be caught. */
    private final Consumer<PlayerPhysics> sabotage;

    private final Deque<Object> rockets = new ArrayDeque<>();
    private boolean startsGlide;
    /** It asked the server for a glide ({@code START_FALL_FLYING}) that has not begun yet. */
    private boolean asked;

    int ticks;
    int different;
    /** Ticks the model did not vouch for. */
    int uncertain;
    /** Ticks in a row that the engine did not vouch for. */
    private int shut;
    double farthest;
    final List<String> examples = new ArrayList<>();

    PhysicsRun(RealClient client, Scene scene, Consumer<PlayerPhysics> sabotage) {
        this.client = client;
        this.scene = scene;
        this.sabotage = sabotage;
    }

    void run(int seed, int length) throws ReflectiveOperationException {
        Random r = new Random(scene.name.hashCode() * 31L + seed);
        client.enter(scene, r);
        rockets.clear();
        Scene.Keys keys = scene.new Keys(r);
        PlayerPhysics p = new PlayerPhysics();
        p.protocol = client.protocol;
        p.own = traits();
        p.depthStrider = Worn.depthStrider(scene.worn);
        copy(p);
        String last = "";
        client.packets = packet -> startsGlide |= starts(packet);
        Random r2 = new Random(r.nextLong());
        for (int t = 0; t < length; t++) {
            server(r2, p);
            Scene.Input in = keys.next(client.number("getX"), client.number("getZ"));
            String before = state();
            boolean sprinted = client.is("isSprinting");
            client.use(in.using);
            client.press(in);
            fly(r2, p, in);
            int rockets = client.gear.rockets();
            startsGlide = false;
            client.tick();
            if (startsGlide && client.protocol < Protocols.V1_15) {
                // It only asks, and glides when the server says so.
                asked = true;
                startsGlide = false;
            }
            p.startsGlide = startsGlide;
            p.yaw = in.yaw;
            p.pitch = in.pitch;
            p.airSprinting = sprinted;
            p.sprinting = client.is("isSprinting");
            p.crouched = p.sneaking;
            p.sneaking = in.sneak;
            p.moveSpeed = (float) client.attribute("MOVEMENT_SPEED");
            p.jumpBoost = scene.effects.getOrDefault("JUMP_BOOST", -1) + 1;
            sabotage.accept(p);
            p.tick(client.blocks, in.forward, in.strafe, in.jump, in.using);
            p.rockets(rockets);
            p.endPose(client.blocks);
            ticks++;
            lifted(p);
            String difference = difference(p);
            shut = p.uncertain ? shut + 1 : 0;
            if (p.uncertain) {
                uncertain++;
                difference = "not judged";
            } else if (difference != null) {
                different++;
            }
            if (difference != null) {
                if (p.uncertain ? examples.size() < EXAMPLES : different <= EXAMPLES) {
                    examples.add(p.uncertain ? examples.size() : 0, String.format(Locale.ROOT,
                            "seed %d tick %d, %s: %s%n  before %s%n  client %s%n  model  %s%n  blocks %s%n  last   %s",
                            seed, t, difference, in, before, state(), state(p), client.blocks.around(
                                    client.number("getX"), client.number("getY"), client.number("getZ")), last));
                }
            }
            if (difference != null) {
                copy(p);
            }
            last = in.toString();
        }
    }

    private static boolean starts(Object packet) {
        try {
            return packet.getClass().getSimpleName().equals("ServerboundPlayerCommandPacket")
                    && Reach.get(packet, "action").toString().equals("START_FALL_FLYING");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * What it flies with, before the tick: rockets come and go, the server ends a glide on the ground some ticks later,
     * and a trident throws it.
     */
    private void fly(Random r, PlayerPhysics p, Scene.Input in) throws ReflectiveOperationException {
        if (client.is("isFallFlying") && r.nextInt(client.is("onGround") ? 4 : 200) == 0) {
            client.glides(false);
        } else if (asked && r.nextInt(2) == 0) {
            client.glides(true);
            asked = false;
        }
        if (scene.rockets && r.nextInt(15) == 0) {
            if (client.gear.rockets() < 3 && client.is("isFallFlying")) {
                rockets.add(client.gear.rocket());
            } else if (!rockets.isEmpty()) {
                client.gear.remove(rockets.poll());
            }
        }
        if (client.gear.spinning() && r.nextInt(15) == 0) {
            client.gear.spins(false);
        }
        p.body = p.body & ~(Body.GLIDES | Body.SPINS) | (client.is("isFallFlying") ? Body.GLIDES : 0)
                | (client.gear.spinning() ? Body.SPINS : 0);
        if (scene.riptide > 0 && r.nextInt(25) == 0) {
            float strength = SpecialMotion.riptideStrength(client.protocol, scene.riptide);
            client.gear.use("TRIDENT");
            client.gear.drawn();
            if (client.gear.release(scene.riptide, false, r.nextBoolean())) {
                p.yaw = in.yaw;
                p.pitch = in.pitch;
                p.riptide(client.blocks, strength);
                client.gear.spins(r.nextBoolean());
                p.body = p.body & ~Body.SPINS | (client.gear.spinning() ? Body.SPINS : 0);
            }
        }
    }

    /** What the server does between two ticks. */
    private void server(Random r, PlayerPhysics p) throws ReflectiveOperationException {
        if (scene.placed != null && shut >= SHUT_IN) {
            // Walled in by what was placed into it, and it would stand there for the rest of the run: dug out.
            for (int cell = 0; cell < 36; cell++) {
                client.blocks.put((int) Math.floor(client.number("getX")) + cell % 3 - 1,
                        (int) Math.ceil(client.number("getY")) + cell / 9,
                        (int) Math.floor(client.number("getZ")) + cell / 3 % 3 - 1, "air");
            }
            shut = 0;
        }
        if (scene.placed != null && r.nextInt(scene.placedEvery) == 0 && (scene.placedHeight > 1 || client.is("onGround"))) {
            int x = (int) Math.floor(client.number("getX")) + r.nextInt(3) - 1;
            // From what holds it up to over its head.
            int y = (int) Math.ceil(client.number("getY")) - 1 + r.nextInt(scene.placedHeight);
            int z = (int) Math.floor(client.number("getZ")) + r.nextInt(3) - 1;
            client.blocks.put(x, y, z, Scene.choose(scene.placed[r.nextInt(scene.placed.length)], r));
        }
        if (scene.thrown > 0.0D && r.nextInt(25) == 0) {
            p.motionX = (r.nextDouble() - 0.5D) * scene.thrown;
            p.motionY = (r.nextDouble() - 0.4D) * 2.0D * scene.thrown;
            p.motionZ = (r.nextDouble() - 0.5D) * scene.thrown;
            client.push(p.motionX, p.motionY, p.motionZ);
        }
    }

    private OwnTraits traits() throws ReflectiveOperationException {
        OwnTraits own = new OwnTraits();
        if (client.knows("STEP_HEIGHT")) {
            own.stepHeight = (float) client.attribute("STEP_HEIGHT");
            own.gravity = client.attribute("GRAVITY");
            own.jumpStrength = (float) client.attribute("JUMP_STRENGTH");
        }
        if (client.knows("SNEAKING_SPEED")) {
            own.sneakSpeed = (float) client.attribute("SNEAKING_SPEED");
            own.movementEfficiency = (float) client.attribute("MOVEMENT_EFFICIENCY");
            own.waterEfficiency = (float) client.attribute("WATER_MOVEMENT_EFFICIENCY");
        }
        own.levitation = scene.effects.getOrDefault("LEVITATION", -1) + 1;
        own.slowFalling = scene.effects.containsKey("SLOW_FALLING");
        own.dolphinsGrace = scene.effects.containsKey("DOLPHINS_GRACE");
        own.weaving = scene.effects.containsKey("WEAVING");
        own.wears(client.protocol, scene.worn, 0);
        return own;
    }

    /** Where an ulp of its box decided whether a liquid lifts it at a wall, the engine takes either. */
    private void lifted(PlayerPhysics p) throws ReflectiveOperationException {
        double up = client.vector("getDeltaMovement")[1];
        if ((boolean) Reach.get(p, "liftEither") && Math.abs(up - (double) Reach.get(p, "otherMotionY")) < TOLERANCE) {
            p.motionY = up;
        }
    }

    /** What is not the same after a tick, null if all of it is. */
    private String difference(PlayerPhysics p) throws ReflectiveOperationException {
        double[] at = client.vector("position");
        double[] motion = client.vector("getDeltaMovement");
        double place = Math.max(Math.abs(at[0] - p.x), Math.max(Math.abs(at[1] - p.y), Math.abs(at[2] - p.z)));
        double speed = Math.max(Math.abs(motion[0] - p.motionX),
                Math.max(Math.abs(motion[1] - p.motionY), Math.abs(motion[2] - p.motionZ)));
        if (!p.uncertain) {
            farthest = Math.max(farthest, place);
        }
        return place > TOLERANCE ? "position " + place : speed > TOLERANCE ? "motion " + speed
                : client.is("onGround") != p.onGround ? "ground" : stuck() != p.inWeb ? "stuck"
                : client.is("isInWater") != p.inWater ? "water" : body() != (p.body & BODY) ? "body"
                : Math.abs(((Number) client.field("fallDistance")).doubleValue() - p.fallDistance) > p.fallSlack + 1.0E-5D
                ? "fall" : null;
    }

    private static final int BODY = Body.POSE | Body.SWIMS | Body.EYES_WET | Body.GLIDES | Body.SPINS
            | Body.SPUN | Body.TOUCHED_LAVA;

    private boolean stuck() throws ReflectiveOperationException {
        return RealClient.numbers(client.field("stuckSpeedMultiplier"))[0] != 0.0D;
    }

    /** The eyes are the ones the next tick asks for ({@code Player.updateIsUnderwater}). */
    private int body() throws ReflectiveOperationException {
        int pose = switch (client.call("getPose").toString()) {
            case "SNEAKING", "CROUCHING" -> Body.CROUCHING;
            case "SWIMMING" -> Body.SWIMMING;
            case "FALL_FLYING" -> Body.LYING;
            case "SPIN_ATTACK" -> Body.LYING | Body.SPUN;
            default -> Body.STANDING;
        };
        return pose | (client.is("isFallFlying") ? Body.GLIDES : 0) | (client.gear.spinning() ? Body.SPINS : 0)
                | (client.is("isSwimming") ? Body.SWIMS : 0)
                | (eyesWet() ? Body.EYES_WET : 0)
                | (client.protocol < Protocols.V1_16_2 && client.is("isInLava") ? Body.TOUCHED_LAVA : 0);
    }

    /** As its last tick found it: up to 1.15.2 {@code isEyeInFluid} looks where the eyes are now. */
    private boolean eyesWet() throws ReflectiveOperationException {
        return client.protocol < Protocols.V1_16 ? client.is("isUnderWater")
                : (Boolean) client.call("isEyeInFluid", client.water);
    }

    /** Puts the model on the client's state. */
    private void copy(PlayerPhysics p) throws ReflectiveOperationException {
        double[] at = client.vector("position");
        double[] motion = client.vector("getDeltaMovement");
        p.x = at[0];
        p.y = at[1];
        p.z = at[2];
        p.motionX = motion[0];
        p.motionY = motion[1];
        p.motionZ = motion[2];
        p.onGround = client.is("onGround");
        p.collidedHorizontally = (Boolean) client.field("horizontalCollision");
        p.inWeb = stuck();
        p.jumpTicks = (Integer) client.field("noJumpDelay");
        p.inWater = client.is("isInWater");
        p.fallDistance = ((Number) client.field("fallDistance")).doubleValue();
        p.fallSlack = 0.0D;
        p.body = body() | (client.protocol >= Protocols.V1_17 && (Boolean) client.field("isInPowderSnow") ? Body.IN_SNOW : 0);
        p.placed();
    }

    private String state() throws ReflectiveOperationException {
        double[] at = client.vector("position");
        double[] motion = client.vector("getDeltaMovement");
        return String.format(Locale.ROOT, "%s %s %s motion %s %s %s ground %b stuck %b water %b body %d fall %s jump %s",
                at[0], at[1], at[2], motion[0], motion[1], motion[2], client.is("onGround"), stuck(),
                client.is("isInWater"), body(), client.field("fallDistance"), client.field("noJumpDelay"));
    }

    private static String state(PlayerPhysics p) {
        return String.format(Locale.ROOT, "%s %s %s motion %s %s %s ground %b stuck %b water %b body %d fall %s jump %s",
                p.x, p.y, p.z, p.motionX, p.motionY, p.motionZ, p.onGround, p.inWeb, p.inWater, p.body & BODY,
                p.fallDistance, p.jumpTicks);
    }
}
