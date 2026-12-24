package com.rajozost.anticheat.core.check.autoclicker;

/** The last click intervals of a player with their histogram and sums, kept as they come and go. No allocation. */
final class IntervalWindow {

    /** New intervals between two judgements. */
    static final int STEP = 10;
    /** After a pause this long (ticks) a rule may wait for new intervals; the window goes on. */
    static final int PAUSE_TICKS = 60;
    /** A pause this long (ticks) is a break between fights: a window over it needs a longer run of judgements. */
    static final int BREAK_TICKS = 600;

    private final int size;
    private final byte[] ticks;
    /** How many of each length; one longer than the longest, for {@code histogram[k + 1]}. */
    final int[] histogram = new int[ClickInterval.MAX_TICKS + 2];
    int sum;
    int squares;
    /** Intervals seen. */
    long count;
    private long lastBreak;

    IntervalWindow(int size) {
        this.size = size;
        this.ticks = new byte[size];
    }

    /** Where the next interval goes: the oldest one's place. */
    int slot() {
        return (int) (count % size);
    }

    /** The length of the {@code k}th newest, from 1. */
    int newest(int k) {
        return ticks[(int) ((count - k) % size)];
    }

    int at(int slot) {
        return ticks[slot];
    }

    void add(int interval) {
        int slot = slot();
        if (count >= size) {
            int old = ticks[slot];
            histogram[old]--;
            sum -= old;
            squares -= old * old;
        }
        ticks[slot] = (byte) interval;
        histogram[interval]++;
        sum += interval;
        squares += interval * interval;
        count++;
    }

    boolean full() {
        return count >= size;
    }

    /** A full window, {@link #STEP} intervals after the last judged one. */
    boolean due() {
        return full() && count % STEP == 0L;
    }

    void onBreak() {
        lastBreak = count;
    }

    /** No break between fights within the window. */
    boolean oneFight() {
        return count - lastBreak >= size;
    }
}
