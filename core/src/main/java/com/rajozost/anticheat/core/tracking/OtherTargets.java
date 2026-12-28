package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.util.IntObjectMap;

/**
 * The entities one client was sent that its crosshair can pick and that no tracker has a box of: mobs the client moves
 * itself (squid, ghast, guardian, dragon), armor stands, boats, minecarts, item frames. Only their ids, so a check can
 * tell a hit on one from an attack on an id nobody has. Owned by the connection's thread; allocates only to grow.
 */
public final class OtherTargets {

    private static final int MINECART = 10;
    private static final int ARMOR_STAND = 78;
    private static final int DRAGON = 63;
    /** The ender dragon is hit on its parts, whose ids follow its own: 7 up to 1.8, 8 since. */
    private static final int DRAGON_PARTS = 8;
    /** Kept per client; a hit on one beyond it is one on an unknown id. */
    static final int MAX = 1024;
    private static final int GONE = 32;

    /** Every id, with how many follow it as its parts. */
    private final IntObjectMap<Integer> ids = new IntObjectMap<>(8);
    /** The last destroyed ones and the transaction written before: a client that has not answered it may hit them. */
    private final int[] goneIds = new int[GONE];
    private final long[] goneSeqs = new long[GONE];
    private int goneNext;

    /** The {@code S0E} types kept here; the rest cannot be picked, or are gone at once (TNT, falling blocks). */
    public static boolean isObject(int type) {
        return type == Boats.TYPE || type == MINECART || type == ARMOR_STAND
                || type == ConnectionEvents.OBJECT_ENDER_CRYSTAL || Fireballs.isFireball(type);
    }

    /** A mob of 1.8 {@code EntityList} id {@code type}. */
    public void onSpawnMob(int id, int type) {
        int parts = type == DRAGON ? DRAGON_PARTS : 0;
        add(id, parts);
        for (int i = 1; i <= parts; i++) {
            add(id + i, 0);
        }
    }

    public void onSpawn(int id) {
        add(id, 0);
    }

    private void add(int id, int parts) {
        if (ids.size() < MAX) {
            ids.put(id, parts);
        }
    }

    /** A destroy written after transaction {@code seq}; also of ids not kept here. */
    public void onDestroy(int id, long seq) {
        Integer parts = ids.size() == 0 ? null : ids.remove(id);
        if (parts == null) {
            return;
        }
        gone(id, seq);
        for (int i = 1; i <= parts; i++) {
            ids.remove(id + i);
            gone(id + i, seq);
        }
    }

    private void gone(int id, long seq) {
        goneIds[goneNext] = id;
        goneSeqs[goneNext] = seq + 1L;
        goneNext = (goneNext + 1) % GONE;
    }

    /** True if a client that answered the transactions up to {@code acked} may still have {@code id}. */
    public boolean mayHave(int id, long acked) {
        if (ids.get(id) != null) {
            return true;
        }
        for (int i = 0; i < GONE; i++) {
            if (goneIds[i] == id && goneSeqs[i] > acked) {
                return true;
            }
        }
        return false;
    }

    /** A new client world. */
    public void clear() {
        ids.clear();
    }
}
