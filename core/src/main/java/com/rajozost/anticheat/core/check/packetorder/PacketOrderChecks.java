package com.rajozost.anticheat.core.check.packetorder;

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
 * PacketOrderA and PacketOrderB: what one 1.8.9 client tick can contain. See {@code docs/checks/packetorder.md}.
 *
 * <p>{@code Minecraft.runTick} picks what the crosshair is on once ({@code objectMouseOver}) and every click of the
 * tick uses that pick: {@code clickMouse} attacks the picked entity or digs the picked block, {@code rightClickMouse}
 * right-clicks the picked entity ({@code C02} INTERACT) or block ({@code C08} with its position), and the held button
 * ({@code sendClickBlockToController}) keeps digging the picked block.
 * <ul>
 *   <li><b>PacketOrderA</b>: one tick names two different things: an entity and a block (attack or entity right click
 *       next to a dig START/FINISH or a block click), two different entities across attack and right click, or two
 *       different blocks across dig and block click. Two attacks are KillAuraB's, two digs NukerA's, two block clicks
 *       FastPlaceB's. Multi-aura, Nuker with aura, Scaffold or AutoBlock that click a block while the aura hits.</li>
 *   <li><b>PacketOrderB</b>: a dig START or FINISH in a tick without an arm swing ({@code C0A}). {@code clickMouse}
 *       swings before {@code clickBlock} sends START; the held button sends START or FINISH from
 *       {@code onPlayerDamageBlock}, which returns true and swings right after; {@code EntityPlayerSP.swingItem} always
 *       sends {@code C0A}. Packet Nuker/FastBreak/GhostHand that send digs without the click.</li>
 * </ul>
 * Exact: no margin. Not judged in a tick the camera may have been on another entity or spectator mode is possible.
 * O(1) per packet, no allocation unless it reports.
 */
public final class PacketOrderChecks implements PlayerContext.DigListener, PlayerContext.PlaceListener,
        PlayerContext.InteractListener, PlayerContext.FlagListener, PlayerContext.TickListener {

    private static final int NONE = 0;
    private static final int ATTACK = 1;
    private static final int INTERACT = 2;
    private static final int DIG = 1;
    private static final int PLACE = 2;
    private static final String[] ENTITY_NAMES = {"", "attacked", "right-clicked"};
    private static final String[] BLOCK_NAMES = {"", "dug", "clicked"};

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck target = new SubCheck(CheckType.PACKETORDER_A);
    private final SubCheck swing = new SubCheck(CheckType.PACKETORDER_B);

    // A: the first entity and block of the tick, and the first conflict found.
    private int entityKind;
    private int entityId;
    private int blockKind;
    private boolean blockKnown;
    private int blockX;
    private int blockY;
    private int blockZ;
    private String conflict;
    private int pendingDig = -1;
    // B: START/FINISH digs of the tick.
    private int digs;
    private int lastDig;

    private long judgedTargetTicks;
    private long judgedDigTicks;

    public PacketOrderChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    // ---- packets ---------------------------------------------------------------------------------------------------

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int id) {
        if (cause == PlayerContext.FlagCause.ATTACK) {
            entity(ATTACK, id);
        }
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int id, boolean at, float x, float y, float z) {
        entity(INTERACT, id);
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        pendingDig = -1;
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH) {
            digs++;
            lastDig = action;
            pendingDig = action;
            // The position follows in digTarget (platform record); until then the block is unknown.
            block(DIG, false, 0, 0, 0);
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (pendingDig < 0) {
            return;
        }
        pendingDig = -1;
        block(DIG, true, x, y, z);
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        pendingDig = -1;
        block(PLACE, false, 0, 0, 0);
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        block(PLACE, true, x, y, z);
    }

    private void entity(int kind, int id) {
        if (conflict == null) {
            if (blockKind != NONE) {
                conflict = String.format("%s entity %d and %s block %s in one tick (vanilla: one crosshair pick)",
                        ENTITY_NAMES[kind], id, BLOCK_NAMES[blockKind], blockText());
            } else if (entityKind != NONE && id != entityId && kind != entityKind) {
                conflict = String.format("%s entity %d and %s entity %d in one tick (vanilla: one crosshair pick)",
                        ENTITY_NAMES[entityKind], entityId, ENTITY_NAMES[kind], id);
            }
        }
        if (entityKind == NONE) {
            entityKind = kind;
            entityId = id;
        }
    }

    private void block(int kind, boolean known, int x, int y, int z) {
        if (conflict == null) {
            if (entityKind != NONE) {
                conflict = String.format("%s entity %d and %s block %s in one tick (vanilla: one crosshair pick)",
                        ENTITY_NAMES[entityKind], entityId, BLOCK_NAMES[kind],
                        known ? x + "," + y + "," + z : "?");
            } else if (known && blockKnown && kind != blockKind && (x != blockX || y != blockY || z != blockZ)) {
                conflict = String.format("%s block %d,%d,%d and %s block %d,%d,%d in one tick (vanilla: one pick)",
                        BLOCK_NAMES[blockKind], blockX, blockY, blockZ, BLOCK_NAMES[kind], x, y, z);
            }
        }
        if (blockKind == NONE) {
            blockKind = kind;
        }
        if (known && !blockKnown) {
            blockKnown = true;
            blockX = x;
            blockY = y;
            blockZ = z;
        }
    }

    private String blockText() {
        return blockKnown ? blockX + "," + blockY + "," + blockZ : "?";
    }

    // ---- tick ------------------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean hadTarget = entityKind != NONE || blockKind != NONE;
        String failedTarget = conflict;
        int dug = digs;
        int dig = lastDig;
        entityKind = NONE;
        blockKind = NONE;
        blockKnown = false;
        conflict = null;
        pendingDig = -1;
        digs = 0;
        if (!hadTarget || player.cameraAwayThisTick() || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        CheckConfig cfg = config.get();
        CheckSettings a = cfg.get(CheckType.PACKETORDER_A);
        if (a.enabled) {
            judgedTargetTicks++;
            if (failedTarget != null) {
                target.fail(player, a, sink, 1.0D, failedTarget);
            } else {
                target.pass(a);
            }
        }
        CheckSettings b = cfg.get(CheckType.PACKETORDER_B);
        if (b.enabled && dug > 0) {
            judgedDigTicks++;
            if (!player.swungInTick()) {
                swing.fail(player, b, sink, 1.0D, String.format("sent %d dig %s without an arm swing in its tick"
                        + " (vanilla swings with every START/FINISH)", dug,
                        dig == ConnectionEvents.DIG_START ? "START" : "FINISH"));
            } else {
                swing.pass(b);
            }
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.PACKETORDER_A || type == CheckType.PACKETORDER_B;
    }

    private SubCheck check(CheckType type) {
        return type == CheckType.PACKETORDER_A ? target : swing;
    }

    /** Ticks with an attack, entity right click, dig or block click judged by PacketOrderA. */
    public long judgedTargetTicks() {
        return judgedTargetTicks;
    }

    /** Ticks with a dig START/FINISH judged by PacketOrderB. */
    public long judgedDigTicks() {
        return judgedDigTicks;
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
