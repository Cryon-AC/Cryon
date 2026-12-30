package com.rajozost.anticheat.core.check.fastbreak;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.DugBlock;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.movement.EyesInWater;
import com.rajozost.anticheat.core.movement.LegacyBlocks;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.tracking.SkipClock;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * FastBreakA: a block finished ({@code C07} FINISH) before the client's ticks since its START could have dealt the
 * block's damage. See {@code docs/checks/fastbreak.md}. <h2>Model (PlayerControllerMP, 1.8.9)</h2> Every tick the
 * attack key is held on a block, {@code onPlayerDamageBlock} first spends {@code blockHitDelay} (5 after each break)
 * and otherwise adds the block's relative hardness to {@code curBlockDamageMP}; at 1 it sends FINISH.
 */
public final class FastBreakChecks extends CheckFamily
        implements PlayerContext.DigListener, PlayerContext.TickListener,
        PlayerContext.MotionListener {

    /** {@code blockHitDelay} set after every break. */
    static final int BREAK_DELAY_TICKS = 5;
    /** Only for a stronger tool first seen at FINISH, where its float additions cannot be replayed. */
    private static final double LATE_TOOL_EPSILON = 1e-3D;
    /** Speed beyond vanilla (x1) at which a failure weighs the full 2. */
    private static final double FULL_WEIGHT_AT = 1.0D;

    private final DigDamage damage = new DigDamage();
    /** Digs with the eyes in water are slower: known a few ticks later, on a modern server. Null elsewhere. */
    private WetDigs wet;
    private boolean ground = true;
    private boolean groundBefore = true;
    /** The client's blockHitDelay, as low as it can be. */
    private int delay;
    /** The current client tick may still deal damage (the break delay was over at its start). */
    private boolean slot = true;

    /** A FINISH at {@link #x}, {@link #y}, {@link #z} is timed; after an ABORT too (see {@link #restart}). */
    private boolean digging;
    /** {@link #digging} before the START whose target has not arrived yet. */
    private boolean diggingBefore;
    private boolean awaitingStart;
    private boolean awaitingFinish;
    /** Count the tick when it ends or FINISH arrives, after any effect update since the last flying. */
    private boolean damagePending;
    private int x;
    private int y;
    private int z;
    private int blockId;
    private int itemId;
    /**
     * The block was just broken here. With the button held a 1.14+ client goes on without a START if another one comes
     * to its place ({@link Protocols#keepsBrokenBlock}), from no damage and after the break delay.
     */
    private boolean again;
    /** {@link PlayerContext#clientPackets} of the last ABORT of a timed dig. */
    private long abortPacket = -1L;
    /** The START broke in on a dig ({@link #again} before it) that the client may go on with if its block breaks at once. */
    private boolean brokeIn;
    private boolean againBefore;
    /** A 1.9+ client's dig: damage ticks bounded by its swings since START. */
    private boolean modern;
    private long swingsAtStart;
    private int damageTicks;
    /** At the last {@link #pause}: {@link #damageTicks}, and the skipped ticks its damage took. */
    private int pausedTicks;
    private int pausedSkips;
    private int ticks;
    private int delayTicks;
    /** The held slot when the START's tick ended ({@link #SLOT_OPEN}: that tick is not over). */
    private int slotAfterStart;
    /** A client that skips ticks: those its breaks needed, and with those counted since the last break. */
    private final SkipClock kept = new SkipClock();
    private final SkipClock skips = new SkipClock();
    /** Skipped ticks counted since the last break: in its delay, and since the damage last started over. */
    private int delaySkips;
    private int digSkips;
    /** Flying packets of ticks that needed neither delay nor damage any more: so many skipped ticks were not needed. */
    private int spareTicks;
    private static final int SLOT_OPEN = -2;

    private final SubCheck a = sub(CheckType.FASTBREAK_A);
    private long judged;
    private double maxSpeed;

    public FastBreakChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.FASTBREAK_A);
    }

    /**
     * On a modern server: PredictionA's {@code eyes}, and how many of the client's ticks it has heard of by now. It has
     * to hear of each before this check.
     */
    public void setEyes(EyesInWater eyes, LongSupplier ticks) {
        wet = new WetDigs(eyes, ticks);
        damage.mayBeWet(wet);
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        if (awaitingFinish) {
            // Its target never came.
            broken(0);
        }
        awaitingFinish = false;
        if (wet != null) {
            wet.inTick();
        }
        if (action == ConnectionEvents.DIG_START) {
            boolean timed = !player.gameMode().possibly(GameModeTracker.CREATIVE);
            brokeIn = digging && !awaitingStart;
            if (brokeIn && abortPacket != player.clientPackets() - 1L) {
                pause(player, nanos); // it dug on without a START, or the ABORT was not this click's
            }
            againBefore = again;
            again = false;
            diggingBefore = timed && digging;
            digging = timed;
            awaitingStart = timed;
            modern = Protocols.newerThan18(player.protocol());
            restart(player);
            // A swing earlier in the START's tick counts as that tick's: 1.8.9 swings before START, 1.9+ after it, and
            // both swing once more after the tick's damage, so every order gives the START tick two.
            swingsAtStart = player.clicks().swings() - (player.clicks().swungThisTick() ? 1 : 0);
            if (modern && delay > 0) {
                // The ticks it may have run since the last flying packet spent the break delay first.
                spendDelay(player.skipsTicks() ? skips.mostAt(player, nanos) : 0);
                slot = slot || delay == 0;
            }
            // Only a fresh click (C0A before START) damages in the START tick; a 1.9+ client's swings come after START
            // and bound its damage ticks instead.
            damagePending = slot && (modern || player.clicks().swungThisTick());
        } else if (action == ConnectionEvents.DIG_ABORT) {
            digging &= !awaitingStart;
            awaitingStart = false;
            if (digging) {
                pause(player, nanos);
                abortPacket = player.clientPackets();
            }
            restart(player);
            // Back on the block from the next tick; a 26.3+ client's teleport ABORT comes before its tick's dig.
            damagePending = digging && modern && slot;
        } else if (action == ConnectionEvents.DIG_FINISH) {
            stop(player, nanos);
        }
    }

    /** The client leaves the block it digs, with what it had done by now: it may go on with it ({@link #resume}). */
    private void pause(PlayerContext player, long nanos) {
        if (player.skipsTicks() && Protocols.keepsBrokenBlock(player.protocol())) {
            // The ticks it may have run since the last flying packet; this one does not dig.
            damagePending = false;
            span(player, skips.mostAt(player, nanos), 1);
        }
        damage.pause();
        pausedTicks = damageTicks;
        pausedSkips = Math.max(0, delaySkips + digSkips - spareTicks) - Math.max(0, delaySkips - spareTicks);
    }

    /** From the START of a block that broke at once: its swing comes after it, and its tick does not dig. */
    private void resume(PlayerContext player) {
        damage.resume();
        damageTicks = pausedTicks;
        swingsAtStart = player.clicks().swings() - pausedTicks;
        digSkips = pausedSkips;
        skips.take(pausedSkips);
        damagePending = false;
    }

    /** The FINISH: the ticks up to it are in, and its target decides. */
    private void stop(PlayerContext player, long nanos) {
        // Swings ViaVersion dropped while a window the server opened was open do not bound the ticks: not judged.
        awaitingFinish = digging && !awaitingStart && !player.clicks().swingMayBeDropped();
        if (awaitingFinish) {
            if (modern) {
                // The ticks since the last flying packet up to this one: its own and those it may have skipped;
                // the FINISH's tick swings after it.
                span(player, player.skipsTicks() ? skips.mostAt(player, nanos) : 0, 0);
            } else if (damagePending) {
                damage(player, false);
            }
        }
        if (!awaitingFinish) {
            broken(0);
        }
        digging = false;
        awaitingStart = false;
        delay = BREAK_DELAY_TICKS;
        slot = false;
    }

    /** A break is over, and {@code needed} of the skipped ticks counted for it had to run: the next one starts there. */
    private void broken(int needed) {
        skips.giveBack(kept, needed);
        kept.copy(skips);
        delaySkips = 0;
        digSkips = 0;
        spareTicks = 0;
    }

    /** The break delay runs in the {@code most} ticks the client can have skipped too. */
    private void spendDelay(int most) {
        int spent = Math.min(delay, most);
        if (spent > 0) {
            skips.take(spent);
            delaySkips += spent;
            delay -= spent;
        }
    }

    /**
     * The damage starts over. A START does that, and an ABORT: {@code resetBlockRemoving} sets {@code curBlockDamageMP}
     * to 0 but keeps {@code currentBlock}, so with the button held the crosshair may come back to the same block and
     * {@code onPlayerDamageBlock} goes on from 0 without a new START. The server times a break from the START and
     * accepts it after an ABORT, so that FINISH is timed from the ABORT here.
     */
    private void restart(PlayerContext player) {
        // The skipped ticks of the dig given up do not count, nor those of the delay its flying packets covered.
        delaySkips = Math.max(0, delaySkips - spareTicks);
        digSkips = 0;
        spareTicks = 0;
        skips.giveBack(kept, delaySkips);
        // The first tick back on the block damages before its swing.
        swingsAtStart = player.clicks().swings() - 1;
        damageTicks = 0;
        damage.restart();
        ticks = 0;
        delayTicks = 0;
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (player.legacyClient() && blockId > 0 && blockId < 4096) {
            // A 1.7 client digs the block ViaRewind shows it (an iron trapdoor is a wooden one): its time is 1.7's.
            blockId = LegacyBlocks.map(blockId << 4) >>> 4;
        }
        if (player.digs().dug() != null) {
            blockId = player.digs().dug().block(); // a modern server's own number
        }
        if (awaitingStart) {
            awaitingStart = false;
            boolean timed = damage.start(player, blockId, itemId, efficiency, modern);
            if (Double.isInfinite(damage.base())) {
                // Broken at once: nothing to time. The server keeps the block it was digging before, so a FINISH for
                // that one still breaks it; the client dropped it (currentBlock's y is -1): no damage from here on. A
                // 1.14+ client did not: back on that block, it goes on from what it had done before this click.
                digging = diggingBefore;
                if (brokeIn && Protocols.keepsBrokenBlock(player.protocol())) {
                    resume(player);
                    again = againBefore;
                }
                return;
            }
            this.x = x;
            this.y = y;
            this.z = z;
            this.blockId = blockId;
            this.itemId = itemId;
            slotAfterStart = SLOT_OPEN;
            digging &= timed; // unknown or unbreakable: nothing to time
        } else if (awaitingFinish) {
            awaitingFinish = false;
            finished(player, x, y, z, blockId, itemId, efficiency);
        }
    }

    /** The block of the FINISH, as the START's: the last tick's damage is in. */
    private void finished(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (x != this.x || y != this.y || z != this.z || blockId != this.blockId && !again) {
            broken(0);
            return;
        }
        double finish = damage.finish(player, blockId, itemId, efficiency, modern);
        if (again) {
            this.blockId = blockId;
            this.itemId = itemId;
            if (finish > 0.0D && !Double.isInfinite(finish)) {
                judge(player, damage.withFinish(player, finish), LATE_TOOL_EPSILON, player.digs().dug());
            } else {
                broken(0);
            }
        } else if (finish > damage.base() && (slotAfterStart < 0 || slotAfterStart == player.hand().heldSlot())) {
            // The START's tick changed the slot after it (clickBlock does not sync the slot, onPlayerDamageBlock
            // does), or the main thread had not moved the item yet: the faster item counts for every tick. A slot
            // changed later does not: isHittingPosition compares the held item, so the client starts over.
            this.itemId = itemId;
            judge(player, damage.withFinish(player, finish), LATE_TOOL_EPSILON, player.digs().dug());
        } else {
            judge(player, damage.progress(), 0.0D, null);
        }
        if (Protocols.keepsBrokenBlock(player.protocol())) {
            restart(player);
            again = true;
            digging = true;
        }
    }

    /**
     * A 1.9+ client's ticks since the last flying packet: the first one as prepared then, up to {@code gap} skipped
     * ones more before it (the break delay first). A tick deals damage only while the ticks since START stay within the
     * swings since START less {@code spare}: every digging tick swings once after its damage or delay, and the START's tick once more
     * after a fresh click (none after a held button's START, which deals no damage), so at a tick's end the ticks
     * since START are at most the swings less 1 ({@code spare} 1); at FINISH, whose own swing follows it, the swings
     * ({@code spare} 0).
     */
    private void span(PlayerContext player, int gap, int spare) {
        if (damagePending) {
            boolean broken = damage.broken();
            if (!damageWithin(player, spare, gap > 0) || broken) {
                spareTicks++;
            }
        }
        if (gap == 0) {
            return;
        }
        int before = delay;
        spendDelay(gap);
        delayTicks += before - delay;
        int damaged = 0;
        // Out of swings, or broken already: more ticks change nothing.
        while (damaged < gap - (before - delay)) {
            boolean broken = damage.broken();
            if (!damageWithin(player, spare, true)) {
                break;
            }
            damaged++;
            digSkips += broken ? 0 : 1;
        }
        skips.take(damaged);
    }

    /** One 1.9+ damage tick if a swing since START is left for it; false once none is, or the block is broken. */
    private boolean damageWithin(PlayerContext player, int spare, boolean anytime) {
        if (damage.enough() || damageTicks + delayTicks >= player.clicks().swings() - swingsAtStart - spare) {
            return false;
        }
        damageTicks++;
        damage(player, anytime);
        return true;
    }

    private void damage(PlayerContext player, boolean anytime) {
        damage.tick(player, ground || groundBefore, anytime);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean skipping = player.skipsTicks();
        if (awaitingFinish) {
            awaitingFinish = false;
            broken(0);
        }
        int before = delaySkips + digSkips;
        if (player.clicks().swingMayBeDroppedInTick()) {
            digging = false;
        }
        if (digging && !awaitingStart) {
            if (modern) {
                span(player, skipping ? skips.most(player, nanos) : 0, 1);
            } else if (damagePending
                    && (player.clicks().attacksThisTick() == 0 || player.camera().cameraAwayThisTick())) {
                damage(player, false);
            }
        } else if (delay == 0) {
            spareTicks++;
        } else if (skipping) {
            // The break delay runs in ticks without a flying packet too.
            spendDelay(skips.most(player, nanos));
        }
        if (skipping) {
            skips.settle(player);
            kept.settle(player);
            damage.endTick(player);
        }
        groundBefore = ground;
        // The answer to a teleport says that it is off the ground, whatever it stands on; one that stands still says no more.
        ground = Protocols.newerThan18(player.protocol()) ? player.self().tickGround() : player.self().onGround();
        if (wet != null) {
            wet.inTick();
            for (WetDigs.Break dig = wet.next(); dig != null; dig = wet.next()) {
                judge(player, dig);
            }
        }
        // The next tick: the break delay goes first.
        if (delay > 0) {
            delay--;
            slot = false;
        } else {
            slot = true;
        }
        if (digging && !awaitingStart) {
            if (slotAfterStart == SLOT_OPEN) {
                slotAfterStart = player.hand().heldSlot();
            }
            ticks += 1 + delaySkips + digSkips - before;
            damagePending = slot;
            if (!slot) {
                delayTicks++;
            }
        }
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        damage.effect(player, effectId, amplifier);
    }

    /** {@code finish}: the block with the item at FINISH, if that one counts. */
    private void judge(PlayerContext player, double damage, double epsilon, DugBlock finish) {
        judged++;
        if (modern) {
            // The damage beyond 1 took ticks the break did not need.
            int spare = damage > 1.0D ? (int) ((damage - 1.0D) * this.damage.ticks() / damage) : 0;
            broken(Math.max(0, delaySkips + digSkips - spareTicks - spare));
        }
        CheckSettings s = settings(CheckType.FASTBREAK_A);
        if (!s.enabled) {
            return;
        }
        if (damage < (1.0D - epsilon) / (1.0D + s.margin)) {
            fail(player, s, ended(finish), damage, "");
        } else if (wet != null) {
            wet.broken(ended(finish));
        } else {
            a.pass(s);
        }
    }

    /** A break in time for dry eyes, now that it is known when they were in water. */
    private void judge(PlayerContext player, WetDigs.Break dig) {
        CheckSettings s = settings(CheckType.FASTBREAK_A);
        if (!s.enabled) {
            return;
        }
        if (dig.damage < (1.0D - LATE_TOOL_EPSILON) / (1.0D + s.margin)) {
            fail(player, s, dig, dig.damage, " in water");
        } else {
            a.pass(s);
        }
    }

    private WetDigs.Break ended(DugBlock finish) {
        WetDigs.Break dig = damage.end(finish);
        dig.x = x;
        dig.y = y;
        dig.z = z;
        dig.block = blockId;
        dig.item = itemId;
        dig.ticks = ticks;
        dig.delayTicks = delayTicks;
        return dig;
    }

    private void fail(PlayerContext player, CheckSettings s, WetDigs.Break dig, double damage, String where) {
        double speed = damage > 0.0D ? 1.0D / damage : Double.POSITIVE_INFINITY;
        maxSpeed = Math.max(maxSpeed, Math.min(speed, 100.0D));
        double weight = 1.0D + Math.min(1.0D, (speed - 1.0D) / FULL_WEIGHT_AT);
        String speedText = Double.isInfinite(speed) ? "no damage possible" : String.format("x%.2f", speed);
        a.failWeighted(player, s, sink, weight, Math.min(speed, 100.0D) - 1.0D, String.format(
                "block %d at %d,%d,%d with item %d broken after %d ticks%s (%d in the break delay): %.0f%% of "
                        + "its damage at most, %s vanilla speed", dig.block, dig.x, dig.y, dig.z, dig.item, dig.ticks,
                where, dig.delayTicks, 100.0D * damage, speedText));
    }

    /**
     * Network thread: the most levels of Haste the client may have now, the old and the new level until it answered a
     * change (a dig's START that may break its block at once, {@code BreakSpeed.mayBreakAtOnce}).
     */
    public int hasteLevel(PlayerContext player) {
        return damage.hasteLevel(player);
    }

    /** Breaks timed from START to FINISH on a known block. */
    public long judged() {
        return judged;
    }

    /** Fastest failed break, as a multiple of vanilla speed (capped at 100). */
    public double maxSpeed() {
        return maxSpeed;
    }
}
