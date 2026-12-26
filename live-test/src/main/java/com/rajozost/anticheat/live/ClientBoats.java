package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.tracking.Boats;
import com.rajozost.anticheat.live.net.Buf;

/**
 * The boats a 1.8 bot's client shows, which stop its player ({@code World.getCollidingBoundingBoxes}): the core's own
 * model, told every packet as the client handles it, so that there is only one order they can have come in.
 */
final class ClientBoats {

    private final Boats boats = new Boats();
    private final BoxList boxes = new BoxList();
    private final double[] box = new double[6];
    private long packets;

    BoxList boxes() {
        return boats.any() ? boxes : null;
    }

    void spawn(int id, int x, int y, int z) {
        boats.onSpawn(id, x, y, z, packets++);
        place();
    }

    /** {@code S15}-{@code S18}. */
    void move(int packet, int id, Buf in) {
        if (!boats.has(id)) {
            return;
        }
        if (packet == 0x18) {
            int x = in.readInt();
            int y = in.readInt();
            int z = in.readInt();
            in.readByte();
            in.readByte();
            boats.onTeleport(id, x, y, z, in.readBoolean(), packets++);
        } else {
            int x = packet == 0x16 ? 0 : in.readByte();
            int y = packet == 0x16 ? 0 : in.readByte();
            int z = packet == 0x16 ? 0 : in.readByte();
            if (packet != 0x15) {
                in.readByte();
                in.readByte();
            }
            boats.onMove(id, x, y, z, in.readBoolean(), packets++);
        }
        place();
    }

    void velocity(int id, int x, int y, int z) {
        boats.onVelocity(id, x, y, z, packets++);
        place();
    }

    void remove(int id) {
        boats.onDestroy(id, packets++);
        place();
    }

    void clear() {
        boats.clear();
    }

    /** After the player's tick. */
    void tick() {
        boats.tick(false);
        place();
    }

    private void place() {
        boats.packets(packets);
        boxes.clear();
        for (int s = boats.next(0, 0.0D, 0.0D, 0.0D, 1.0E9D); s >= 0; s = boats.next(s + 1, 0.0D, 0.0D, 0.0D, 1.0E9D)) {
            boats.copyBox(s, box, 0);
            boxes.add(box[0], box[1], box[2], box[3], box[4], box[5]);
        }
    }
}
