package com.rajozost.anticheat.core.check.autoblock;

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
 * AutoBlockA and AutoBlockB: the order of block ({@code C08}) and unblock ({@code C07 RELEASE_USE_ITEM}) packets a
 * 1.8.9 client can send. See {@code docs/checks/autoblock.md}.
 *
 * <p>{@code Minecraft.runTick} handles the use key once per tick, before the tick's flying packet: while an item is in
 * use it may only release it ({@code onStoppedUsingItem}, only when the use key is up) and drops every click of the
 * tick; otherwise it runs the attack clicks and then {@code rightClickMouse}, which sends the {@code C08}s (a block
 * click, then the item use that starts the block). The held-key repeat also calls {@code rightClickMouse} only while no
 * item is in use. So:
 * <ul>
 *   <li><b>AutoBlockA</b>: a {@code C08} (item use or block click) while a sword block or bow draw started in an
 *       earlier tick surely still goes on: no release, slot change, click on the slot in hand, death or server packet that may
 *       have replaced the stack in hand since (the client then ends the use without a packet). Auras that re-send the
 *       block every tick or after every hit without unblocking ("packet"/"fake" AutoBlock).</li>
 *   <li><b>AutoBlockB</b>: a release and a {@code C08} in the same tick, in either order. After a release the use key
 *       is up, so nothing right-clicks in that tick; a {@code C08} starts the use only after the release point of
 *       the tick. Auras that unblock and re-block around their hit in one tick, NoSlow "switch" modes.</li>
 * </ul>
 * Attacks inside a block are KillAuraE's, entity right clicks KillAuraJ's, a release without a use BadPacketsI's.
 * Exact: no margin. Not judged in a tick the camera may have been on another entity (several client ticks between
 * two flying packets) or spectator mode is possible; A not in creative (the client swaps the stack in hand itself).
 * O(1) per packet, no allocation unless it reports.
 */
public final class AutoBlockChecks implements PlayerContext.FlagListener, PlayerContext.ItemUseListener,
        PlayerContext.PlaceListener, PlayerContext.TickListener {

    private static final int USE_THEN_RELEASE = 1;
    private static final int RELEASE_THEN_USE = 2;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck reblock = new SubCheck(CheckType.AUTOBLOCK_A);
    private final SubCheck sameTick = new SubCheck(CheckType.AUTOBLOCK_B);

    // The use the client surely still holds (sword block or bow draw), and the tick it started in.
    private long tickIndex;
    private int useKind = ConnectionEvents.USE_NONE;
    private long useTick;
    /** Transaction written before the last server packet that may end the client's item use. */
    private long serverEndSeq = Long.MIN_VALUE;
    /**
     * Transaction written before the first server packet that ends the current use (an {@code S2F} for the sword's
     * durability after a hit, {@code S30}, {@code S09}, death), or {@link Long#MAX_VALUE}. That packet ends the use only
     * once the client processes it: until it answered this transaction it has not, so the use surely still goes on.
     * Until 2026-12-20 (review) the use was dropped when the server wrote the packet, so every hit with a breakable
     * sword made the next attacks within one round trip unjudged.
     */
    private long useEndSeq = Long.MAX_VALUE;

    // A: C08s of this tick sent while the earlier use surely still went on.
    private int reblocks;
    private int reblockKind;
    private long reblockAgeTicks;
    private int clicksThisTick;
    // B: release and C08 seen this tick, and the first conflicting order.
    private boolean releaseThisTick;
    private boolean placeThisTick;
    private int conflict;

    private long judgedClicks;
    private long judgedTicks;

    public AutoBlockChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    // ---- packets ---------------------------------------------------------------------------------------------------

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.RELEASE_ITEM) {
            releaseThisTick = true;
            if (placeThisTick && conflict == 0) {
                conflict = USE_THEN_RELEASE;
            }
        }
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        click(player);
        boolean held = kind == ConnectionEvents.USE_BLOCK || kind == ConnectionEvents.USE_BOW;
        // Sent before the client processed a server packet that ends the use: that packet ends this one.
        boolean tracked = held && player.latency().ackedSequence() > serverEndSeq;
        if (!tracked && surelyUsing(player)) {
            return; // a C08 while an earlier use surely goes on (A) does not end that use
        }
        useKind = tracked ? kind : ConnectionEvents.USE_NONE;
        useTick = tickIndex;
        useEndSeq = Long.MAX_VALUE;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        if (!fromServer) {
            useKind = ConnectionEvents.USE_NONE;
            return;
        }
        serverEndSeq = player.latency().sentSequence();
        if (useKind != ConnectionEvents.USE_NONE && useEndSeq == Long.MAX_VALUE) {
            useEndSeq = serverEndSeq;
        }
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        click(player);
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
    }

    private void click(PlayerContext player) {
        clicksThisTick++;
        if (releaseThisTick && conflict == 0) {
            conflict = RELEASE_THEN_USE;
        }
        placeThisTick = true;
        if (surelyUsing(player)) {
            if (reblocks++ == 0) {
                reblockKind = useKind;
                reblockAgeTicks = tickIndex - useTick;
            }
        }
    }

    /** A sword block or bow draw started in an earlier tick surely still goes on. */
    private boolean surelyUsing(PlayerContext player) {
        return useKind != ConnectionEvents.USE_NONE && useTick < tickIndex && player.handClicksThisTick() == 0
                && player.latency().ackedSequence() < useEndSeq
                && !player.gameMode().possibly(GameModeTracker.CREATIVE);
    }

    // ---- tick ------------------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        int clicks = clicksThisTick;
        int failedReblocks = reblocks;
        int kind = reblockKind;
        long age = reblockAgeTicks;
        boolean released = releaseThisTick;
        int order = conflict;
        clicksThisTick = 0;
        reblocks = 0;
        releaseThisTick = false;
        placeThisTick = false;
        conflict = 0;
        if (player.handClicksThisTick() > 0 || player.latency().ackedSequence() >= useEndSeq) {
            // A click on the slot in hand may move the stack away, which ends the use without a packet; so does the
            // server packet that replaced it once the client may have processed it.
            useKind = ConnectionEvents.USE_NONE;
        }
        tickIndex++;
        if ((clicks == 0 && !released) || player.cameraAwayThisTick()
                || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        CheckConfig cfg = config.get();
        CheckSettings a = cfg.get(CheckType.AUTOBLOCK_A);
        if (a.enabled && clicks > 0) {
            judgedClicks += clicks;
            if (failedReblocks > 0) {
                reblock.fail(player, a, sink, 1.0D, String.format("sent %d block/use click%s (C08) while its %s from"
                        + " %d tick%s ago was still going, without a release (vanilla never right-clicks while"
                        + " using an item)", failedReblocks, failedReblocks == 1 ? "" : "s",
                        kind == ConnectionEvents.USE_BOW ? "bow draw" : "sword block", age, age == 1 ? "" : "s"));
            } else {
                reblock.pass(a);
            }
        }
        CheckSettings b = cfg.get(CheckType.AUTOBLOCK_B);
        if (b.enabled && released) {
            judgedTicks++;
            if (order != 0) {
                sameTick.fail(player, b, sink, 1.0D, order == RELEASE_THEN_USE
                        ? "released its item (C07) and then blocked/used again (C08) in one tick (vanilla: the use key"
                        + " is up after a release)"
                        : "blocked/used (C08) and then released (C07) in one tick (vanilla releases only at the start"
                        + " of a tick)");
            } else {
                sameTick.pass(b);
            }
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.AUTOBLOCK_A || type == CheckType.AUTOBLOCK_B;
    }

    private SubCheck check(CheckType type) {
        return type == CheckType.AUTOBLOCK_A ? reblock : sameTick;
    }

    /** C08 block/use clicks judged by AutoBlockA. */
    public long judgedClicks() {
        return judgedClicks;
    }

    /** Ticks with a release, judged by AutoBlockB. */
    public long judgedTicks() {
        return judgedTicks;
    }

    public long failures(CheckType type) {
        return check(type).failures();
    }

    public int violations(CheckType type) {
        return check(type).violations();
    }

    public double buffer(CheckType type) {
        return check(type).buffer();
    }
}
