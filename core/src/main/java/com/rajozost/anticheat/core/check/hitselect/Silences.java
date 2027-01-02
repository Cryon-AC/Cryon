package com.rajozost.anticheat.core.check.hitselect;

/** HitSelectB: the player's last silences next to a player, kept to tell how they end by themselves. */
final class Silences {

    private static final int KEPT = 64;
    /** Before any silence is known one in eight is taken to end in time by itself; it weighs like four silences. */
    private static final double CHANCE_ENDED = 0.5D;
    private static final double CHANCE_SEEN = 4.0D;

    /** Ticks of each; negative: not ended by a click. */
    private final int[] ticks = new int[KEPT];
    private int count;
    private int next;

    /** One ended after {@code length} ticks by a click, or in another way after {@code -length}. */
    void ended(int length) {
        ticks[next] = length;
        next = (next + 1) % KEPT;
        count = Math.min(KEPT, count + 1);
    }

    /**
     * The chance that a silence of this player that lasted {@code length} ticks ends by a click within {@code react}
     * ticks more by itself: the share of the kept ones that did, hit or not. A hit that has nothing to do with the click
     * finds it as often as that.
     */
    double chance(int length, int react) {
        double seen = CHANCE_SEEN;
        double ended = CHANCE_ENDED;
        for (int i = 0; i < count; i++) {
            int s = ticks[i];
            if (s >= length && s <= length + react) {
                seen++;
                ended++;
            } else if (Math.abs(s) > length + react) {
                seen++;
            }
        }
        return ended / seen;
    }
}
