package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A 1.11+ player on a modern server whose totems of undying pop, and who fills the off hand again: by hand with the swap
 * key, in the world or on a slot of the open inventory, or with an AutoTotem module. The client runs in frames ({@code
 * Minecraft.runTick}): packets, then the ticks that are due with the swap key's clicks, then the picture; a key on an
 * open screen is sent at once, between two frames. A totem only pops from a filled off hand.
 */
public final class TotemSimulation {

    /** How a hand fills the off hand. */
    public enum Hand {
        /** Slot key and swap key once it sees the pop. */
        REACT,
        /** The inventory stays open with the mouse on a totem: the swap key once it sees the pop. */
        SCREEN,
        /** Holds the swap key for seconds at a time: it repeats. */
        HOLD,
        /** Presses the swap key all the time. */
        SPAM,
        /** Presses it a few times in a row whenever it is in danger: from a hit it sees coming to the pop's picture. */
        PANIC,
        /** Sees the hit coming and presses the swap key at about its time, before or after the pop. */
        EXPECT
    }

    public static final class Config {
        public long seed;
        public int protocol = Protocols.V1_21_11;
        public int ticks = 12_000;
        public double fps = 144D;
        public double frameSpread = 0.1D;
        /** Frames per second that take 40-160 ms longer; of the frames that show a pop a tenth as many. */
        public double hitches = 0.05D;
        public double oneWay = 25D;
        public double jitter = 1.5D;
        /** Server ticks from one pop to the next, at least the 10 the player cannot be hurt in. */
        public int popMin = 12;
        public int popMax = 60;
        public Hand hand = Hand.REACT;
        /** From the picture of the pop to the key, ms; never under 130. */
        public double reaction = 220D;
        public double spread = 40D;
        /** {@link Hand#EXPECT}: how long after the pop's picture the hand aims at, ms, and its spread. */
        public double aim = 0D;
        public double aimSpread = 70D;
        /** {@link Hand#EXPECT}: share of the pops it sees coming; it reacts to the others. */
        public double expected = 1D;
        /**
         * Share of the pops from the player's own anchor, set off with the totem in hand: its swap key comes
         * {@link #ownGap} ms after that click, off by {@link #ownSpread} (one sigma), whenever the pop does.
         */
        public double own;
        public double ownGap = 80D;
        public double ownSpread = 20D;
        /** A module fills it: ticks after the one that saw the pop, drawn anew for each; {@code -1}: a hand. */
        public int delayMin = -1;
        public int delayMax = -1;
        /** The module clicks the totem and the off-hand slot in window 0 instead of the swap key. */
        public boolean clicks;
        /** ... and closes the window right after. */
        public boolean closes;
        /** The player walks: movement keys down (1.21.2+ sends them) and a position every tick, but behind a screen. */
        public boolean walks;
        /** Hand and module take a totem from the hotbar into the main hand with a slot change instead. */
        public boolean hotbar;
        /** Slot changes per second that happen to end on a totem, whatever the off hand does. */
        public double scroll;
        /** The module presses the swap key twice every so many ticks when nothing popped; 0: it does not. */
        public int decoy;
        /** Share of ticks the mouse turns the player in (never with {@link Hand#SCREEN}). */
        public double mouse = 0.95D;
    }

    private static final double TICK = 50D;
    private static final double MS = 1_000_000D;

    private final Config cfg;
    private final Random r;
    private final ConnectionEvents sink;
    private final PriorityQueue<Event> events = new PriorityQueue<>();
    private long order;
    private double now;
    private double upFree;
    private double downFree;
    private double written = -1D;
    private short transaction = -1;
    private int untilPop = 40;
    /** The server's off hand holds a totem. */
    private boolean filled = true;

    private final ArrayDeque<Runnable> inbox = new ArrayDeque<>();
    private double tickDue;
    private long tick;
    private float yaw = -90F;
    private float sentYaw = yaw;
    private int sinceMoved;
    private double x = 0.5D;
    private int sentKeys;
    private int held;
    private boolean changed;
    /** Swap-key clicks since the last tick, and the times of those to come. */
    private int presses;
    private final PriorityQueue<Double> keys = new PriorityQueue<>();
    private double heldUntil;
    private double nextRepeat;
    private boolean popShown;
    private boolean ownClick;
    private boolean ownArrived;
    private long moduleAt = Long.MAX_VALUE;

    /** Totems popped. */
    public int pops;

    public TotemSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.sink = sink;
        this.r = new Random(cfg.seed * 7919L + 11L);
    }

    private boolean keyed() {
        return Protocols.playerInputPacketId(cfg.protocol) >= 0;
    }

    private long nanos() {
        return (long) ((now + 1000D) * MS);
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

    /** Packets written together travel together. */
    private void down(Runnable what) {
        downFree = now == written ? downFree + 0.001D : Math.max(downFree + 0.001D, now + late());
        written = now;
        at(downFree, () -> inbox.add(what));
    }

    public void run() {
        sink.serverVersion(nanos(), Protocols.V1_21_11);
        sink.clientVersion(nanos(), cfg.protocol);
        if (keyed()) {
            sink.clientTickEnd(nanos());
            sink.clientInput(nanos(), InputKeys.STATE);
        }
        sink.serverJoinGame(nanos(), 1);
        sink.serverTeleport(nanos(), 1, 0.5D, 64D, 0.5D, 0D, 0D, 0D, yaw, 0F, 0);
        sink.clientTeleportConfirm(nanos() + 1, 1);
        sink.clientFlying(nanos() + 1, true, 0.5D, 64D, 0.5D, true, yaw, 0F, false);
        now = 1D;
        tickDue = 2D + r.nextDouble() * TICK;
        heldUntil = -1D;
        nextRepeat = 2000D;
        at(2D + r.nextDouble() * TICK, this::serverTick);
        at(tickDue, this::frame);
        double end = cfg.ticks * TICK;
        while (!events.isEmpty() && events.peek().time < end) {
            Event e = events.poll();
            now = Math.max(now, e.time);
            e.what.run();
        }
    }

    // ---- the server ------------------------------------------------------------------------------------------------

    private void transaction() {
        short id = transaction;
        transaction = (short) (id == -30_000 ? -1 : id - 1);
        sink.serverTransaction(nanos(), 0, id, false);
        down(() -> up(() -> sink.clientTransaction(nanos(), 0, id, true)));
    }

    private void serverTick() {
        at(now + TICK, this::serverTick);
        transaction();
        if (ownArrived) {
            ownArrived = false;
            pop();
        }
        if (--untilPop > 0) {
            return;
        }
        // The hit that will pop it: the client may see it coming a third of a second before.
        untilPop = cfg.popMin + r.nextInt(cfg.popMax - cfg.popMin + 1);
        double pop = now + 320D;
        if (r.nextDouble() < cfg.own) {
            at(pop, () -> ownClick = true);
            if (cfg.delayMin < 0) {
                keys.add(pop + Math.max(5D, cfg.ownGap + cfg.ownSpread * r.nextGaussian()));
            }
            return;
        }
        if (cfg.hand == Hand.EXPECT && cfg.delayMin < 0 && r.nextDouble() < cfg.expected) {
            keys.add(pop + cfg.oneWay + cfg.aim + cfg.aimSpread * r.nextGaussian());
        }
        if (cfg.hand == Hand.PANIC && cfg.delayMin < 0) {
            double press = pop - 250D + 250D * r.nextDouble();
            for (int n = 2 + r.nextInt(4); n > 0; n--) {
                keys.add(press += Math.max(70D, 130D + 25D * r.nextGaussian()));
            }
        }
        at(pop, this::pop);
    }

    private void pop() {
        if (!filled) {
            return;
        }
        filled = false;
        pops++;
        sink.serverTotemPop(nanos());
        down(() -> popShown = true);
        transaction(); // OutboundBridge.schedulePostTransaction
    }

    // ---- the client ------------------------------------------------------------------------------------------------

    private void frame() {
        pressKeys();
        while (!inbox.isEmpty()) {
            inbox.poll().run();
        }
        double length = 1000D / cfg.fps * Math.max(0.2D, 1D + cfg.frameSpread * r.nextGaussian());
        if (r.nextDouble() < cfg.hitches * length / 1000D || popShown && r.nextDouble() < cfg.hitches / 10D) {
            length += 40D + r.nextInt(120);
        }
        if (popShown) {
            moduleAt = cfg.delayMin < 0 ? Long.MAX_VALUE
                    : tick + 1 + cfg.delayMin + r.nextInt(cfg.delayMax - cfg.delayMin + 1);
        }
        for (int ticks = 0; tickDue <= now && ticks < 10; ticks++) {
            tickDue += TICK;
            tick();
        }
        tickDue = Math.max(tickDue, now - TICK);
        if (popShown) {
            popShown = false;
            if (cfg.delayMin < 0) {
                seen(now + length);
            }
        }
        at(now + length, this::frame);
    }

    /** The pop is in the picture at {@code picture}. */
    private void seen(double picture) {
        double key = picture + Math.max(130D, cfg.reaction + cfg.spread * r.nextGaussian());
        switch (cfg.hand) {
            case REACT:
                keys.add(key + (r.nextBoolean() ? 0D : Math.max(5D, 60D + 20D * r.nextGaussian())));
                break;
            case SCREEN:
            case PANIC:
                keys.add(key);
                break;
            case EXPECT:
                // It did not see this one coming, or its key came before the pop did.
                keys.add(key);
                break;
            default:
                break;
        }
    }

    private void pressKeys() {
        int pressed = 0;
        for (; !keys.isEmpty() && keys.peek() <= now; keys.poll()) {
            pressed++;
        }
        if (cfg.delayMin < 0 && cfg.hand == Hand.SPAM) {
            for (; nextRepeat <= now; nextRepeat += Math.max(60D, 250D + 100D * r.nextGaussian())) {
                pressed++;
            }
        } else if (cfg.delayMin < 0 && cfg.hand == Hand.HOLD) {
            if (now > heldUntil && nextRepeat <= now) {
                heldUntil = now + 300D + r.nextInt(4000);
                nextRepeat = now + 500D;
                pressed++;
            }
            for (; nextRepeat <= Math.min(now, heldUntil); nextRepeat += 33D) {
                pressed++;
            }
            if (nextRepeat > heldUntil && now > heldUntil) {
                nextRepeat = Math.max(nextRepeat, heldUntil + 200D + r.nextInt(3000));
            }
        }
        for (; pressed > 0; pressed--) {
            if (cfg.hand == Hand.SCREEN) {
                up(() -> {
                    sink.clientWindowClick(nanos(), 0, 20, 40, 2);
                    filled = true;
                });
            } else {
                presses++;
            }
        }
    }

    private void tick() {
        tick++;
        if (changed) {
            sendSlot();
        }
        if (ownClick) {
            ownClick = false;
            up(() -> {
                sink.traceUsedItem(nanos(), ConnectionEvents.ITEM_TOTEM, 0);
                sink.clientBlockPlace(nanos(), 1);
                sink.placeTarget(nanos(), 3, 64, 0, 8, 16, 8);
                ownArrived = true;
            });
        }
        for (; presses > 0; presses--) {
            swap();
        }
        if (cfg.decoy > 0 && moduleAt == Long.MAX_VALUE && tick % cfg.decoy == 0) {
            swap();
            swap();
        }
        if (tick >= moduleAt) {
            moduleAt = Long.MAX_VALUE;
            if (cfg.clicks) {
                up(() -> {
                    sink.clientWindowClick(nanos(), 0, 20, 0, 0);
                    sink.clientWindowClick(nanos(), 0, 45, 0, 0);
                    if (cfg.closes) {
                        sink.clientCloseWindow(nanos(), 0);
                    }
                    filled = true;
                });
            } else if (cfg.hotbar) {
                sendSlot(); // a module syncs the slot itself
            } else {
                swap();
            }
        }
        if (r.nextDouble() < cfg.scroll / 20D) {
            hold();
        }
        boolean screen = cfg.delayMin < 0 && cfg.hand == Hand.SCREEN;
        if (!screen && r.nextDouble() < cfg.mouse) {
            yaw += (float) ((1 + r.nextInt(5)) * 0.0324D * (r.nextBoolean() ? 1D : -1D));
        }
        boolean walks = cfg.walks && !screen;
        int keys = !walks ? 0 : InputKeys.FORWARD | (tick / 13 % 3 == 0 ? InputKeys.LEFT : 0);
        x += walks ? tick / 200 % 2 == 0 ? 0.2D : -0.2D : 0D;
        boolean hasPos = ++sinceMoved >= 20 || walks;
        boolean hasLook = yaw != sentYaw;
        if (hasPos || hasLook || keyed()) {
            float py = yaw;
            double px = x;
            boolean newKeys = keyed() && keys != sentKeys;
            sentKeys = keys;
            up(() -> {
                if (newKeys) {
                    sink.clientInput(nanos(), keys);
                }
                sink.clientFlying(nanos(), hasPos, px, 64D, 0.5D, hasLook, py, 0F, true);
                if (keyed()) {
                    sink.clientTickEnd(nanos());
                }
            });
        }
        sinceMoved = hasPos ? 0 : sinceMoved;
        sentYaw = yaw;
    }

    private void swap() {
        if (cfg.hotbar) {
            hold();
            return;
        }
        up(() -> {
            sink.clientOffhand(nanos(), ConnectionEvents.OFFHAND_SWAP, -1, ConnectionEvents.USE_NONE, 0, 0, 0, 0);
            filled = true;
        });
    }

    /** The next tick sends it before its clicks ({@code MultiPlayerGameMode.tick}). */
    private void hold() {
        changed = true;
    }

    private void sendSlot() {
        changed = false;
        int slot = held = held % 8 + 1;
        up(() -> {
            sink.traceUsedItem(nanos(), ConnectionEvents.ITEM_TOTEM, 0);
            sink.clientHeldItemChange(nanos(), slot);
            filled |= cfg.hotbar;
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
