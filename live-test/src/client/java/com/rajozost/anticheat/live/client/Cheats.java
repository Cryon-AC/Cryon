package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.List;

/**
 * What PredictionA has to catch the real client at: each is done to it behind the server's back, before its tick. A
 * comparison that lets one pass proves nothing.
 */
enum Cheats {

    SPEED("two hundredths too fast", "stone", (c, t) -> c.attribute("MOVEMENT_SPEED", 0.102D)),
    GRAVITY("a fiftieth less gravity", "stone", (c, t) -> c.attribute("GRAVITY", 0.0784D)),
    JUMP("jumps a twentieth higher", "stone", (c, t) -> c.attribute("JUMP_STRENGTH", 0.441D)),
    STEP("steps a block high", "hills", (c, t) -> c.attribute("STEP_HEIGHT", 1.0D)),
    SNEAK("sneaks at walking speed", "stone", (c, t) -> { }),
    NO_SLOW("walks as fast with a drawn bow", "stone", (c, t) -> c.use(false)),
    NO_WEB("is not held by cobwebs", "slowing", (c, t) -> c.unstick()),
    HOVER("stays in the air", "stone", (c, t) -> {
        double[] motion = c.vector("getDeltaMovement");
        if (!c.is("onGround") && motion[1] < 0.0D) {
            c.push(motion[0], 0.0D, motion[2]);
        }
    }),
    AIR_JUMP("jumps in the air", "stone", (c, t) -> c.call("setOnGround", true)),
    SPIDER("climbs walls", "steps", (c, t) -> {
        double[] motion = c.vector("getDeltaMovement");
        if ((Boolean) c.field("horizontalCollision")) {
            c.push(motion[0], 0.2D, motion[2]);
        }
    }),
    FAST_CLIMB("climbs a fiftieth faster", "shaft", (c, t) -> {
        double[] motion = c.vector("getDeltaMovement");
        if (c.climbs() && motion[1] > 0.1D && motion[1] < 0.2D) {
            c.push(motion[0], motion[1] * 1.02D, motion[2]);
        }
    }),
    NO_KNOCKBACK("takes no knockback", "thrown", (c, t) -> { }),
    NO_FALL("says it is on the ground all the time", "stone", (c, t) -> { }),
    BESIDE("moves a tenth of a block farther when another player pushes it", "stone", (c, t) -> { }),
    KEEP_SPRINT("is not slowed by its own hits", "stone", (c, t) -> { }),
    FAST_BREAK("says that a block is broken at 70 % of its damage", "leather-boots", (c, t) -> { }),
    DIG_DRY("digs in water as on land", "sunk", (c, t) -> { }),
    NO_BURST("is not pushed by wind charges", "blown", (c, t) -> { }),
    GLIDE_LEVEL("glides without sinking", "glide", (c, t) -> {
        double[] motion = c.vector("getDeltaMovement");
        if (c.is("isFallFlying") && motion[1] < 0.0D) {
            c.push(motion[0], 0.0D, motion[2]);
        }
    }),
    GLIDE_FAST("glides a hundredth faster", "glide", (c, t) -> {
        double[] motion = c.vector("getDeltaMovement");
        if (c.is("isFallFlying")) {
            c.push(motion[0] * 1.01D, motion[1], motion[2] * 1.01D);
        }
    }),
    GLIDE_BOOST("is carried by rockets it did not light", "glide", (c, t) -> {
        if (c.is("isFallFlying") && c.gear.rockets() == 0) {
            c.gear.rocket();
        }
    }),
    GLIDE_ON("glides on when the server ended it", "glide-low", (c, t) -> {
        if (t > 20 && !c.is("onGround")) {
            c.data("DATA_SHARED_FLAGS_ID", Gear.GLIDES);
        }
    }),
    GLIDE_BARE("glides without an elytra", "stone", (c, t) -> c.gear.glider(true)),
    THROW_DRY("throws itself with a trident on dry land", "riptide", (c, t) -> { }),
    THROW_EARLY("throws itself with a trident just drawn", "riptide", (c, t) -> { }),
    THROW_FAR("throws itself farther than its trident does", "riptide", (c, t) -> { });


    private static final int TICKS = 600;
    private static final int RUNS = 3;
    /** Before 1.16 there is nothing to climb in two shafts of three. */
    private static final int SHAFTS = 9;
    /** Seeds whose {@link Company} has a player; before 1.21.2 the server hears late of the sneaking in the first. */
    private static final int[] WITH_RIVAL = {2, 3, 6, 7};
    /** One whose {@link Flights} has none. */
    private static final int WITHOUT_RAIN = 1;

    final String text;
    private final String scene;
    private final JudgeRun.Cheat before;

    Cheats(String text, String scene, JudgeRun.Cheat before) {
        this.text = text;
        this.scene = scene;
        this.before = before;
    }

    /**
     * Whether the release shows it: before 1.20.5 there is no such attribute to cheat with. Where the server hears late
     * that it sneaks, one that walks may have stopped. 1.14 only glides once the server says so.
     */
    boolean shows(RealClient client) {
        if (this == SNEAK) {
            return !JudgeRun.tellsLate(client, 0);
        }
        if (this == GRAVITY || this == JUMP || this == STEP) {
            return client.protocol >= Protocols.V1_20_5;
        }
        return this != GLIDE_BARE || client.protocol >= Protocols.V1_15;
    }

    /** Whether it is caught by any rule: one run may give it no occasion (no step in its way, no block to break). */
    boolean caught(RealClient client, List<Scene> scenes) throws ReflectiveOperationException {
        for (Scene s : scenes) {
            if (s.name.equals(scene)) {
                JudgeRun run = new JudgeRun(client, s, before);
                run.takesNoPush = this == NO_KNOCKBACK || this == NO_BURST;
                run.alwaysGround = this == NO_FALL;
                run.alwaysSneaks = this == SNEAK;
                run.keepsSprint = this == KEEP_SPRINT;
                run.farther = this == BESIDE ? 0.1D : 0.0D;
                run.digsUntil = this == FAST_BREAK ? 0.7F : 1.0F; // what a server takes
                run.digsAsOnLand = this == DIG_DRY;
                run.throwsDry = this == THROW_DRY;
                run.throwsEarly = this == THROW_EARLY;
                run.throwsFar = this == THROW_FAR;
                if (this == THROW_DRY) {
                    run.run(WITHOUT_RAIN, TICKS);
                }
                for (int i = 0; (this == KEEP_SPRINT || this == BESIDE) && i < WITH_RIVAL.length; i++) {
                    if (run.flags.isEmpty()) {
                        run.run(WITH_RIVAL[i], TICKS);
                    }
                }
                for (int seed = 0; seed < (this == FAST_CLIMB ? SHAFTS : RUNS) && run.flags.isEmpty(); seed++) {
                    run.run(seed, TICKS);
                }
                return !run.flags.isEmpty();
            }
        }
        throw new IllegalStateException("no scene " + scene);
    }
}
