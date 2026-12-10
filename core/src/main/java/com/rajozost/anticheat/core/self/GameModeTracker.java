package com.rajozost.anticheat.core.self;

/**
 * The attacker's game mode as its client sees it. A change is applied by the client when it processes the packet,
 * which the transaction sequence brackets like any other update: a change written before transaction {@code s} is
 * certainly applied once a later transaction is acknowledged, and may or may not be applied before that. Questions
 * are answered favourably: creative is "possible" while any applied or pending state is creative.
 */
public final class GameModeTracker {

    public static final int SURVIVAL = 0;
    public static final int CREATIVE = 1;
    public static final int ADVENTURE = 2;
    public static final int SPECTATOR = 3;

    private static final int CAPACITY = 8;

    private int applied = SURVIVAL;
    private final long[] pendingSeqs = new long[CAPACITY];
    private final int[] pendingModes = new int[CAPACITY];
    private int pendingCount;
    private boolean known;

    /** A game-mode packet was written after transaction sequence {@code seqBefore}. */
    public void onServerGameMode(int mode, long seqBefore) {
        known = true;
        if (pendingCount == CAPACITY) {
            applyFirst();
        }
        pendingSeqs[pendingCount] = seqBefore;
        pendingModes[pendingCount] = mode;
        pendingCount++;
    }

    /** Applies every change the client has certainly processed. */
    public void onAcked(long ackedSeq) {
        while (pendingCount > 0 && pendingSeqs[0] < ackedSeq) {
            applyFirst();
        }
    }

    public boolean possibly(int mode) {
        if (applied == mode) {
            return true;
        }
        for (int i = 0; i < pendingCount; i++) {
            if (pendingModes[i] == mode) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether any game mode has been recorded. False until the first one: the session registers after the server
     * wrote JOIN_GAME, so the join's game mode is never seen as a packet and must come from the server itself.
     */
    public boolean known() {
        return known;
    }

    /** The newest game mode the client has certainly applied. */
    public int applied() {
        return applied;
    }

    /** The game mode the server sent last (what the client will be in once it catches up). */
    public int latest() {
        return pendingCount == 0 ? applied : pendingModes[pendingCount - 1];
    }

    private void applyFirst() {
        applied = pendingModes[0];
        System.arraycopy(pendingSeqs, 1, pendingSeqs, 0, pendingCount - 1);
        System.arraycopy(pendingModes, 1, pendingModes, 0, pendingCount - 1);
        pendingCount--;
    }
}
