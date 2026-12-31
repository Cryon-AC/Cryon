package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * AimQ: the look meets the same point of the opponent's body again and again, however far it has to turn up or down for
 * it. An aura aims at one point (the eyes, the middle of the box) and hits it to the centimetre; a hand that follows a
 * player who jumps, or walks up to one, lands somewhere else each time.
 *
 * <p>Only a look that turned {@value #TURN} degrees up or down since the last one that counted says something: whoever
 * keeps the mouse still stays at one height too. Each layer of the body is a kind of {@link Evidence}, for each view the
 * aura may have aimed from and each of the {@link Sign}s.
 *
 * <p>O({@value #LAYERS}) in a tick that counts, else O(1). 7 KB from the first fight on, no allocation after it.
 */
final class BodyPointCheck {

    /** Least turn up or down since the last look that counted, degrees. */
    private static final double TURN = 3.0D;
    /** Blocks above and below the middle of a layer that belong to it; the next layer's middle is as far up. */
    private static final double LAYER = 0.03D;
    private static final int LAYERS = 62;
    /** Blocks beside the middle of the body that are still its middle. */
    private static final double MIDDLE = 0.05D;
    private static final int COMBAT_TICKS = 20;
    /** Fewest ticks between two reports. */
    private static final int PAUSE = 20;
    private static final double NEAREST = 1.0D;
    private static final double FARTHEST = 4.5D;
    /** Farther beside the opponent, or this steep, the look is on nobody. */
    private static final double ASIDE = 30.0D;
    private static final double STEEP = 75.0D;
    /** The aura's eye and opponent: as the last tick ended, or the eye after its own move of this one. */
    private static final int VIEWS = 2;

    /**
     * What may be the same each time, with the share of a module's looks that are and more than any hand's
     * ({@code docs/checks/aim.md}).
     */
    private enum Sign {
        POINT(false, true, 0.1D, 0.9D),
        /** Of an aura that needs a few ticks to get there. */
        POINT_AT_LAST(false, true, 0.1D, 0.4D),
        HEIGHT(false, false, 0.35D, 0.9D),
        /** Of an aura that turns for its hits alone. */
        POINT_OF_HITS(true, true, 0.1D, 0.9D);

        private static final Sign[] ALL = values();

        private final boolean hits;
        private final boolean middle;
        private final double met;
        private final double missed;

        Sign(boolean hits, boolean middle, double hand, double module) {
            this.hits = hits;
            this.middle = middle;
            this.met = Math.log(module / hand);
            this.missed = Math.log((1D - module) / (1D - hand));
        }
    }

    private static final int KINDS = VIEWS * Sign.ALL.length * LAYERS;

    private final SubCheck check;
    /** Created for the first look that counts. */
    private Evidence evidence;
    /** Looks of each kind that met its layer, and all of them, since they began to speak against the hand. */
    private short[] met;
    private short[] all;
    /** The pitch of the last look that counted, and of the last hit that did. */
    private double counted = Double.NEGATIVE_INFINITY;
    private double countedHit = Double.NEGATIVE_INFINITY;
    /** The clock at the last report: one a second is enough. */
    private long reported = Long.MIN_VALUE / 2;
    private double most;

    BodyPointCheck(SubCheck check) {
        this.check = check;
    }

    void onTick(AimTick t) {
        boolean turned = Math.abs(t.pitch - counted) >= TURN;
        boolean hit = t.attackedPlayer >= 0 && Math.abs(t.pitch - countedHit) >= TURN;
        if (!turned && !hit || !t.fighting(COMBAT_TICKS) || !onSomebody(t) || !check.settings().enabled) {
            return;
        }
        if (evidence == null) {
            evidence = new Evidence(KINDS);
            met = new short[KINDS];
            all = new short[KINDS];
        }
        counted = turned ? t.pitch : counted;
        countedHit = hit ? t.pitch : countedHit;
        AimTick before = t.before();
        look(0, t, before.x, before.eye, before.z, turned, hit);
        look(1, t, t.x, t.eye, t.z, turned, hit);
        check.judged++;
        most = Math.max(most, evidence.value());
        if (t.clock - reported >= PAUSE) {
            settle(t);
        }
    }

    /** Everything about both views is known, and the look is somewhere near the opponent. */
    private static boolean onSomebody(AimTick t) {
        AimTick before = t.before();
        return t.usable && t.follows() && t.distance >= NEAREST && t.distance <= FARTHEST
                && Math.abs(t.offset) <= ASIDE && Math.abs(t.pitch) <= STEEP
                && !Double.isNaN(before.targetX + before.eye + t.eye);
    }

    /** Where the look of this tick met the opponent of the last one from an eye. */
    private void look(int view, AimTick t, double x, double eye, double z, boolean turned, boolean hit) {
        AimTick before = t.before();
        double yaw = Math.toRadians(t.yaw);
        double lookX = -Math.sin(yaw);
        double lookZ = Math.cos(yaw);
        double dx = before.targetX - x;
        double dz = before.targetZ - z;
        boolean middle = Math.abs(dx * lookZ - dz * lookX) <= MIDDLE;
        double height = eye - before.targetY - Math.tan(Math.toRadians(t.pitch)) * (dx * lookX + dz * lookZ);
        int layer = (int) Math.floor(height / LAYER);
        for (Sign sign : Sign.ALL) {
            if (sign.hits ? hit : turned) {
                add(sign, (view * Sign.ALL.length + sign.ordinal()) * LAYERS, middle || !sign.middle ? layer : -2);
            }
        }
    }

    private void add(Sign sign, int first, int layer) {
        for (int i = 0; i < LAYERS; i++) {
            boolean meets = i == layer || i == layer - 1;
            int kind = first + i;
            all[kind]++;
            if (meets) {
                met[kind]++;
            }
            if (!evidence.add(kind, meets ? sign.met : sign.missed) || all[kind] == Short.MAX_VALUE) {
                all[kind] = 0;
                met[kind] = 0;
            }
        }
    }

    private void settle(AimTick t) {
        int says = evidence.settle();
        if (says < 0) {
            check.pass();
        } else if (says > 0) {
            reported = t.clock;
            int kind = evidence.strongest();
            Sign sign = Sign.ALL[kind / LAYERS % Sign.ALL.length];
            check.failWeighted(t.player, evidence.value(), 2D, String.format("%d of %d %s up or down met the opponent"
                    + " %.2f blocks up%s, to within %.0f cm", met[kind], all[kind], sign.hits ? "hits after a turn"
                    : "turns", (kind % LAYERS + 1) * LAYER, sign.middle ? " in the middle" : "", 100D * LAYER));
        }
    }

    /** The most that ever spoke against the hand (research). */
    double most() {
        return most;
    }
}
