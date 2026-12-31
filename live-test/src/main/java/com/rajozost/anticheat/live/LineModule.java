package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Random;

/**
 * What stands between a {@link ModernClient}'s game and its connection: a module that holds packets or ticks back in a
 * fight, or a machine that hangs now and then. It acts from {@link #on} on.
 */
public final class LineModule implements Connection.Gate {

    /** What is held back. */
    public enum Way {
        /** Everything the game sends, with its answers, for half a second at a time. */
        FAKELAG(400, 600, 700),
        /** The moves and hits, but not the answers. */
        BLINK(500, 700, 900),
        /** Everything the server sends, for as long after a hit. */
        BACKTRACK(220, 320, 300),
        /** Everything the server sends, from each push of the player's own on. */
        KNOCKBACK(200, 300, 0),
        /** The answers alone, always, by the same time. */
        PINGSPOOF(300, 300, 0),
        /** The moves of a fall, but neither the hits nor the answers. */
        CRITICALS(100, 300, 250),
        /** Ticks, which then run at once. */
        TICKBASE(230, 330, 1500),
        /** No module: the whole game stands still, as while it loads or collects garbage. */
        HITCHES(120, 700, 6000);

        private final int least;
        private final int most;
        private final int apart;

        Way(int least, int most, int apart) {
            this.least = least;
            this.most = most;
            this.apart = apart;
        }
    }

    private static final int CLIENT_TICKS = 10;

    private final Way way;
    private final Random random;
    /** Held packets: when to send, id, payload. */
    private final ArrayDeque<Object[]> held = new ArrayDeque<>();
    private Connection connection;
    private volatile boolean on;
    private volatile int holds;
    /** The hold: from, to. */
    private long from;
    private long to;
    private boolean hit;
    /** The push at hand has been held. */
    private boolean pushed;
    /** Of the last move, for {@link Way#CRITICALS}. */
    private double height;
    private int saved;

    public LineModule(Way way, long seed) {
        this.way = way;
        random = new Random(seed);
    }

    void on(Connection to) {
        connection = to;
    }

    /** Whether it works: a player turns it on as the fight begins. */
    public void on(boolean now) {
        on = now;
    }

    /** How often it held something back. */
    public int holds() {
        return holds;
    }

    private boolean sends() {
        return way == Way.FAKELAG || way == Way.BLINK || way == Way.PINGSPOOF || way == Way.CRITICALS;
    }

    @Override
    public synchronized boolean takes(int id, Buf payload) {
        hit |= id == ModernClient.C_INTERACT;
        boolean answer = id == ModernClient.C_PONG || id == ModernClient.C_KEEP_ALIVE;
        long now = System.nanoTime();
        if (!sends() || !on && held.isEmpty()) {
            return false;
        }
        if (way == Way.PINGSPOOF) {
            if (answer) {
                holds++;
                held.add(new Object[] {now + way.least * 1_000_000L, id, payload});
            }
            return answer;
        }
        if (way == Way.CRITICALS) {
            // A teleport is answered by the confirmation and the move after it (ViaVersion makes one of both). Apart, a
            // move it held came between them, and a 26.3+ server throws out who moves twice in a tick.
            if (id != ModernClient.C_TICK_END && id != ModernClient.C_TELEPORT_CONFIRM && !moves(id)) {
                return false;
            }
            if (falls(id, payload) && on && now >= to + way.apart * 1_000_000L) {
                hold(now);
            }
        }
        if (now >= to && held.isEmpty() || way == Way.BLINK && answer) {
            return false;
        }
        held.add(new Object[] {to, id, payload});
        return true;
    }

    private static boolean moves(int id) {
        return id >= ModernClient.C_POSITION && id <= ModernClient.C_ON_GROUND;
    }

    private boolean falls(int id, Buf payload) {
        if (id != ModernClient.C_POSITION && id != ModernClient.C_POSITION_LOOK) {
            return false;
        }
        Buf move = Buf.wrap(payload.array(), payload.readerIndex(), payload.readable());
        move.readDouble();
        double before = height;
        height = move.readDouble();
        return height < before;
    }

    private void hold(long now) {
        from = now;
        to = now + (way.least + random.nextInt(way.most - way.least + 1)) * 1_000_000L;
        holds++;
    }

    /** Once a frame, before the server's packets: false while those wait. */
    boolean frame() throws IOException, InterruptedException {
        boolean reads = begin();
        long left = to - System.nanoTime();
        if (way == Way.HITCHES && left > 0L) {
            Thread.sleep(left / 1_000_000L);
        }
        return reads;
    }

    private synchronized boolean begin() throws IOException {
        long now = System.nanoTime();
        for (Object[] p = held.peek(); p != null && (Long) p[0] <= now; p = held.peek()) {
            held.poll();
            connection.pass((Integer) p[1], (Buf) p[2]);
        }
        boolean starts = way != Way.PINGSPOOF && way != Way.CRITICALS && way != Way.KNOCKBACK
                && (way != Way.BACKTRACK || hit);
        hit = false;
        if (on && starts && now >= to + way.apart * 1_000_000L) {
            hold(now);
        }
        return way != Way.BACKTRACK && way != Way.KNOCKBACK || now >= to;
    }

    /** Whether the game may read this packet now: else it and those after it wait. */
    synchronized boolean reads(int id, Buf in, int self) {
        if (way != Way.KNOCKBACK || !on || id != ModernRunner.S_SET_ENTITY_MOTION
                || Buf.wrap(in.array(), in.readerIndex(), in.readable()).readVarInt() != self) {
            return true;
        }
        pushed = !pushed;
        if (pushed) {
            hold(System.nanoTime());
        }
        return !pushed;
    }

    /** The ticks to run of the {@code due} ones. */
    synchronized int ticks(int due) {
        if (way != Way.TICKBASE) {
            return due;
        }
        saved += due;
        long now = System.nanoTime();
        if (now >= from && now < to) {
            return 0;
        }
        int run = Math.min(CLIENT_TICKS, saved);
        saved = 0;
        return run;
    }
}
