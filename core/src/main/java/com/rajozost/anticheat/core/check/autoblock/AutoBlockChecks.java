package com.rajozost.anticheat.core.check.autoblock;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.SwordBlocking;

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
 *
 * <p>1.9+ clients (ViaVersion), as a version branch: the key handling is the same ({@code Minecraft.handleKeybinds}:
 * no click while an item is in use, the held-key repeat only while none is), but the sword block is what ViaVersion
 * gives the client ({@link SwordBlocking}). With the shield patch the client blocks with a shield ViaVersion takes away
 * at every release, drop and other use and gives back with the next block, through packets of its own: until the
 * client answered a transaction written after such a moment ({@link #VIA_MARGIN}), its block may end without a
 * packet, or (no-delay mode) not have started. With the shield patch off a sword {@code C08} starts nothing, and is
 * not tracked. A 1.9+ client predicts drops and window clicks itself, so either may end its use. Spans that may hold
 * skipped ticks are not one tick for B, and the translator's idle packet is no tick for either.
 */
public final class AutoBlockChecks implements PlayerContext.FlagListener, PlayerContext.ItemUseListener,
        PlayerContext.PlaceListener, PlayerContext.TickListener, PlayerContext.DigListener,
        PlayerContext.WindowListener, PlayerContext.DeathListener {

    private static final int USE_THEN_RELEASE = 1;
    private static final int RELEASE_THEN_USE = 2;
    /**
     * Transactions that may be written between ViaVersion's handling of a client packet and the shield packet it
     * sends for it: ViaVersion queues that packet on the connection's event loop ({@code scheduleSend}), behind
     * transaction writes already queued there (one per server tick, {@code Pinger}). The client has processed it once
     * it answered the {@code VIA_MARGIN}th transaction written after the moment: 3 covers two queued writes (100 ms
     * of backlog on the event loop). {@code ModernAutoBlockTest} fails with 1 when a write is queued.
     */
    public static final int VIA_MARGIN = 3;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    /** {@link SwordBlocking} feature bits of this server's ViaVersion (0: none or unknown). */
    private final int via;
    private final SubCheck reblock = new SubCheck(CheckType.AUTOBLOCK_A);
    private final SubCheck sameTick = new SubCheck(CheckType.AUTOBLOCK_B);

    // The use the client surely still holds (sword block or bow draw), and the tick it started in.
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
    /** Flying packets that may end a client tick (not the translator's idle packet): the tick clock. */
    private long tickIndex;
    /** 1.9+: the last flying packet was the translator's idle packet. */
    private boolean afterIdlePacket;
    /**
     * {@link SwordBlocking#VIA_SHIELD}: ViaVersion's {@code blocking} flag as far as the packets show (set by every
     * sword {@code C08}, cleared by a release, drop or other use), and the last transaction that may have been
     * written before ViaVersion's shield packet for the last such moment (taken away, given back, or synced).
     */
    private boolean viaBlocking;
    private long viaShieldSeq = Long.MIN_VALUE;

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
        this(config, sink, 0);
    }

    /** {@code via}: the {@link SwordBlocking} feature bits of this server's ViaVersion (0 when none or unknown). */
    public AutoBlockChecks(Supplier<CheckConfig> config, ViolationSink sink, int via) {
        this.config = config;
        this.sink = sink;
        this.via = via;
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
        int sword = SwordBlocking.of(player.protocol(), via);
        boolean held = kind == ConnectionEvents.USE_BOW
                || kind == ConnectionEvents.USE_BLOCK && sword != SwordBlocking.NONE;
        long acked = player.latency().ackedSequence();
        if (sword == SwordBlocking.VIA_SHIELD) {
            if (kind != ConnectionEvents.USE_BLOCK) {
                // Another item: ViaVersion takes its shield away (and its blocking flag).
                viaShield(player, false);
            } else if (!viaBlocking) {
                // The first block since: ViaVersion gives the shield back (with no-delay-shield-blocking this C08 is
                // the main hand's, sent whether or not the client already had a shield to block with).
                viaShield(player, true);
            }
            held &= kind != ConnectionEvents.USE_BLOCK || acked > viaShieldSeq;
        }
        // Sent before the client processed a server packet that ends the use: that packet ends this one.
        boolean tracked = held && acked > serverEndSeq;
        if (!tracked && surelyUsing(player)) {
            return; // a C08 while an earlier use surely goes on (A) does not end that use
        }
        useKind = tracked ? kind : ConnectionEvents.USE_NONE;
        useTick = tickIndex;
        useEndSeq = Long.MAX_VALUE;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        if (SwordBlocking.of(player.protocol(), via) == SwordBlocking.VIA_SHIELD) {
            // A release takes ViaVersion's shield away; a slot change, or a server packet for the slot in hand, may
            // sync it (show-shield-when-sword-in-hand): sent after the moment it answers.
            viaShield(player, viaBlocking && fromServer);
        }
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
    public void onServerUseFlag(PlayerContext player, boolean using) {
        if (using) {
            return;
        }
        // The flag byte of an earlier release (or of any flag change before the server read the C08) ends the use on
        // the client, which then clicks again without a release while the key is held.
        serverEndSeq = player.latency().sentSequence();
        if (useKind != ConnectionEvents.USE_NONE && useEndSeq == Long.MAX_VALUE) {
            useEndSeq = serverEndSeq;
        }
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        if ((action == ConnectionEvents.DIG_DROP_STACK || action == ConnectionEvents.DIG_DROP_ITEM)
                && SwordBlocking.of(player.protocol(), via) != SwordBlocking.VANILLA) {
            // 1.9+ drops the stack in hand itself (1.8.9 waits for the server's S2F); ViaVersion takes its shield away.
            if (SwordBlocking.of(player.protocol(), via) == SwordBlocking.VIA_SHIELD) {
                viaShield(player, false);
            }
            useKind = ConnectionEvents.USE_NONE;
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        int sword = SwordBlocking.of(player.protocol(), via);
        if (sword != SwordBlocking.VANILLA) {
            // A 1.9+ client moves the stacks itself; a click on its off hand slot reaches the server as a throw
            // (ViaVersion), and may take the shield it blocks with. ViaVersion may sync the shield after any click.
            if (sword == SwordBlocking.VIA_SHIELD) {
                viaShield(player, viaBlocking);
            }
            useKind = ConnectionEvents.USE_NONE;
        }
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
    }

    @Override
    public void onSelfDeath(PlayerContext player, long nanos) {
        if (SwordBlocking.of(player.protocol(), via) == SwordBlocking.VIA_SHIELD) {
            viaShield(player, false); // ViaVersion clears its blocking flag (and shield) at the respawn
        }
    }

    /** A moment ViaVersion may send the client a shield packet of its own; {@code blocking}: its flag after it. */
    private void viaShield(PlayerContext player, boolean blocking) {
        viaBlocking = blocking;
        viaShieldSeq = player.latency().sentSequence() + VIA_MARGIN - 1;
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
        // 1.9+: the translator's idle packet comes on its own clock, so it may split one client tick; a span that may
        // hold skipped ticks may hold a release and a later tick's use.
        boolean oneTick = true;
        if (player.skipsTicks()) {
            boolean idle = player.tickStatusOnly();
            oneTick = !idle && !afterIdlePacket && player.skippedBeforeTick() == 0;
            afterIdlePacket = idle;
            if (!idle) {
                tickIndex++;
            }
        } else {
            tickIndex++;
        }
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
        if (b.enabled && released && oneTick) {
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
