package com.rajozost.anticheat.replay;

import java.util.Random;

/**
 * How a practised player of 1.9+ fights with both hands (docs/FUZZ.md, "Techniques"), for {@link PacketFuzzer}: hits
 * timed by the attack charge, a weapon key pressed together with the click (attribute swap), a second hit with another
 * weapon (stun slam), sprint resets, jump resets, falling hits, hits right after a received one, and a look down to
 * throw something. Times are the fingers' in ms; the client turns them into packets at its next tick, in its order
 * (hotbar keys, attacks, uses).
 */
final class Technique {

    static final int RESET_NONE = 0;
    static final int RESET_W = 1;
    static final int RESET_S = 2;
    static final int RESET_SNEAK = 3;

    final String name;
    /** Ticks between two timed hits: 12.5 a full sword, 10.6 its critical and sprint limit (84.8 %), 25 an axe. */
    double rhythm = 12.5D;
    /** Spread of a timed hit, ms. */
    double spreadMs = 35.0D;
    /** Clicks between the timed hits too (hands that click all the time), per second; 0 for none. */
    double spamCps;
    /** Hotbar slot of the weapon each hit is made with, by a key pressed with the click; -1 for none. */
    int swap = -1;
    /** Spread and mean of (key - click), ms. A macro has 0 and 0. */
    double keySpreadMs = 14.0D;
    double keyMeanMs = -4.0D;
    /** The weapon of the charge comes back this long after the hit, ms. */
    double backMs = 110.0D;
    /** A macro: the switch comes with the click, and back this many ticks later; 0 for a hand. */
    int macroTicks;
    /** A second hit with this slot {@link #secondMs} after the first (stun slam: axe, then mace); -1 for none. */
    int second = -1;
    double secondMs = 150.0D;
    int reset = RESET_NONE;
    /** Share of the received hits answered with a jump timed on them. */
    double jumpReset;
    /** Jumps so that each timed hit comes while falling. */
    boolean falling;
    /** Hits as soon as a received hit is seen, and otherwise waits. */
    boolean select;
    /** Chance after a hit to look down, throw something and look back. */
    double flick;

    private Technique(String name) {
        this.name = name;
    }

    /** ms between the click and the key for one try. */
    double keyOffset(Random r) {
        return keyMeanMs + r.nextGaussian() * keySpreadMs;
    }

    static Technique sword() {
        return new Technique("full charge");
    }

    static Technique halfSwing() {
        Technique t = new Technique("half swing");
        t.rhythm = 10.6D;
        return t;
    }

    static Technique swap(double keySpreadMs) {
        Technique t = new Technique("attribute swap " + (int) keySpreadMs + " ms");
        t.swap = 3;
        t.keySpreadMs = keySpreadMs;
        t.keyMeanMs = -15.0D;
        return t;
    }

    static Technique swapMacro() {
        Technique t = new Technique("attribute swap macro");
        t.swap = 3;
        t.keySpreadMs = 0.0D;
        t.keyMeanMs = 0.0D;
        t.macroTicks = 1;
        return t;
    }

    static Technique swapSpam() {
        Technique t = new Technique("attribute swap, spam clicks");
        t.swap = 3;
        t.rhythm = 10.0D;
        t.spamCps = 8.0D;
        return t;
    }

    static Technique stunSlam() {
        Technique t = new Technique("stun slam");
        t.rhythm = 25.0D;
        t.swap = 3;
        t.second = 4;
        t.falling = true;
        return t;
    }

    static Technique tap(int reset) {
        Technique t = new Technique(reset == RESET_W ? "W-tap" : reset == RESET_S ? "S-tap" : "sneak tap");
        t.reset = reset;
        t.jumpReset = 0.5D;
        return t;
    }

    static Technique jumpReset() {
        Technique t = new Technique("jump reset");
        t.jumpReset = 0.95D;
        return t;
    }

    static Technique crits() {
        Technique t = new Technique("falling hits");
        t.falling = true;
        return t;
    }

    static Technique hitSelect() {
        Technique t = new Technique("hit select");
        t.select = true;
        return t;
    }

    static Technique flicks() {
        Technique t = new Technique("throws with a look down");
        t.flick = 0.4D;
        return t;
    }

    static Technique[] all() {
        return new Technique[]{sword(), halfSwing(), swap(8.0D), swap(14.0D), swap(25.0D), swapSpam(), stunSlam(),
                tap(RESET_W), tap(RESET_S), tap(RESET_SNEAK), jumpReset(), crits(), hitSelect(), flicks()};
    }

    @Override
    public String toString() {
        return name;
    }
}
