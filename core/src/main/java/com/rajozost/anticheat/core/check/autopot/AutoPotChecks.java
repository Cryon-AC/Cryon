package com.rajozost.anticheat.core.check.autopot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.TickSpans;

import java.util.function.Supplier;

/**
 * AutoPotA-C: silent slot switches and silent rotations around an item use. See
 * {@code docs/checks/autopot.md}.
 *
 * <ul>
 *   <li><b>AutoPotA</b> (order): a {@code C09} slot change or a {@code C07} drop after a {@code C08} or {@code C02}
 *       in the same client tick. {@code Minecraft.runTick} reads the hotbar keys, the scroll wheel and the drop key
 *       before it runs the attack and use loops, and {@code syncCurrentPlayItem} sends {@code C09} before the
 *       {@code C08}/{@code C02} that needs it; a slot picked later in the tick (pick block) is sent by the next
 *       tick's {@code updateController}, after this tick's flying packet. So a 1.8.9 client never switches or drops
 *       after using or attacking in one tick. AutoPot/AutoSoup/AutoPearl switch to the item, use it and switch back
 *       (or drop the bowl) in one tick. Exact; one failure per tick, weight 2, the second is confirmed. 0 of 18,368
 *       such ticks in all traces.</li>
 *   <li><b>AutoPotB</b> (silent rotation): an item use ({@code C08} face 255) sent after a tick whose rotation jumped
 *       {@value #MIN_JUMP_DEGREES} degrees or more from the tick before, and the next tick's rotation is back within
 *       {@code margin} degrees of that earlier one. The use aims with the jumped rotation (the server uses the last
 *       flying packet's), the camera never went there. A hand that flicks down and back in two ticks lands somewhere
 *       else. A failure weighs 2, the second is confirmed. 0 of 1,111 uses in all
 *       traces.</li>
 * </ul>
 * <b>AutoPotC</b> (reaction, long-term): the first heal ({@value #SOUP} soup, or a healing potion, splash or not:
 * {@code 373} with potion type {@value #HEALING_TYPE}) after each health drop ({@code S06} lower than the last), if it
 * came within {@value #REACTION_WINDOW} client ticks of the earliest tick the client may have handled that
 * {@code S06} (the tick the transaction written before it was answered). Within {@value #REFLEX_TICKS} ticks (at most
 * ~150 ms, also for the earliest handling) is a reflex no hand makes: a heal timed to a hit is a reaction of 200 ms or
 * more, a heal not timed to it lands that close only by chance (about 3 in 10 when hits come every 10 ticks). The
 * counts of earlier sessions come from the long-term profile ({@link #setLongTermHeals}); once
 * {@value #LONG_TERM_MIN} heals are known, every {@value #LONG_TERM_STEP} new ones judge the reflex share against
 * {@code margin}. Only judges in a session with heals, so a stored share never alerts on its own.
 *
 * <p>Not judged while the camera may be on another entity (ticks are not delimited), while the client may have applied a
 * server rotation, or in creative/spectator. O(1) per packet, no allocation unless it reports.
 *
 * <p>1.9+ clients (ViaVersion): {@code handleKeybinds} keeps 1.8.9's order (hotbar keys and drop before the attack and
 * use loops; {@code ensureHasSentCarriedItem} sends the slot before the use; a 1.13+ scroll is sent by the next tick's
 * {@code MultiPlayerGameMode.tick}), and the slot ViaVersion picks for a 1.21.4+ pick-block is set by the server, not
 * sent by the client. A client that skips idle ticks ({@link PlayerContext#skipsTicks}, 1.9-1.21.1) may send no flying
 * packet for a tick, so a span between two of them can hold the next tick's slot change: AutoPotA judges only spans
 * proven one tick, AutoPotB only a use whose span and the jump's span are proven one tick ({@link TickSpans}; a slower
 * flick down and back can share a longer span). AutoPotC counts the most ticks each span may hold
 * ({@link PlayerContext#skippedBeforeTick}), so a heal is never counted closer to the drop than it was.
 *
 * <p>1.17+ clients aim a use with its own rotation ({@link PlayerContext.UseRotationListener}): the camera's in the key
 * handling. Nothing turns the camera between that and the tick's movement packet, and {@code LocalPlayer.sendPosition}
 * sends every changed rotation, so a use that turned from the last rotation is followed by a flying packet with exactly
 * the use's rotation. AutoPotB fails any other one (exact, no {@code margin}), at any angle. Riding (a boat turns its
 * passenger after the keys) and {@value #FORCED_GRACE_TICKS} ticks after a server rotation are not judged.
 */
public final class AutoPotChecks implements PlayerContext.FlagListener, PlayerContext.PlaceListener,
        PlayerContext.DigListener, PlayerContext.TickListener, PlayerContext.HealthListener,
        PlayerContext.UseRotationListener {

    static final float MIN_JUMP_DEGREES = 20.0F;
    /** AutoPotB, 1.17+: ticks after a server rotation a use is not judged (the client may still load chunks). */
    static final int FORCED_GRACE_TICKS = 20;
    /**
     * AutoPotB, 1.21+: uses in a row that came with a rotation before one is judged. ViaVersion writes it before every
     * use unless {@code fix-1_21-placement-rotation} is off; then only a turn sent at an unchanged position looks like it.
     */
    static final int ROTATED_USES = 4;

    /** AutoPotC: mushroom stew. */
    static final int SOUP = 282;
    static final int POTION = 373;
    /** AutoPotC: the potion type (damage value bits 0-3) of Instant Health. */
    static final int HEALING_TYPE = 5;
    /** AutoPotC: a heal this many client ticks or fewer after the drop could be handled is a reflex. */
    static final int REFLEX_TICKS = 2;
    /** AutoPotC: a heal later than this after the drop is not timed to it and not counted. */
    static final int REACTION_WINDOW = 20;
    /** AutoPotC: heals over all sessions before the share is judged. */
    public static final long LONG_TERM_MIN = 40;
    /** AutoPotC: the share is judged every this many heals of all sessions. */
    static final long LONG_TERM_STEP = 10;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck order = new SubCheck(CheckType.AUTOPOT_A);
    private final SubCheck rotation = new SubCheck(CheckType.AUTOPOT_B);
    private final SubCheck reaction = new SubCheck(CheckType.AUTOPOT_C);
    private final TickSpans spans = new TickSpans();

    private static final String[] USES = {null, "attack", "item use", "block click"};
    private static final String[] AFTERS = {null, "slot change", "item drop", "stack drop"};

    // AutoPotA: the first use or attack of this tick (index into USES), and what came after it (AFTERS).
    private int usedThisTick;
    private int afterUse;
    private int afterSlot = -1;
    private long ticksJudged;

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
    private boolean useTurned;
    private float useYaw;
    private float usePitch;
    /** The rotation sent before the use's. */
    private float fromYaw;
    private float fromPitch;
    /** The next rotation must be {@link #useYaw}/{@link #usePitch}. */
    private boolean useOpen;
    private int rotatedUses;
    private int ticksSinceForced;

    // AutoPotC: the last health drop (transaction written before its S06, earliest client tick it was handled).
    private float lastHealth = Float.NaN;
    private long dropSeq = -1;
    private long dropTick = -1;
    private long ticks;
    private long heals;
    private long reflexHeals;
    private volatile long priorHeals;
    private volatile long priorReflexHeals;

    public AutoPotChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.ATTACK) {
            used(1);
        } else if (cause == PlayerContext.FlagCause.USE_ITEM) {
            used(2);
            useAfterLast = true;
            useWithRotation(player);
            if (heal(player.usedItemId(), player.usedItemData())) {
                healed(player);
            }
        } else if (cause == PlayerContext.FlagCause.HELD_ITEM) {
            if (after(1)) {
                afterSlot = player.heldSlot();
            }
        }
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        used(3);
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        if (action == ConnectionEvents.DIG_DROP_ITEM || action == ConnectionEvents.DIG_DROP_STACK) {
            after(action == ConnectionEvents.DIG_DROP_STACK ? 3 : 2);
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
    }

    // ---- AutoPotB, 1.17+: the use's own rotation -------------------------------------------------------------------

    @Override
    public void onUseRotation(PlayerContext player, long nanos, float yaw, float pitch) {
        useTurned = rotationKnown && (yaw != lastYaw || pitch != lastPitch);
        fromYaw = lastYaw;
        fromPitch = lastPitch;
        useRotated = true;
        // A second use in the tick, or the tick's own packet if it was taken for one: the turn is not judged twice.
        useOpen = false;
        lastYaw = useYaw = yaw;
        lastPitch = usePitch = pitch;
        rotationKnown = true;
    }

    private void useWithRotation(PlayerContext player) {
        if (!useRotated) {
            rotatedUses = 0;
            useOpen = false;
            return;
        }
        useRotated = false;
        rotatedUses = Math.min(ROTATED_USES, rotatedUses + 1);
        useOpen = useTurned && (rotatedUses == ROTATED_USES || !Protocols.useCarriesRotation(player.protocol()));
    }

    /** The first flying packet after a use that turned: in vanilla it has the use's rotation. */
    private void judgeUseRotation(PlayerContext player, float yaw, float pitch, boolean skip, boolean forced) {
        ticksSinceForced = forced ? 0 : Math.min(FORCED_GRACE_TICKS, ticksSinceForced + 1);
        if (useOpen && player.skipsTicks() && player.tickStatusOnly()) {
            // The translator's idle filler, which may come between any two packets: the client's own is still to come.
            return;
        }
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
        rotationKnown = true;
        if (!judged) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.AUTOPOT_B);
        if (!s.enabled) {
            return;
        }
        usesJudged++;
        if (yaw != useYaw || pitch != usePitch) {
            rotation.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, String.format("used an item at %.1f/%.1f, but the"
                    + " tick ended at %.1f/%.1f (%.2f degrees away)", useYaw, usePitch, yaw, pitch,
                    distance(useYaw, usePitch, yaw, pitch)));
        }
    }

    private void used(int what) {
        if (usedThisTick == 0) {
            usedThisTick = what;
        }
    }

    private boolean after(int what) {
        if (usedThisTick != 0 && afterUse == 0) {
            afterUse = what;
            return true;
        }
        return false;
    }

    // ---- AutoPotC: heal reaction over all sessions ------------------------------------------------------------------

    static boolean heal(int itemId, int data) {
        return itemId == SOUP || itemId == POTION && (data & 0xF) == HEALING_TYPE;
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
        if (dropTick < 0 || since > REACTION_WINDOW || player.cameraAwayThisTick()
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
        CheckSettings s = config.get().get(CheckType.AUTOPOT_C);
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
        ticks += player.skipsTicks() ? 1 + player.skippedBeforeTick() : 1;
        boolean oneTick = spans.next(player);
        boolean skip = player.cameraAwayThisTick() || player.gameMode().possibly(GameModeTracker.CREATIVE)
                || player.gameMode().possibly(GameModeTracker.SPECTATOR);
        judgeOrder(player, skip || !oneTick);
        judgeRotation(player, skip, oneTick);
    }

    private void judgeOrder(PlayerContext player, boolean skip) {
        int used = usedThisTick;
        int after = afterUse;
        usedThisTick = 0;
        afterUse = 0;
        if (used == 0 || skip) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.AUTOPOT_A);
        if (!s.enabled) {
            return;
        }
        ticksJudged++;
        if (after != 0) {
            order.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, AFTERS[after] + (after == 1 ? " to " + afterSlot : "")
                    + " after an " + USES[used] + " in the same tick");
        } else {
            order.pass(s);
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
            CheckSettings s = config.get().get(CheckType.AUTOPOT_B);
            if (s.enabled) {
                usesJudged++;
                float jump = distance(yaw1, pitch1, yaw0, pitch0);
                float back = distance(yaw, pitch, yaw0, pitch0);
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
        have1 = true;
        yaw1 = yaw;
        pitch1 = pitch;
        forcedLast = forced;
    }

    /** Largest of the pitch change and the yaw change (wrapped to -180..180), degrees. */
    public static float distance(float yawA, float pitchA, float yawB, float pitchB) {
        float dYaw = (yawA - yawB) % 360.0F;
        if (dYaw > 180.0F) {
            dYaw -= 360.0F;
        } else if (dYaw < -180.0F) {
            dYaw += 360.0F;
        }
        return Math.max(Math.abs(dYaw), Math.abs(pitchA - pitchB));
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.AUTOPOT_A || type == CheckType.AUTOPOT_B || type == CheckType.AUTOPOT_C;
    }

    /** Ticks with a use or attack judged by AutoPotA. */
    public long ticksJudged() {
        return ticksJudged;
    }

    /** Item uses judged by AutoPotB. */
    public long usesJudged() {
        return usesJudged;
    }

    public long failures(CheckType type) {
        return sub(type).failures();
    }

    public int violations(CheckType type) {
        return sub(type).violations();
    }

    public double buffer(CheckType type) {
        return sub(type).buffer();
    }

    private SubCheck sub(CheckType type) {
        return type == CheckType.AUTOPOT_A ? order : type == CheckType.AUTOPOT_B ? rotation : reaction;
    }
}
