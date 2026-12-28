package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.check.wall.ClickEffects;

/**
 * Blocks a 1.8.9 client changes in its own world before the server answers, marked on {@link BlockSync} the moment
 * the packet arrives (network thread), so that no tick after it is judged against a block the client may hold
 * differently: the server may not have handled the packet yet (it runs on the next server tick), or may refuse it
 * (WorldGuard, spawn protection) and send the old block back.
 *
 * <p>{@code PlayerControllerMP.onPlayerRightClick} first calls {@code onBlockActivated} on the clicked block unless the
 * player sneaks with an item (doors, trapdoors and fence gates toggle, cake is eaten, a door's lower half follows a
 * click on its upper half); if that took the click, the item is not used. Otherwise {@code ItemStack.onItemUse}
 * (ItemBlock places at the clicked block or next to it, a bed also one block further, doors two high). Which block
 * took the click is decided on the main thread ({@link BlockSync#clientState}, {@link ClickEffects#activation}): here
 * only whether the click ran {@code onBlockActivated} is marked. An item used in the air
 * ({@code ItemBucket.onItemRightClick}) fills or empties a bucket at the liquid or block the look ray reaches within
 * 5 blocks, and a lily pad goes on the water the same way ({@code ItemLilyPad}). Digging is marked by the caller
 * ({@code onPlayerDestroyBlock} sets the block to air). A click with an item that places nothing in the server's
 * inventory and in the packet ({@link ClickEffects#inert}) changes only what {@code onBlockActivated} changes: the
 * cells stay known through the server's echo ({@link BlockSync#blockClicked}).
 */
final class ClientBlockChanges {

    private static final int BED = 355;
    private static final int BUCKET = 325;
    private static final int WATER_BUCKET = 326;
    private static final int LAVA_BUCKET = 327;
    private static final int LILY_PAD = 111;
    private static final int SNOW_LAYER = 78;
    /** {@code Item.getMovingObjectPositionFromPlayer}: the reach of a bucket. */
    private static final double BUCKET_REACH = 5.0D;
    /** Sampling step along the look ray; the cells it may skip at a corner are covered by marking both neighbours. */
    private static final double RAY_STEP = 0.1D;

    private ClientBlockChanges() {
    }

    /**
     * A {@code C08}: {@code face} 0-5 for a block click, {@link ConnectionEvents#PLACE_FACE_USE_ITEM} in the air;
     * {@code cursor} the cursor bytes {@code cx << 16 | cy << 8 | cz}; {@code held} the held item's id in the server's
     * inventory ({@code ServerEngine.heldItemId}, -1 if not known), {@code damage} the packet's.
     */
    static void placed(Session session, int held, int x, int y, int z, int face, int cursor,
            int packetItem, int damage, long now) {
        BlockSync sync = session.blockSync();
        long sent = session.context().latency().sentSequence();
        long acked = session.context().latency().ackedSequence();
        PlayerBlocks own = session.ownBlocks();
        if (face != ConnectionEvents.PLACE_FACE_USE_ITEM) {
            if (face < 0 || face > 5) {
                return;
            }
            if (own != null) {
                // What the client says it held is what it placed, also where the server's inventory has moved on. (Any item
                // it could be would leave blocks around unknown that the server's answer does not name: for good.)
                own.clicked(x, y, z, face, (cursor >> 8 & 0xFF) / 16.0F, packetItem, damage,
                        session.context().self().sneaking(), acked, now);
            }
            // ScaffoldF/H: what the client held at the clicked block, before this click marks it.
            sync.clickTarget(x, y, z, face << 24 | (cursor & 0xFFFFFF), now, acked);
            // PlayerControllerMP.onPlayerRightClick: onBlockActivated on the clicked block unless the player sneaks
            // with an item (the server's sneak state is the client's at the click: its C0B came in an earlier tick).
            boolean sneaking = session.context().self().sneaking();
            int here = !sneaking || held == 0 ? BlockSync.ACTIVATE_HERE
                    : held < 0 ? BlockSync.ACTIVATE_UNKNOWN : BlockSync.ACTIVATE_NONE;
            int below = here == BlockSync.ACTIVATE_HERE ? BlockSync.ACTIVATE_BELOW : here;
            if (ClickEffects.inert(held) && ClickEffects.inert(packetItem)) {
                int ex = x + (face == 4 ? -1 : face == 5 ? 1 : 0);
                int ey = y + (face == 0 ? -1 : face == 1 ? 1 : 0);
                int ez = z + (face == 2 ? -1 : face == 3 ? 1 : 0);
                sync.blockClicked(x, y - 1, z, below, sent, now, acked);
                sync.blockClicked(x, y, z, here, sent, now, acked);
                sync.blockClicked(x, y + 1, z, BlockSync.ACTIVATE_NONE, sent, now, acked);
                sync.blockClicked(ex, ey, ez, BlockSync.ACTIVATE_NONE, sent, now, acked);
                return;
            }
            if (held == packetItem && ClickEffects.simplePlace(held)) {
                // One block of a fixed shape, into the clicked block if replaceable or next to it
                // (BlockChangeListener.onPlace confirms where).
                int ex = x + (face == 4 ? -1 : face == 5 ? 1 : 0);
                int ey = y + (face == 0 ? -1 : face == 1 ? 1 : 0);
                int ez = z + (face == 2 ? -1 : face == 3 ? 1 : 0);
                sync.blockClicked(x, y - 1, z, below, sent, now, acked);
                sync.blockClicked(x, y + 1, z, BlockSync.ACTIVATE_NONE, sent, now, acked);
                // Data 0: a simple block's box does not depend on its data.
                sync.blockPlaced(x, y, z, held << 4, here, sent, now, acked);
                sync.blockPlaced(ex, ey, ez, held << 4, BlockSync.ACTIVATE_NONE, sent, now, acked);
                return;
            }
            if (held == SNOW_LAYER) {
                sync.snowClicked(x, y, z, face, sent, now, acked);
            }
            // The clicked block (the item may change it) and its upper or lower half (doors). A door, trapdoor, gate
            // or cake that takes the click is still followed (BlockSync.clientState): the client skips the item then.
            sync.blockClicked(x, y - 1, z, below, sent, now, acked);
            sync.blockChanged(x, y, z, here, sent, now, acked);
            sync.blockClicked(x, y + 1, z, BlockSync.ACTIVATE_NONE, sent, now, acked);
            int px = x + (face == 4 ? -1 : face == 5 ? 1 : 0);
            int py = y + (face == 0 ? -1 : face == 1 ? 1 : 0);
            int pz = z + (face == 2 ? -1 : face == 3 ? 1 : 0);
            // The placed block (or a replaceable clicked block, marked above), and a door's or tall plant's top.
            sync.blockChanged(px, py, pz, sent, now, acked);
            if (ClickEffects.twoHigh(held) || ClickEffects.twoHigh(packetItem)) {
                sync.blockChanged(px, py + 1, pz, sent, now, acked);
            }
            if (held == BED || held < 0) {
                // The head goes one block in the player's facing.
                sync.blockChanged(px + 1, py, pz, sent, now, acked);
                sync.blockChanged(px - 1, py, pz, sent, now, acked);
                sync.blockChanged(px, py, pz + 1, sent, now, acked);
                sync.blockChanged(px, py, pz - 1, sent, now, acked);
            }
            return;
        }
        boolean lilyPad = held == LILY_PAD;
        if (held != BUCKET && held != WATER_BUCKET && held != LAVA_BUCKET && !lilyPad) {
            return;
        }
        com.rajozost.anticheat.core.self.SelfState self = session.context().self();
        if (!self.hasPosition() || !self.hasLook()) {
            return;
        }
        // The ray from the eyes (1.62, 1.54 sneaking) along the look, as Entity.getLook builds it.
        double yawRad = -self.yaw() * 0.017453292F - (float) Math.PI;
        double pitchRad = -self.pitch() * 0.017453292F;
        double cosPitch = -Math.cos(pitchRad);
        double lx = Math.sin(yawRad) * cosPitch;
        double ly = Math.sin(pitchRad);
        double lz = Math.cos(yawRad) * cosPitch;
        for (int e = 0; e < 2; e++) {
            double ex = self.x();
            double ey = self.y() + (e == 0 ? 1.62D : 1.54D);
            double ez = self.z();
            int lastX = Integer.MIN_VALUE;
            int lastY = Integer.MIN_VALUE;
            int lastZ = Integer.MIN_VALUE;
            for (double d = 0.0D; d <= BUCKET_REACH + RAY_STEP; d += RAY_STEP) {
                int cx = floor(ex + lx * d);
                int cy = floor(ey + ly * d);
                int cz = floor(ez + lz * d);
                if (cx == lastX && cy == lastY && cz == lastZ) {
                    continue;
                }
                if (lastX != Integer.MIN_VALUE) {
                    // A diagonal step passes one of the cells between: mark both sides.
                    changed(sync, own, cx, lastY, lastZ, sent, now, acked);
                    changed(sync, own, lastX, cy, lastZ, sent, now, acked);
                    changed(sync, own, lastX, lastY, cz, sent, now, acked);
                }
                changed(sync, own, cx, cy, cz, sent, now, acked);
                if (lilyPad) {
                    // ItemLilyPad.onItemRightClick: on the client too, on the water the ray reaches, one block up.
                    changed(sync, own, cx, cy + 1, cz, sent, now, acked);
                }
                lastX = cx;
                lastY = cy;
                lastZ = cz;
            }
        }
    }

    private static void changed(BlockSync sync, PlayerBlocks own, int x, int y, int z, long sent, long now, long acked) {
        sync.blockChanged(x, y, z, sent, now, acked);
        if (own != null) {
            own.touched(x, y, z, acked, now);
        }
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
