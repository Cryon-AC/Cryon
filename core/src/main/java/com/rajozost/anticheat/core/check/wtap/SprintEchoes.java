package com.rajozost.anticheat.core.check.wtap;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * WTapC: when the server's echo of the player's own flag byte ({@code S1C}, sprint bit off) may have been processed by
 * the client. The echo overwrites the client's sprint flag without {@code setSprinting}; a client that does not hold
 * the sprint key then sends {@code STOP_SPRINTING} with the forward key still down, a stop 1.8.9 otherwise never makes.
 *
 * <p>Reported echoes ({@link PlayerContext#selfFlagsReported}): an echo written after transaction {@code j} is
 * processed between the client's answers to {@code j} and {@code j + 1}, so a tick may have processed it when its
 * acked sequence reached {@code j} and the previous tick's had not passed {@code j}.
 *
 * <p>Without reports (traces recorded before 2026-12-19) the echo is guessed as KeepSprintA does: every client packet
 * that may have changed the server's flags while the server may have been sprinting (an attack, a stop, sneaking, an
 * item use or slot change while it may not be), echoed within {@link #GUESS_TRANSACTIONS} transactions after the one
 * written before it, and only if the client was sprinting after it (it held the sprint key, so the hit did not stop it,
 * or it started again before the echo).
 *
 * <p>Echoes with the sprint bit on ({@link #possibleStart}) set the flag the same way: a client that stopped its own
 * sprint (its hit, a released key) and has not processed the server's sprint-on {@code S20} yet sends
 * {@code START_SPRINTING} and moves without the sprint modifier. Only reported ones count. Network thread only; fixed
 * arrays, no allocation.
 */
public final class SprintEchoes {

    /** Transactions after a flag packet within which the server has certainly echoed it (KeepSprintA's). */
    static final int GUESS_TRANSACTIONS = 3;
    /**
     * Server ticks (one transaction each) between two hits on one target after which the second certainly found it
     * vulnerable, so the server's sprint is certainly off after it (KeepSprintA's).
     */
    static final int INVULNERABLE_TRANSACTIONS = 12;
    static final int MAX = 64;

    // Reported sprint-off echoes: the transaction written before each.
    private final long[] echoSeqs = new long[MAX];
    private int echoHead;
    private int echoCount;
    // Reported sprint-on echoes: the transaction written before each.
    private final long[] startSeqs = new long[MAX];
    private int startHead;
    private int startCount;

    // Reported echoes of a swim (1.13+ servers): the transaction written before each.
    private final long[] swimSeqs = new long[MAX];
    private int swimHead;
    private int swimCount;

    // Guessed echoes.
    private final long[] flagSeqs = new long[MAX];
    private final boolean[] flagArmed = new boolean[MAX];
    private int flagHead;
    private int flagCount;
    /** Flag packets of the current client tick (the newest ones), not yet armed or disarmed. */
    private int flagFresh;
    private boolean serverMaySprint;
    private boolean serverSurelySprints;
    private int firstAttackTarget = -1;
    private long firstAttackSeq;

    /** A reported {@code S1C} flag byte; {@code seq} is the transaction written before it. */
    public void onSelfFlags(int flags, long seq) {
        if ((flags & 16) != 0 && (swimCount == 0 || swimSeqs[(swimHead + swimCount - 1) % MAX] != seq)) {
            if (swimCount == MAX) {
                swimHead = (swimHead + 1) % MAX;
                swimCount--;
            }
            swimSeqs[(swimHead + swimCount) % MAX] = seq;
            swimCount++;
        }
        if ((flags & 8) != 0) {
            if (startCount > 0 && startSeqs[(startHead + startCount - 1) % MAX] == seq) {
                return;
            }
            if (startCount == MAX) {
                startHead = (startHead + 1) % MAX;
                startCount--;
            }
            startSeqs[(startHead + startCount) % MAX] = seq;
            startCount++;
            return;
        }
        if (echoCount > 0 && echoSeqs[(echoHead + echoCount - 1) % MAX] == seq) {
            return;
        }
        if (echoCount == MAX) {
            echoHead = (echoHead + 1) % MAX;
            echoCount--;
        }
        echoSeqs[(echoHead + echoCount) % MAX] = seq;
        echoCount++;
    }

    /** A client packet that may change the server's flags (see {@link PlayerContext.FlagListener}). */
    public void onFlagPacket(PlayerContext.FlagCause cause, int target, long seq) {
        boolean risky;
        switch (cause) {
            case START_SPRINTING:
                // Its echo says "sprinting"; a client sprinting again before an earlier echo arrives is stopped by it.
                serverMaySprint = true;
                serverSurelySprints = true;
                firstAttackTarget = -1;
                for (int i = 0; i < flagCount; i++) {
                    flagArmed[(flagHead + i) % MAX] = true;
                }
                risky = false;
                break;
            case STOP_SPRINTING:
                serverMaySprint = false;
                serverSurelySprints = false;
                risky = true;
                break;
            case ATTACK:
                // A damaging hit stops the server's sprint. A later hit on the same target past its invulnerability
                // certainly damaged it (or it is immune and the server never stops the sprint).
                risky = serverMaySprint;
                serverSurelySprints = false;
                if (serverMaySprint) {
                    if (firstAttackTarget != target) {
                        firstAttackTarget = target;
                        firstAttackSeq = seq;
                    } else if (seq - firstAttackSeq >= INVULNERABLE_TRANSACTIONS) {
                        serverMaySprint = false;
                    }
                }
                break;
            default:
                // Sneaking or item use: the echo carries the server's sprint, which may already be off.
                risky = !serverSurelySprints;
                break;
        }
        if (!risky) {
            return;
        }
        if (flagCount > 0 && flagSeqs[(flagHead + flagCount - 1) % MAX] == seq) {
            return;
        }
        if (flagCount == MAX) {
            flagHead = (flagHead + 1) % MAX;
            flagCount--;
            flagFresh = Math.max(0, flagFresh - 1);
        }
        int slot = (flagHead + flagCount) % MAX;
        flagSeqs[slot] = seq;
        flagArmed[slot] = false;
        flagCount++;
        flagFresh++;
    }

    /**
     * True if an echo with the sprint bit off may have been processed in the tick that just ended: the client had
     * answered {@code acked} by its flying packet and {@code prevAcked} by the one before.
     */
    public boolean possible(boolean reported, long acked, long prevAcked) {
        if (reported) {
            for (int i = 0; i < echoCount; i++) {
                long seq = echoSeqs[(echoHead + i) % MAX];
                if (seq <= acked && seq >= prevAcked) {
                    return true;
                }
            }
            return false;
        }
        for (int i = 0; i < flagCount; i++) {
            int slot = (flagHead + i) % MAX;
            long seq = flagSeqs[slot];
            if (flagArmed[slot] && seq <= acked && seq + GUESS_TRANSACTIONS > prevAcked) {
                return true;
            }
        }
        return false;
    }

    /**
     * True if a reported echo with the sprint bit on may have been processed in the tick that just ended (as
     * {@link #possible}). False without reports: an old trace guesses no starts.
     */
    public boolean possibleStart(boolean reported, long acked, long prevAcked) {
        if (!reported) {
            return false;
        }
        for (int i = 0; i < startCount; i++) {
            long seq = startSeqs[(startHead + i) % MAX];
            if (seq <= acked && seq >= prevAcked) {
                return true;
            }
        }
        return false;
    }

    /** As {@link #possibleStart} for one with the swim bit on: the client swims on by it if it sprints in water. */
    public boolean possibleSwim(long acked, long prevAcked) {
        for (int i = 0; i < swimCount; i++) {
            long seq = swimSeqs[(swimHead + i) % MAX];
            if (seq <= acked && seq >= prevAcked) {
                return true;
            }
        }
        return false;
    }

    /**
     * End of a client tick, after {@link #possible}: arms this tick's flag packets if the client is still sprinting
     * ({@code sprinting}, its last sprint action), and forgets echoes certainly processed before {@code acked}.
     */
    public void tickEnd(boolean sprinting, long acked) {
        for (int i = flagCount - flagFresh; i < flagCount; i++) {
            flagArmed[(flagHead + i) % MAX] |= sprinting;
        }
        flagFresh = 0;
        while (echoCount > 0 && echoSeqs[echoHead] < acked) {
            echoHead = (echoHead + 1) % MAX;
            echoCount--;
        }
        while (startCount > 0 && startSeqs[startHead] < acked) {
            startHead = (startHead + 1) % MAX;
            startCount--;
        }
        while (swimCount > 0 && swimSeqs[swimHead] < acked) {
            swimHead = (swimHead + 1) % MAX;
            swimCount--;
        }
        while (flagCount > flagFresh && flagSeqs[flagHead] + GUESS_TRANSACTIONS <= acked) {
            flagHead = (flagHead + 1) % MAX;
            flagCount--;
        }
    }
}
