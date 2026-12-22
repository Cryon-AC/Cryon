package com.rajozost.anticheat.core.check.nuker;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.tracking.SkipClock;

import java.util.function.Supplier;

/**
 * NukerA-C: digging that the 1.8.9 client's {@code PlayerControllerMP} never sends. See {@code docs/checks/nuker.md}.
 *
 * <p><b>NukerA</b>: digging ({@code C07} START or FINISH) at two or more different blocks in one client tick. See
 * {@code docs/checks/nuker.md}.
 *
 * <p>The 1.8.9 client digs one block at a time, and only the block its crosshair picked at the start of the tick
 * ({@code objectMouseOver}). In {@code Minecraft.runTick} a new left click ({@code clickMouse}) runs before the held
 * button ({@code sendClickBlockToController}), and both use that same pick:
 * <ul>
 *   <li>{@code PlayerControllerMP.clickBlock} sends ABORT for the old block and START for the picked one; an instant
 *       break (relative hardness 1 or more, creative) happens there, without a FINISH. Once broken the block is air,
 *       so {@code clickMouse} skips it and the held button only repeats a START at the same position.</li>
 *   <li>{@code onPlayerDamageBlock} sends FINISH for the block it was hitting once the damage reaches 1 and then waits
 *       5 ticks ({@code blockHitDelay}); a START elsewhere in that tick would need a new pick.</li>
 * </ul>
 * So all START and FINISH packets of one tick name one block position. ABORT is not counted (it names the old block
 * next to a START). A Nuker that breaks every block around the player sends them for many. Exact: there is no
 * margin. Ticks in which the camera may have been on another entity hold several real ticks (no flying packets), so
 * they are not judged.
 *
 * <p><b>NukerB</b> ({@link #dugBlock}, main thread): a START or FINISH at a block that was air, a liquid or fire on the
 * client's screen for certain (the platform's {@code BlockSync} decides that, as for ScaffoldF). {@code clickMouse} and
 * {@code sendClickBlockToController} only dig a picked block whose material is not air, and the look ray
 * ({@code rayTraceBlocks}, {@code stopOnLiquid} false) never picks air, a liquid or fire. Exact.
 *
 * <p><b>NukerC</b>: an ABORT or FINISH at another block than the client's current one. {@code clickBlock} sets
 * {@code currentBlock} at every START that does not break at once, and both ABORT ({@code resetBlockRemoving}, or
 * {@code clickBlock} before a new START) and FINISH ({@code onPlayerDamageBlock} once the damage reaches 1, only while
 * {@code isHittingPosition}) name {@code currentBlock}. An instant START leaves it as it was. So each ABORT or FINISH
 * must name the block of the last ABORT/FINISH (which revealed {@code currentBlock}) or of a START since; which STARTs
 * broke at once is not needed. {@code onPlayerDestroyBlock} (an instant START or a FINISH) sets {@code currentBlock}'s
 * y to -1 and keeps x and z, so an ABORT at y -1 (255 from a 1.7.10 client) with a known block's x and z is vanilla. For
 * native 1.8.x, START and FINISH compare exact coordinates; only ABORT accepts this destroyed-position alias. Until
 * the first ABORT/FINISH and after more than {@value #CANDIDATES} different STARTs
 * the block is not known and nothing is judged. Positions come from the raw {@code C07} fields (traces from
 * 2026-11-23 on). Exact, the 1.7.10 client the same.
 *
 * <p>1.9+ clients ({@code docs/CLIENT-1.9.md}) dig the same way from one pick per tick ({@code MultiPlayerGameMode}:
 * ABORT for {@code destroyBlockPos}, then START; FINISH for it; from 1.14 {@code destroyBlockPos} keeps its y after a
 * break, so the y -1 alias is only needed up to 1.13, and it is accepted for every translated client). A client that
 * skips idle ticks ({@link PlayerContext#tickGap}) may send several ticks' digs between two flying packets: NukerA
 * takes every further block of a span as a later tick's while the client can have skipped one ({@link SkipClock}), and
 * fails at the block no tick is left for, before any flying packet. NukerB takes fire as pickable from 1.16. O(1) per
 * packet, no allocation unless it reports.
 */
public final class NukerChecks implements PlayerContext.DigListener, PlayerContext.TickListener,
        PlayerContext.PacketFieldListener {

    /** NukerC: block positions kept that the client's {@code currentBlock} may be. */
    static final int CANDIDATES = 8;
    /** NukerB and NukerC: a failure weighs this much (exact: the second within the decay is confirmed). */
    static final double EXACT_WEIGHT = 2.0D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.NUKER_A);
    /** NukerB: main thread only. */
    private final SubCheck air = new SubCheck(CheckType.NUKER_B);
    private final SubCheck wrong = new SubCheck(CheckType.NUKER_C);

    // NukerC: positions the client's currentBlock may be (packed), valid once an ABORT/FINISH revealed it.
    private final long[] candidates = new long[CANDIDATES];
    private int candidateCount;
    private boolean currentKnown;
    private long wrongJudged;
    private volatile long airJudged;

    private int pendingAction = -1;
    private long digNanos;
    /** A client that skips ticks: those its digs used. */
    private final SkipClock skips = new SkipClock();
    /** Distinct START/FINISH positions this tick (the first one kept to compare against), capped. */
    private int distinct;
    private int firstX;
    private int firstY;
    private int firstZ;
    private int lastX;
    private int lastY;
    private int lastZ;
    private long judgedTicks;

    public NukerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        pendingAction = action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH ? action : -1;
        digNanos = nanos;
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (pendingAction < 0) {
            return;
        }
        pendingAction = -1;
        if (distinct > 0 && player.skipsTicks() && (x != firstX || y != firstY || z != firstZ)
                && (x != lastX || y != lastY || z != lastZ) && skips.mostAt(player, digNanos) > 0) {
            // Another pick: a later tick's dig, the tick before it had no flying packet.
            skips.take(1);
            endTick(player);
        }
        if (distinct == 0) {
            firstX = x;
            firstY = y;
            firstZ = z;
            lastX = x;
            lastY = y;
            lastZ = z;
            distinct = 1;
        } else if ((x != firstX || y != firstY || z != firstZ) && (x != lastX || y != lastY || z != lastZ)) {
            // Counts changes of position; the client never returns to a block within a tick, so this is a lower
            // bound on distinct blocks and exact for 2.
            lastX = x;
            lastY = y;
            lastZ = z;
            if (distinct < Integer.MAX_VALUE) {
                distinct++;
            }
            if (player.skipsTicks() && distinct == least()) {
                // Judged here: a client without flying packets would never end the tick.
                judge(player);
            }
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean skipping = player.skipsTicks();
        pendingAction = -1;
        if (player.cameraAwayThisTick()) {
            // Several ticks may lie in the span: not judged.
            distinct = 0;
        }
        endTick(player);
        if (skipping) {
            skips.settle(player);
        }
    }

    /** NukerA: a tick is over, at its flying packet or at a dig that must come from a later one. */
    private void endTick(PlayerContext player) {
        if (distinct > 0 && (distinct < least() || !player.skipsTicks())) {
            judge(player);
        }
        distinct = 0;
    }

    /** The fewest blocks in one tick that fail NukerA. */
    private int least() {
        return 2 + (int) config.get().get(CheckType.NUKER_A).margin;
    }

    private void judge(PlayerContext player) {
        CheckSettings s = config.get().get(CheckType.NUKER_A);
        if (!s.enabled) {
            return;
        }
        judgedTicks++;
        if (distinct >= least()) {
            check.fail(player, s, sink, distinct - 1, String.format("dug %d blocks in one tick (vanilla: 1)", distinct));
        } else {
            check.pass(s);
        }
    }

    // ---- NukerC (network thread) ----------------------------------------------------------------------------------

    @Override
    public void onRawFields(PlayerContext player, int kind, int a, int b, int c, int d, int e, long nanos) {
        if (kind != ConnectionEvents.RAW_DIG) {
            return;
        }
        long pos = pack(b, c, d);
        // Only native 1.8.x uses the exact signed position and the native ABORT sentinel rule here.
        // Keep the existing behaviour for translated protocols.
        boolean native18 = player.protocol() == 47;
        if (a == ConnectionEvents.DIG_START) {
            if (!currentKnown || contains(pos, a, native18)) {
                return;
            }
            if (candidateCount == CANDIDATES) {
                // Too many blocks that may have become currentBlock: unknown until the next ABORT/FINISH.
                currentKnown = false;
                return;
            }
            candidates[candidateCount++] = pos;
            return;
        }
        if (a != ConnectionEvents.DIG_ABORT && a != ConnectionEvents.DIG_FINISH) {
            return;
        }
        boolean judge = currentKnown;
        boolean match = judge && contains(pos, a, native18);
        // The ABORT/FINISH names currentBlock (legit), so it is known from here on.
        candidates[0] = pos;
        candidateCount = 1;
        currentKnown = true;
        if (!judge) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.NUKER_C);
        if (!s.enabled) {
            return;
        }
        wrongJudged++;
        if (match) {
            wrong.pass(s);
            return;
        }
        wrong.failWeighted(player, s, sink, EXACT_WEIGHT, 0.0D, String.format("%s at %d %d %d, a block it had not "
                + "started (vanilla: the block of the last unfinished START)", a == ConnectionEvents.DIG_FINISH
                ? "FINISH" : "ABORT", b, c, d));
    }

    @Override
    public void onRemovedTarget(PlayerContext player, int entityId, boolean attack, long nanos) {
    }

    private boolean contains(long pos, int action, boolean native18) {
        // onPlayerDestroyBlock sets currentBlock's y to -1 (1.7.10: currentBlockY = -1, 255 as the packet's byte),
        // keeping its x and z: an ABORT after a break may name that.
        long y = pos >>> 26 & 0xFFFL;
        boolean destroyedY = (!native18 || action == ConnectionEvents.DIG_ABORT)
                && (y == 0xFFFL || !native18 && y == 255L);
        for (int i = 0; i < candidateCount; i++) {
            if (candidates[i] == pos || destroyedY && (candidates[i] & XZ_MASK) == (pos & XZ_MASK)) {
                return true;
            }
        }
        return false;
    }

    private static final long XZ_MASK = 0x3FFFFFFL << 38 | 0x3FFFFFFL;

    private static long pack(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }

    // ---- NukerB (main thread) -------------------------------------------------------------------------------------

    /**
     * NukerB, main thread: the client dug ({@code C07} START, or FINISH with {@code finish}) the block at {@code x, y,
     * z}, which held {@code state} ({@code id << 4 | data}) on its screen at the dig for certain. Only called from one
     * thread.
     */
    public void dugBlock(PlayerContext player, int x, int y, int z, int state, boolean finish) {
        CheckSettings s = config.get().get(CheckType.NUKER_B);
        if (!s.enabled || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        airJudged++;
        int id = state >>> 4;
        if (!ScaffoldChecks.unpickable(id, player.protocol())) {
            air.pass(s);
            return;
        }
        air.failWeighted(player, s, sink, EXACT_WEIGHT, 0.0D, String.format("%s on %s at %d %d %d (the look ray "
                + "cannot stop there)", finish ? "FINISH" : "START", id == 0 ? "air" : id == 51 ? "fire"
                : id <= 9 ? "water" : "lava", x, y, z));
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.NUKER_A || type == CheckType.NUKER_B || type == CheckType.NUKER_C;
    }

    private SubCheck sub(CheckType type) {
        switch (type) {
            case NUKER_A:
                return check;
            case NUKER_B:
                return air;
            case NUKER_C:
                return wrong;
            default:
                throw new IllegalArgumentException(type.id() + " is not a Nuker check");
        }
    }

    /** NukerB: digs whose block was certain on the client. */
    public long airJudged() {
        return airJudged;
    }

    /** NukerC: ABORT/FINISH packets judged against a known current block. */
    public long wrongJudged() {
        return wrongJudged;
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

    /** Ticks with a dig that were judged. */
    public long judgedTicks() {
        return judgedTicks;
    }

    public long failures() {
        return check.failures();
    }

    public int violations() {
        return check.violations();
    }

    public double buffer() {
        return check.buffer();
    }
}
