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
    /** Modes possible at the previous tick-ending flying packet, one bit per mode ({@link #possiblyAtPick}). */
    private int tickMask;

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
     * As {@link #possibly}, at the moment the client picked what it aims at in its current tick. A 1.8.9 client
     * handles packets at the start of a frame, before the tick's {@code getMouseOver}, so that is now. A 1.7.10 client
     * ({@code legacy}) runs {@code getMouseOver} first and handles the tick's packets after it, so a mode it applied
     * since the previous tick-ending flying packet was not in force yet: the modes possible then count too.
     */
    public boolean possiblyAtPick(int mode, boolean legacy) {
        return possibly(mode) || legacy && (tickMask & bit(mode)) != 0;
    }

    /**
     * As {@link #possiblyAtPick}, for a client that has processed at least every change written before transaction
     * {@code processedSeq} (one answering within the fresh view's window, {@code AttackQueue}): a client that holds its
     * answers back longer keeps no older game mode for that. A negative {@code processedSeq} (no window) changes nothing.
     */
    public boolean possiblyAtPick(int mode, boolean legacy, long processedSeq) {
        if (processedSeq < 0) {
            return possiblyAtPick(mode, legacy);
        }
        int state = applied;
        int i = 0;
        while (i < pendingCount && pendingSeqs[i] < processedSeq) {
            state = pendingModes[i];
            i++;
        }
        if (state == mode) {
            return true;
        }
        for (; i < pendingCount; i++) {
            if (pendingModes[i] == mode) {
                return true;
            }
        }
        return legacy && (tickMask & bit(mode)) != 0;
    }

    /** A tick-ending flying packet: remembers the modes possible now for {@link #possiblyAtPick}. */
    public void endTick() {
        tickMask = mask();
    }

    private int mask() {
        int m = bit(applied);
        for (int i = 0; i < pendingCount; i++) {
            m |= bit(pendingModes[i]);
        }
        return m;
    }

    private static int bit(int mode) {
        return mode >= SURVIVAL && mode <= SPECTATOR ? 1 << mode : 0;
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
