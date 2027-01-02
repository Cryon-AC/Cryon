package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.BaitWindows;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A 1.21.2+ player on a modern server whose hotbar has something a module looks for, and the bait for it: the items are
 * look-alikes in half of the windows ({@link #deal}, as the plugin's {@code HotbarBait}). The connection, both clocks and
 * the bait; what the player does is the subclass's.
 */
public abstract class HotbarBaitSimulation implements BaitWindows.Table {

    /** The connection and the length of the fight. */
    public static class Link {
        public long seed;
        public int protocol = Protocols.V1_21_11;
        public int ticks = 12_000;
        public double oneWay = 25D;
        public double jitter = 2D;
        /** The items are in the off hand, and never out of sight; the main hand has a sword. */
        public boolean offHand;
    }

    protected static final double TICK = 50D;
    private static final double FAKES = 0.5D;
    private static final int SWORD = 276;

    protected final Random r;
    protected final ConnectionEvents sink;
    private final Link link;
    private final Random coin;
    /** The hotbar slot of the items, and what an event about them says besides. */
    private final int items;
    private final int kind;
    private final PriorityQueue<Event> events = new PriorityQueue<>();
    private final ArrayDeque<Runnable> inbox = new ArrayDeque<>();
    private long order;
    private double upFree;
    private double downFree;
    private short transaction = -1;
    private int serverSlot;
    private boolean shown;

    /** Ms. */
    protected double now;
    /** The client's ticks, its slot, and whether its items are the real ones. */
    protected long tick;
    protected int slot;
    protected boolean real = true;

    /** Items written for a window, look-alikes among them, and those the hand held just then. */
    public int dealt;
    public int fakes;
    public int inHand;

    protected HotbarBaitSimulation(Link link, ConnectionEvents sink, int items, int kind) {
        this.link = link;
        this.sink = sink;
        this.items = items;
        this.kind = kind;
        this.r = new Random(link.seed * 7919L + 13L);
        this.coin = new Random(link.seed * 104_729L + 5L);
    }

    /** One tick of the player, after the packets that came before it. */
    protected abstract void play();

    protected final long nanos() {
        return (long) ((now + 1000D) * 1_000_000D);
    }

    private void at(double time, Runnable what) {
        events.add(new Event(time, order++, what));
    }

    private double late() {
        return link.oneWay - link.jitter * Math.log(1D - r.nextDouble());
    }

    /** To the server. */
    protected final void up(Runnable what) {
        upFree = Math.max(upFree + 0.001D, now + late());
        at(upFree, what);
    }

    /** To the client's next tick. */
    protected final void down(Runnable what) {
        downFree = Math.max(downFree + 0.001D, now + late());
        at(downFree, () -> inbox.add(what));
    }

    public final void run() {
        sink.serverVersion(nanos(), Protocols.V1_21_11);
        sink.clientVersion(nanos(), link.protocol);
        sink.clientTickEnd(nanos());
        sink.clientInput(nanos(), InputKeys.STATE);
        sink.serverJoinGame(nanos(), 1);
        sink.serverTeleport(nanos(), 1, 0.5D, 64D, 0.5D, 0D, 0D, 0D, 0F, 0F, 0);
        sink.clientTeleportConfirm(nanos() + 1, 1);
        sink.clientFlying(nanos() + 1, true, 0.5D, 64D, 0.5D, true, 0F, 0F, false);
        now = 1D;
        at(2D + r.nextDouble() * TICK, this::serverTick);
        at(2D + r.nextDouble() * TICK, this::clientTick);
        double end = link.ticks * TICK;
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

    @Override
    public final boolean deal(boolean evenInHand) {
        if (inHand() && !evenInHand) {
            return false;
        }
        boolean fake = coin.nextDouble() < FAKES;
        dealt++;
        fakes += fake ? 1 : 0;
        give(fake, ConnectionEvents.HOTBAR_SHOWN | (fake ? ConnectionEvents.HOTBAR_LOOKALIKE : 0));
        return true;
    }

    @Override
    public final boolean putBack(boolean evenInHand) {
        if (inHand() && !evenInHand) {
            return false;
        }
        give(false, 0);
        return true;
    }

    private boolean inHand() {
        return link.offHand || serverSlot == items;
    }

    /** The client used one: it has the real ones again at once, look-alikes or not. */
    protected final void used() {
        if (shown) {
            give(false, 0);
        }
    }

    private void give(boolean fake, int flags) {
        shown = flags != 0;
        sink.serverHotbarItems(nanos(), flags | kind);
        down(() -> {
            real = !fake;
            inHand += flags != 0 && slot == items ? 1 : 0;
        });
        transaction();
    }

    // ---- the client ------------------------------------------------------------------------------------------------

    private void clientTick() {
        at(now + TICK, this::clientTick);
        tick++;
        while (!inbox.isEmpty()) {
            inbox.poll().run();
        }
        play();
        boolean input = tick % 40 == 0;
        up(() -> {
            if (input) {
                sink.clientInput(nanos(), tick % 80 == 0 ? InputKeys.FORWARD : 0);
            }
            sink.clientFlying(nanos(), true, 0.5D + tick % 7 * 0.01D, 64D, 0.5D, true, tick % 13, 0F, true);
            sink.clientTickEnd(nanos());
        });
    }

    /** The hand takes this slot, with this item in it. */
    protected final void select(int to, int item) {
        slot = to;
        if (link.offHand) {
            return;
        }
        up(() -> {
            serverSlot = to;
            sink.traceUsedItem(nanos(), item, 0);
            sink.clientHeldItemChange(nanos(), to);
        });
    }

    /** A click on the top of this block with this item, and what it does at the server. */
    protected final void useOn(int item, int x, int y, int z, Runnable then) {
        up(() -> {
            sink.traceUsedItem(nanos(), link.offHand ? SWORD : item, 0);
            sink.traceItemUse(nanos(), ConnectionEvents.USE_NONE);
            sink.clientBlockPlace(nanos(), 1);
            sink.placeTarget(nanos(), x, y, z, 8, 16, 8);
            if (link.offHand) {
                sink.clientOffhand(nanos(), ConnectionEvents.OFFHAND_USE_ON, item, ConnectionEvents.USE_NONE, x, y, z, 1);
            }
            then.run();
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
