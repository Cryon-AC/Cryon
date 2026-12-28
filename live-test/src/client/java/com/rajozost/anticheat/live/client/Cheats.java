package com.rajozost.anticheat.live.client;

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
    SNEAK("sneaks at walking speed", "stone", (c, t) -> {
        if (c.knows("SNEAKING_SPEED")) {
            c.attribute("SNEAKING_SPEED", 1.0D);
        } else {
            c.key("Shift", false);
        }
    }),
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
    NO_KNOCKBACK("takes no knockback", "thrown", (c, t) -> { }),
    NO_FALL("says it is on the ground all the time", "stone", (c, t) -> { });

    private static final int TICKS = 600;

    final String text;
    private final String scene;
    private final JudgeRun.Cheat before;

    Cheats(String text, String scene, JudgeRun.Cheat before) {
        this.text = text;
        this.scene = scene;
        this.before = before;
    }

    /** Whether it is caught in one run, by any rule. */
    boolean caught(RealClient client, List<Scene> scenes) throws ReflectiveOperationException {
        for (Scene s : scenes) {
            if (s.name.equals(scene)) {
                JudgeRun run = new JudgeRun(client, s, before);
                run.takesNoPush = this == NO_KNOCKBACK;
                run.alwaysGround = this == NO_FALL;
                run.run(0, TICKS);
                return !run.flags.isEmpty();
            }
        }
        throw new IllegalStateException("no scene " + scene);
    }
}
