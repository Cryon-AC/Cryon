package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.UUID;

/**
 * A 1.8 server and one client of a given release over a connection with delay, jitter and lost packets (in order, as
 * TCP delivers them), in milliseconds of virtual time. The server writes a transaction every tick. The client runs
 * frames as {@code Minecraft.runTick} does in every release: it adds the time since the last frame to its timer, handles
 * the packets that arrived, runs the ticks that are due (at most ten) and reads the mouse. Some frames take long.
 */
public abstract class FrameClientModel {

    private static final long MS = 1_000_000L;

    private static final class Event {
        final double at;
        final long order;
        final Runnable run;

        Event(double at, long order, Runnable run) {
            this.at = at;
            this.order = order;
            this.run = run;
        }
    }

    protected final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    protected final List<Violation> raised = new ArrayList<>();
    protected final Random random;
    /** Virtual time in ms. */
    protected double now = 1000.0D;
    private final PriorityQueue<Event> events = new PriorityQueue<>((a, b) -> a.at != b.at
            ? Double.compare(a.at, b.at) : Long.compare(a.order, b.order));
    private final ArrayDeque<Runnable> received = new ArrayDeque<>();
    private final double oneWay;
    private final double jitter;
    private final double loss;
    /** How often a frame takes long, and what a normal one takes. */
    private final double stalls;
    private final double frame;
    private long order;
    private final double[] drawnAt = {-1.0D, -1.0D};
    private final double[] drawn = new double[2];
    private double lastDown;
    private double lastUp;
    private double lastFrame;
    private double partialTicks;
    private short id = -1;

    protected FrameClientModel(int protocol, long seed, double ping, double jitter, double loss, double fps,
                               double stalls) {
        this.random = new Random(seed);
        this.oneWay = ping / 2.0D;
        this.jitter = jitter;
        this.loss = loss;
        this.frame = 1000.0D / fps;
        this.stalls = stalls;
        ctx.serverJoinGame(0, 1);
        ctx.clientVersion(1, protocol);
        at(now, this::serverTickLoop);
        lastFrame = now;
        at(now + 3.0D, this::frameLoop);
    }

    public final PlayerContext ctx() {
        return ctx;
    }

    protected final void at(double time, Runnable run) {
        events.add(new Event(time, order++, run));
    }

    public final void run(double millis) {
        double end = now + millis;
        while (!events.isEmpty() && events.peek().at <= end) {
            Event e = events.poll();
            now = e.at;
            e.run.run();
        }
        now = end;
    }

    protected final long nanos() {
        return (long) (now * MS);
    }

    /** Packets written at the same moment take the same way; one lost is sent again. */
    private double delay(int direction) {
        if (now - drawnAt[direction] > 1.0D) {
            drawnAt[direction] = now;
            drawn[direction] = random.nextDouble() * jitter / 2.0D;
        }
        double d = oneWay + drawn[direction];
        return random.nextDouble() < loss ? d + 200.0D + 2.0D * oneWay : d;
    }

    /** The server writes a packet now; {@code handle} runs in the client's frame that handles it. */
    protected final void toClient(Runnable handle) {
        lastDown = Math.max(lastDown, now + delay(0));
        at(lastDown, () -> received.add(handle));
    }

    /** The client writes a packet now; {@code arrive} runs when the server reads it. */
    protected final void toServer(Runnable arrive) {
        lastUp = Math.max(lastUp, now + delay(1));
        at(lastUp, arrive);
    }

    protected final void transaction() {
        short i = id--;
        if (id == Short.MIN_VALUE) {
            id = -1;
        }
        ctx.serverTransaction(nanos(), 0, i, false);
        toClient(() -> toServer(() -> ctx.clientTransaction(nanos(), 0, i, true)));
    }

    private void serverTickLoop() {
        serverTick();
        transaction();
        double late = random.nextInt(40) == 0 ? random.nextDouble() * 100.0D : random.nextDouble() * 2.0D;
        at(now + 50.0D + late, this::serverTickLoop);
    }

    private void frameLoop() {
        partialTicks += (now - lastFrame) / 50.0D;
        lastFrame = now;
        int ticks = (int) partialTicks;
        partialTicks -= ticks;
        for (Runnable r = received.poll(); r != null; r = received.poll()) {
            r.run();
        }
        for (int i = 0; i < Math.min(10, ticks); i++) {
            clientTick();
        }
        mouse();
        double took = random.nextDouble() < stalls ? 50.0D + random.nextDouble() * 750.0D
                : frame * (0.7D + 0.6D * random.nextDouble());
        at(now + took, this::frameLoop);
    }

    protected abstract void serverTick();

    protected abstract void clientTick();

    /** After a frame's ticks: the input events. */
    protected void mouse() {
    }
}
