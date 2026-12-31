package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.util.Random;

/**
 * A 1.8.9 player who empties chests with shift-clicks, or fills the hotbar with potions from the own inventory
 * ({@link Config#refill}), by hand or with a module. The mouse moves in continuous time and
 * by Fitts' law ({@link Config#bitsPerSecond}, the click included); the client reads its clicks at the next tick, a frame
 * that hangs reads them all at once and makes up for its ticks after it.
 */
public final class LootSimulation {

    /** The way through the chest. */
    public enum Order {
        /** The slot closest to the mouse next. */
        NEAREST,
        /** Row by row, every other one backwards. */
        SNAKE,
        /** Row by row, each from the left. */
        ROWS,
        /** What the player wants most first. */
        ANY
    }

    public enum Style {
        /** Goes to a slot, stops, clicks. */
        AIMED,
        /** Clicks {@link Config#cps} times a second while the mouse sweeps over the rows. */
        SPAM,
        /** A mod that takes each slot the mouse passes with the button held, one a frame (Mouse Tweaks). */
        DRAG,
        /** Waits {@link Config#minDelayMs} to {@link Config#maxDelayMs} between two slots, however far. */
        STEALER
    }

    /** Settings of one run. */
    public static final class Config {
        public long seed = 1;
        public Style style = Style.AIMED;
        public Order order = Order.NEAREST;
        public int chests = 100;
        public int chestSlots = 27;
        /** The potions of the own inventory instead of a chest: 3 to 8 at a time, until none are left. */
        public boolean refill = false;
        /**
         * With {@link #refill}: throws out all but the potions, a stack a click. The drop key does nothing over an empty
         * slot, so a sweep wastes no click.
         */
        public boolean throwsOut = false;
        /** Share of the inventory's slots that hold a potion; of the others, half hold something else. */
        public double potions = 1.0;
        /**
         * The first press of a refill comes this many ms after the inventory key, half as many at least (two fingers one
         * after the other), when a potion is under the cursor; else after the way there. 0: the player looks first.
         */
        public double rollMs = 0;
        /** ms from the inventory key to the first click of a refill, and from the last one to the close. */
        public int firstMinMs = 250;
        public int firstMaxMs = 550;
        public int closeMinMs = 100;
        public int closeMaxMs = 100;
        /** The same for a chest, from the moment it shows. */
        public int chestFirstMinMs = 300;
        public int chestFirstMaxMs = 600;
        public int chestCloseMinMs = 200;
        public int chestCloseMaxMs = 200;
        /** A module waits this many ms more for each slot of the way. */
        public double msASlot = 0;
        /** Share of slots before which a module clicks an empty one on purpose. */
        public double misses = 0;
        /** Number keys instead of shift-clicks. */
        public boolean numberKeys = false;
        public int minItems = 5;
        public int maxItems = 14;
        /** Throughput of the hand, and how much each way differs from it (one standard deviation, as a share). */
        public double bitsPerSecond = 8;
        public double spread = 0.2;
        /** Time a way takes beside its bits, and the longest look for the next item now and then. */
        public double baseMs = 30;
        public double lookMs = 0;
        /** Keeps a beat of this many ms where the hand can, or 0. */
        public double beatMs = 0;
        public double cps = 10;
        /** Slots a second of a sweep. */
        public double sweepSpeed = 25;
        public int minDelayMs = 150;
        public int maxDelayMs = 200;
        public double fps = 144;
        /** Share of ways with a frame that hangs 100-400 ms. */
        public double hangs = 0;
        public int pingMs = 40;
        public double jitterMs = 3;
        /** The clicks carry the stack in the slot, as those of a client before 1.17. */
        public boolean stacks = true;
        /** The client sends a packet for a tick it stood still in; 1.9-1.21.1 send one a second. */
        public boolean idlePackets = true;
    }

    private static final long MS = 1_000_000L;
    private static final int POTION = 373;
    private static final int[] ITEMS = {1, 4, 265, 264, 322, 262, 364, 373, 276, 310};

    private final Config cfg;
    private final ConnectionEvents out;
    private final Random r;
    private final int[] stacks;
    /** When the client's next tick is due, in ms, and the frame that hangs. */
    private double tickEnd = 50;
    private double hangsFrom;
    private double hangsUntil;
    private double arrived;
    private int window;
    private short transaction = -1;
    private short action;
    private double x;
    private double y;
    /** Until the next click of a sweep, in ms. */
    private double press;
    private boolean walking;
    private double walked;
    private int idle;
    /** Free slots in the hotbar that a refill fills. */
    private int room = Integer.MAX_VALUE;

    public LootSimulation(Config cfg, ConnectionEvents out) {
        this.cfg = cfg;
        this.out = out;
        this.r = new Random(cfg.seed);
        this.stacks = new int[cfg.chestSlots];
    }

    public void run() {
        out.serverJoinGame(0L, 1);
        double now = 100;
        for (int i = 0; i < cfg.chests; i++) {
            now = chest(now) + 1_500;
            walking = true;
            ticksUntil(now);
            walking = false;
        }
    }

    private double chest(double start) {
        ticksUntil(start);
        if (cfg.refill) {
            return refill(start);
        }
        out.clientBlockPlace(at(start), 2);
        window = window % 100 + 1;
        long opened = at(start + 1);
        out.serverTransaction(opened, 0, transaction, false);
        transaction--;
        out.serverChestSlots(opened, cfg.chestSlots);
        out.serverOpenWindow(opened, window);
        out.serverTransaction(opened, 0, transaction, false);
        double shown = start + cfg.pingMs + 5;
        ticksUntil(shown);
        out.clientTransaction(at(shown), 0, (short) (transaction + 1), true);
        out.clientTransaction(at(shown), 0, transaction--, true);
        action = 1;
        fill();
        x = 4;
        y = cfg.chestSlots / 18;
        double now = shown + between(cfg.chestFirstMinMs, cfg.chestFirstMaxMs);
        now = cfg.style == Style.SPAM || cfg.style == Style.DRAG ? sweep(now) : pick(now);
        now += between(cfg.chestCloseMinMs, cfg.chestCloseMaxMs);
        ticksUntil(now);
        out.clientCloseWindow(at(now), window);
        return now;
    }

    private double refill(double start) {
        out.clientStatus(at(runs(tickEnd)), ConnectionEvents.STATUS_OPEN_INVENTORY);
        room = cfg.throwsOut ? 100 : 3 + r.nextInt(6);
        while (next() < 0) {
            for (int i = 0; i < stacks.length; i++) {
                stacks[i] = r.nextDouble() < cfg.potions ? POTION : r.nextBoolean() ? ITEMS[r.nextInt(7)] : -1;
            }
        }
        x = 4;
        y = -1;
        double now = start + between(cfg.firstMinMs, cfg.firstMaxMs);
        if (cfg.rollMs > 0) {
            // The cursor starts on the first row's middle slot.
            y = 0;
            int first = next();
            double way = first < 0 ? 0 : Math.hypot(first % 9 - x, first / 9 - y);
            now = runs(tickEnd) + cfg.rollMs * (0.5 + 0.5 * r.nextDouble()) + (way > 0 ? way(way) : 0);
        }
        now = cfg.style == Style.SPAM || cfg.style == Style.DRAG ? sweep(now) : pick(now);
        now += between(cfg.closeMinMs, cfg.closeMaxMs);
        ticksUntil(now);
        out.clientCloseWindow(at(now), 0);
        return now;
    }

    private int between(int min, int max) {
        return min + (max > min ? r.nextInt(max - min) : 0);
    }

    private void fill() {
        java.util.Arrays.fill(stacks, -1);
        int n = Math.min(cfg.chestSlots, cfg.minItems + r.nextInt(cfg.maxItems - cfg.minItems + 1));
        while (n > 0) {
            int slot = r.nextInt(cfg.chestSlots);
            if (stacks[slot] < 0) {
                stacks[slot] = ITEMS[r.nextInt(ITEMS.length)];
                n--;
            }
        }
    }

    /** One slot after another. */
    private double pick(double now) {
        int slot = next();
        while (slot >= 0) {
            if (r.nextDouble() < cfg.hangs) {
                hangsFrom = now + r.nextInt(200);
                hangsUntil = hangsFrom + 100 + r.nextInt(300);
            }
            if (cfg.misses > 0 && r.nextDouble() < cfg.misses) {
                int empty = r.nextInt(stacks.length);
                if (stacks[empty] < 0) {
                    click(now, empty);
                    now += between(cfg.minDelayMs, cfg.maxDelayMs + 1);
                }
            }
            click(now, slot);
            x = slot % 9;
            y = slot / 9;
            slot = next();
            if (slot >= 0) {
                now += cfg.style == Style.STEALER ? cfg.minDelayMs + r.nextInt(cfg.maxDelayMs - cfg.minDelayMs + 1)
                        + cfg.msASlot * Math.hypot(slot % 9 - x, slot / 9 - y)
                        : way(Math.hypot(slot % 9 - x, slot / 9 - y));
            }
        }
        return now;
    }

    private double way(double distance) {
        double bits = Math.log(distance + 1) / Math.log(2);
        double ms = cfg.baseMs + 1000 * bits / cfg.bitsPerSecond;
        ms *= Math.max(0.4, 1 + cfg.spread * r.nextGaussian());
        if (cfg.beatMs > 0) {
            ms = Math.max(ms, cfg.beatMs * (1 + 0.05 * r.nextGaussian()));
        }
        return ms + (cfg.lookMs > 0 && r.nextInt(3) == 0 ? r.nextDouble() * cfg.lookMs : 0);
    }

    private int next() {
        int best = -1;
        double least = Double.MAX_VALUE;
        for (int s = 0; s < stacks.length; s++) {
            if (stacks[s] < 0 || room == 0 || cfg.refill && cfg.throwsOut == (stacks[s] == POTION)) {
                continue;
            }
            double cost;
            switch (cfg.order) {
                case NEAREST: cost = Math.hypot(s % 9 - x, s / 9 - y) + 0.01 * r.nextDouble(); break;
                case SNAKE: cost = s / 9 % 2 == 0 ? s : s / 9 * 9 + 8 - s % 9; break;
                case ROWS: cost = s; break;
                default: cost = r.nextDouble(); break;
            }
            if (cost < least) {
                least = cost;
                best = s;
            }
        }
        return best;
    }

    /** Over the rows and back until the chest is empty, 5 times at most. */
    private double sweep(double now) {
        double pressed = now;
        int last = -1;
        double step = cfg.style == Style.DRAG ? 1000 / cfg.fps : 1;
        for (int pass = 0; pass < 5 && next() >= 0; pass++) {
            if (pass > 0 && cfg.order == Order.SNAKE) {
                // From the last row's end back to the first slot, without a click.
                now += 1000 * Math.hypot(8, cfg.chestSlots / 9 - 1) / (2 * cfg.sweepSpeed);
            }
            for (int row = 0; row < cfg.chestSlots / 9; row++) {
                boolean back = cfg.order == Order.SNAKE && row % 2 == 1;
                double speed = cfg.sweepSpeed * (1 + 0.2 * r.nextGaussian());
                // The hand slows down where it turns, and a flight back to the left passes the slots too.
                double ms = 9000 / Math.max(5, speed);
                for (double t = 0; t < ms; t += step) {
                    int column = Math.min(8, (int) ((1 - Math.cos(Math.PI * t / ms)) / 2 * 9));
                    last = passes(now + t, row * 9 + (back ? 8 - column : column), last, pressed);
                    pressed = last < -1 ? now + t : pressed;
                    last = last < -1 ? -last - 2 : last;
                }
                now += ms;
                if (room == 0) {
                    return now;
                }
                if (cfg.order != Order.SNAKE) {
                    double flight = ms / 2;
                    for (double t = 0; t < flight; t += step) {
                        int column = Math.min(8, (int) ((1 - Math.cos(Math.PI * t / flight)) / 2 * 9));
                        last = passes(now + t, row * 9 + 8 - column, last, pressed);
                        pressed = last < -1 ? now + t : pressed;
                        last = last < -1 ? -last - 2 : last;
                    }
                    now += flight;
                }
            }
        }
        return now;
    }

    /** The mouse is on {@code slot}; -2 - slot when that clicked it, else {@code last}. */
    private int passes(double now, int slot, int last, double pressed) {
        boolean clicks = cfg.style == Style.DRAG ? slot != last && stacks[slot] >= 0
                : now - pressed >= press;
        if (!clicks) {
            return last;
        }
        click(now, slot);
        press = 1000 / cfg.cps * Math.max(0.4, 1 + 0.15 * r.nextGaussian());
        return -2 - slot;
    }

    private void click(double now, int slot) {
        if (cfg.throwsOut && (stacks[slot] < 0 || stacks[slot] == POTION)) {
            return;
        }
        ticksUntil(now);
        long nanos = at(runs(tickEnd));
        out.clientClickAction(nanos, action++);
        boolean moves = room > 0 && stacks[slot] >= 0;
        if (cfg.stacks) {
            out.clientClickedItem(nanos, moves && !cfg.throwsOut ? stacks[slot] : -1);
        }
        out.clientWindowClick(nanos, cfg.refill ? 0 : window, cfg.refill ? 9 + slot : slot,
                cfg.throwsOut ? 1 : cfg.numberKeys ? room % 9 : 0, cfg.throwsOut ? 4 : cfg.numberKeys ? 2 : 1);
        if (moves) {
            stacks[slot] = -1;
            room--;
        }
    }

    /** Runs every tick that comes before {@code now}. */
    private void ticksUntil(double now) {
        while (runs(tickEnd) < now) {
            idle = walking ? 0 : idle + 1;
            if (walking || cfg.idlePackets || idle % 20 == 0) {
                walked += walking ? 0.1 : 0;
                out.clientFlying(at(runs(tickEnd)), true, 0.5 + walked, 64, 0.5, true, 0F, 30F, true);
            }
            tickEnd += 50;
        }
    }

    /** When the tick due at {@code due} runs: after the frame that hangs. */
    private double runs(double due) {
        return due >= hangsFrom && due < hangsUntil ? hangsUntil : due;
    }

    /** When a packet the client sends at {@code ms} arrives; packets stay in order. */
    private long at(double ms) {
        arrived = Math.max(arrived + 0.001, ms + cfg.pingMs / 2.0 + Math.abs(cfg.jitterMs * r.nextGaussian()));
        return (long) (arrived * MS);
    }
}
