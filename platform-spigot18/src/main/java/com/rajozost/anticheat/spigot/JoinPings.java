package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.util.Stamps;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.ObjLongConsumer;

/**
 * The ping at login (PingSpoofF, {@code SocketAcks.direct}): right after {@code JoinGame} is written, {@value #PINGS}
 * keep-alives with own ids, each once the one before is answered. Clients answer keep-alives on their network thread
 * ({@code handleKeepAlive} is not passed to the main thread; 1.7.10: {@code S00.hasPriority}) and have not handled
 * {@code JoinGame} yet, so they have no world or player, and lag modules that act only in a world pass them. Written to
 * answered is one round trip on the game connection's own path. Queues, a hold and ViaVersion's wait for a 1.20.2+
 * client's configuration can only make it larger, so the fastest counts.
 *
 * <p>Handed on once the player's address was judged the player's own ({@link PeerGuard}): each as it comes, or the
 * fastest so far. Network threads and the main thread; one small object per join, gone after {@link #KEEP_NANOS}.
 *
 * @param <K> a connection
 */
final class JoinPings<K> {

    static final int PINGS = 4;
    /** The ids, kept apart from the server's (positive) and the sessions' probes. */
    static final long ID_BASE = -2_000_000_000L;
    static final long KEEP_NANOS = 30_000_000_000L;

    private static final class Join {
        private long id;
        private long written;
        private int left = PINGS;
        private long fastest = Long.MAX_VALUE;
        private boolean own;
        private long since;
    }

    private final Map<K, Join> joins = new ConcurrentHashMap<>();
    private final AtomicInteger counter = new AtomicInteger();
    private final ObjLongConsumer<K> writer;
    private final ObjLongConsumer<K> hand;

    /** {@code writer} writes a keep-alive with an id, {@code hand} gives a round trip to the connection's session. */
    JoinPings(ObjLongConsumer<K> writer, ObjLongConsumer<K> hand) {
        this.writer = writer;
        this.hand = hand;
    }

    int size() {
        return joins.size();
    }

    /** Network thread, right after {@code JoinGame} (on a modern server: the login) was written. */
    void begin(K connection, long now) {
        Join join = new Join();
        join.since = now;
        joins.put(connection, join);
        synchronized (join) {
            write(connection, join, now);
        }
    }

    private void write(K connection, Join join, long now) {
        join.left--;
        join.id = ID_BASE - (counter.getAndIncrement() & 0xFFFFF);
        join.written = now;
        writer.accept(connection, join.id);
    }

    /** Network thread, every keep-alive answer: true (and the answer is ours, to drop) if it answers one of these. */
    boolean take(K connection, long id, long now) {
        Join join = joins.get(connection);
        if (join == null) {
            return false;
        }
        synchronized (join) {
            if (join.written == Stamps.NEVER || join.id != id) {
                return false;
            }
            long roundTrip = now - join.written;
            join.written = Stamps.NEVER;
            if (roundTrip > 0) {
                join.fastest = Math.min(join.fastest, roundTrip);
                if (join.own) {
                    hand.accept(connection, roundTrip);
                }
            }
            if (join.left > 0) {
                write(connection, join, now);
            }
            return true;
        }
    }

    /** Main thread: the connection's address was judged the player's own. */
    void own(K connection) {
        Join join = joins.get(connection);
        if (join == null) {
            return;
        }
        synchronized (join) {
            if (!join.own && join.fastest != Long.MAX_VALUE) {
                hand.accept(connection, join.fastest);
            }
            join.own = true;
        }
    }

    void expire(long now) {
        joins.values().removeIf(join -> now - join.since > KEEP_NANOS);
    }

    /** A connection closed: drop its join at once, rather than holding it (and the channel) until {@link #expire}. */
    void gone(K connection) {
        joins.remove(connection);
    }
}
