package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;

/**
 * A 1.21.2+ player on a modern server who places end crystals on one block of obsidian and breaks them, with CrystalAuraB's
 * bait: its crystals are look-alikes in half of the windows ({@link #deal}, as the plugin's {@code CrystalBait}). A hand
 * goes from the sword to the crystals and back; a module, and some mods, look at the item.
 */
public final class CrystalBaitSimulation extends HotbarBaitSimulation {

    /** Who places and hits. */
    public enum Who {
        /** Right and left button in turn, in a rhythm. */
        HAND,
        /** The right button held down, the left one clicked fast. */
        HOLD,
        /** ... with a mod that takes the use button's delay away while the hand holds crystals. */
        NO_DELAY,
        /** {@link #HAND} with a mod that shows a crystal at once where the hand places one. */
        SHOWS_AT_ONCE,
        /** Never lets go of the crystals. */
        KEEPS,
        /** The right button held down; a module places and hits while the hand holds crystals. */
        MODULE_BUTTON,
        /** The same on a key of its own: without crystals in hand nothing happens. */
        MODULE_KEY,
        /** A module that takes the crystals from the hotbar itself for each place, and hits whatever stands there. */
        AURA
    }

    public static final class Config extends Link {
        public Who who = Who.HAND;
        /** A module's delay after what it sees, ticks, drawn anew each time. */
        public int delayMin = 3;
        public int delayMax = 6;
        /** How often a module's player places or hits by hand once nothing happens, per visit. */
        public double manual = 0.1D;
        /** From the right to the left button, ms. */
        public double rhythm = 190D;
        public double spread = 35D;
        /** Share of the visits that end in a pause of 5-15 s. */
        public double pauses = 0.05D;
    }

    private static final int SWORD = 0;
    private static final int CRYSTALS = 2;
    private static final int CRYSTAL = 426;

    private final Config cfg;

    // The server: the crystal on the block (0: none).
    private int standing;
    private int nextId = 100;

    // The client.
    private int sees;
    private long seesSince;
    private long goneSince;
    private double visitEnds;
    private double visitStarts;
    private double nextRight;
    private double nextLeft;
    private long useDelay;
    private long moduleAt = Long.MAX_VALUE;
    private boolean byHand;

    public int placed;
    public int hits;
    public CrystalBaitSimulation(Config cfg, ConnectionEvents sink) {
        super(cfg, sink, CRYSTALS, 0);
        this.cfg = cfg;
    }

    private void place() {
        placed++;
        if (standing == 0) {
            int id = nextId++;
            standing = id;
            sink.serverEntitySpawn(nanos(), id, ConnectionEvents.SPAWN_END_CRYSTAL, 2.5D, 64D, 0.5D);
            down(() -> {
                sees = id;
                seesSince = tick;
            });
        }
    }

    private void hit(int id) {
        hits++;
        if (standing == id) {
            standing = 0;
            sink.serverDestroyEntities(nanos(), new int[] {id});
            down(() -> {
                sees = 0;
                goneSince = tick;
            });
        }
    }

    // ---- the client ------------------------------------------------------------------------------------------------

    @Override
    protected void play() {
        if (cfg.who == Who.AURA) {
            aura();
        } else {
            hand();
        }
        useDelay--;
    }

    /** Sword, then crystals for one to five of them, then the sword again. */
    private void hand() {
        if (now < visitStarts) {
            return;
        }
        if (slot != CRYSTALS) {
            select(CRYSTALS);
            visitEnds = now + 300D + r.nextInt(2200);
            nextRight = now + 60D + r.nextInt(80);
            nextLeft = nextRight + rhythm();
            byHand = r.nextDouble() < cfg.manual;
            moduleAt = Long.MAX_VALUE;
        } else if (now >= visitEnds && cfg.who != Who.KEEPS) {
            select(SWORD);
            visitStarts = now + (r.nextDouble() < cfg.pauses ? 5000D + r.nextInt(10_000) : 200D + r.nextInt(1800));
            return;
        }
        boolean module = cfg.who == Who.MODULE_BUTTON || cfg.who == Who.MODULE_KEY;
        if (module && real) {
            module();
        } else {
            clicks(module);
        }
    }

    private double rhythm() {
        return Math.max(60D, cfg.rhythm + cfg.spread * r.nextGaussian());
    }

    private void clicks(boolean module) {
        boolean held = cfg.who == Who.HOLD || cfg.who == Who.NO_DELAY || cfg.who == Who.MODULE_BUTTON;
        if (held ? useDelay <= 0 && now >= nextRight : now >= nextRight && (!module || byHand)) {
            useOn();
            useDelay = cfg.who == Who.NO_DELAY && real ? 0 : 4;
            nextRight = held ? nextRight : Double.MAX_VALUE;
        }
        if (now < nextLeft || module && !byHand) {
            return;
        }
        boolean early = cfg.who == Who.SHOWS_AT_ONCE && real && standing != 0;
        if (sees != 0 || early) {
            attack(sees != 0 ? sees : standing);
            nextRight = held ? nextRight : now + rhythm();
            nextLeft = held ? now + 125D : nextRight + rhythm();
        } else {
            nextLeft = now + 125D + 20D * r.nextGaussian(); // too early: again
            nextRight = held || nextRight != Double.MAX_VALUE ? nextRight : now + 600D;
        }
    }

    /** Places and hits, so many ticks after it saw the last crystal go or the next one come. */
    private void module() {
        if (moduleAt == Long.MAX_VALUE) {
            moduleAt = Math.max(tick, sees != 0 ? seesSince : goneSince) + cfg.delayMin
                    + r.nextInt(cfg.delayMax - cfg.delayMin + 1);
        }
        if (tick >= moduleAt) {
            moduleAt = Long.MAX_VALUE;
            if (sees != 0) {
                attack(sees);
            } else {
                useOn();
            }
        }
    }

    private void aura() {
        if (now >= visitEnds) {
            visitEnds = now + 2000D + r.nextInt(8000);
            visitStarts = r.nextDouble() < 0.3D ? visitEnds : now; // nobody is near for as long
        }
        if (now < visitStarts) {
            return;
        }
        if (sees != 0 || real) {
            boolean places = sees == 0 && tick >= moduleAt;
            if (places) {
                select(CRYSTALS);
            }
            module();
            if (places) {
                select(SWORD);
            }
        }
    }

    private void select(int to) {
        select(to, to == CRYSTALS ? CRYSTAL : 276);
    }

    private void useOn() {
        useOn(CRYSTAL, 2, 63, 0, this::place);
    }

    private void attack(int id) {
        up(() -> {
            sink.clientAttack(nanos(), id);
            sink.clientSwing(nanos());
            hit(id);
        });
    }
}
