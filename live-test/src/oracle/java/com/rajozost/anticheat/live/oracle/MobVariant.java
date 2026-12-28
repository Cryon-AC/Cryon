package com.rajozost.anticheat.live.oracle;

import java.util.ArrayList;
import java.util.List;

/** One kind of a mob the oracles spawn: its {@code S0F} type and the one save tag that makes it that kind. */
final class MobVariant {

    /** The living types of {@code EntityList} a server spawns with {@code S0F}, without the abstract 48 and 49. */
    static final int FIRST = 50;
    static final int LAST = 120;

    private static final int[] AGEABLE = {90, 91, 92, 93, 95, 96, 98, 100, 101, 120};

    final int type;
    /** Null: as the constructor makes it. */
    final String tag;
    final int value;

    private MobVariant(int type, String tag, int value) {
        this.type = type;
        this.tag = tag;
        this.value = value;
    }

    /** Every kind whose size could differ: grown, young, and the variants the metadata tells. */
    static List<MobVariant> all() {
        List<MobVariant> out = new ArrayList<>();
        for (int type = FIRST; type <= LAST; type++) {
            out.add(new MobVariant(type, null, 0));
        }
        for (int type : AGEABLE) {
            out.add(new MobVariant(type, "Age", -24000));
        }
        for (int zombie : new int[]{54, 57}) {
            out.add(new MobVariant(zombie, "IsBaby", 1));
            out.add(new MobVariant(zombie, "IsVillager", 1));
        }
        out.add(new MobVariant(50, "powered", 1));
        out.add(new MobVariant(51, "SkeletonType", 1));
        for (int slime : new int[]{55, 62}) {
            for (int size : new int[]{0, 1, 3, 7, 126}) {
                out.add(new MobVariant(slime, "Size", size));
            }
        }
        for (int horse = 1; horse <= 4; horse++) {
            out.add(new MobVariant(100, "Type", horse));
        }
        for (int cat = 1; cat <= 3; cat++) {
            out.add(new MobVariant(98, "CatType", cat));
        }
        out.add(new MobVariant(101, "RabbitType", 99));
        out.add(new MobVariant(68, "Elder", 1));
        return out;
    }

    @Override
    public String toString() {
        return type + (tag == null ? "" : " " + tag + "=" + value);
    }
}
