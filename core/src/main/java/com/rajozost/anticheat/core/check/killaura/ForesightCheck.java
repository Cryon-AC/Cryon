package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.Clicks;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * TriggerBotD (triggerbot): clicks that hit where nobody could know it. See {@code docs/checks/triggerbot.md}.
 *
 * <p>A hand sees the other player {@value #LATE} ticks late or later, its own look and steps at once. So when it clicks, it
 * can only go by where the other one was heading then. Where that puts the other one beside the crosshair, or out of reach, the
 * click misses more often than not, whoever clicks and however well: it hits only when the other one has just turned the
 * right way. A triggerbot looks at the client's own pick, and always hits. Only to the side: how somebody falls, a hand knows.
 *
 * <p>Each such click is a likelihood ratio, by how far the crosshair would have missed ({@link #HAND}), so a module's
 * delay between hits says nothing: it may be as random as it likes. Only the first hit after a rest: how the other one flies
 * from a hit, the hand that hit does foresee. Up to four rays per click, no allocation.
 */
final class ForesightCheck {

    /** What a hand sees is so many ticks old at least: 100 ms. */
    private static final int LATE = 2;
    /** How far the other one comes in them, in its last ticks: it slows down or turns now and then. */
    private static final double COMES = 1.7D;
    /** Blocks a tick. One that flies or rides faster goes straight on, and a hand knows how far. */
    private static final double FASTEST = 0.5D;
    /** No hit within so many ticks before. */
    private static final int REST = 10;
    /** The crosshair would have missed by this many blocks or more, and less than the next; from the last on nothing counts. */
    private static final double[] MISSES_BY = {0.0D, 0.1D, 0.2D, 0.4D};
    /** How many of its clicks there hit: more than any hand's measured (docs/checks/triggerbot.md). */
    private static final double[] HAND = {0.45D, 0.2D, 0.12D};
    /** And a module's: its player may click too. */
    private static final double MODULE = 0.95D;

    private final SubCheck check;
    private final Crosshair crosshair;
    private final Evidence evidence = new Evidence(1);
    private int hits;
    private int clicks;

    ForesightCheck(SubCheck check, Crosshair crosshair) {
        this.check = check;
        this.crosshair = crosshair;
    }

    /**
     * Before the crosshair is scanned at the end of this tick. {@code blockClick}: it had a C07 START, the attack key on
     * a block; {@code mobHits}: its attacks on anything but a player.
     */
    void onTick(AimTick t, boolean blockClick, int mobHits) {
        Clicks made = t.player.clicks();
        boolean hit = made.attacksThisTick() > 0;
        if (!hit && !blockClick && made.clicksThisTick() == 0 || mobHits > 0 || !follows(t)
                || t.clock - t.before().lastAttack < REST || crosshairAt(t) != (hit ? Crosshair.ON : Crosshair.OFF)
                || hit && crosshair.met() != t.opponent) {
            return;
        }
        AimTick at = t.before();
        AimTick seen = at.back(LATE);
        AimTick earlier = seen.before();
        double stepX = seen.targetX - earlier.targetX;
        double stepZ = seen.targetZ - earlier.targetZ;
        if (stepX * stepX + stepZ * stepZ > FASTEST * FASTEST) {
            return;
        }
        double dx = seen.targetX + COMES * stepX - at.targetX;
        double dz = seen.targetZ + COMES * stepZ - at.targetZ;
        int by = 0;
        while (by < MISSES_BY.length && !crosshair.wouldMeet(t.opponent, dx, dz, MISSES_BY[by])) {
            by++;
        }
        if (by > 0 && by < MISSES_BY.length) {
            say(t, hit, HAND[by - 1]);
        }
    }

    /** The same opponent, its only place known, in every tick from the first one asked about. */
    private static boolean follows(AimTick t) {
        for (int k = 0; k <= LATE + 2; k++) {
            AimTick b = t.back(k);
            if (!b.usable || b.gap != 0 || b.opponent != t.opponent || k > 0 && b.targetX != b.targetX) {
                return false;
            }
        }
        return true;
    }

    /** As the client picks: a 1.8 client by the yaw of the tick before, or by its own with a mouse delay fix. */
    private int crosshairAt(AimTick t) {
        int own = crosshair.at(t.yaw, t.pitch);
        if (Protocols.newerThan18(t.player.protocol())) {
            return own;
        }
        int vanilla = crosshair.at(t.before().yaw, t.pitch);
        return vanilla == own ? vanilla : Crosshair.UNSURE;
    }

    private void say(AimTick t, boolean hit, double hand) {
        check.judged++;
        clicks++;
        hits += hit ? 1 : 0;
        if (!evidence.add(0, hit ? Math.log(MODULE / hand) : Math.log((1.0D - MODULE) / (1.0D - hand)))) {
            clicks = 0;
            hits = 0;
        }
        int says = evidence.settle();
        if (says < 0) {
            check.pass();
        } else if (says > 0) {
            check.failWeighted(t.player, evidence.value(), 2D, String.format("%d of %d clicks hit where the crosshair was not"
                    + " heading for the player", hits, clicks));
        }
    }
}
