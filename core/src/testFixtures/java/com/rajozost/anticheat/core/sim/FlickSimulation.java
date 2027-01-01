package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.Random;

/**
 * A hand that stands still and rests its mouse, turns to a block in one quick movement, clicks it, rests and turns back.
 * At rest its look does not change at all, so a 1.9-1.21.1 client sends nothing then. The client runs in frames: a look
 * only changes with one, an answer to the server leaves at the start of one, and a slow one runs several ticks.
 */
public final class FlickSimulation {

    private static final double TICK = 50D;
    private static final double MS = 1_000_000D;
    private static final double MOUSE = 0.15D;
    private static final float PITCH = 20F;

    private final Random r;
    private final int protocol;
    private final double fps;
    /** How long a turn takes, ms; a quarter more or less. */
    private final double turn;
    private final double oneWay;
    private final double jitter;
    private final double hitches;
    private final ConnectionEvents sink;
    private final SimEvents events = new SimEvents();
    private final ArrayDeque<Runnable> inbox = new ArrayDeque<>();
    private final boolean keyed;
    private double now;
    private double upFree;
    private double downFree;
    private short transaction = -1;
    private double tickDue;
    private int sinceMoved;

    // The hand: from one look to another.
    private double from;
    private double to;
    private double start;
    private double length = 1D;
    private double home;
    private boolean away;
    private double next = 500D;
    private double clickAt = Double.MAX_VALUE;
    private float yaw;
    private float sentYaw;

    public FlickSimulation(int seed, int protocol, double fps, double turn, ConnectionEvents sink) {
        r = new Random(seed * 911L + 7L);
        this.protocol = protocol;
        this.fps = fps;
        this.turn = turn;
        this.sink = sink;
        oneWay = 5D + r.nextInt(90);
        jitter = new double[] {0D, 0.5D, 2D, 5D}[seed % 4];
        hitches = seed % 3;
        keyed = Protocols.playerInputPacketId(protocol) >= 0;
    }

    private long nanos() {
        return (long) ((now + 1000D) * MS);
    }

    private double late() {
        return now + oneWay - jitter * Math.log(1D - r.nextDouble());
    }

    private void up(Runnable what) {
        upFree = Math.max(upFree + 0.001D, late());
        events.at(upFree, what);
    }

    public void run(int ticks) {
        sink.serverVersion(nanos(), Protocols.V1_21_11);
        sink.clientVersion(nanos(), protocol);
        if (keyed) {
            sink.clientTickEnd(nanos());
            sink.clientInput(nanos(), InputKeys.STATE);
        }
        sink.serverJoinGame(nanos(), 1);
        sink.serverTeleport(nanos(), 1, 0.5D, 64D, 0.5D, 0D, 0D, 0D, yaw, PITCH, 0);
        sink.clientTeleportConfirm(nanos() + 1, 1);
        sink.clientFlying(nanos() + 1, true, 0.5D, 64D, 0.5D, true, yaw, PITCH, false);
        tickDue = 2D + r.nextDouble() * TICK;
        events.at(1D, this::serverTick);
        events.at(2D, this::frame);
        while (events.before(ticks * TICK)) {
            now = Math.max(now, events.time());
            events.next().run();
        }
    }

    private void serverTick() {
        events.at(now + TICK, this::serverTick);
        short id = transaction;
        transaction = (short) (id == -30_000 ? -1 : id - 1);
        sink.serverTransaction(nanos(), 0, id, false);
        downFree = Math.max(downFree + 0.001D, late());
        events.at(downFree, () -> inbox.add(() -> up(() -> sink.clientTransaction(nanos(), 0, id, true))));
    }

    private void frame() {
        while (!inbox.isEmpty()) {
            inbox.poll().run();
        }
        hand();
        boolean click = now >= clickAt && tickDue <= now;
        for (; tickDue <= now; tickDue += TICK) {
            tick(click);
            clickAt = click ? Double.MAX_VALUE : clickAt;
            click = false;
        }
        double took = 1000D / fps * Math.max(0.2D, 1D + 0.1D * r.nextGaussian());
        events.at(now + took + (r.nextDouble() < hitches * took / 1000D ? 40D + r.nextInt(160) : 0D), this::frame);
    }

    private void hand() {
        if (now >= next) {
            from = yaw;
            home = away ? home : yaw;
            to = away ? home + 3D * r.nextGaussian() : yaw + (r.nextBoolean() ? 1D : -1D) * (25 + r.nextInt(80));
            away = !away;
            start = next;
            length = Math.max(20D, turn * (1D + 0.25D * r.nextGaussian()));
            double rest = away ? 30D + 250D * r.nextDouble() : 400D + 1_500D * r.nextDouble();
            next = start + length + rest;
            clickAt = away ? start + length + r.nextDouble() * Math.min(rest, 120D) : clickAt;
        }
        // The smoothest way: it speeds up and slows down.
        double t = Math.min(1D, (now - start) / length);
        yaw = (float) (Math.round((from + (to - from) * t * t * t * (10D - 15D * t + 6D * t * t)) / MOUSE) * MOUSE);
    }

    private void tick(boolean click) {
        float look = yaw;
        boolean turned = look != sentYaw;
        boolean moved = ++sinceMoved >= 20;
        sinceMoved = moved ? 0 : sinceMoved;
        sentYaw = look;
        if (!click && !turned && !moved && !keyed) {
            return;
        }
        up(() -> {
            if (click) {
                sink.traceUsedItem(nanos(), 49, 64);
                sink.clientBlockPlace(nanos(), 1);
                sink.placeTarget(nanos(), 1, 63, 0, 8, 16, 8);
                sink.clientSwing(nanos());
            }
            if (turned || moved || keyed) {
                sink.clientFlying(nanos(), moved, 0.5D, 64D, 0.5D, turned, look, PITCH, true);
            }
            if (keyed) {
                sink.clientTickEnd(nanos());
            }
        });
    }
}
