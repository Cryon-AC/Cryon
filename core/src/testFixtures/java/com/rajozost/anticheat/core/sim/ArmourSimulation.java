package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.util.ArrayDeque;
import java.util.Random;

/**
 * A 1.8.9 player on a 1.8 server who changes armour in the own inventory now and then, one piece after another, by hand, with
 * a clicker, or with an AutoArmor. The mouse moves in pixels of the window, by Fitts' law; the client reads its clicks at
 * the start of a tick, after the server's packets, and a frame that hangs reads and runs them all at once.
 */
public final class ArmourSimulation {

    /** How one piece is changed. */
    public enum Way {
        /** Takes the new piece up, clicks the armour slot, puts the old one down. */
        CLICKS,
        /** Shift-clicks the worn piece off and the new one on. */
        SHIFT,
        /** Throws the worn piece away and shift-clicks the new one on. */
        DROP,
        /** Shift-clicks the new one on; nothing is worn. */
        PUT_ON
    }

    public static final class Config {
        public long seed = 1;
        public Way way = Way.CLICKS;
        public int visits = 120;
        /** Pieces changed a visit, at most; one at least. */
        public int pieces = 4;
        /** An AutoArmor: the clicks of a piece at once. */
        public boolean module = false;
        /** ms from a piece to the next, and between the clicks of one (modules only). */
        public int pieceMinMs = 100;
        public int pieceMaxMs = 200;
        public int clickMs = 0;
        /** Opens no screen: no packet before or after it. */
        public boolean silent = false;
        /** Clicks this many times a second all the time the mouse moves, as a clicker held down; 0: only where it stops. */
        public double cps = 0;
        /** Throughput of the hand, the click included, and the time a way takes beside its bits. */
        public double bitsPerSecond = 8;
        public double spread = 0.2;
        public double baseMs = 30;
        public double fps = 144;
        /** Frames a second that take 60-400 ms longer. */
        public double hangs = 0.05;
        public double oneWay = 20;
        public double jitter = 3;
        /** 1.9-1.21.1: no packet for a tick in which the player stood still, but one a second. */
        public boolean idlePackets = true;
    }

    private static final double MS = 1_000_000D;
    private static final double TICK = 50D;
    private static final int SHIFT = 1;
    private static final int DROP = 4;
    private static final int CHESTPLATE = 311;

    private final Config cfg;
    private final ConnectionEvents out;
    private final Random r;
    private final SimEvents events = new SimEvents();
    private final ArrayDeque<Runnable> mouse = new ArrayDeque<>();
    private final ArrayDeque<Runnable> inbox = new ArrayDeque<>();
    private double now;
    private double tickDue = TICK;
    private double upFree;
    private double downFree;
    private short transaction = -1;
    private short action = 1;
    private int idle;
    /** Where the mouse is, in the window's pixels. */
    private double x;
    private double y;
    private double press;
    private double end;

    /** Pieces changed. */
    public int changed;

    public ArmourSimulation(Config cfg, ConnectionEvents out) {
        this.cfg = cfg;
        this.out = out;
        this.r = new Random(cfg.seed * 7919L + 3L);
    }

    public void run() {
        out.serverJoinGame(nanos(), 1);
        double at = 1_000D;
        for (int i = 0; i < cfg.visits; i++) {
            at = visit(at) + 1_500D + r.nextInt(3_000);
        }
        end = at;
        events.at(1D, this::serverTick);
        events.at(2D, this::frame);
        while (events.before(end)) {
            now = Math.max(now, events.time());
            events.next().run();
        }
    }

    private long nanos() {
        return (long) ((now + 1_000D) * MS);
    }

    private double late() {
        return cfg.oneWay - cfg.jitter * Math.log(1D - r.nextDouble());
    }

    private void up(Runnable what) {
        upFree = Math.max(upFree + 0.001D, now + late());
        events.at(upFree, what);
    }

    private void serverTick() {
        events.at(now + TICK, this::serverTick);
        short id = transaction;
        transaction = (short) (id == -30_000 ? -1 : id - 1);
        out.serverTransaction(nanos(), 0, id, false);
        downFree = Math.max(downFree + 0.001D, now + late());
        events.at(downFree, () -> inbox.add(() -> up(() -> out.clientTransaction(nanos(), 0, id, true))));
    }

    /** The server's packets, then the ticks that are due; the first of them reads the whole mouse. */
    private void frame() {
        while (!inbox.isEmpty()) {
            inbox.poll().run();
        }
        for (; tickDue <= now; tickDue += TICK) {
            while (!mouse.isEmpty()) {
                mouse.poll().run();
            }
            if (cfg.idlePackets || ++idle % 20 == 0) {
                up(() -> out.clientFlying(nanos(), !cfg.idlePackets, 0.5D, 64D, 0.5D, false, 0F, 0F, true));
            }
        }
        double length = 1_000D / cfg.fps;
        events.at(now + length + (r.nextDouble() < cfg.hangs * length / 1_000D ? 60 + r.nextInt(340) : 0), this::frame);
    }

    // ---- one visit ---------------------------------------------------------------------------------------------------

    private double visit(double at) {
        if (!cfg.silent) {
            hand(at, () -> out.clientStatus(nanos(), ConnectionEvents.STATUS_OPEN_INVENTORY));
        }
        x = 88D;
        y = 83D;
        at += 250D + r.nextInt(300);
        int count = 1 + r.nextInt(cfg.pieces);
        for (int piece = 0; piece < count; piece++) {
            at = change(at, 5 + (piece + 1) % 4, 9 + r.nextInt(36));
            at += cfg.module ? cfg.pieceMinMs + r.nextInt(cfg.pieceMaxMs - cfg.pieceMinMs + 1) : 0;
        }
        at += 150D + r.nextInt(200);
        if (!cfg.silent) {
            hand(at, () -> out.clientCloseWindow(nanos(), 0));
        }
        return at;
    }

    private double change(double at, int armour, int from) {
        events.at(at, () -> changed++);
        switch (cfg.way) {
            case CLICKS:
                at = click(at, from, 0, CHESTPLATE);
                at = click(at, armour, 0, CHESTPLATE);
                return click(at, from, 0, -1);
            case SHIFT:
                return click(click(at, armour, SHIFT, CHESTPLATE), from, SHIFT, CHESTPLATE);
            case DROP:
                return click(click(at, armour, DROP, -1), from, SHIFT, CHESTPLATE);
            default:
                return click(at, from, SHIFT, CHESTPLATE);
        }
    }

    /** The mouse goes to the slot and clicks there. */
    private double click(double at, int slot, int mode, int item) {
        if (cfg.module) {
            hand(at, () -> send(slot, mode, item));
            return at + cfg.clickMs;
        }
        double toX = pixelX(slot);
        double toY = pixelY(slot);
        double bits = Math.log(Math.hypot(toX - x, toY - y) / 18D + 1D) / Math.log(2D);
        double took = Math.max(15D, (cfg.baseMs + 1_000D * bits / cfg.bitsPerSecond)
                * Math.max(0.4D, 1D + cfg.spread * r.nextGaussian()));
        if (cfg.cps > 0D) {
            sweep(at, took, toX, toY, mode);
        }
        x = toX;
        y = toY;
        hand(at + took, () -> send(slot, mode, item));
        return at + took;
    }

    /** What a held clicker hits on the way. */
    private void sweep(double at, double took, double toX, double toY, int mode) {
        for (press = Math.max(press, at); press < at + took - 5D; press += 1_000D / cfg.cps * (0.85D + 0.3D * r.nextDouble())) {
            double share = (1D - Math.cos(Math.PI * (press - at) / took)) / 2D;
            int slot = under(x + (toX - x) * share, y + (toY - y) * share);
            if (slot >= 0) {
                hand(press, () -> send(slot, mode, r.nextInt(3) == 0 ? CHESTPLATE : -1));
            }
        }
    }

    private void hand(double at, Runnable what) {
        events.at(at, () -> mouse.add(() -> up(what)));
    }

    private void send(int slot, int mode, int item) {
        out.clientClickAction(nanos(), action++);
        out.clientClickedItem(nanos(), item);
        out.clientWindowClick(nanos(), 0, slot, 0, mode);
    }

    // ---- the window ----------------------------------------------------------------------------------------------------

    private static double pixelX(int slot) {
        return slot < 9 ? 16D : 16D + 18D * (slot % 9);
    }

    private static double pixelY(int slot) {
        return slot < 9 ? 16D + 18D * (slot - 5) : slot < 36 ? 92D + 18D * (slot / 9 - 1) : 150D;
    }

    private static int under(double px, double py) {
        for (int slot = 5; slot < 45; slot++) {
            if (Math.abs(px - pixelX(slot)) <= 9D && Math.abs(py - pixelY(slot)) <= 9D) {
                return slot;
            }
        }
        return -1;
    }
}
