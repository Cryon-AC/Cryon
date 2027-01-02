package com.rajozost.anticheat.core.shield;

import com.rajozost.anticheat.core.util.IntObjectMap;

/**
 * The players one client is not told of now, by entity id: no packet about them may reach it. Whom, the main thread
 * decides; this is told in the order of the packets around it. Network thread only.
 */
public final class HiddenPlayers {

    private static final class Entry {
        /** Its next spawn goes out, at this place in 1/32 blocks. */
        boolean comesBack;
        /** And nowhere else, whatever the spawn says. */
        boolean placed;
        int x;
        int y;
        int z;
    }

    private final IntObjectMap<Entry> hidden = new IntObjectMap<>(8);
    /** Where {@link #spawns} said the player stands. */
    private boolean placed;
    private int x;
    private int y;
    private int z;

    public boolean any() {
        return hidden.size() > 0;
    }

    /** From here on every packet about the player is kept back. */
    public void hide(int id) {
        hidden.put(id, new Entry());
    }

    /**
     * The server is about to spawn it again. It counts the moves it sends from the last place it told everyone, not from
     * where the player is by now: the spawn has to name that place, or the client's copy stays beside it.
     */
    public void comesBack(int id, int x, int y, int z) {
        Entry e = hidden.get(id);
        if (e != null) {
            e.comesBack = true;
            e.placed = true;
            e.x = x;
            e.y = y;
            e.z = z;
        }
    }

    /** As {@link #comesBack(int, int, int, int)}, where the spawn itself says. */
    public void comesBack(int id) {
        Entry e = hidden.get(id);
        if (e != null) {
            e.comesBack = true;
        }
    }

    /** Whatever comes from here on is sent. */
    public void forget(int id) {
        hidden.remove(id);
    }

    public boolean hides(int id) {
        return hidden.size() > 0 && hidden.get(id) != null;
    }

    /**
     * A spawn of a hidden player: true if it goes out, if {@link #placed()} at {@link #x()}, {@link #y()}, {@link #z()};
     * it is hidden no more.
     */
    public boolean spawns(int id) {
        Entry e = hidden.get(id);
        if (e == null || !e.comesBack) {
            return false;
        }
        placed = e.placed;
        x = e.x;
        y = e.y;
        z = e.z;
        hidden.remove(id);
        return true;
    }

    public boolean placed() {
        return placed;
    }

    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    public int z() {
        return z;
    }
}
