package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.util.RecentTimes;

/**
 * When a client is given items of its hotbar anew, half of the time as look-alikes, and which it has. A window opens when it
 * has them and ends when the check has seen enough of it. The first few windows of a fight are a sample; more follow only
 * while something speaks for a module, then none for a while. Network thread; no allocation.
 */
public final class BaitWindows {

    /** Who writes the items. */
    public interface Table {
        /** All of these items in the hotbar anew, as look-alikes or not, drawn at random; false if not now. */
        boolean deal(boolean evenInHand);

        /** The server's own back; false if not now. */
        boolean putBack(boolean evenInHand);
    }

    /** The items change while the hand holds something else, unless it does not for so long. */
    public static final long KEPT_NANOS = 6_000_000_000L;
    /** A fight: so many of its items used within so long. */
    public static final long FIGHT_NANOS = 10_000_000_000L;
    /** Windows of a sample, of a suspect at most, and the rest after them. */
    public static final int SAMPLE = 8;
    static final int MOST = 250;
    public static final long REST_NANOS = 300_000_000_000L;

    private final int fight;
    private final long fightNanos;
    private final RecentTimes used = new RecentTimes(8);
    private volatile Table table;

    /** What the client was last given ({@code HOTBAR_*}), the transaction written before it, and when it had it. */
    private int given;
    private long after;
    private long seen;
    private boolean open;

    private boolean asking;
    private int windows;
    private boolean rests;
    private long restsUntil;
    /** Since when new items wait for the hand to hold something else; 0: they do not. */
    private long waits;

    /** {@code fight}: so many items used within {@link #FIGHT_NANOS} are one. */
    public BaitWindows(int fight) {
        this(fight, FIGHT_NANOS);
    }

    public BaitWindows(int fight, long fightNanos) {
        this.fight = fight;
        this.fightNanos = fightNanos;
    }

    /** Without a table (a replay) only the windows it is told of are judged. */
    public void setTable(Table table) {
        this.table = table;
    }

    /** {@link ConnectionEvents#serverHotbarItems}. */
    public void given(PlayerContext player, int flags) {
        given = flags & (ConnectionEvents.HOTBAR_SHOWN | ConnectionEvents.HOTBAR_LOOKALIKE);
        open = given != 0;
        after = player.latency().sentSequence();
        seen = 0L;
        waits = 0L;
    }

    public void answered(long sequence, long nanos) {
        if (seen == 0L && given != 0 && sequence > after) {
            seen = nanos;
        }
    }

    /** The items of a window that is not over were written: the client has them before whatever is written next. */
    public boolean waiting() {
        return open;
    }

    /** The client has the items of a window that is not over. */
    public boolean open() {
        return open && seen != 0L;
    }

    /** When it had them. */
    public long since() {
        return seen;
    }

    public boolean lookalike() {
        return (given & ConnectionEvents.HOTBAR_LOOKALIKE) != 0;
    }

    public void over() {
        open = false;
        windows++;
    }

    /** It used an item of the fight. */
    public void used(long nanos) {
        used.add(nanos);
    }

    /** Every tick; {@code undecided}: more windows can still tell. */
    public void tick(long nanos, boolean undecided) {
        if (table == null) {
            return;
        }
        boolean fights = used.size() >= fight && nanos - used.get(fight) < fightNanos;
        if (rests && nanos - restsUntil >= 0L) {
            rests = false;
        }
        if (!asking) {
            asking = fights && !rests;
            windows = asking ? 0 : windows;
        } else if (windows >= SAMPLE && !undecided || windows >= MOST) {
            asking = false;
            rests = true;
            restsUntil = nanos + REST_NANOS;
        } else {
            asking = fights || windows > 0 && nanos - used.get(1) < 3L * fightNanos;
        }
        if (asking ? !open : given != 0) {
            change(nanos);
        }
    }

    /** The server's own back, for as long as something else needs them. */
    public void pause(long nanos) {
        asking = false;
        if (given != 0 && table != null) {
            change(nanos);
        }
    }

    private void change(long nanos) {
        if (waits == 0L) {
            waits = nanos;
        }
        boolean evenInHand = nanos - waits > KEPT_NANOS;
        if (asking ? table.deal(evenInHand) : table.putBack(evenInHand)) {
            waits = 0L;
        }
    }
}
