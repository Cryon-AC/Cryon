package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.combat.AttackResult;

/** Hits made on a held-back view of the target ({@link AttackResult#heldAdvantage}), shown in the Backtrack alerts. */
final class HeldHits {

    private static final int HITS = 32;
    /** One bit per hit, the newest lowest: it hit only because of the held view. */
    private int advantages;
    private int count;

    void onAttack(AttackResult result) {
        if (result.freshRayDistance == result.freshRayDistance) {
            advantages = advantages << 1 | (result.heldAdvantage() ? 1 : 0);
            count = Math.min(HITS, count + 1);
        }
    }

    /**
     * For the alert: of the last hits made while the client's view was held back, how many hit only because of it
     * (a miss or beyond reach on the target's fresh position). Empty when there were none.
     */
    String note() {
        return count == 0 ? "" : String.format("; %d of the last %d held hits only legal on the held view",
                Integer.bitCount(advantages), count);
    }
}
