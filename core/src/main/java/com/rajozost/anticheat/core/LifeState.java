package com.rajozost.anticheat.core;

/**
 * Deaths, respawns and joins of one {@link PlayerContext}'s own player, as the transaction sequences written before
 * them. Single writer: the connection's network thread.
 */
final class LifeState {

    /** ViaVersion's 20 movement packets of a dead player last this long at least. */
    private static final long DEAD_MOVES_NANOS = 500_000_000L;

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
    /** The server wrote that the player has no health left, and no respawn since. */
    private boolean noHealth;
    private long noHealthNanos;
    private boolean movesDropped;

    /** A death packet written after transaction {@code seq}; the first one of a death counts. */
    void death(long seq) {
        if (deathSeq == -1 || deathRespawnSeq != -1) {
            deathSeq = seq;
            deathRespawnSeq = -1;
        }
    }

    /** {@code S06}: ViaVersion takes the player for dead as soon as the server writes it, until {@code S07}. */
    void health(float health, long nanos) {
        if (health <= 0.0F && !noHealth) {
            noHealthNanos = nanos;
        }
        noHealth = health <= 0.0F;
        movesDropped |= noHealth;
    }

    /** A movement packet reached the server. */
    void moved() {
        movesDropped = noHealth;
    }

    /**
     * ViaVersion may have dropped movement packets that no other has followed yet, answers to teleports too
     * ({@code Protocols.translatorDropsDeadMoves}): from the death until the first one after the respawn.
     */
    boolean movesDropped() {
        return movesDropped;
    }

    /** The death was long enough ago for ViaVersion to drop every movement packet until the respawn. */
    boolean movesEnded(long nanos) {
        return noHealth && nanos - noHealthNanos > DEAD_MOVES_NANOS;
    }

    /** {@code S07} written after transaction {@code seq}. */
    void respawn(long seq) {
        noHealth = false;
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
