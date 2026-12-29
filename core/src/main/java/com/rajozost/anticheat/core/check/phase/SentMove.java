package com.rajozost.anticheat.core.check.phase;

/** One position the client sent, from the network thread's {@link MoveQueue} to its verdict on the main thread. */
final class SentMove {
    static final int RESET = 1;
    static final int START = 2;
    static final int AFTER_OMITTED = 4;
    static final int CONSECUTIVE = 8;
    /**
     * The move may be a step: the client was on the ground before it (the last flying packet said so) or landed in it
     * (this one says so). {@code Entity.moveEntity} steps only then ({@code onGround || d1 != y && d1 < 0}).
     */
    static final int STEP = 16;
    /** The client may have been put back to {@code backX, backY, backZ} before the move. */
    static final int BACK = 32;
    /** With {@link #START}: the answer to a teleport. */
    static final int ANSWER = 64;
    /**
     * The client left out a position after the answer to a teleport. It measures the threshold from the last position it
     * sent as a move, not from the answer, so it had gone back there ({@code backX, backY, backZ}).
     */
    static final int SENT = 128;
    /** With {@link #ANSWER}: the teleport moved the client from where it was, along some axis. */
    static final int RELATIVE = 256;
    /** No rule failed. */
    static final int NONE = -1;

    double x;
    double y;
    double z;
    /** With {@link #BACK} or {@link #SENT}. */
    double backX;
    double backY;
    double backZ;
    long acked;
    long nanos;
    /** The transaction answered, and the time, at the last position sent before it. */
    long sentAcked;
    long sentNanos;
    int flags;
    /** The client's in that tick (a modern server's attributes). */
    float scale = 1.0F;
    float step = 0.6F;
    /** The rule it failed at its last look while it waits ({@link WaitingMoves}), and the block. */
    int rule = NONE;
    int cellX;
    int cellY;
    int cellZ;
    /** The mark queued at the drain after the first look; 0 before. */
    long mark;

    boolean has(int flag) {
        return (flags & flag) != 0;
    }

    void at(double px, double py, double pz) {
        x = px;
        y = py;
        z = pz;
    }

    void failed(int failedRule, BlockHit hit, long atMark) {
        rule = failedRule;
        cellX = hit.x;
        cellY = hit.y;
        cellZ = hit.z;
        mark = atMark;
    }

    void passed() {
        rule = NONE;
        mark = 0L;
    }

    boolean failedAt(int failedRule, BlockHit hit) {
        return rule == failedRule && cellX == hit.x && cellY == hit.y && cellZ == hit.z;
    }

    void set(SentMove other) {
        at(other.x, other.y, other.z);
        backX = other.backX;
        backY = other.backY;
        backZ = other.backZ;
        acked = other.acked;
        nanos = other.nanos;
        sentAcked = other.sentAcked;
        sentNanos = other.sentNanos;
        flags = other.flags;
        scale = other.scale;
        step = other.step;
        rule = other.rule;
        cellX = other.cellX;
        cellY = other.cellY;
        cellZ = other.cellZ;
        mark = other.mark;
    }
}
