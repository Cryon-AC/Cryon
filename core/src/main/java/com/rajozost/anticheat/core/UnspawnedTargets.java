package com.rajozost.anticheat.core;

/**
 * Attacks and right clicks on an entity the client cannot know: one whose spawn was not written yet, or whose spawn the
 * client had not processed. A server counts entity ids up ({@code Entity.entityCount}), so an id above every one this
 * client was ever sent was never in its world; the target is proven once that id is spawned after the click (an id that
 * never is may belong to a packet entity another plugin sent past this one). Ids from {@link #FOREIGN} on are packet
 * entities' (NPC and name tag plugins), not the server's counter, and are left out. No allocation after construction.
 */
final class UnspawnedTargets {

    /** No server counts this far; plugins pick ids from here to {@code Integer.MAX_VALUE} for packet entities. */
    static final int FOREIGN = 1 << 30;
    private static final int CAPACITY = 8;

    /** The highest id of the server's counter this client was sent (spawned, destroyed, or its own). */
    private int highest;
    /** Clicked ids above {@link #highest} at the time, newest last. */
    private final int[] clicked = new int[CAPACITY];
    private int clickedCount;
    /** The last first-time spawns and the own transaction written before each. */
    private final int[] spawnedIds = new int[CAPACITY];
    private final long[] spawnedSeqs = new long[CAPACITY];
    private int spawnedNext;

    /** An id the client may know from now on without a first-time spawn worth remembering. */
    void known(int id) {
        if (id > highest && id < FOREIGN) {
            highest = id;
        }
    }

    /**
     * A spawn written after transaction {@code seq}. True if this client clicked the id before: it was in no packet
     * then.
     */
    boolean spawned(int id, long seq) {
        if (id <= highest || id >= FOREIGN) {
            return false;
        }
        highest = id;
        spawnedIds[spawnedNext] = id;
        spawnedSeqs[spawnedNext] = seq;
        spawnedNext = (spawnedNext + 1) % CAPACITY;
        return forgetClick(id);
    }

    /** A destroy: the client had the entity (from a packet not seen here), so an earlier click on it proves nothing. */
    void destroyed(int id) {
        if (clickedCount > 0) {
            forgetClick(id);
        }
        known(id);
    }

    /**
     * A click on {@code id} by a client that answered the transactions up to {@code acked}. True if the entity's first
     * spawn is written but certainly not processed; an id never spawned is remembered for {@link #spawned}.
     */
    boolean clicked(int id, long acked) {
        if (id > highest) {
            if (highest > 0 && id < FOREIGN) {
                forgetClick(id);
                if (clickedCount == CAPACITY) {
                    System.arraycopy(clicked, 1, clicked, 0, CAPACITY - 1);
                    clickedCount--;
                }
                clicked[clickedCount++] = id;
            }
            return false;
        }
        for (int i = 0; i < CAPACITY; i++) {
            if (spawnedIds[i] == id) {
                // The transaction written before the spawn is not answered yet: the spawn behind it is not processed.
                return acked < spawnedSeqs[i];
            }
        }
        return false;
    }

    private boolean forgetClick(int id) {
        for (int i = 0; i < clickedCount; i++) {
            if (clicked[i] == id) {
                System.arraycopy(clicked, i + 1, clicked, i, clickedCount - i - 1);
                clickedCount--;
                return true;
            }
        }
        return false;
    }
}
