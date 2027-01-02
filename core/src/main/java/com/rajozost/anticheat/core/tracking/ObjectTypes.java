package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.ConnectionEvents;

/** The {@code S0E SpawnObject} types a client can hit, or whose motion it keeps. */
public final class ObjectTypes {

    private static final int MINECART = 10;
    private static final int ARMOR_STAND = 78;

    private ObjectTypes() {
    }

    /** One of the 1.8 fireball object types. */
    public static boolean isFireball(int type) {
        return type == Fireballs.LARGE || type == Fireballs.SMALL || type == Fireballs.WITHER_SKULL;
    }

    /** The types {@link OtherTargets} keeps; the rest cannot be picked, or are gone at once (TNT, falling blocks). */
    public static boolean isPicked(int type) {
        return type == Boats.TYPE || type == MINECART || type == ARMOR_STAND
                || type == ConnectionEvents.OBJECT_ENDER_CRYSTAL || isFireball(type);
    }
}
