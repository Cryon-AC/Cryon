package com.rajozost.anticheat.core.check.fastbow;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.TickSpans;

import java.util.function.Supplier;

/**
 * FastBowB (silent bow aimbot): a bow release after a tick whose rotation jumped {@value #MIN_JUMP_DEGREES} degrees
 * or more from the tick before, and the release tick's rotation is back within {@code margin} degrees of that earlier
 * one (raw yaw, not wrapped). {@code runTick} sends the {@code C07} before the tick's flying packet, so the server shoots the arrow with the
 * previous flying packet's rotation: the jumped one, where the camera never was. Same rule as AutoPotB, for the
 * release. Not judged while the camera may be on another entity, after a server rotation, or in creative/spectator.
 * O(1), no allocation unless it reports. See {@code docs/checks/fastbow.md}.
 *
 * <p>1.9+ clients (ViaVersion) release the bow from {@code handleKeybinds} before the tick's movement packet, as 1.8.9.
 * A client that skips idle ticks
 * ({@link PlayerContext#skipsTicks}, 1.9-1.21.1) may send no flying packet for a tick: FastBowB judges a release only
 * when its span and the jump's span are proven one tick ({@link TickSpans}), as AutoPotB.
 */
public final class FastBowChecks implements PlayerContext.ItemUseListener, PlayerContext.TickListener,
        PlayerContext.FlagListener {

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    static final float MIN_JUMP_DEGREES = 20.0F;

    private final SubCheck aim = new SubCheck(CheckType.FASTBOW_B);

    private boolean drawing;

    // FastBowB: rotations of the last two ticks and whether a bow release followed the last one.
    private boolean have0;
    private boolean have1;
    private float yaw0;
    private float pitch0;
    private float yaw1;
    private float pitch1;
    private boolean releaseAfterLast;
    private boolean forcedLast;
    /** The span that ended with the last tick (the jump's) was proven one tick. */
    private boolean oneTickLast;
    private final TickSpans spans = new TickSpans();
    private long releasesJudged;

    public FastBowChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        drawing = kind == ConnectionEvents.USE_BOW;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        judgeAim(player);
    }

    private void judgeAim(PlayerContext player) {
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        boolean forced = player.rotationForcedThisTick();
        boolean oneTick = spans.next(player);
        boolean spansOneTick = oneTick && oneTickLast;
        oneTickLast = oneTick;
        if (releaseAfterLast && have0 && have1 && !forced && !forcedLast && spansOneTick
                && !player.cameraAwayThisTick()
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            CheckSettings s = config.get().get(CheckType.FASTBOW_B);
            if (s.enabled) {
                releasesJudged++;
                float jump = AutoPotChecks.distance(yaw1, pitch1, yaw0, pitch0);
                if (jump >= MIN_JUMP_DEGREES) {
                    // The return is measured on the raw yaw: the client's yaw is never wrapped, so a camera that
                    // spins 180 degrees per tick lands 360 away, not back.
                    float back = Math.max(Math.abs(yaw - yaw0), Math.abs(pitch - pitch0));
                    if (back <= s.margin) {
                        aim.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, String.format("turned %.1f degrees for a"
                                + " bow release (yaw %.1f -> %.1f, pitch %.1f -> %.1f) and %.2f degrees from where it"
                                + " was the tick after", jump, yaw0, yaw1, pitch0, pitch1, back));
                    } else {
                        aim.pass(s);
                    }
                }
            }
        }
        releaseAfterLast = false;
        have0 = have1 && !forced;
        yaw0 = yaw1;
        pitch0 = pitch1;
        have1 = true;
        yaw1 = yaw;
        pitch1 = pitch;
        forcedLast = forced;
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause != PlayerContext.FlagCause.RELEASE_ITEM || !drawing) {
            return;
        }
        drawing = false;
        releaseAfterLast = true;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        // A release is judged in onFlagPacket, which runs first; any other end (slot change, stack replaced) fires
        // nothing.
        drawing = false;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.FASTBOW_B;
    }

    /** Bow releases judged by FastBowB. */
    public long releasesJudged() {
        return releasesJudged;
    }

    public long failures(CheckType type) {
        return aim.failures();
    }

    public int violations(CheckType type) {
        return aim.violations();
    }

    public double buffer(CheckType type) {
        return aim.buffer();
    }
}
