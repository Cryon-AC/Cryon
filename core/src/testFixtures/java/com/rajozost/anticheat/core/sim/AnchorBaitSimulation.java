package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;

/**
 * A 1.21.2+ player on a modern server who places respawn anchors, charges them with glowstone and sets them off, with
 * AnchorAuraB's bait: its glowstone is a look-alike in half of the windows, until it uses some. A hand has one habit for
 * both; a module looks for the item, and its player may take over once nothing happens.
 */
public final class AnchorBaitSimulation extends HotbarBaitSimulation {

    /** Who charges the anchors. */
    public enum Who {
        /** Everything by hand. */
        HAND,
        /** The hand places, a module charges and sets off. */
        MACRO,
        /** A module does all of it, and starts only with both items in the hotbar. */
        AURA
    }

    public static final class Config extends Link {
        public Who who = Who.HAND;
        /** A module's delay before each of its clicks, ticks, drawn anew each time. */
        public int delayMin = 2;
        public int delayMax = 5;
        /** How often a module's player charges an anchor by hand once nothing happens. */
        public double help;
        /** A hand's time from the anchor to the glowstone's click, ms. */
        public double rhythm = 260D;
        public double spread = 60D;
        /** Share of the anchors a hand leaves without glowstone, of those it charges twice, and of long pauses. */
        public double forgets = 0.04D;
        public double twice = 0.05D;
        public double pauses = 0.04D;
        /**
         * It waits until the anchor lights up, which a look-alike's does a round trip later: with none after a while it
         * clicks again, and takes longer for the next anchors.
         */
        public boolean watches;
        /** Between two anchors, ms: at least, and up to so much more. */
        public double between = 400D;
        public double more = 1_600D;
    }

    private static final int TOTEM = 0;
    private static final int ANCHORS = 3;
    private static final int GLOWSTONE = 4;
    private static final int TOTEM_ITEM = 449;

    /** What comes next in a round. */
    private enum Step { PLACE, CHARGE, SET_OFF, NOTHING }

    private final Config cfg;
    private Step step = Step.NOTHING;
    private double stepAt;
    private double roundAt = 200D;
    private boolean byModule;
    private int charges;
    /** Anchors a hand still takes longer for, since one stayed dark. */
    private int wary;
    /** The anchor's block, another one each round. */
    private int x;

    public int placed;
    public int charged;

    public AnchorBaitSimulation(Config cfg, ConnectionEvents sink) {
        super(cfg, sink, GLOWSTONE, ConnectionEvents.HOTBAR_GLOWSTONE);
        this.cfg = cfg;
    }

    @Override
    protected void play() {
        if (step == Step.NOTHING) {
            round();
        } else if (now >= stepAt) {
            switch (step) {
                case PLACE:
                    place();
                    break;
                case CHARGE:
                    charge();
                    break;
                default:
                    setOff();
                    break;
            }
        }
    }

    private void round() {
        if (now < roundAt) {
            return;
        }
        if (cfg.who == Who.AURA) {
            byModule = real;
            if (!real) {
                if (r.nextDouble() >= cfg.help) {
                    roundAt = now + TICK; // looks again every tick, and so does its player
                    if (r.nextDouble() < 0.95D) {
                        return;
                    }
                }
                if (cfg.help == 0D) {
                    return;
                }
            }
        }
        x = 2 + placed % 5;
        select(ANCHORS, ConnectionEvents.ITEM_RESPAWN_ANCHOR);
        next(Step.PLACE, 60D + r.nextInt(120));
    }

    private void next(Step step, double in) {
        this.step = step;
        stepAt = now + in;
    }

    private double hand(double mean) {
        return Math.max(40D, mean + cfg.spread * r.nextGaussian());
    }

    private double ticks() {
        return TICK * (cfg.delayMin + r.nextInt(cfg.delayMax - cfg.delayMin + 1)) - 1D;
    }

    private void place() {
        useOn(ConnectionEvents.ITEM_RESPAWN_ANCHOR, x, 63, 0, () -> placed++);
        charges = 0;
        if (cfg.who == Who.HAND) {
            next(Step.CHARGE, hand(cfg.rhythm) + (wary-- > 0 ? 0.5D * cfg.rhythm : 0D));
            if (r.nextDouble() < cfg.forgets) {
                over();
            }
            return;
        }
        byModule = real;
        if (real) {
            next(Step.CHARGE, ticks());
        } else if (r.nextDouble() < cfg.help) {
            next(Step.CHARGE, 350D + hand(cfg.rhythm)); // sees that nothing happens
        } else {
            next(Step.NOTHING, 0D);
            roundAt = now + 900D + r.nextInt(900);
        }
    }

    private void charge() {
        if (byModule && !real) {
            byModule = false; // the item went meanwhile
            if (r.nextDouble() >= cfg.help) {
                over();
                return;
            }
            stepAt = now + 350D + hand(cfg.rhythm);
            return;
        }
        double light = cfg.watches && !byModule && charges == 0 && !real ? 2D * cfg.oneWay + TICK * r.nextDouble() : 0D;
        select(GLOWSTONE, ConnectionEvents.ITEM_GLOWSTONE);
        useOn(ConnectionEvents.ITEM_GLOWSTONE, x, 64, 0, () -> {
            charged++;
            used();
        });
        charges++;
        if (light > 150D) {
            wary = 3;
            stepAt = now + hand(150D);
        } else if (light > 0D) {
            next(Step.SET_OFF, light + hand(cfg.rhythm * 0.8D));
        } else if (charges == 1 && !byModule && r.nextDouble() < cfg.twice) {
            stepAt = now + hand(180D);
        } else {
            next(Step.SET_OFF, byModule ? ticks() : hand(cfg.rhythm * 0.8D));
        }
    }

    private void setOff() {
        select(TOTEM, TOTEM_ITEM);
        useOn(TOTEM_ITEM, x, 64, 0, () -> { });
        over();
    }

    private void over() {
        step = Step.NOTHING;
        select(TOTEM, TOTEM_ITEM);
        roundAt = now + cfg.between + r.nextDouble() * cfg.more
                + (r.nextDouble() < cfg.pauses ? 5_000D + r.nextInt(10_000) : 0D);
    }
}
