package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.blocks.ClickEffects;

/**
 * Clicks after which the client may keep another block than the server sends back, by {@link BlockSync}'s lock: on a
 * door's upper half, and with a snow layer two blocks from the one it ends in ({@link BlockRecord#DOOR_HALF}).
 */
final class DoorClicks {
    static final int SNOW = 78;
    /**
     * {@link BlockSync#ACTIVATE_BELOW} and {@link BlockSync#snowClicked} clicks waiting for
     * {@link BlockSync#reconcile}.
     */
    private static final int DOOR_CLICKS = 16;
    private final long[] keys = new long[DOOR_CLICKS];
    /** The face of a {@link BlockSync#snowClicked} one, -1 for a door. */
    private final int[] faces = new int[DOOR_CLICKS];
    private int count;
    private final long[] drainedKeys = new long[DOOR_CLICKS];
    private final int[] drainedFaces = new int[DOOR_CLICKS];

    void clear() {
        count = 0;
    }

    /** {@code face}: of the block clicked with a snow layer, -1 for a door. */
    void add(long key, int face) {
        if (count < DOOR_CLICKS) {
            keys[count] = key;
            faces[count++] = face;
        }
    }

    /** Main thread, with the lock: takes the waiting clicks for {@link #mayKeep}; how many. */
    int take() {
        int n = count;
        System.arraycopy(keys, 0, drainedKeys, 0, n);
        System.arraycopy(faces, 0, drainedFaces, 0, n);
        count = 0;
        return n;
    }

    long key(int i) {
        return drainedKeys[i];
    }

    boolean snow(int i) {
        return drainedFaces[i] >= 0;
    }

    /** Main thread, without the lock: the block is a wooden door's lower half, or the snow layer may stay there. */
    boolean mayKeep(int i, BlockSync.WorldStates world) {
        long key = drainedKeys[i];
        int x = BlockKeys.x(key);
        int y = BlockKeys.y(key);
        int z = BlockKeys.z(key);
        int state = world.state(x, y, z);
        return snow(i) ? snowMayStay(world, x, y, z, state, drainedFaces[i])
                : state > 0 && ClickEffects.activation(state, false, true) == ClickEffects.TOGGLES
                && world.state(x, y + 1, z) >>> 4 == state >>> 4;
    }

    /**
     * True if the client puts a snow layer at {@code x, y, z} ({@code state}) by a click on {@code face} of the block
     * two on ({@link BlockSync#snowClicked}), and it changes how the client moves there: in place of a liquid or a
     * vine.
     */
    private static boolean snowMayStay(BlockSync.WorldStates world, int x, int y, int z, int state, int face) {
        if (!wetOrVine(state) || !ClickEffects.holdsSnow(world.state(x, y - 1, z))) {
            return false;
        }
        int dx = faceX(face);
        int dy = faceY(face);
        int dz = faceZ(face);
        int clicked = world.state(x - 2 * dx, y - 2 * dy, z - 2 * dz);
        // No ray hits a liquid, and a layer on a layer stays in that block.
        return clicked > 0 && !ClickEffects.takesPlacement(clicked) && !wet(clicked)
                && !(clicked >>> 4 == SNOW && dy > 0)
                && !ClickEffects.takesPlacement(world.state(x - dx, y - dy, z - dz));
    }

    private static boolean wet(int state) {
        return state >>> 4 >= 8 && state >>> 4 <= 11;
    }

    static boolean wetOrVine(int state) {
        return state > 0 && (wet(state) || state >>> 4 == 106);
    }

    static int faceX(int face) {
        return face == 4 ? -1 : face == 5 ? 1 : 0;
    }

    static int faceY(int face) {
        return face == 0 ? -1 : face == 1 ? 1 : 0;
    }

    static int faceZ(int face) {
        return face == 2 ? -1 : face == 3 ? 1 : 0;
    }
}
