package com.rajozost.anticheat.core.check.autotool;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.TickGrid;

import java.util.function.Supplier;

/**
 * AutoToolC: a weapon taken out for one hit and put away by a macro (mace, breach swap, attribute swap, stun slam;
 * 1.9+ clients on a modern server). By hand it is a legitimate technique, as fast as the hand likes. What no hand does
 * is put the weapon away the same number of ticks after its hit, hit after hit: both presses are cut to ticks, so a
 * hand whose time between them is off by 8 ms (one standard deviation) gets the same number again 0.87 of the time at
 * best, one off by 6 ms 0.90 ({@link #HAND}); a macro {@value #MODULE}.
 *
 * <p>The client ({@code Minecraft.tick}) sends a slot at the start of a tick and reads the slot keys before the clicks:
 * a slot key after the hit is seen 2 ticks after it at the soonest, or with the next click. The wheel turns between
 * ticks, one slot at a time, and is seen in the very next tick. Such a fast hand loses the hits whose tick ends too
 * late or too soon, and would look exact in those that are left, so what becomes of the others counts against a macro:
 *
 * <ul>
 *   <li>The weapon goes again without a hit: a tick ended between its key and the click.</li>
 *   <li>The hit lands with the slot next to the weapon, or with one the wheel passes: it turned before the click's
 *       tick. The more slots, the more often that happens ({@link #WHEEL}).</li>
 * </ul>
 *
 * <p>One hand is exact: a client can bind the weapon's slot to the attack button as well (1.21.9+), and the other
 * slot's key, held down, repeats. Every click hits with the weapon, put away 2 ticks later. Keys are read from the
 * first slot to the last, so none of these clicks is ever with a lower slot: 2 ticks only count after such a click.
 *
 * <p>One {@link Evidence}, by the weapon's slot. Only ticks that are certain speak for a macro ({@link TickGrid}).
 * PacketOrderC has the weapons put away in the tick of the hit. Network thread only; no allocation unless it reports.
 */
public final class WeaponSwapChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.LeftClickListener, PlayerContext.FlagListener, PlayerContext.TransactionListener, TickGrid.Ticks {

    private static final int HOTBAR = 9;
    /** Share of hits after which the weapon goes in the same tick again: more than any hand's, and a macro's. */
    private static final double HAND = 0.9D;
    private static final double MODULE = 0.98D;
    /** ... in the tick after the hit, by how many slots away: more than any wheel's. */
    private static final double[] WHEEL = {HAND, HAND, 0.88D, 0.78D, 0.7D};
    /** A weapon is taken out for a hit at most so many ticks before it. */
    private static final int READY = 3;
    /** Put away later than this, it was not taken out for one hit. */
    private static final int LONGEST = 20;
    /** A slot key pressed after a hit is seen so many ticks after it at the soonest. */
    private static final int KEY = 2;
    private static final long TICK = 50_000_000L;
    private static final long LATE = 25_000_000L;
    /** Two ticks closer together than this ran in one frame, with the keys and clicks of both. */
    private static final long FRAME = 20_000_000L;

    private final SubCheck check = checks[0];
    private final Evidence evidence = Evidence.split(HOTBAR);
    private final TickGrid grid = new TickGrid(this);

    // By weapon slot: the ticks from the hit to the next slot (0: none yet) and that slot, and the hits like that.
    private final int[] ticksTo = new int[HOTBAR];
    private final int[] slotTo = new int[HOTBAR];
    private final int[] same = new int[HOTBAR];
    private final int[] other = new int[HOTBAR];
    /** Weapon slots with a click on a lower slot since their last hit that counted. */
    private int lowerClicked;

    // The slot in hand: since which tick, what the client had answered by then, and its first click (0: none).
    private int slot = -1;
    private int takenFrom = -1;
    private long takenAt;
    private long takenAcked;
    private long clickedAt;
    /** It was not taken out for a hit: used, or taken with a click that hit nothing. */
    private boolean used;
    private long attackedAt;
    /**
     * The tick of the last click on nothing until its slot is certain, else -1: such a click sends no slot, so one its
     * key changed comes with the next tick.
     */
    private long missedAt = -1L;

    // The last weapon put away, until the slot after it has stayed a tick: ticks from its hit (0: none), and when.
    private int awayTicks;
    private long awayAt;
    private int awaySlot;
    private int awayTo;
    /** The ticks are certain, and neither a click nor a wheel turning on put it away: they may speak for a macro. */
    private boolean awaySure;

    private long judged;

    public WeaponSwapChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.AUTOTOOL_C);
    }

    // ---- packets ---------------------------------------------------------------------------------------------------

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.USE_ITEM) {
            grid.arrive(player, player.flagNanos());
            used = true;
            clickAfterSlot();
        } else if (cause == PlayerContext.FlagCause.HELD_ITEM && !player.hand().slotRepeated()) {
            grid.arrive(player, player.flagNanos());
            onSlot(player, player.hand().slotPacket());
        }
    }

    private void onSlot(PlayerContext player, int next) {
        long now = grid.open();
        if (awayTicks != 0) {
            awaySure &= now > awayAt;
            putAway(player, clickedAt != 0L || used);
        }
        if (slot >= 0 && !player.hand().serverMayHaveChangedSlotAfter(takenAcked)) {
            if (clickedAt == 0L && !used && now - takenAt <= LONGEST) {
                miss(player, slot);
            } else if (clickedAt != 0L && clickedAt - takenAt <= READY && now > clickedAt
                    && now - clickedAt <= LONGEST) {
                awayTicks = (int) (now - clickedAt);
                awaySure = awayTicks > KEY || !goesOn(next);
                awaySlot = slot;
                awayTo = next;
                awayAt = now;
            }
        }
        takenFrom = slot;
        slot = next >= 0 && next < HOTBAR ? next : -1;
        takenAt = now;
        clickedAt = 0L;
        takenAcked = player.latency().ackedSequence();
        used = missedAt == now - 1L;
        missedAt = -1L;
    }

    @Override
    public void onAttackClick(PlayerContext player, int entityId, long nanos) {
        click(player, nanos);
        attackedAt = grid.open();
        missedAt = -1L;
        if (slot < 0) {
            return;
        }
        lowerClicked |= -2 << slot;
        for (int weapon = 0; weapon < HOTBAR; weapon++) {
            if (ticksTo[weapon] == 1 && passed(slot, weapon, slotTo[weapon])) {
                miss(player, weapon);
            }
        }
    }

    @Override
    public void onSwingClick(PlayerContext player, long nanos) {
        click(player, nanos);
        missedAt = attackedAt == grid.open() ? missedAt : grid.open();
    }

    private void click(PlayerContext player, long nanos) {
        grid.arrive(player, nanos);
        if (slot < 0 || clickedAt == grid.open()) {
            return;
        }
        clickAfterSlot();
        if (clickedAt == 0L) {
            clickedAt = grid.open();
        }
    }

    /** A click in the tick that put the weapon away: it sent the slot of that tick's key, a tick sooner than alone. */
    private void clickAfterSlot() {
        awaySure &= awayTicks != 1 || awayAt != grid.open();
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        grid.acked(player, sequence, nanos);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        grid.tick(player, nanos);
    }

    @Override
    public void onTickClosed(PlayerContext player, boolean idle) {
        if (missedAt >= 0L && grid.last() - missedAt >= READY && slot >= 0) {
            lowerClicked |= -2 << slot;
            missedAt = -1L;
        }
        if (awayTicks == 0) {
            return;
        }
        if (grid.last() == awayAt) {
            // The button held on a block sends the slot of the tick's keys as a click does.
            boolean held = !idle && player.clicks().swungInTick();
            boolean certain = certain(awayAt - awayTicks, awayAt);
            awaySure &= !(awayTicks == 1 && held) && certain;
            if (!certain && player.skipsTicks()) {
                awayTicks = 0; // the count itself is a guess
            }
        } else if (grid.last() > awayAt) {
            putAway(player, true);
        }
    }

    /** Every tick between them is proven one tick, and they came as far apart as ticks do. */
    private boolean certain(long from, long to) {
        for (long t = from; t <= to; t++) {
            if (!grid.single(t) || t > from && grid.arrived(t) - grid.arrived(t - 1L) < FRAME) {
                return false;
            }
        }
        return grid.arrived(to) - grid.arrived(from) <= (to - from) * TICK + LATE;
    }

    // ---- judgement -------------------------------------------------------------------------------------------------

    /** {@code stayed}: the slot after the weapon got a click or stayed a tick, so no wheel was still on its way. */
    private void putAway(PlayerContext player, boolean stayed) {
        int weapon = awaySlot;
        int ticks = awayTicks;
        awayTicks = 0;
        judged++;
        if (ticksTo[weapon] != 0 && (!stayed || ticks != ticksTo[weapon] || awayTo != slotTo[weapon])) {
            miss(player, weapon);
        } else if (ticksTo[weapon] != 0 && awaySure && (ticks != KEY || (lowerClicked & 1 << weapon) != 0)) {
            lowerClicked &= ~(1 << weapon);
            same[weapon]++;
            evidence.add(weapon, Math.log(MODULE / hand(weapon)));
            settle(player, weapon);
        }
        if (ticksTo[weapon] == 0 && stayed && awaySure) {
            // From here on, these ticks: nothing speaks for others any more.
            ticksTo[weapon] = ticks;
            slotTo[weapon] = awayTo;
            same[weapon] = 1;
            other[weapon] = 0;
        }
    }

    /** What a macro does not do with {@code weapon}. */
    private void miss(PlayerContext player, int weapon) {
        if (ticksTo[weapon] == 0) {
            return;
        }
        other[weapon]++;
        if (!evidence.add(weapon, Math.log((1D - MODULE) / (1D - hand(weapon))))) {
            ticksTo[weapon] = 0;
        }
        settle(player, weapon);
    }

    /** The most a hand does what is expected of {@code weapon}. */
    private double hand(int weapon) {
        return ticksTo[weapon] == 1 ? WHEEL[Math.abs(turn(weapon, slotTo[weapon]))] : HAND;
    }

    /** Slots the wheel turns from one to another, the short way round. */
    private static int turn(int from, int to) {
        int by = Math.floorMod(to - from, HOTBAR);
        return by > HOTBAR / 2 ? by - HOTBAR : by;
    }

    /** The hit fell on a slot in passing: the wheel turns on, the way it came. */
    private boolean goesOn(int next) {
        return takenFrom >= 0 && Integer.signum(turn(takenFrom, slot)) == Integer.signum(turn(slot, next));
    }

    /** The wheel gets to {@code slot} on its way, or it is the next one, where a hit too early for it lands. */
    private static boolean passed(int slot, int from, int to) {
        int all = turn(from, to);
        int part = turn(from, slot);
        return Integer.signum(part) == Integer.signum(all) && Math.abs(part) <= Math.max(1, Math.abs(all) - 1);
    }

    private void settle(PlayerContext player, int weapon) {
        int result = evidence.settle();
        CheckSettings s = settings(CheckType.AUTOTOOL_C);
        if (result < 0) {
            check.pass(s);
        } else if (result > 0 && s.enabled) {
            check.fail(player, s, sink, 1.0D, String.format("put the weapon in slot %d away exactly %d ticks after its"
                    + " hit, %d of %d times", weapon + 1, ticksTo[weapon], same[weapon], same[weapon] + other[weapon]));
        }
    }

    // ---- for tests -------------------------------------------------------------------------------------------------

    /** Weapons taken out for a hit and put away again. */
    public long judged() {
        return judged;
    }
}
