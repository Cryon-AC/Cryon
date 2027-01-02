package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.BaitWindows;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.check.autototem.SpareTotemChecks;
import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.function.BooleanSupplier;

/**
 * A 1.21.2+ player on a modern server whose totems pop, with both baits: the off hand's totem is mostly a look-alike
 * ({@link #deal}, as the plugin's {@code TotemBait}), and the spare ones are half of the time ({@link #spares}, as its
 * {@code SpareTotems}). A hand cannot see which; a module can, and so can a mod that warns its player. The hotbar holds a
 * few totems, filled up from the inventory by hand now and then.
 */
public final class TotemBaitSimulation {

    /** What fills the off hand. */
    public enum Who {
        /** Slot key and swap key once it sees the pop. */
        HAND,
        /** ... and often once more, to be sure. */
        TWICE,
        /** Presses the swap key several times around every pop, on whatever it holds. */
        MASH,
        /** Flicks the mouse onto a totem it knows in the open inventory and presses the swap key there, often twice. */
        FLICK,
        /** Plays with a mod that warns while the off hand holds no totem, by the item: it refills until that stops. */
        WARNED,
        /** A module, {@link Config#delayMin} to {@link Config#delayMax} ticks after it finds no totem. */
        MODULE,
        /** ... that fills an empty off hand only. */
        MODULE_EMPTY,
        /** ... that waits for the pop, and never looks at the off hand. */
        MODULE_POP
    }

    public static final class Config {
        public long seed;
        public Who who = Who.HAND;
        public int protocol = Protocols.V1_21_11;
        public int ticks = 12_000;
        public double oneWay = 25D;
        public double jitter = 2D;
        /** Ticks from one pop to the next. */
        public int popMin = 40;
        public int popMax = 400;
        /** Hotbar slots with totems when they are filled up, and how many lie in the main inventory all along. */
        public int totems = 2;
        public int bag = 4;
        /** The module takes them from the main inventory too, by clicks. */
        public boolean digs;
        /** From the picture to the keys, ms; never under 130. */
        public double reaction = 260D;
        public double spread = 60D;
        /** {@link Who#TWICE}: how often. */
        public double twice = 0.7D;
        public int delayMin = 3;
        public int delayMax = 6;
        /** Its client's answers to transactions wait for the end of the tick, behind what the module does in it. */
        public boolean answersLate;
        /** Share of its refills a module leaves out. */
        public double misses;
        /** {@link Who#WARNED}: how often it takes notice when the warning comes on; else it does a second later. */
        public double heeds = 1D;
        /** The module swaps on a slot of its own inventory instead of with the keys. */
        public boolean clicks;
        /** How often the player of a module fills an off hand it left empty, so many ms after the pop, a third around it. */
        public double help;
        public double helpAfter = 900D;
        /** Share of the pops at which a hand waits, as its counter shows no totems: a mod that counts them by the item. */
        public double doubts;
        /** The module works only while health is low: this share of the time, for some seconds each. */
        public double low = 1D;
    }

    private static final double TICK = 50D;
    private static final int HOTBAR = 9;
    /** Ticks a player lives without a totem. */
    private static final int LIFE = 100;

    private final Config cfg;
    private final Random r;
    private final Random coin;
    private final ConnectionEvents sink;
    private final SimEvents events = new SimEvents();
    private double now;
    private double upFree;
    private double downFree;
    private short transaction = -1;

    // The server: the off hand and the hotbar.
    private boolean off = true;
    private final boolean[] bar = new boolean[HOTBAR];
    private int slot;
    private int untilPop = 60;
    private int empty;

    // The client: what its off hand holds (0 nothing, 1 a totem, 2 a look-alike).
    private final ArrayDeque<Runnable> inbox = new ArrayDeque<>();
    private int sees = 1;
    /** Which of its spare totems is a real one: all of them, or that slot. */
    private static final int ALL = -2;
    private int real = ALL;
    private boolean popped;
    private final PriorityQueue<Double> keys = new PriorityQueue<>();
    private long tick;
    private long moduleAt = Long.MAX_VALUE;
    private final ArrayDeque<Short> unanswered = new ArrayDeque<>();
    private long lowUntil;
    private boolean warned;

    public int pops;
    /** Items written only for a window, and look-alikes among all windows. */
    public int dips;
    public int fakes;
    /** {@link TotemBaitChecks#asking}: the totems that come by themselves are real then. */
    public BooleanSupplier asked = () -> false;
    /** The bait among the spare totems. */
    public final Spares spares = new Spares();

    public TotemBaitSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.sink = sink;
        this.r = new Random(cfg.seed * 7919L + 13L);
        this.coin = new Random(cfg.seed * 104_729L + 5L);
    }

    private long nanos() {
        return (long) ((now + 1000D) * 1_000_000D);
    }

    private void at(double time, Runnable what) {
        events.at(time, what);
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
        restock();
        at(2D + r.nextDouble() * TICK, this::serverTick);
        at(2D + r.nextDouble() * TICK, this::clientTick);
        double end = cfg.ticks * TICK;
        while (events.before(end)) {
            now = Math.max(now, events.time());
            events.next().run();
        }
    }

    // ---- the server and the plugin ---------------------------------------------------------------------------------

    private void transaction() {
        short id = transaction;
        transaction = (short) (id == -30_000 ? -1 : id - 1);
        sink.serverTransaction(nanos(), 0, id, false);
        down(() -> {
            unanswered.add(id);
            if (!cfg.answersLate) {
                answer();
            }
        });
    }

    private void answer() {
        while (!unanswered.isEmpty()) {
            short id = unanswered.poll();
            up(() -> sink.clientTransaction(nanos(), 0, id, true));
        }
    }

    private void serverTick() {
        at(now + TICK, this::serverTick);
        transaction();
        empty = off ? 0 : empty + 1;
        if (empty > LIFE) {
            off = true; // it died without one, and comes back with a new one
            filled();
        }
        if (--untilPop <= 0) {
            untilPop = cfg.popMin + r.nextInt(cfg.popMax - cfg.popMin + 1);
            if (off) {
                off = false;
                pops++;
                sink.serverTotemPop(nanos());
                sink.serverOffhandTotem(nanos(), 0);
                down(() -> {
                    popped = true;
                    gets(0);
                });
                transaction();
            }
        }
    }

    private boolean more() {
        return !spares.ours && spare();
    }

    private boolean spare() {
        for (boolean totem : bar) {
            if (totem) {
                return true;
            }
        }
        return false;
    }

    /** The slots of its spare totems, as {@link ConnectionEvents#serverSpareTotems} has them. */
    private long slots() {
        long slots = (1L << HOTBAR + cfg.bag) - (1L << HOTBAR);
        for (int i = 0; i < HOTBAR; i++) {
            slots |= bar[i] ? 1L << i : 0L;
        }
        return slots;
    }

    /** AutoTotemC's look-alikes. */
    public final class Spares implements BaitWindows.Table {

        /** A click is carried out so long after it. */
        private static final double CLICK = 500D;

        private boolean ours;
        private double free;
        public int dealt;

        @Override
        public boolean deal(boolean evenInHand) {
            long slots = slots();
            if (now < free || !off || slots == 0L || !evenInHand && bar[slot]) {
                return false;
            }
            dealt++;
            give(slots, SpareTotemChecks.draw(slots, coin.nextDouble()));
            return true;
        }

        @Override
        public boolean putBack(boolean evenInHand) {
            if (now < free || !evenInHand && bar[slot]) {
                return false;
            }
            give(0L, SpareTotemChecks.NONE);
            return true;
        }

        private void give(long slots, int which) {
            ours = slots != 0L;
            sink.serverSpareTotems(nanos(), slots, which);
            int shown = ours ? which : ALL;
            down(() -> real = shown);
            transaction();
        }

        /** The client clicked in a window: nothing is written until the server has carried that out. */
        private void clicked() {
            free = now + CLICK;
            if (ours) {
                give(0L, SpareTotemChecks.NONE);
            }
        }
    }

    /** The server's own packet for a totem that came into the empty off hand. */
    private void filled() {
        write(0, !asked.getAsBoolean() && coin.nextDouble() < TotemBaitChecks.FAKES);
    }

    /** A window of its own; false if the off hand or the hotbar holds no totem. */
    public boolean deal() {
        if (!off || !more()) {
            return false;
        }
        dips++;
        write(ConnectionEvents.TOTEM_ASKED, true);
        return true;
    }

    private void write(int flags, boolean fake) {
        fakes += fake ? 1 : 0;
        sink.serverOffhandTotem(nanos(), flags | ConnectionEvents.TOTEM_SHOWN
                | (fake ? ConnectionEvents.TOTEM_LOOKALIKE : 0) | (more() ? ConnectionEvents.TOTEM_MORE : 0));
        down(() -> gets(fake ? 2 : 1));
        transaction();
    }

    public void putBack() {
        if (off) {
            sink.serverOffhandTotem(nanos(), ConnectionEvents.TOTEM_SHOWN);
            down(() -> gets(1));
            transaction();
        }
    }

    /** The client sees its totem pop, the server keeps it (the plugin's {@code FakePops}); false without a spare one. */
    public boolean fakePop() {
        if (!off || !more()) {
            return false;
        }
        pops++;
        sink.serverTotemPop(nanos());
        sink.serverOffhandTotem(nanos(), 0);
        down(() -> {
            popped = true;
            gets(0);
        });
        transaction();
        return true;
    }

    private void swap() {
        sink.clientOffhand(nanos(), ConnectionEvents.OFFHAND_SWAP, bar[slot] ? ConnectionEvents.ITEM_TOTEM : 0,
                ConnectionEvents.USE_NONE, 0, 0, 0, 0);
        swapped(slot);
    }

    private void swapped(int with) {
        boolean was = off;
        off = bar[with];
        bar[with] = was;
        if (off && !was) {
            filled();
        } else if (was && !off) {
            sink.serverOffhandTotem(nanos(), 0);
            down(() -> gets(0));
        }
    }

    private void restock() {
        boolean full = true;
        for (int i = 0; i < cfg.totems; i++) {
            full &= bar[8 - i];
            bar[8 - i] = true;
        }
        if (!full) {
            sink.clientWindowClick(nanos(), 0, 9, 8, 2);
            spares.clicked();
        }
        at(now + 2000D + r.nextInt(9000), this::restock);
    }

    // ---- the client ------------------------------------------------------------------------------------------------

    /** The off hand's new item is on the screen a moment later. */
    private void gets(int what) {
        boolean empty = what == 0 && sees != 0;
        sees = what;
        if (cfg.who == Who.FLICK && empty) {
            double key = now + reacts() + 60D + 120D * r.nextDouble();
            for (int n = r.nextDouble() < cfg.twice ? 2 : 1; n > 0; n--) {
                at(key += 70D + 60D * r.nextDouble(), () -> take(HOTBAR + (int) (cfg.seed % cfg.bag), true));
            }
        } else if (cfg.who == Who.HAND || cfg.who == Who.TWICE) {
            if (empty) {
                double key = now + reacts() + (real == -1 && r.nextDouble() < cfg.doubts ? 1000D : 0D);
                keys.add(key);
                if (cfg.who == Who.TWICE && r.nextDouble() < cfg.twice) {
                    keys.add(key + 100D + r.nextInt(600));
                }
            }
        } else if (cfg.who == Who.MASH && empty) {
            double key = now + reacts() - 200D * r.nextDouble();
            for (int n = 1 + r.nextInt(4); n > 0; n--) {
                keys.add(key += Math.max(60D, 130D + 30D * r.nextGaussian()));
            }
        } else if (cfg.who == Who.WARNED && !warned && what != 1) {
            warned = true;
            keys.add(now + reacts() + (r.nextDouble() < cfg.heeds ? 0D : 1000D));
        } else if (empty && cfg.help > 0D && r.nextDouble() < cfg.help) {
            keys.add(now + Math.max(250D, cfg.helpAfter * (1D + r.nextGaussian() / 3D)));
        }
    }

    private double reacts() {
        return Math.max(130D, cfg.reaction + cfg.spread * r.nextGaussian());
    }

    private void clientTick() {
        at(now + TICK, this::clientTick);
        tick++;
        while (!inbox.isEmpty()) {
            inbox.poll().run();
        }
        for (; !keys.isEmpty() && keys.peek() <= now; keys.poll()) {
            if (cfg.help > 0D && sees != 0) {
                continue; // the module was there first
            }
            press(cfg.who != Who.MASH || r.nextInt(3) == 0);
            if (cfg.who == Who.WARNED) {
                warned = false;
                if (sees != 1) {
                    warned = true;
                    keys.add(now + 1D + reacts()); // still warned
                }
            }
        }
        module();
        boolean input = tick % 40 == 0;
        up(() -> {
            if (input) {
                sink.clientInput(nanos(), tick % 80 == 0 ? InputKeys.FORWARD : 0);
            }
            sink.clientFlying(nanos(), true, 0.5D + tick % 7 * 0.01D, 64D, 0.5D, true, tick % 13, 0F, true);
            sink.clientTickEnd(nanos());
        });
        answer();
    }

    private void module() {
        boolean pop = popped;
        popped = false;
        if (cfg.who != Who.MODULE && cfg.who != Who.MODULE_EMPTY && cfg.who != Who.MODULE_POP) {
            return;
        }
        if (cfg.low < 1D && tick % 100 == 0 && r.nextDouble() < cfg.low) {
            lowUntil = tick + 100;
        }
        boolean misses = cfg.who == Who.MODULE ? sees != 1 : cfg.who == Who.MODULE_EMPTY ? sees == 0
                : pop || moduleAt != Long.MAX_VALUE;
        if (!misses || cfg.low < 1D && tick >= lowUntil) {
            moduleAt = Long.MAX_VALUE;
        } else if (moduleAt == Long.MAX_VALUE) {
            moduleAt = tick + cfg.delayMin + r.nextInt(cfg.delayMax - cfg.delayMin + 1);
        }
        if (tick >= moduleAt) {
            moduleAt = Long.MAX_VALUE;
            if (r.nextDouble() >= cfg.misses) {
                find();
            }
        }
    }

    /** A module takes a real one where it looks. */
    private void find() {
        if (real >= HOTBAR || real == ALL && !spare()) {
            if (cfg.digs && cfg.bag > 0) {
                take(real == ALL ? HOTBAR : real, false);
            }
        } else if (real != -1) {
            press(true, real);
        }
    }

    /** The swap key on that slot of its own inventory. */
    private void take(int from, boolean closes) {
        up(() -> {
            sink.clientWindowClick(nanos(), 0, from, 40, 2);
            spares.clicked();
            boolean was = off;
            off = true;
            if (!was) {
                filled();
            }
            if (closes) {
                sink.clientCloseWindow(nanos(), 0);
            }
        });
    }

    private void press(boolean choose) {
        press(choose, ALL);
    }

    /** Slot key and swap key, or the swap key alone; the client knows its slots. {@code only}: of a module, which. */
    private void press(boolean choose, int only) {
        int totem = -1;
        for (int i = 0; i < HOTBAR; i++) {
            totem = bar[i] && (only == ALL || only == i) ? i : totem;
        }
        int to = totem;
        if (choose && to < 0) {
            return;
        }
        up(() -> {
            if (cfg.clicks) {
                sink.clientWindowClick(nanos(), 0, 36 + to, 40, 2);
                spares.clicked();
                swapped(to);
                return;
            }
            if (choose && to != slot) {
                slot = to;
                sink.traceUsedItem(nanos(), bar[to] ? ConnectionEvents.ITEM_TOTEM : 0, 0);
                sink.clientHeldItemChange(nanos(), to);
            }
            swap();
        });
        if (choose && !cfg.clicks && cfg.who != Who.MASH) {
            at(now + 120D, () -> up(this::back));
        }
    }

    /** What it fought with. */
    private void back() {
        if (slot != 0) {
            slot = 0;
            sink.traceUsedItem(nanos(), 0, 0);
            sink.clientHeldItemChange(nanos(), 0);
        }
    }
}
