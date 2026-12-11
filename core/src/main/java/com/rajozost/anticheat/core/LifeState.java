package com.rajozost.anticheat.core;

/**
 * Deaths, respawns and joins of one {@link PlayerContext}'s own player, as the transaction sequences written before
 * them. Single writer: the connection's network thread.
 */
final class LifeState {

    /** Sequence written before this player's death, or -1 while alive. */
    private long deathSeq = -1;
    /** Sequence written before the respawn that follows {@link #deathSeq}, or -1 before it was sent. */
    private long deathRespawnSeq = -1;
    /** Respawns and join games written so far (each gives the client a new player entity). */
    private int respawns;
    /** {@code S07} respawns only (not joins), and the own transaction written before the last one. */
    private int respawnsOnly;
    private long lastRespawnSeq = -1;
    /** The own transaction written right before the last {@code S01} or {@code S07}; -1 before the first. */
    private long newEntitySeq = -1;

    /** A death packet written after transaction {@code seq}; the first one of a death counts. */
    void death(long seq) {
        if (deathSeq == -1 || deathRespawnSeq != -1) {
            deathSeq = seq;
            deathRespawnSeq = -1;
        }
    }

    /** {@code S07} written after transaction {@code seq}. */
    void respawn(long seq) {
        respawns++;
        respawnsOnly++;
        lastRespawnSeq = seq;
        newEntitySeq = lastRespawnSeq;
        if (deathSeq != -1 && deathRespawnSeq == -1) {
            deathRespawnSeq = seq;
        }
    }

    /** {@code S01} written after transaction {@code seq}: a new player entity, alive. */
    void join(long seq) {
        respawns++;
        newEntitySeq = seq;
        deathSeq = -1;
        deathRespawnSeq = -1;
    }

    boolean certainlyDead(long acked) {
        return deathSeq != -1 && acked > deathSeq && (deathRespawnSeq == -1 || acked < deathRespawnSeq);
    }

    boolean possiblyDead(long acked) {
        if (deathSeq == -1 || acked < deathSeq) {
            return false;
        }
        if (deathRespawnSeq != -1 && acked > deathRespawnSeq) {
            deathSeq = -1;
            deathRespawnSeq = -1;
            return false;
        }
        return true;
    }

    int respawns() {
        return respawns;
    }

    int respawnsOnly() {
        return respawnsOnly;
    }

    long lastRespawnSeq() {
        return lastRespawnSeq;
    }

    long newEntitySeq() {
        return newEntitySeq;
    }
}
