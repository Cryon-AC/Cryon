package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.check.wall.ClickEffects;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.PistonMove;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.StructureGrowEvent;

import java.util.List;
import java.util.UUID;

/**
 * Every block event of the server, also cancelled ones (the client may have shown them before the server undid them):
 * {@link RecentChanges} for the drains' views, {@link PistonCells} and {@link PistonMoveLog} for pistons, and the
 * {@link BlockSync} of the player who did it. Main thread.
 */
final class BlockChangeListener implements Listener {

    private final SessionRegistry sessions;
    private final RecentChanges recent;
    private final PistonCells pistonCells;
    private final PistonMoveLog pistonMoves;

    BlockChangeListener(SessionRegistry sessions, RecentChanges recent, PistonCells pistonCells,
                        PistonMoveLog pistonMoves) {
        this.sessions = sessions;
        this.recent = recent;
        this.pistonCells = pistonCells;
        this.pistonMoves = pistonMoves;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    @SuppressWarnings("deprecation") // 1.8 ids
    public void onPlace(BlockPlaceEvent event) {
        Block placed = event.getBlock();
        Session placer = event instanceof BlockMultiPlaceEvent ? null : sessions.get(event.getPlayer().getUniqueId());
        if (placer != null && event.isCancelled()) {
            if (placer.blockSync().placing(placed.getX(), placed.getY(), placed.getZ())) {
                // Refused: the placer's client held its block at most until the echo (BlockSync.clientState).
                recent.markBy(placed, event.getPlayer().getUniqueId(), System.nanoTime(), -1);
                return;
            }
            placer = null;
        }
        if (placer != null) {
            // The placer's own client predicted this block itself (BlockSync.blockPlaced): PredictionA still knows it.
            int replaced = event.getBlockReplacedState().getTypeId();
            recent.markBy(placed, event.getPlayer().getUniqueId(), System.nanoTime(),
                    ClickEffects.airLike(replaced) ? 0 : -1);
            BlockState was = event.getBlockReplacedState();
            placer.blockSync().placeConfirmed(placed.getX(), placed.getY(), placed.getZ(),
                    ClickEffects.airLike(replaced), replaced << 4 | (was.getRawData() & 0xF));
            return;
        }
        mark(placed);
        if (event instanceof BlockMultiPlaceEvent) {
            for (BlockState state : ((BlockMultiPlaceEvent) event).getReplacedBlockStates()) {
                mark(state.getBlock());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    @SuppressWarnings("deprecation") // 1.8 ids
    public void onBreak(BlockBreakEvent event) {
        // The breaker's own dig is tracked per client (BlockSync.blockDug): PredictionA still knows its two states.
        // Other players know the block before the break (the event comes first).
        Block block = event.getBlock();
        int before = event.isCancelled() || block.getTypeId() == 0 ? -1 : state(block);
        recent.markBy(block, event.getPlayer().getUniqueId(), System.nanoTime(), before);
    }

    /**
     * Before any plugin acts on the click (some open iron doors): what the clicked block and the one below it (a door's
     * lower half) held goes to the clicker's {@link BlockSync#activationSeen}. Its client keeps that until it handles
     * the change, and PredictionA judges ticks from before the click after it.
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void beforeInteract(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (block == null || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Session session = sessions.get(event.getPlayer().getUniqueId());
        if (session != null) {
            BlockSync sync = session.blockSync();
            sync.activationSeen(block.getX(), block.getY(), block.getZ(), state(block));
            Block below = block.getRelative(BlockFace.DOWN);
            sync.activationSeen(below.getX(), below.getY(), below.getZ(), state(below));
        }
    }

    /**
     * A right click on a block may toggle a door, trapdoor or fence gate, or eat cake, without a block event: the world
     * changes at once, the block change packet only goes out at the end of the server tick. Players near it must not
     * be judged against the new state before they can have it. A click with an item that places nothing changes no
     * other block. The clicker's own client is followed by its {@link BlockSync} from the click on, so it is left out.
     *
     * <p>The server runs {@code onBlockActivated} right after this event (PlayerInteractManager.interact), unless it is
     * denied or the player sneaks with an item: the block it flips (a door's lower half also for a click on its upper
     * half) still holds the state before. For the other players it stays as the state they may still hold until they
     * handled the change; the clicker's own is {@link #beforeInteract}'s.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    @SuppressWarnings("deprecation") // 1.8 ids
    public void onInteract(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (block == null || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Player player = event.getPlayer();
        UUID clicker = player.getUniqueId();
        long now = System.nanoTime();
        int id = block.getTypeId();
        if (ClickEffects.activatable(id) && event.useInteractedBlock() != org.bukkit.event.Event.Result.DENY
                && (!player.isSneaking() || event.getItem() == null)) {
            Block target = block;
            int state = id << 4 | (block.getData() & 0xF);
            int act = ClickEffects.activation(state, true, false);
            if (act == ClickEffects.KEEPS && (state & 8) != 0 && (id == 64 || id >= 193 && id <= 197)) {
                // A wooden door's upper half: the lower half flips.
                target = block.getRelative(BlockFace.DOWN);
                state = target.getTypeId() << 4 | (target.getData() & 0xF);
                act = ClickEffects.activation(state, false, true);
            }
            if (act == ClickEffects.TOGGLES || act == ClickEffects.EATS) {
                recent.markBy(target, clicker, now, state);
                return;
            }
        }
        if (ClickEffects.inert(event.getItem() == null ? 0 : event.getItem().getTypeId())
                && !ClickEffects.activatable(id)) {
            return;
        }
        recent.markBy(block, clicker, now, -1);
        recent.markBy(block.getRelative(BlockFace.UP), clicker, now, -1);
        recent.markBy(block.getRelative(BlockFace.DOWN), clicker, now, -1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        Block block = event.getBlockClicked();
        if (block != null) {
            mark(block);
            mark(block.getRelative(event.getBlockFace()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBucketFill(PlayerBucketFillEvent event) {
        Block block = event.getBlockClicked();
        if (block != null) {
            mark(block);
            mark(block.getRelative(event.getBlockFace()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        piston(event.getBlock(), event.getBlocks(), event.getDirection(), true, event.isSticky(), event.isCancelled());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        piston(event.getBlock(), event.getBlocks(), event.getDirection(), false, event.isSticky(),
                event.isCancelled());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onForm(BlockFormEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onFade(BlockFadeEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGrow(BlockGrowEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSpread(BlockSpreadEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onStructureGrow(StructureGrowEvent event) {
        for (BlockState state : event.getBlocks()) {
            mark(state.getBlock());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onLeavesDecay(LeavesDecayEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBurn(BlockBurnEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityExplode(EntityExplodeEvent event) {
        for (Block block : event.blockList()) {
            mark(block);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBlockExplode(BlockExplodeEvent event) {
        for (Block block : event.blockList()) {
            mark(block);
        }
    }

    /**
     * The event comes before the blocks move (BlockPistonBase.doMove; a sticky retract has already set the base to a
     * moving block and cleared the head). Every cell the move changes is kept with the state it had
     * ({@link PistonCells}); PredictionA follows each client through the move by its {@code S24}. The wall checks
     * keep the cells unsettled for the whole window ({@link RecentChanges#markPiston}).
     */
    @SuppressWarnings("deprecation") // 1.8 ids
    private void piston(Block piston, List<Block> blocks, BlockFace direction, boolean extending, boolean sticky,
            boolean cancelled) {
        long now = System.nanoTime();
        int facing = facingMeta(direction);
        Block head = piston.getRelative(direction);
        // CraftBukkit lists the helper's moved blocks, then the blocks the move breaks.
        int movedCount = PistonBlocks.moved(blocks);
        if (!cancelled && facing >= 0) {
            int base = (sticky ? 29 : 33) << 4 | facing;
            long key = PistonCells.key(piston.getX(), piston.getY(), piston.getZ());
            pistonCells.begin(piston.getWorld(), key, now);
            pistonCells.cell(piston, extending ? state(piston) : base | 8);
            pistonCells.cell(head, extending ? state(head) : 34 << 4 | facing | (sticky ? 8 : 0));
            BlockFace to = extending ? direction : direction.getOppositeFace();
            int known = movedCount < 0 ? blocks.size() : movedCount;
            for (int i = 0; i < blocks.size(); i++) {
                Block block = blocks.get(i);
                pistonCells.cell(block, state(block));
                if (i < known) {
                    Block dest = block.getRelative(to);
                    pistonCells.cell(dest, state(dest));
                }
            }
            if (movedCount >= 0 && movedCount <= PistonMove.MAX_BLOCKS
                    && blocks.size() - movedCount <= PistonMove.MAX_BLOCKS) {
                int[] moved = new int[movedCount * 4];
                for (int i = 0; i < movedCount; i++) {
                    Block b = blocks.get(i);
                    moved[i * 4] = b.getX();
                    moved[i * 4 + 1] = b.getY();
                    moved[i * 4 + 2] = b.getZ();
                    moved[i * 4 + 3] = state(b);
                }
                int[] broken = new int[(blocks.size() - movedCount) * 3];
                for (int i = movedCount; i < blocks.size(); i++) {
                    Block b = blocks.get(i);
                    int j = (i - movedCount) * 3;
                    broken[j] = b.getX();
                    broken[j + 1] = b.getY();
                    broken[j + 2] = b.getZ();
                }
                pistonMoves.add(new PistonMove(piston.getX(), piston.getY(), piston.getZ(), facing, extending, sticky,
                        moved, broken), now);
            }
        }
        // The wall checks: the base, the head, every moved block, both its neighbours along the move and the cell a
        // player in front of it ends up in.
        recent.markPiston(piston, now);
        recent.markPiston(head, now);
        recent.markPiston(piston.getRelative(direction, 2), now);
        for (Block block : blocks) {
            recent.markPiston(block, now);
            recent.markPiston(block.getRelative(direction), now);
            recent.markPiston(block.getRelative(direction, 2), now);
            recent.markPiston(block.getRelative(direction.getOppositeFace()), now);
        }
    }

    @SuppressWarnings("deprecation") // 1.8 ids
    private static int state(Block block) {
        int id = block.getTypeId();
        return BlockShapes.dataMatters(id) ? id << 4 | (block.getData() & 0xF) : id << 4;
    }

    /** {@code EnumFacing} index as the piston's metadata holds it, -1 for a face a piston cannot have. */
    private static int facingMeta(BlockFace face) {
        switch (face) {
            case DOWN:
                return 0;
            case UP:
                return 1;
            case NORTH:
                return 2;
            case SOUTH:
                return 3;
            case WEST:
                return 4;
            case EAST:
                return 5;
            default:
                return -1;
        }
    }

    private void mark(Block block) {
        recent.mark(block, System.nanoTime());
    }
}
