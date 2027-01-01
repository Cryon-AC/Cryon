package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.Clicks;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/**
 * <b>KillAuraP</b>, the triggerbot trap: now and then, while the player clicks at nothing and looks past everybody, this
 * client alone is told of an invisible player right under its crosshair, for a quarter of a second
 * ({@link ConnectionEvents#serverDecoy}). Its own player sees nothing and hears nothing; a triggerbot asks the client what
 * the crosshair is on, and hits. {@link TrapDraws} weighs the hits against the lots that chose the moments. See
 * {@code docs/checks/killaura.md}.
 *
 * <p>Network thread; {@link #chance} may be read by any. O(players around) in a tick after a quiet time, else O(1); no
 * allocation.
 */
public final class TriggerTrapChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.DecoyListener, PlayerContext.DigListener, PlayerContext.PlaceListener,
        PlayerContext.ItemUseListener {

    /** How often a moment that fits is taken: with nobody hit lately, in a fight, and once something speaks. */
    private static final double PEACE = 1D / 200D;
    private static final double FIGHT = 1D / 40D;
    private static final double SUSPECT = 1D / 15D;
    /** A 1.9+ client may blink its attack indicator at one, so it sees fewer. */
    private static final double MODERN = 0.4D;
    /** A fight is over this many ticks after its last hit. */
    private static final int OVER = 600;
    /** KillAuraI's or KillAuraO's evidence that makes it come often: more than any hand's that was measured. */
    private static final double SUSPICIOUS = 5D;

    private final SubCheck check = sub(CheckType.KILLAURA_P);
    private final TrapDraws draws = new TrapDraws();
    private final TrapMoment moment = new TrapMoment();
    /** What the other triggerbot rules have against this player. */
    private final DoubleSupplier others;

    /** The chance of the lot for the next transaction: 0 while no moment fits. */
    private volatile double chance;
    private boolean pressed;
    private int sinceHit = OVER;

    /** The one shown last: its id, the transaction after it, the ticks the client has had it, and the last one before it went. */
    private int trapId = Integer.MIN_VALUE;
    private long with = Long.MAX_VALUE;
    private long goneAfter = -1L;
    private int age;
    private boolean hit;
    private long shown;

    public TriggerTrapChecks(Supplier<CheckConfig> config, ViolationSink sink, DoubleSupplier others) {
        super(config, sink, CheckType.KILLAURA_P);
        this.others = others;
    }

    // ---- the moment ---------------------------------------------------------------------------------------------------

    /** Any thread: the chance of this moment's lot, 0 if there is none. */
    public double chance() {
        return chance;
    }

    /**
     * Whether one may be shown right before the transaction that is written next, won by a lot of {@code drawn}: the moment
     * still fits, and the last one is gone.
     */
    public boolean fits(PlayerContext player, double drawn) {
        return drawn > 0D && chance >= drawn && goneAfter != Long.MAX_VALUE
                && player.latency().ackedSequence() > goneAfter;
    }

    /** The player walks towards the one that is out: it must go now. */
    public boolean nearing(PlayerContext player) {
        return moment.near(player);
    }

    /** Where the one shown last stands, 1/32 block: axis 0 to 2. */
    public int fixed(int axis) {
        return moment.fixed(axis);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        long acked = player.latency().ackedSequence();
        draws.tick(acked);
        age = acked >= with ? age + 1 : -1;
        Clicks clicks = player.clicks();
        sinceHit = clicks.attacksThisTick() > 0 ? 0 : Math.min(OVER, sinceHit + 1);
        if (hit || pressed || clicks.clicksThisTick() > 0 || clicks.leftClicksThisTick() > 0
                || clicks.attacksThisTick() > 0) {
            click(player, acked < with);
            moment.busy();
        }
        hit = false;
        pressed = false;
        chance = moment.fits(player) ? share(player) : 0D;
        moment.endTick(player);
    }

    private double share(PlayerContext player) {
        double share = draws.speaks() || others.getAsDouble() >= SUSPICIOUS ? SUSPECT
                : sinceHit < OVER ? FIGHT : PEACE;
        return share == SUSPECT || !Protocols.newerThan18(player.protocol()) ? share : share * MODERN;
    }

    // ---- what it is shown, and what it does ------------------------------------------------------------------------------

    @Override
    public void onDecoy(PlayerContext player, int action, int decoyId, int realId, int value, long nanos) {
        long sent = player.latency().sentSequence();
        if (action == ConnectionEvents.DECOY_LOT) {
            draws.lot(sent + 1L, chance);
        } else if (action == ConnectionEvents.DECOY_UNSEEN) {
            moment.aim(player);
            trapId = decoyId;
            with = sent + 1L;
            goneAfter = Long.MAX_VALUE;
            age = -1;
            shown++;
            player.decoys().onSpawn(decoyId, fixed(0), fixed(1), fixed(2), sent);
        } else if (action == ConnectionEvents.DECOY_GONE && decoyId == trapId && goneAfter == Long.MAX_VALUE) {
            goneAfter = sent;
            player.decoys().onDestroy(decoyId, sent);
        }
    }

    @Override
    public void onDecoyHit(PlayerContext player, int decoyId, AttackResult pick, double excess, long nanos) {
        hit |= decoyId == trapId;
    }

    @Override
    public void onDecoyLook(PlayerContext player, int decoyId, AttackResult pick, long nanos) {
    }

    private void click(PlayerContext player, boolean early) {
        if (!moment.past()) {
            // At somebody, shown or not: that says nothing about the lots.
            draws.skip();
            return;
        }
        int says = draws.click(!hit ? -1 : early ? 0 : age, hit && early);
        check.judged++;
        if (says > 0) {
            check.failWeighted(player, draws.evidence(), 2D, String.format("hit %d invisible players in the moment they"
                    + " came under the crosshair, and clicked %d times at nothing", draws.taken(), draws.others()));
        } else if (says < 0) {
            check.pass();
        }
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        pressed |= action == ConnectionEvents.DIG_START;
        moment.busy();
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        moment.busy();
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        moment.busy();
    }

    /** Shown so far. */
    public long shown() {
        return shown;
    }

    /** What speaks against a hand so far, in the units of {@link com.rajozost.anticheat.core.check.Evidence}. */
    public double evidence() {
        return draws.evidence();
    }
}
