package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CrystalDraws;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A 1.21.2+ player on a modern server who places end crystals on one block of obsidian and breaks them, with CrystalAuraB's
 * bait: its crystals are look-alikes in half of the windows ({@link #deal}, as the plugin's {@code CrystalBait}). A hand
 * goes from the sword to the crystals and back; a module, and some mods, look at the item.
 */
public final class CrystalBaitSimulation {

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

    public static final class Config {
        public long seed;
        public Who who = Who.HAND;
        public int protocol = Protocols.V1_21_11;
        public int ticks = 12_000;
        public double oneWay = 25D;
        public double jitter = 2D;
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

    private static final double TICK = 50D;
    private static final int SWORD = 0;
    private static final int CRYSTALS = 2;
    private static final int CRYSTAL = 426;

    private final Config cfg;
    private final Random r;
    private final Random coin;
    private final ConnectionEvents sink;
    private final PriorityQueue<Event> events = new PriorityQueue<>();
    private long order;
    private double now;
    private double upFree;
    private double downFree;
    private short transaction = -1;

    // The server: its slot, and the crystal on the block (0: none).
    private int serverSlot;
    private int standing;
    private int nextId = 100;

    // The client.
    private final ArrayDeque<Runnable> inbox = new ArrayDeque<>();
    private int slot;
    private boolean real = true;
    private int sees;
    private long seesSince;
    private long goneSince;
    private long tick;
    private double visitEnds;
    private double visitStarts;
    private double nextRight;
    private double nextLeft;
    private long useDelay;
    private long moduleAt = Long.MAX_VALUE;
    private boolean byHand;

    public int placed;
    public int hits;
    /** Items written for a window, look-alikes among them, and those the hand held just then. */
    public int dealt;
    public int fakes;
    public int inHand;

    public CrystalBaitSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.sink = sink;
        this.r = new Random(cfg.seed * 7919L + 13L);
        this.coin = new Random(cfg.seed * 104_729L + 5L);
    }

    private long nanos() {
        return (long) ((now + 1000D) * 1_000_000D);
    }

    private void at(double time, Runnable what) {
        events.add(new Event(time, order++, what));
    }

    private double late() {
        return cfg.oneWay - cfg.jitter * Math.log(1D - r.nextDouble());
    }

    private void up(Runnable what) {
        upFree = Math.max(upFree + 0.001D, now + late());
        at(upFree, what);
    }

    private void down(Runnable what) {
        downFree = Math.max(downFree + 0.001D, now + late());
        at(downFree, () -> inbox.add(what));
    }

    public void run() {
        sink.serverVersion(nanos(), Protocols.V1_21_11);
        sink.clientVersion(nanos(), cfg.protocol);
        sink.clientTickEnd(nanos());
        sink.clientInput(nanos(), InputKeys.STATE);
        sink.serverJoinGame(nanos(), 1);
        sink.serverTeleport(nanos(), 1, 0.5D, 64D, 0.5D, 0D, 0D, 0D, 0F, 0F, 0);
        sink.clientTeleportConfirm(nanos() + 1, 1);
        sink.clientFlying(nanos() + 1, true, 0.5D, 64D, 0.5D, true, 0F, 0F, false);
        now = 1D;
        at(2D + r.nextDouble() * TICK, this::serverTick);
        at(2D + r.nextDouble() * TICK, this::clientTick);
        double end = cfg.ticks * TICK;
        while (!events.isEmpty() && events.peek().time < end) {
            Event e = events.poll();
            now = Math.max(now, e.time);
            e.what.run();
        }
    }

    // ---- the server and the plugin ---------------------------------------------------------------------------------

    private void transaction() {
        short id = transaction;
        transaction = (short) (id == -30_000 ? -1 : id - 1);
        sink.serverTransaction(nanos(), 0, id, false);
        down(() -> up(() -> sink.clientTransaction(nanos(), 0, id, true)));
    }

    private void serverTick() {
        at(now + TICK, this::serverTick);
        transaction();
    }

    /** As {@code CrystalBaitChecks.Table}. */
    public boolean deal(boolean evenInHand) {
        if (serverSlot == CRYSTALS && !evenInHand) {
            return false;
        }
        boolean fake = coin.nextDouble() < CrystalDraws.FAKES;
        dealt++;
        fakes += fake ? 1 : 0;
        give(fake, ConnectionEvents.CRYSTALS_SHOWN | (fake ? ConnectionEvents.CRYSTALS_LOOKALIKE : 0));
        return true;
    }

    public boolean putBack(boolean evenInHand) {
        if (serverSlot == CRYSTALS && !evenInHand) {
            return false;
        }
        give(false, 0);
        return true;
    }

    private void give(boolean fake, int flags) {
        sink.serverHotbarCrystals(nanos(), flags);
        down(() -> {
            real = !fake;
            inHand += slot == CRYSTALS ? 1 : 0;
        });
        transaction();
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

    private void clientTick() {
        at(now + TICK, this::clientTick);
        tick++;
        while (!inbox.isEmpty()) {
            inbox.poll().run();
        }
        if (cfg.who == Who.AURA) {
            aura();
        } else {
            hand();
        }
        useDelay--;
        boolean input = tick % 40 == 0;
        up(() -> {
            if (input) {
                sink.clientInput(nanos(), tick % 80 == 0 ? InputKeys.FORWARD : 0);
            }
            sink.clientFlying(nanos(), true, 0.5D + tick % 7 * 0.01D, 64D, 0.5D, true, tick % 13, 0F, true);
            sink.clientTickEnd(nanos());
        });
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
        slot = to;
        up(() -> {
            serverSlot = to;
            sink.traceUsedItem(nanos(), to == CRYSTALS ? CRYSTAL : 276, 0);
            sink.clientHeldItemChange(nanos(), to);
        });
    }

    private void useOn() {
        up(() -> {
            sink.traceUsedItem(nanos(), CRYSTAL, 0);
            sink.traceItemUse(nanos(), ConnectionEvents.USE_NONE);
            sink.clientBlockPlace(nanos(), 1);
            sink.placeTarget(nanos(), 2, 63, 0, 8, 16, 8);
            place();
        });
    }

    private void attack(int id) {
        up(() -> {
            sink.clientAttack(nanos(), id);
            sink.clientSwing(nanos());
            hit(id);
        });
    }

    private static final class Event implements Comparable<Event> {
        private final double time;
        private final long order;
        private final Runnable what;

        Event(double time, long order, Runnable what) {
            this.time = time;
            this.order = order;
            this.what = what;
        }

        @Override
        public int compareTo(Event o) {
            int c = Double.compare(time, o.time);
            return c != 0 ? c : Long.compare(order, o.order);
        }
    }
}
