package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

import java.util.Map;
import java.util.Random;

/**
 * A slime, zombie, cow or chicken as the client shows it: moved like another player, with its release's own box. The numbers
 * are written out here, not read from the core's table, so that the two can disagree ({@code docs/PHYSICS-ORACLE.md},
 * "Mob boxes", holds both to Mojang's mobs). A box that gets another size keeps its lowest corner on older clients until
 * the mob is moved ({@code Entity.setSize}); a 1.7.10 client then moves the mob to the middle of the box, and moves it
 * between the updates too ({@link MobMotion}).
 */
public final class RemoteMob extends RemotePlayer {

    public static final int ZOMBIE = 54;
    public static final int SLIME = 55;
    public static final int COW = 92;
    public static final int CHICKEN = 93;
    /** Metadata of the 1.8 layout: an animal's age or a zombie's baby flag, a slime's size. */
    private static final int BABY_INDEX = 12;
    private static final int SIZE_INDEX = 16;

    /** The {@code S0F} type id. */
    public final int type;
    private final boolean legacy;
    private final Aabb box = new Aabb();
    private final MobMotion motion = new MobMotion();
    private float width;
    private float height;
    private boolean baby;
    private int size;

    RemoteMob(int entityId, int protocol, int type, int sx, int sy, int sz, Random random) {
        super(entityId, protocol, sx, sy, sz);
        this.type = type;
        legacy = Protocols.legacy(protocol);
        if (type == SLIME) {
            // 1.7.10's constructor draws a size; 1.14-1.20.4 start with the type's own box, the others with Entity's.
            width = legacy ? 0.6F * (1 << random.nextInt(3))
                    : protocol >= Protocols.V1_14 && protocol < Protocols.V1_20_5 ? 2.04F : 0.6F;
            height = width;
        } else {
            width = grownWidth();
            height = grownHeight();
        }
        centre();
    }

    /** A mob the bots know the box of. */
    public static boolean known(int type) {
        return type == ZOMBIE || type == SLIME || type == COW || type == CHICKEN;
    }

    private float grownWidth() {
        return type == COW ? 0.9F : type == CHICKEN ? (legacy ? 0.3F : 0.4F) : 0.6F;
    }

    private float grownHeight() {
        boolean modern = Protocols.newerThan18(protocol);
        return type == COW ? (modern ? 1.4F : 1.3F) : type == CHICKEN ? 0.7F : legacy ? 1.8F : 1.95F;
    }

    private float slimeWidth() {
        return legacy ? 0.6F * size : protocol < Protocols.V1_14 ? 0.51000005F * size
                : protocol < Protocols.V1_20_5 ? 2.04F * (0.255F * size) : 0.52F * size;
    }

    /** Whether it is a young one. */
    public boolean baby() {
        return baby;
    }

    /** {@code Entity.setPosition}: the box around the position. */
    private void centre() {
        double half = (double) (width / 2.0F);
        box.minX = x - half;
        box.maxX = x + half;
        box.minZ = z - half;
        box.maxZ = z + half;
        box.minY = y;
        box.maxY = y + (double) height;
    }

    private void resize(float w, float h) {
        if (w == width && h == height) {
            return;
        }
        boolean grows = w > width;
        width = w;
        height = h;
        boolean corner = protocol < Protocols.V1_11
                || grows && protocol < (type == SLIME ? Protocols.V1_15 : Protocols.V1_17);
        if (!corner) {
            centre();
            return;
        }
        box.maxX = box.minX + (double) w;
        box.maxZ = box.minZ + (double) w;
        box.maxY = box.minY + (double) h;
    }

    /** The size its metadata gives it. A 1.7 or 1.8 client's young zombies are as large as grown ones. */
    private void takeSize() {
        if (type == SLIME) {
            if (size > 0) {
                resize(slimeWidth(), slimeWidth());
            }
        } else if (type != ZOMBIE || Protocols.newerThan18(protocol)) {
            float scale = baby ? 0.5F : 1.0F;
            resize(grownWidth() * scale, grownHeight() * scale);
        }
    }

    @Override
    void metadata(Map<Integer, Object> entries) {
        super.metadata(entries);
        if (entries.get(BABY_INDEX) instanceof Number && type != SLIME) {
            int age = ((Number) entries.get(BABY_INDEX)).intValue();
            baby = type == ZOMBIE ? age != 0 : age < 0;
        }
        if (entries.get(SIZE_INDEX) instanceof Number && type == SLIME) {
            size = ((Number) entries.get(SIZE_INDEX)).intValue();
        }
        // 1.7.10 slimes and up to 1.8 the animals take it in their tick, the others with the packet.
        if (!legacy && (type == SLIME || Protocols.newerThan18(protocol))) {
            takeSize();
        }
    }

    @Override
    public double height() {
        return (double) height;
    }

    @Override
    void box(Aabb out) {
        out.set(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
    }

    @Override
    void velocity(double mx, double my, double mz) {
        motion.x = mx;
        motion.y = my;
        motion.z = mz;
    }

    @Override
    boolean slowsAttacker() {
        return false;
    }

    @Override
    void tick(ClientWorld world) {
        age++;
        if (step()) {
            centre();
        }
        if (legacy) {
            motion.tick(world, box);
            x = (box.minX + box.maxX) / 2.0D;
            y = box.minY;
            z = (box.minZ + box.maxZ) / 2.0D;
        }
        takeSize();
    }
}
