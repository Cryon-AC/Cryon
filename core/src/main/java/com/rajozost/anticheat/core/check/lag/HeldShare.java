package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.SECOND;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * BacktrackB: the server's packets held back in a fight for longer than this player's own line would by itself
 * ({@link HoldChance}). A fight is an own attack or knockback less than its window before the hold: out of combat a held
 * downlink gains nothing, and a bad wifi looks the same.
 */
final class HeldShare {

    private final SubCheck check;
    private final LagLine line;
    private final HeldHits heldHits;
    private final HoldChance usual = new HoldChance();

    HeldShare(SubCheck check, LagLine line, HeldHits heldHits) {
        this.check = check;
        this.line = line;
        this.heldHits = heldHits;
    }

    /** {@code gap} went by, {@code seconds} of which could have shown a hold; the server sent {@code packets} in it. */
    void addTime(long nanos, double keep, long gap, double seconds, long packets) {
        usual.decay(keep);
        usual.addTime(seconds, packets * seconds * SECOND / Math.max(1L, gap), calm(nanos));
    }

    /**
     * An inbound hold with smooth ticks has ended; fails if the line hardly ever holds as much as lately. {@code proven}:
     * false if the client's own ticks explain it, which take longer in a fight.
     */
    void onHold(PlayerContext player, long start, long excess, long floor, boolean proven) {
        if (excess < HoldChance.MIN_HOLD_MS * MS) {
            return;
        }
        if (calm(start)) {
            usual.calmHold(excess);
        } else if (proven && usual.fightHold(start, excess, check.settings().margin)) {
            check.judged++;
            double weight = FightHolds.weight(excess) * (usual.mostlyHeld() ? 2.0D : 1.0D);
            check.failWeighted(player, weight, usual.heldMs(),
                    String.format("incoming packets held %.0fms of the last %ds in %d holds (this one %.0fms, usually "
                                    + "%.0fms in all) above the %.0fms floor with smooth ticks", usual.heldMs(),
                            HoldChance.WINDOW_SECONDS, usual.holds(), excess / 1e6, usual.usualMs(), floor / 1e6)
                            + heldHits.note());
        }
    }

    private boolean calm(long nanos) {
        return line.lastCombat == Stamps.NEVER || nanos - line.lastCombat > HoldChance.WINDOW_SECONDS * SECOND;
    }
}
