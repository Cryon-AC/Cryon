package com.rajozost.anticheat.core.check.autopot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * AutoPotA and AutoPotB: silent slot switches and silent rotations around an item use. See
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
 * Not judged while the camera may be on another entity (ticks are not delimited), while the client may have applied a
 * server rotation, or in creative/spectator. O(1) per packet, no allocation unless it reports.
 */
public final class AutoPotChecks implements PlayerContext.FlagListener, PlayerContext.PlaceListener,
        PlayerContext.DigListener, PlayerContext.TickListener {

    static final float MIN_JUMP_DEGREES = 20.0F;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck order = new SubCheck(CheckType.AUTOPOT_A);
    private final SubCheck rotation = new SubCheck(CheckType.AUTOPOT_B);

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
    private long usesJudged;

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

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean skip = player.cameraAwayThisTick() || player.gameMode().possibly(GameModeTracker.CREATIVE)
                || player.gameMode().possibly(GameModeTracker.SPECTATOR);
        judgeOrder(player, skip);
        judgeRotation(player, skip);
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

    private void judgeRotation(PlayerContext player, boolean skip) {
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        boolean forced = player.rotationForcedThisTick();
        if (useAfterLast && have0 && have1 && !skip && !forced && !forcedLast) {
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
        return type == CheckType.AUTOPOT_A || type == CheckType.AUTOPOT_B;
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
        return type == CheckType.AUTOPOT_A ? order : rotation;
    }
}
