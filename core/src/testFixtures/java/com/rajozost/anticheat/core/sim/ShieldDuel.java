package com.rajozost.anticheat.core.sim;

import java.util.Random;

/**
 * The shield of the other player in a {@link ChargedFightSimulation}, and the axe that breaks it: taken out by a hand,
 * which reacts, foresees the shield or takes it out for the next hit, or by a program ({@link Breaker}).
 */
public final class ShieldDuel {

    /** A program that takes the axe out when the crosshair is on a raised shield. */
    public static final class Breaker {
        /** Waits until the shield stops hits ({@code isBlocking}), not only for its owner's raised arm. */
        public boolean stops = true;
        /** Ticks from then to the axe, from the axe to the hit, and from the hit to the sword. */
        public int axe;
        public int hit = 1;
        public int back = 2;
        /** The axe comes up to so many ticks later, at random. */
        public int random;
    }

    /** How a hand does it. */
    public static final class Skill {
        public double reactionMs = 230D;
        public double spreadMs = 35D;
        /** From the axe's key to the click, and to the sword's key after it. */
        public double leadMs = 60D;
        public double backMs = 250D;
        /** Shares of the shields it takes the axe out for before it sees them, and for which it comes at random. */
        public double foresees = 0.15D;
        public double sloppy = 0.1D;
        /** Share of the shields it takes the axe out for with its next click, by hand or by a macro on the click. */
        public double clicks = 0.1D;

        public static Skill random(Random r) {
            Skill s = new Skill();
            s.reactionMs = 170D + 180D * r.nextDouble();
            s.spreadMs = 20D + 40D * r.nextDouble();
            s.leadMs = 10D + 100D * r.nextDouble();
            s.backMs = 120D + 300D * r.nextDouble();
            s.foresees = 0.4D * r.nextDouble();
            s.sloppy = 0.3D * r.nextDouble();
            s.clicks = r.nextDouble() < 0.5D ? r.nextDouble() : 0D;
            return s;
        }
    }

    static final int NOTHING = 0;
    static final int AXE = 1;
    static final int SWORD = 2;
    static final int HIT = 4;

    /** {@code BlocksAttacks.blockDelayTicks}. */
    private static final int DELAY = 5;
    private static final double NEVER = Double.POSITIVE_INFINITY;

    private final Breaker breaker;
    private final Skill skill;
    private final Random r;

    // The server's side: the shield, how long it stays up or down, and until when it is broken.
    boolean up;
    private int turns = 60;
    private int broken;

    // The client's: ticks it has shown the shield up, and what the hand is about to do.
    private int shown;
    private boolean visible;
    private boolean axe;
    private double axeAt = NEVER;
    private double hitAt = NEVER;
    private double swordAt = NEVER;
    private boolean withClick;
    private int waits = -1;
    int breaks;

    ShieldDuel(Breaker breaker, Skill skill, long seed) {
        this.breaker = breaker;
        this.skill = skill;
        this.r = new Random(seed * 41L + 11L);
    }

    /** A tick of the server, with the players so far apart. Returns whether the shield went up or down in it. */
    boolean serverTick(double distance) {
        broken--;
        if (--turns > 0 || broken > 0 || !up && distance > 5D) {
            return false;
        }
        up = !up;
        turns = up ? 12 + r.nextInt(50) : 8 + r.nextInt(60);
        return true;
    }

    /** The axe hit it on the server: {@code Player.disableShield}. Returns whether it was up. */
    boolean hit() {
        boolean was = up;
        up = false;
        broken = was ? 100 : broken;
        breaks += was ? 1 : 0;
        return was;
    }

    /** The client reads that it went up or down. */
    void shows(boolean raised, double now) {
        visible = raised;
        shown = 0;
        withClick = false;
        if (!raised || breaker != null || axe) {
            return;
        }
        withClick = r.nextDouble() < skill.clicks;
        double p = r.nextDouble();
        if (p >= skill.foresees && !withClick) {
            axeAt = now + (p < skill.foresees + skill.sloppy ? 100D + 900D * r.nextDouble()
                    : Math.max(130D, skill.reactionMs + skill.spreadMs * r.nextGaussian()));
        }
    }

    /** The player's own hit may be what makes the other one raise the shield, which a hand gets ready for. */
    void expects(double now) {
        if (breaker == null && !axe && !visible && axeAt == NEVER && r.nextDouble() < skill.foresees * 0.3D) {
            axeAt = now + 300D + 60D * r.nextGaussian();
        }
    }

    /** A tick of the client; {@code on}: its crosshair is on the other player. Returns what it does, the axe first. */
    int tick(double now, boolean on) {
        shown += visible ? 1 : 0;
        return breaker != null ? program(on) : hand(now, on);
    }

    /** The hand's own click comes. Returns whether the axe comes out for it. */
    boolean clicks(double now) {
        if (!withClick || axe) {
            return false;
        }
        withClick = false;
        axe = true;
        swordAt = now + skill.backMs * (0.8D + 0.4D * r.nextDouble());
        return true;
    }

    private int hand(double now, boolean on) {
        int does = NOTHING;
        if (axeAt <= now) {
            axeAt = NEVER;
            axe = true;
            swordAt = NEVER;
            hitAt = now + Math.max(0D, skill.leadMs + 12D * r.nextGaussian());
            does |= AXE;
        }
        if (hitAt <= now) {
            // One that missed is followed by another.
            hitAt = on ? NEVER : now + 130D + 100D * r.nextDouble();
            swordAt = now + skill.backMs * (0.8D + 0.4D * r.nextDouble());
            does |= HIT;
        } else if (swordAt <= now) {
            swordAt = NEVER;
            hitAt = NEVER;
            axe = false;
            does |= SWORD;
        }
        return does;
    }

    private int program(boolean on) {
        if (axe) {
            waits--;
            if (hitAt != NEVER && waits <= 0 && on) {
                hitAt = NEVER;
                waits = breaker.back;
                return HIT;
            }
            if (hitAt == NEVER && waits <= 0) {
                axe = false;
                waits = -1;
                return SWORD;
            }
            return NOTHING;
        }
        if (!on || shown <= (breaker.stops ? DELAY : 0)) {
            waits = -1;
            return NOTHING;
        }
        waits = waits < 0 ? breaker.axe + (breaker.random == 0 ? 0 : r.nextInt(breaker.random + 1)) : waits - 1;
        if (waits > 0) {
            return NOTHING;
        }
        axe = true;
        hitAt = 0D;
        waits = breaker.hit;
        if (breaker.hit == 0) {
            hitAt = NEVER;
            waits = breaker.back;
            return AXE | HIT;
        }
        return AXE;
    }
}
