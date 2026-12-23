package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;

/**
 * BacktrackB: the server's packets held back in a fight for longer than this player's own line would by itself
 * ({@link HoldChance}).
 */
final class HeldShare {

    /**
     * BacktrackB only judges a hold while the player fights: an own attack or knockback ({@code S12}) at most this
     * long before the hold began, or during it. Out of combat a held downlink gains nothing, and a bad wifi or a
     * congested downlink looks the same as Blink In.
     */
    static final long COMBAT_NANOS = HoldChance.WINDOW_SECONDS * 1_000_000_000L;

    private final LagRule rule;
    private final LagLine line;
    private final HeldHits heldHits;
    private final HoldChance usual = new HoldChance();

    HeldShare(LagRule rule, LagLine line, HeldHits heldHits) {
        this.rule = rule;
        this.line = line;
        this.heldHits = heldHits;
    }

    void decay(double keep) {
        usual.decay(keep);
    }

    void addTime(long nanos, double seconds) {
        if (calm(nanos)) {
            usual.calmTime(seconds);
        }
    }

    /** An inbound hold with smooth ticks has ended; fails if the line hardly ever holds as much as lately. */
    void onHold(PlayerContext player, long start, long excess, long floor) {
        if (excess < HoldChance.MIN_HOLD_MS * MS) {
            return;
        }
        if (calm(start)) {
            usual.calmHold(excess);
            return;
        }
        CheckSettings s = rule.settings();
        if (!usual.fightHold(start, excess, s.margin)) {
            return;
        }
        rule.seen++;
        if (!s.enabled) {
            return;
        }
        rule.fail(player, s, HoldRate.weight(excess), usual.heldMs(),
                String.format("incoming packets held %.0fms of the last %ds in %d holds (this one %.0fms, usually "
                                + "%.0fms in all) above the %.0fms floor with smooth ticks", usual.heldMs(),
                        HoldChance.WINDOW_SECONDS, usual.holds(), excess / 1e6, usual.usualMs(), floor / 1e6)
                        + heldHits.note());
    }

    private boolean calm(long nanos) {
        return line.lastCombat == Long.MIN_VALUE || line.lastCombat < nanos - COMBAT_NANOS;
    }
}
