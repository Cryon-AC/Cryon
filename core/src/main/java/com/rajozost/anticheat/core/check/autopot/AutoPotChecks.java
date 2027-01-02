package com.rajozost.anticheat.core.check.autopot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.util.Angles;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.TickSpans;

import java.util.function.Supplier;

/**
 * Silent rotations around an item use ({@link ThrowLook} over any ticks) and heals timed to the damage, exact per client tick. Measurements and the client's order of
 * keys, uses and slot packets: {@code docs/checks/autopot.md}.
 */
public final class AutoPotChecks extends CheckFamily implements PlayerContext.FlagListener,
        PlayerContext.TickListener, PlayerContext.HealthListener, PlayerContext.UseRotationListener {

    static final float MIN_JUMP_DEGREES = 20.0F;
    /** AutoPotB, 1.17+: ticks after a server rotation a use is not judged (the client may still load chunks). */
    static final int FORCED_GRACE_TICKS = 20;
    /**
     * AutoPotB, 1.21+: uses in a row that came with a rotation before one is judged. ViaVersion writes it before every
     * use unless {@code fix-1_21-placement-rotation} is off; then only a turn sent at an unchanged position looks like it.
     * A 1.21+ server reads it in the use itself, of either hand.
     */
    static final int ROTATED_USES = 4;

    /** AutoPotC: mushroom stew. */
    static final int SOUP = 282;
    static final int POTION = 373;
    /** The data bit of a splash potion, and the items of their own from 1.9 on. */
    static final int SPLASH = 0x4000;
    static final int SPLASH_POTION = 438;
    static final int LINGERING_POTION = 441;
    static final int PEARL = 368;
    static final int WATER_BUCKET = 326;
    static final int EXPERIENCE_BOTTLE = 384;
    /** AutoPotC: the potion type (damage value bits 0-3) of Instant Health. */
    static final int HEALING_TYPE = 5;
    /** AutoPotC: meals of a fight, golden apples and player heads (UHC and kit servers). */
    static final int GOLDEN_APPLE = 322;
    static final int SKULL = 397;
    static final int PLAYER_HEAD = 3;
    /** AutoPotC: a heal this many client ticks or fewer after the drop could be handled is a reflex. */
    static final int REFLEX_TICKS = 2;
    /** AutoPotC: a heal later than this after the drop is not timed to it and not counted. */
    static final int REACTION_WINDOW = 20;
    /** AutoPotC: heals over all sessions before the share is judged. */
    public static final long LONG_TERM_MIN = 40;
    /** AutoPotC: the share is judged every this many heals of all sessions. */
    static final long LONG_TERM_STEP = 10;

    private final SubCheck rotation = sub(CheckType.AUTOPOT_B);
    private final SubCheck reaction = sub(CheckType.AUTOPOT_C);
    private final SubCheck look = sub(CheckType.AUTOPOT_D);
    private final TickSpans spans = new TickSpans();
    private final ThrowLook throwLook = new ThrowLook();
    /** AutoPotD: an item was thrown since the last flying packet. */
    private boolean threw;

    // AutoPotB: rotations of the last two ticks and whether an item use followed the last one.
    private boolean have0;
    private boolean have1;
    private float yaw0;
    private float pitch0;
    private float yaw1;
    private float pitch1;
    private boolean useAfterLast;
    private boolean forcedLast;
    /** The span that ended with the last tick (the jump's) was proven one tick. */
    private boolean oneTickLast;
    private long usesJudged;

    // AutoPotB, 1.17+: the rotation of the use packet itself, and the one sent before it.
    private boolean rotationKnown;
    private float lastYaw;
    private float lastPitch;
    /** A use rotation came and its use has not yet. */
    private boolean useRotated;
    /**
     * The tick must end with that rotation: it turned, so the tick has to send it, or the client reports the end of each
     * tick, so the next flying packet is the tick's own.
     */
    private boolean useBinds;
    private float useYaw;
    private float usePitch;
    /** The rotation sent before the use's. */
    private float fromYaw;
    private float fromPitch;
    /** The next rotation must be {@link #useYaw}/{@link #usePitch}. */
    private boolean useOpen;
    /** Two uses of one tick turned to different rotations. */
    private boolean useSplit;
    private int rotatedUses;
    private int ticksSinceForced;

    // AutoPotC: the last health drop (transaction written before its S06, earliest client tick it was handled).
    private float lastHealth = Float.NaN;
    private long dropSeq = -1;
    private long dropTick = -1;
    private long ticks;
    /** The slot of the last meal while it stays in hand, or -1. */
    private int mealSlot = -1;
    private long heals;
    private long reflexHeals;
    private volatile long priorHeals;
    private volatile long priorReflexHeals;

    public AutoPotChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.AUTOPOT_B, CheckType.AUTOPOT_C, CheckType.AUTOPOT_D);
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.USE_ITEM) {
            useAfterLast = true;
            useWithRotation(player);
            int item = player.hand().usedItemId();
            int data = player.hand().usedItemData();
            threw |= thrown(item, data);
            if (heal(item, data) || meal(item, data) && mealStarts(player)) {
                healed(player);
            }
        }
    }

    // ---- AutoPotB, 1.17+: the use's own rotation -------------------------------------------------------------------

    @Override
    public void onUseRotation(PlayerContext player, long nanos, float yaw, float pitch) {
        boolean turned = rotationKnown && (yaw != lastYaw || pitch != lastPitch);
        useBinds = turned || rotationKnown && player.ends().read();
        if (Protocols.useNamesRotation(player.protocol(), player.serverProtocol())) {
            namedRotation(yaw, pitch, turned);
            return;
        }
        fromYaw = lastYaw;
        fromPitch = lastPitch;
        useRotated = true;
        // A second use in the tick, or the tick's own packet if it was taken for one: the turn is not judged twice.
        useOpen = false;
        lastYaw = useYaw = yaw;
        lastPitch = usePitch = pitch;
        rotationKnown = true;
    }

    /** One of a use-item packet's own: nothing else may stand for it, and all of one tick are the same. */
    private void namedRotation(float yaw, float pitch, boolean turned) {
        if (!useOpen) {
            fromYaw = lastYaw;
            fromPitch = lastPitch;
        }
        useSplit |= useOpen && turned;
        useOpen |= useBinds;
        lastYaw = useYaw = yaw;
        lastPitch = usePitch = pitch;
        rotationKnown = true;
    }

    private void useWithRotation(PlayerContext player) {
        if (Protocols.useNamesRotation(player.protocol(), player.serverProtocol())) {
            return;
        }
        if (!useRotated) {
            rotatedUses = 0;
            useOpen = false;
            return;
        }
        useRotated = false;
        rotatedUses = Math.min(ROTATED_USES, rotatedUses + 1);
        useOpen = useBinds && (rotatedUses == ROTATED_USES || !Protocols.useCarriesRotation(player.protocol()));
    }

    /** The first flying packet after a use that turned: in vanilla it has the use's rotation. */
    private void judgeUseRotation(PlayerContext player, float yaw, float pitch, boolean skip, boolean forced) {
        ticksSinceForced = forced ? 0 : Math.min(FORCED_GRACE_TICKS, ticksSinceForced + 1);
        if (useOpen && player.skipsTicks() && player.tickStatusOnly()) {
            // The translator's idle filler, which may come between any two packets: the client's own is still to come.
            return;
        }
        boolean split = useSplit;
        useSplit = false;
        boolean judged = useOpen && !skip && ticksSinceForced == FORCED_GRACE_TICKS && !player.selfPossiblyRiding();
        if (useOpen && !player.tickHadLook()) {
            // The tick kept the rotation from before the use.
            yaw = fromYaw;
            pitch = fromPitch;
        }
        useOpen = false;
        useRotated = false;
        lastYaw = yaw;
        lastPitch = pitch;
        rotationKnown = player.self().hasLook();
        if (!judged) {
            return;
        }
        CheckSettings s = settings(CheckType.AUTOPOT_B);
        if (!s.enabled) {
            return;
        }
        usesJudged++;
        if (split || yaw != useYaw || pitch != usePitch) {
            rotation.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, String.format("used an item at %.1f/%.1f, but the"
                    + " tick ended at %.1f/%.1f (%.2f degrees away)", useYaw, usePitch, yaw, pitch,
                    Angles.distance(useYaw, usePitch, yaw, pitch)));
        }
    }

    // ---- AutoPotC: heal reaction over all sessions ------------------------------------------------------------------

    static boolean heal(int itemId, int data) {
        return itemId == SOUP || (itemId == POTION || itemId == SPLASH_POTION) && (data & 0xF) == HEALING_TYPE;
    }

    static boolean meal(int itemId, int data) {
        return itemId == GOLDEN_APPLE || itemId == SKULL && data == PLAYER_HEAD;
    }

    /**
     * Only the first use after the item came to hand: a use button held down starts the next meal by itself, also right
     * after a hit where a plugin resends the inventory and so ends the one before.
     */
    private boolean mealStarts(PlayerContext player) {
        int slot = player.hand().heldSlot();
        boolean starts = slot < 0 || slot != mealSlot;
        mealSlot = slot;
        return starts;
    }

    @Override
    public void onHealth(PlayerContext player, float health, int food, long nanos) {
        float previous = lastHealth;
        lastHealth = health;
        if (health <= 0.0F) {
            dropSeq = -1;
            dropTick = -1;
        } else if (health < previous) {
            dropSeq = player.latency().sentSequence();
            dropTick = -1;
        }
    }

    /** The client may have handled the last drop's S06 from the open tick on. */
    private void noteDropHandled(PlayerContext player) {
        if (dropSeq >= 0 && dropTick < 0 && player.latency().ackedSequence() >= dropSeq) {
            dropTick = ticks;
        }
    }

    private void healed(PlayerContext player) {
        noteDropHandled(player);
        long since = ticks - dropTick;
        if (dropTick < 0 || since > REACTION_WINDOW || player.camera().cameraAwayThisTick()
                || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        // Only the first heal after each drop: the next ones follow the first, not the hit.
        dropSeq = -1;
        dropTick = -1;
        heals++;
        if (since <= REFLEX_TICKS) {
            reflexHeals++;
        }
        long total = priorHeals + heals;
        if (total % LONG_TERM_STEP != 0 || total < LONG_TERM_MIN) {
            return;
        }
        CheckSettings s = settings(CheckType.AUTOPOT_C);
        if (!s.enabled) {
            return;
        }
        long reflex = priorReflexHeals + reflexHeals;
        double share = (double) reflex / total;
        if (share > s.margin) {
            double weight = 1.0D + Math.min(1.0D, (share - s.margin) / Math.max(1e-9, 1.0D - s.margin));
            reaction.failWeighted(player, s, sink, weight, share - s.margin, String.format(
                    "%.0f%% of %d heals (all sessions) came within %d ticks of the damage; this session %d of %d",
                    share * 100.0D, total, REFLEX_TICKS, reflexHeals, heals));
        } else {
            reaction.pass(s);
        }
    }

    /** AutoPotC: the heals and reflex heals of the player's earlier sessions (long-term profile). */
    public void setLongTermHeals(long healCount, long reflexCount) {
        priorHeals = Math.max(0L, healCount);
        priorReflexHeals = Math.max(0L, Math.min(reflexCount, healCount));
    }

    /** AutoPotC: heals timed to a health drop in this session. */
    public long heals() {
        return heals;
    }

    /** AutoPotC: of {@link #heals()}, those within {@link #REFLEX_TICKS} ticks. */
    public long reflexHeals() {
        return reflexHeals;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        noteDropHandled(player);
        if (player.hand().heldSlot() != mealSlot) {
            mealSlot = -1;
        }
        ticks += player.skipsTicks() ? 1 + player.spans().skippedBeforeTick() : 1;
        boolean oneTick = spans.next(player);
        boolean skip = player.camera().cameraAwayThisTick() || player.gameMode().possibly(GameModeTracker.CREATIVE)
                || player.gameMode().possibly(GameModeTracker.SPECTATOR);
        judgeRotation(player, skip, oneTick);
        judgeLook(player, skip, nanos);
    }

    // ---- AutoPotD: the look around a throw --------------------------------------------------------------------------

    /** Items a module looks away for: thrown at the ground, or a bucket emptied on it. */
    static boolean thrown(int itemId, int data) {
        return itemId == POTION && (data & SPLASH) != 0 || itemId == LINGERING_POTION || itemId == SPLASH_POTION
                || itemId == PEARL || itemId == WATER_BUCKET || itemId == EXPERIENCE_BOTTLE
                || itemId == ConnectionEvents.ITEM_WIND_CHARGE;
    }

    private void judgeLook(PlayerContext player, boolean skip, long nanos) {
        CheckSettings s = settings(CheckType.AUTOPOT_D);
        boolean unknown = skip || player.rotationForcedThisTick() || !player.selfCertainlyNotRiding()
                || !player.self().hasLook();
        int result = throwLook.tick(nanos, player.self().yaw(), player.self().pitch(), threw, unknown,
                s.margin);
        threw = false;
        if (result < 0) {
            look.pass(s);
        } else if (result > 0 && s.enabled) {
            look.fail(player, s, sink, 1.0D, throwLook.detail());
        }
    }

    private void judgeRotation(PlayerContext player, boolean skip, boolean oneTick) {
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        boolean forced = player.rotationForcedThisTick();
        judgeUseRotation(player, yaw, pitch, skip, forced);
        boolean spansOneTick = oneTick && oneTickLast;
        oneTickLast = oneTick;
        if (useAfterLast && have0 && have1 && !skip && !forced && !forcedLast && spansOneTick) {
            CheckSettings s = settings(CheckType.AUTOPOT_B);
            if (s.enabled) {
                usesJudged++;
                float jump = Angles.distance(yaw1, pitch1, yaw0, pitch0);
                float back = Angles.distance(yaw, pitch, yaw0, pitch0);
                if (jump >= MIN_JUMP_DEGREES && back <= s.margin) {
                    rotation.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, String.format("turned %.1f degrees for an item use (pitch"
                            + " %.1f -> %.1f) and %.2f degrees from where it was the tick after", jump, pitch0, pitch1,
                            back));
                } else if (jump >= MIN_JUMP_DEGREES) {
                    rotation.pass(s);
                }
            }
        }
        useAfterLast = false;
        have0 = have1 && !forced;
        yaw0 = yaw1;
        pitch0 = pitch1;
        have1 = player.self().hasLook();
        yaw1 = yaw;
        pitch1 = pitch;
        forcedLast = forced;
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** Throws judged by AutoPotD. */
    public long throwsJudged() {
        return throwLook.judged();
    }

    /** AutoPotD: what speaks against a hand, reported from {@code Evidence.FIRST} on. */
    public double lookEvidence() {
        return throwLook.evidence();
    }

    /** Item uses judged by AutoPotB. */
    public long usesJudged() {
        return usesJudged;
    }
}
