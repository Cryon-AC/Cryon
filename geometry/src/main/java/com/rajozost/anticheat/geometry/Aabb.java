package com.rajozost.anticheat.geometry;

/**
 * Mutable axis-aligned bounding box. Reused on hot paths; never shared across threads.
 */
public final class Aabb {

    /**
     * Half the player hitbox width. The client stores {@code setSize(0.6F, 1.8F)} as floats and {@code setPosition}
     * computes {@code width / 2.0F} in float, so the exact value is {@code (double) 0.3F}, not {@code 0.3D}.
     * Height does not change when sneaking in 1.8.
     */
    public static final double PLAYER_HALF_WIDTH = (double) (0.6F / 2.0F);
    public static final double PLAYER_HEIGHT = (double) 1.8F;
    /** {@code Entity.getCollisionBorderSize()} returns {@code 0.1F}; the mouse-over ray uses the box expanded by it. */
    public static final double COLLISION_BORDER = (double) 0.1F;

    public double minX;
    public double minY;
    public double minZ;
    public double maxX;
    public double maxY;
    public double maxZ;

    public Aabb set(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
        return this;
    }

    /** Box of a player standing at feet position (x, y, z), as {@code Entity.setPosition} builds it. */
    public Aabb setPlayer(double x, double y, double z) {
        return set(x - PLAYER_HALF_WIDTH, y, z - PLAYER_HALF_WIDTH,
                x + PLAYER_HALF_WIDTH, y + PLAYER_HEIGHT, z + PLAYER_HALF_WIDTH);
    }

    public Aabb expand(double amount) {
        minX -= amount;
        minY -= amount;
        minZ -= amount;
        maxX += amount;
        maxY += amount;
        maxZ += amount;
        return this;
    }

    public Aabb copyFrom(Aabb other) {
        return set(other.minX, other.minY, other.minZ, other.maxX, other.maxY, other.maxZ);
    }

    /** Grows this box to also contain {@code other}. */
    public Aabb union(Aabb other) {
        minX = Math.min(minX, other.minX);
        minY = Math.min(minY, other.minY);
        minZ = Math.min(minZ, other.minZ);
        maxX = Math.max(maxX, other.maxX);
        maxY = Math.max(maxY, other.maxY);
        maxZ = Math.max(maxZ, other.maxZ);
        return this;
    }

    public boolean contains(double x, double y, double z) {
        return x > minX && x < maxX && y > minY && y < maxY && z > minZ && z < maxZ;
    }

    @Override
    public String toString() {
        return String.format("[%.4f %.4f %.4f -> %.4f %.4f %.4f]", minX, minY, minZ, maxX, maxY, maxZ);
    }
}
