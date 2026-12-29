package com.rajozost.anticheat.core.check.crystalaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CrystalDraws;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.util.RecentTimes;

import java.util.function.Supplier;

/**
 * CrystalAuraB: a module that places or hits end crystals, however long and however unevenly it waits, and whoever aims.
 * Now and then in a crystal fight the client is given its hotbar's end crystals anew, half of the time as a look-alike:
 * another item with their picture, name and size, which swings and is used up on obsidian as they are. The server holds the
 * real ones, so every click places a crystal as before. A hand sees no difference and plays on; a module looks for the item
 * and stops ({@link ConnectionEvents#serverHotbarCrystals}, {@link CrystalDraws}).
 *
 * <p>A window opens when the client has the item and ends a second after the first crystal it places. The first few of a
 * fight are a sample; more follow only while something speaks for a module. Network thread; no allocation unless it
 * reports.
 */
public final class CrystalBaitChecks extends CheckFamily
        implements PlayerContext.TickListener, PlayerContext.TransactionListener, PlayerContext.PlaceListener,
        PlayerContext.LeftClickListener, PlayerContext.HotbarCrystalsListener {

    /** Who writes the items. */
    public interface Table {
        /** All of the hotbar's end crystals anew, as look-alikes or not, drawn at random; false if not now. */
        boolean deal(boolean evenInHand);

        /** The server's own back; false if not now. */
        boolean putBack(boolean evenInHand);
    }

    /** From the first crystal placed to the hit: longer than any module's delay with the ping on top. */
    static final long HIT_NANOS = 1_000_000_000L;
    /** A window in which nothing was placed for so long is over: an aura takes the crystals into the hand itself. */
    static final long IDLE_NANOS = 5_000_000_000L;
    /** ... or once the hand that held them for so many ticks holds something else. */
    static final int HELD_TICKS = 8;
    /** The items change while the hand holds something else, unless it does not for so long. */
    static final long KEPT_NANOS = 6_000_000_000L;
    /** A fight: this many crystals placed within so long. */
    private static final int FIGHT = 4;
    private static final long FIGHT_NANOS = 10_000_000_000L;
    /** Windows of a sample, of a suspect at most, and the rest after them. */
    static final int SAMPLE = 8;
    static final int MOST = 250;
    static final long REST_NANOS = 300_000_000_000L;

    private final CrystalDraws draws = new CrystalDraws();
    private final RecentTimes placed = new RecentTimes(8);
    private volatile Table table;

    /** What the client was last given ({@code CRYSTALS_*}), the transaction written before it, and when it had it. */
    private int given;
    private long after;
    private long seen;
    private boolean open;
    /** The window's first crystal, 0 before it. */
    private long first;
    /** Ticks with the crystals in hand before it, and the slot of the last ones used. */
    private int held;
    private int crystalSlot = -1;

    private boolean asking;
    private int windows;
    private boolean rests;
    private long restsUntil;
    /** Since when new items wait for the hand to hold something else; 0: they do not. */
    private long waits;

    public CrystalBaitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.CRYSTALAURA_B);
    }

    /** Without a table (a replay) only the windows it is told of are judged. */
    public void setTable(Table table) {
        this.table = table;
    }

    @Override
    public void onHotbarCrystals(PlayerContext player, int flags, long nanos) {
        given = flags;
        open = flags != 0;
        after = player.latency().sentSequence();
        seen = 0L;
        first = 0L;
        held = 0;
        waits = 0L;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (seen == 0L && given != 0 && sequence > after) {
            seen = nanos;
        }
    }

    // ---- places and hits -------------------------------------------------------------------------------------------

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        if (player.hand().usedItemId() != ConnectionEvents.ITEM_END_CRYSTAL) {
            return;
        }
        placed.add(nanos);
        crystalSlot = player.hand().heldSlot();
        if (open && seen != 0L && first == 0L) {
            first = nanos;
            judge(player, draws.placed(lookalike(), true));
        }
    }

    @Override
    public void onAttackClick(PlayerContext player, int entityId, long nanos) {
        if (open && first != 0L) {
            TrackedPlayer mob = player.mobs().get(entityId);
            if (mob != null && mob.mobType() == MobSizes.ENDER_CRYSTAL) {
                over(player, nanos - first <= HIT_NANOS);
            }
        }
    }

    private boolean lookalike() {
        return (given & ConnectionEvents.CRYSTALS_LOOKALIKE) != 0;
    }

    private void over(PlayerContext player, boolean hit) {
        open = false;
        windows++;
        judge(player, draws.followed(lookalike(), hit));
    }

    /** One tick of a window in which nothing was placed so far. */
    private void idle(PlayerContext player, long nanos) {
        boolean holds = player.hand().heldSlot() == crystalSlot;
        held += holds ? 1 : 0;
        if (nanos - seen > IDLE_NANOS || !holds && held >= HELD_TICKS) {
            open = false;
            windows++;
            judge(player, draws.placed(lookalike(), false));
        }
    }

    private void judge(PlayerContext player, int result) {
        CheckSettings s = settings(CheckType.CRYSTALAURA_B);
        if (result < 0) {
            sub(CheckType.CRYSTALAURA_B).pass(s);
        } else if (result > 0 && s.enabled) {
            sub(CheckType.CRYSTALAURA_B).fail(player, s, sink, 1.0D, draws.detail());
        }
    }

    // ---- when the client is given new ones -------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (open && first != 0L && nanos - first > HIT_NANOS) {
            over(player, false);
        } else if (open && first == 0L && seen != 0L) {
            idle(player, nanos);
        }
        if (table == null) {
            return;
        }
        boolean fights = placed.size() >= FIGHT && nanos - placed.get(FIGHT) < FIGHT_NANOS;
        if (rests && nanos - restsUntil >= 0L) {
            rests = false;
        }
        if (!asking) {
            asking = fights && !rests;
            windows = asking ? 0 : windows;
        } else if (windows >= SAMPLE && !draws.undecided() || windows >= MOST) {
            asking = false;
            rests = true;
            restsUntil = nanos + REST_NANOS;
        } else {
            asking = fights || windows > 0 && nanos - placed.get(1) < 3L * FIGHT_NANOS;
        }
        if (asking ? !open : given != 0) {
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

    // ---- for /ac info and tests ------------------------------------------------------------------------------------

    /** {@link CrystalDraws#judged()}. */
    public long judged() {
        return draws.judged();
    }

    public double evidence() {
        return draws.evidence();
    }
}
