package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.PlayerContext;

/** What a rider sends: BadPacketsR, steering while certainly riding nothing, and P, a steering no key gives. */
final class RidingRules {

    /** Every steering value a 1.8.9 keyboard produces while riding, in the client's float math. */
    private static final float[] STEER_VALUES = steerValues();

    private final PacketRule riding;
    private final PacketRule steering;

    RidingRules(PacketRule riding, PacketRule steering) {
        this.riding = riding;
        this.steering = steering;
    }

    /** A packet only a rider sends. */
    void onAction(PlayerContext player, String what) {
        if (player.selfEntityId() != -1) {
            riding.judge(player, player.selfCertainlyNotRiding() ? what + " while certainly riding nothing" : null);
        }
    }

    void onSteer(PlayerContext player, float strafe, float forward) {
        onAction(player, "steered a vehicle (C0C)");
        boolean strafeOk = validSteer(strafe);
        steering.judge(player, strafeOk && validSteer(forward) ? null
                : String.format("steered a vehicle with %s %s, which no key gives", strafeOk ? "forward" : "strafe",
                        Float.toString(strafeOk ? forward : strafe)));
    }

    private static float[] steerValues() {
        float[] out = new float[9];
        int n = 0;
        out[n++] = 0.0F;
        for (float key : new float[]{1.0F, -1.0F}) {
            for (int sneak = 0; sneak < 2; sneak++) {
                for (int item = 0; item < 2; item++) {
                    float v = key;
                    if (sneak == 1) {
                        v = (float) ((double) v * 0.3D);
                    }
                    if (item == 1) {
                        v *= 0.2F;
                    }
                    out[n++] = v * 0.98F;
                }
            }
        }
        return out;
    }

    /** Whether a 1.8.9 keyboard can produce this {@code C0C} value. */
    static boolean validSteer(float v) {
        for (float ok : STEER_VALUES) {
            if (Float.floatToIntBits(v) == Float.floatToIntBits(ok) || (v == 0.0F && ok == 0.0F)) {
                return true;
            }
        }
        return false;
    }
}
