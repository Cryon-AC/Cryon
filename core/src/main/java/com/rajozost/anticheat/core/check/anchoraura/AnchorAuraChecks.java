package com.rajozost.anticheat.core.check.anchoraura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.ExactAim;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.TickGrid;
import com.rajozost.anticheat.core.version.TickStream;

import java.util.function.Supplier;

/**
 * Respawn anchors placed, charged with glowstone and set off by a module (1.16+ clients on a modern server, which says
 * which item each click was made with). The three clicks are predicted by the client, so ping plays no part, and each
 * needs another item in the main hand: {@code handleKeybinds} reads the hotbar keys before the clicks, so two of them
 * never share a tick (PacketOrderC has the ones that do) and a hand presses a slot key before the second and the third.
 *
 * <p>AnchorAuraA is one {@link Evidence} of four kinds:
 *
 * <ul>
 *   <li><b>Fast</b>: from the first click to the third in 2 ticks or less (under 150 ms), nearly every time. The fastest
 *       hands roll the slot keys under a burst of clicks: 80 ms from one click to the next (12.5 per second) gives 3
 *       ticks two times in three, 4 most of the rest and 2 once in 13 ({@link #FAST}).</li>
 *   <li><b>Steady</b>: the three clicks the same ticks apart, anchor after anchor. All clicks are cut to ticks: a hand
 *       whose clicks are off by 8 ms (one standard deviation) gets the same two spans again 0.78 of the time, at a rhythm
 *       of whole ticks; one off by 6 ms, as a drummer's, 0.84. {@value #MODULE} against {@value #HAND}: a module is
 *       known after about 100. An anchor in other ticks (counted wrong, for a module) takes 14 of them back.</li>
 *   <li><b>Slots</b>: after placing or charging, the next item is in hand in the very next tick, without a click in it.
 *       No slot key does that: {@code handleKeybinds} takes the keys before the clicks and the slot is sent by the next
 *       click or at the start of the next tick, so a key after a click is seen 2 ticks after it, or together with the
 *       next click. The wheel can (it turns between ticks), one slot at a time: a slot further away takes several
 *       notches between two ticks, time after time ({@link #WHEEL}). A module or a macro that readies its next item does
 *       it every time, whatever it waits before the click.</li>
 *   <li><b>Aim</b>: the clicks go through the exact middle of the block ({@link ExactAim}), whatever the module waits
 *       and however long it holds the look.</li>
 * </ul>
 *
 * <p>Only spans proven one tick each count, and only if they took no longer than their ticks do: a frame that stalls
 * puts the clicks of its whole length in one tick. Network thread only; no allocation unless a check reports.
 */
public final class AnchorAuraChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.PlaceListener, PlayerContext.TransactionListener, PlayerContext.FlagListener,
        TickStream.Listener {

    private static final int ANCHORS = AnchorSpots.ANCHORS;
    /** Set off so many ticks after it was placed (the last: and more): how much more a module does it than a hand, as a log. */
    private static final double[] FAST = {6.5D, 4.6D, 0.5D, -2D, -3.5D, -5.2D};
    /** ... from a client that leaves out idle ticks, on a line that jitters: one span in 20 may be a tick off. */
    private static final double[] FAST_ABOUT = {5D, 3D, 0.5D, -2D, -3D, -3D};
    /** Share of anchors in the same ticks as the one before: more than any hand's, and a module's. */
    private static final double HAND = 0.85D;
    private static final double MODULE = 0.98D;
    private static final double SAME = Math.log(MODULE / HAND);
    private static final double OTHER = Math.log((1D - MODULE) / (1D - HAND));
    /**
     * Share of a wheel's slot changes that are over in the tick after a click, by slots between: more than any hand's.
     * All notches (6 ms apart for the fastest) must fall in the 50 ms between two ticks, wherever in its tick the click
     * was. One too early turns the slot under the click itself ({@link #misclicked}), one too late comes a tick later
     * ({@link #turning}). A wheel that starts 47 ms after every click, off by 10 ms (one standard deviation), does it
     * 0.80, 0.68 and 0.56 of the time for 2, 3 and 4 slots; both changes of an anchor share the click's phase, hence the
     * room above that. A single notch proves nothing.
     */
    private static final double[] WHEEL = {0.97D, 0.97D, 0.88D, 0.78D, 0.7D};
    /** ... and a module's. */
    private static final double READY = 0.97D;
    /** A span that is not certain is at most so many ticks shorter. */
    private static final int ABOUT = 3;
    private static final int SPEED = 0;
    private static final int RHYTHM = 1;
    private static final int SLOTS = 2;
    private static final int AIM = 3;
    /** An anchor set off later than this was left standing. */
    private static final int LONGEST = 40;
    private static final long TICK = 50_000_000L;
    private static final long LATE = 25_000_000L;
    /** {@link #onEvent}, after those of {@link AnchorSpots#click}: another click, a slot change, a swing in the tick. */
    private static final int CLICK = 4;
    private static final int SLOT = 5;
    private static final int SWUNG = 6;

    private final SubCheck check = checks[0];
    private final Evidence evidence = new Evidence(4);
    private final TickStream stream = new TickStream(this);
    private final TickGrid grid = stream.grid();
    private final AnchorSpots spots = new AnchorSpots();
    private final ExactAim aim = new ExactAim();

    // Anchors: which one, and the ticks of its three clicks (placed 0: free).
    private final long[] anchor = new long[ANCHORS];
    private final long[] placed = new long[ANCHORS];
    private final long[] charged = new long[ANCHORS];
    private final long[] setOff = new long[ANCHORS];

    /** The tick of the click that placed or charged the last anchor until its slot change is judged, else 0. */
    private long usedAt;
    private int usedSlot;
    /** The tick that sent the slot change after it, or 0; how many slots away. */
    private long switchedAt;
    private int away;
    /** The slot changed in the tick after the click; another change before the next click says that a wheel did it. */
    private boolean turning;
    private boolean swung;
    private int readied;
    private int readiedOf;

    private int face = -1;
    private int item = -1;
    private long placeNanos;
    private long judged;
    /** Anchors since the speed last spoke for a hand, and those within 2 ticks. */
    private int fastOf;
    private int fast;
    private int same;
    private int other;
    private int toCharge = -1;
    private int toSetOff = -1;

    public AnchorAuraChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.ANCHORAURA_A);
    }

    // ---- what the player does --------------------------------------------------------------------------------------

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        this.face = face;
        item = player.hand().usedItemId();
        placeNanos = nanos;
        stream.event(player, CLICK, 0L, 0, nanos);
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        int did = item < 0 ? AnchorSpots.NOTHING : spots.click(item, x, y, z, face);
        if (did == AnchorSpots.NOTHING) {
            return;
        }
        if (did != AnchorSpots.MISCLICKED) {
            aim.block(player, x, y, z, face);
        }
        stream.event(player, did, spots.current(), player.hand().heldSlot(), placeNanos);
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.HELD_ITEM) {
            stream.event(player, SLOT, 0L, player.hand().heldSlot(), player.flagNanos());
        } else if (cause == PlayerContext.FlagCause.ATTACK || cause == PlayerContext.FlagCause.USE_ITEM) {
            stream.event(player, CLICK, 0L, 0, player.flagNanos());
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        stream.acked(player, sequence, rttNanos, nanos);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        double aimed = aim.tick(player);
        if (aimed != 0D) {
            if (!evidence.add(AIM, aimed)) {
                aim.restart();
            }
            settle(player);
        }
        if (player.clicks().swungInTick()) {
            stream.event(player, SWUNG, 0L, 0, nanos);
        }
        stream.tick(player, nanos);
    }

    // ---- in the client's ticks -------------------------------------------------------------------------------------

    @Override
    public void onEvent(PlayerContext player, int kind, long value, int slot, long nanos) {
        int i = AnchorSpots.slot(value);
        switch (kind) {
            case AnchorSpots.PLACED:
                anchor[i] = value;
                placed[i] = grid.open();
                charged[i] = 0L;
                setOff[i] = 0L;
                used(slot);
                break;
            case AnchorSpots.CHARGED:
                charged[i] = anchor[i] == value && charged[i] == 0L ? grid.open() : charged[i];
                used(slot);
                break;
            case AnchorSpots.SET_OFF:
                setOff[i] = anchor[i] == value ? grid.open() : setOff[i];
                usedSlot = slot;
                break;
            case AnchorSpots.MISCLICKED:
                // With the item of the next step: its slot came too early, as a hand's now and then.
                away = away(slot);
                slotChange(player, false);
                break;
            case CLICK:
                clickAfterSlot(player);
                break;
            case SLOT:
                slot(player, slot);
                break;
            default:
                swung = true;
        }
    }

    /** Slots from the click's to this one, the short way round. */
    private int away(int slot) {
        int by = Math.abs(slot - usedSlot);
        return Math.min(by, 9 - by);
    }

    private void used(int slot) {
        usedAt = grid.open();
        usedSlot = slot;
        switchedAt = 0L;
    }

    private void slot(PlayerContext player, int slot) {
        if (turning) {
            turning = false;
            away = Math.max(away, away(slot));
            slotChange(player, false);
        } else if (usedAt != 0L && switchedAt == 0L) {
            switchedAt = grid.open();
            away = away(slot);
        }
    }

    /** A click: a slot change of its own tick may be its slot key's, but later than the tick after the anchor's click. */
    private void clickAfterSlot(PlayerContext player) {
        if (usedAt != 0L && switchedAt == grid.open() && switchedAt - usedAt > 1L && certain(usedAt, switchedAt - 1L)) {
            slotChange(player, false);
        }
        usedAt = 0L;
        turning = false;
    }

    @Override
    public void onTickClosed(PlayerContext player, boolean idle) {
        if (switchedAt != 0L && usedAt != 0L) {
            judgeSlot(player, idle);
        }
        swung = false;
        for (int i = 0; i < ANCHORS; i++) {
            if (placed[i] == 0L) {
                continue;
            }
            if (setOff[i] != 0L) {
                judge(player, i);
                placed[i] = 0L;
            } else if (grid.last() - placed[i] > LONGEST) {
                placed[i] = 0L;
                spots.forget(anchor[i]);
            }
        }
    }

    /** Every tick between them is proven one tick, and none took longer. */
    private boolean certain(long from, long to) {
        for (long t = from; t <= to; t++) {
            if (!grid.single(t)) {
                return false;
            }
        }
        return grid.arrived(to) - grid.arrived(from) <= (to - from) * TICK + LATE;
    }

    /** The tick that sent the slot change after an anchor's click is over, and no click came with it. */
    private void judgeSlot(PlayerContext player, boolean idle) {
        long from = usedAt;
        long to = switchedAt;
        usedAt = 0L;
        if (to == from || to - from > LONGEST || !certain(from, to) || !idle && swung) {
            return; // the button held on a block takes the slot of that tick's keys
        }
        turning = to - from == 1L;
        slotChange(player, turning);
    }

    private void slotChange(PlayerContext player, boolean ready) {
        readiedOf++;
        readied += ready ? 1 : 0;
        double wheel = WHEEL[away];
        if (!evidence.add(SLOTS, Math.log(ready ? READY / wheel : (1D - READY) / (1D - wheel)))) {
            readied = 0;
            readiedOf = 0;
        }
        settle(player);
    }

    private void judge(PlayerContext player, int i) {
        long from = placed[i];
        long to = setOff[i];
        int ticks = (int) (to - from);
        if (!certain(from, to)) {
            // Long spans are the least often certain: left out, a hand's others would look like a module's.
            if (!stream.exact() && ticks - ABOUT >= 3) {
                judgeSpeed(ticks - ABOUT);
                settle(player);
            }
            return;
        }
        judged++;
        judgeSpeed(ticks);
        judgeRhythm((int) (charged[i] - from), ticks);
        settle(player);
    }

    private void settle(PlayerContext player) {
        int result = evidence.settle();
        CheckSettings s = settings(CheckType.ANCHORAURA_A);
        if (result < 0) {
            check.pass(s);
        } else if (result > 0 && s.enabled) {
            int kind = evidence.strongest();
            check.fail(player, s, sink, 1.0D, kind == SPEED
                    ? String.format("placed, charged and set off %d of %d respawn anchors within 2 ticks, with two slot"
                            + " changes each", fast, fastOf)
                    : kind == AIM ? String.format("aimed at the exact middle of the block in %d of %d clicks with respawn"
                            + " anchors", aim.met(), aim.judged())
                    : kind == SLOTS ? String.format("%d of %d times the next item was in hand in the tick after a respawn"
                            + " anchor's click, which no slot key can do", readied, readiedOf)
                    : String.format("charged %d of %d respawn anchors exactly %d and set them off exactly %d ticks after"
                            + " placing them", same, same + other, toCharge, toSetOff));
        }
    }

    private void judgeSpeed(int ticks) {
        fastOf++;
        fast += ticks <= 2 ? 1 : 0;
        double[] says = stream.exact() ? FAST : FAST_ABOUT;
        if (!evidence.add(SPEED, says[Math.min(ticks, says.length - 1)])) {
            fastOf = 0;
            fast = 0;
        }
    }

    private void judgeRhythm(int charge, int ticks) {
        boolean again = charge == toCharge && ticks == toSetOff;
        same += again ? 1 : 0;
        other += again ? 0 : 1;
        if (!evidence.add(RHYTHM, again ? SAME : OTHER)) {
            // Nothing speaks for these spans any more: from here on, the ones just seen.
            same = 1;
            other = 0;
            toCharge = charge;
            toSetOff = ticks;
        }
    }

    // ---- for /ac info and tests ------------------------------------------------------------------------------------

    /** Anchors placed, charged and set off whose ticks are certain. */
    public long judged() {
        return judged;
    }
}
