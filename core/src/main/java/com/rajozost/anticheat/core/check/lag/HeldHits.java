package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.combat.AttackResult;

/** Hits made on a held-back view of the target ({@link AttackResult#heldAdvantage}), shown in the Backtrack alerts. */
final class HeldHits {

    private static final int HITS = 32;
    private final boolean[] ring = new boolean[HITS];
    private int next;
    private int count;
    private int advantages;

    void onAttack(AttackResult result) {
        if (result.freshRayDistance != result.freshRayDistance) {
            return;
        }
        boolean advantage = result.heldAdvantage();
        if (count == HITS) {
            advantages -= ring[next] ? 1 : 0;
        } else {
            count++;
        }
        ring[next] = advantage;
        advantages += advantage ? 1 : 0;
        next = (next + 1) % HITS;
    }

    /**
     * For the alert: of the last hits made while the client's view was held back, how many hit only because of it
     * (a miss or beyond reach on the target's fresh position). Empty when there were none.
     */
    String note() {
        return count == 0 ? "" : String.format("; %d of the last %d held hits only legal on the held view",
                advantages, count);
    }
}
