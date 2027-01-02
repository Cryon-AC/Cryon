package com.rajozost.anticheat.core.check.vehicle;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.movement.Geysers;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.movement.vehicle.VehiclePhysics;

/** {@link VehicleWorld} on a modern server's blocks as PredictionA reads them. */
final class BlockSpace implements VehicleWorld {

    /** The blocks one move may span to each side; one that is further across is not looked at. */
    private static final int WIDEST = 16;
    /** {@link BlockTable#fluid} of still water. */
    private static final int SOURCE = 8;
    /** The top of a lily pad's box, and of no other block. */
    private static final double LILY_PAD = 1.5D / 16.0D;

    private final Geysers geysers = new Geysers();
    private PredictionWorld world;
    private double slip;

    /** Null if the client's blocks are not known: nothing is judged then. */
    BlockSpace of(PredictionWorld world) {
        this.world = world;
        return world.table() == null ? null : this;
    }

    @Override
    public boolean at(long acked, long nanos) {
        if (!world.noted(acked, nanos)) {
            return false;
        }
        world.peek(acked, nanos);
        return true;
    }

    @Override
    public int look(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        slip = VehiclePhysics.PLAIN_SLIP;
        if (maxX - minX > WIDEST || maxY - minY > WIDEST || maxZ - minZ > WIDEST) {
            return UNKNOWN;
        }
        int flags = world.pistonMoves() > 0 ? ODD : 0;
        int x1 = (int) Math.floor(maxX);
        int y1 = (int) Math.floor(maxY);
        int z1 = (int) Math.floor(maxZ);
        for (int x = (int) Math.floor(minX); x <= x1; x++) {
            for (int z = (int) Math.floor(minZ); z <= z1; z++) {
                if (world.borderWall(x, z) != 0) {
                    flags |= ODD;
                }
                for (int y = (int) Math.floor(minY); y <= y1; y++) {
                    int state = world.state(x, y, z);
                    if (state != 0) {
                        flags |= block(state);
                    }
                    if ((flags & (UNKNOWN | ODD)) == UNKNOWN && world.mayMove(x, y, z)) {
                        flags |= ODD;
                    }
                }
            }
        }
        return flags;
    }

    private int block(int state) {
        BlockTable table = world.table();
        if (state == BlockStates.UNKNOWN || (state & (BlockStates.OR_AIR | BlockStates.OR_STATE)) != 0
                || !BlockTable.holds(state)) {
            slip = VehiclePhysics.MAX_SLIP;
            return UNKNOWN;
        }
        if (table.is(state, BlockTable.UNSURE)) {
            return ODD; // powder snow, scaffolding, shulker boxes, moving pistons
        }
        int fluid = table.fluid(state);
        int flags = fluid == BlockTable.DRY ? 0 : (fluid & BlockTable.LAVA) != 0 ? LAVA
                : fluid == SOURCE ? WATER : WATER | FLOWING;
        switch (table.kind(state)) {
            case 0:
            case BlockTable.LADDER:
            case BlockTable.TRAPDOOR_OPEN:
            case BlockTable.GEYSER:
                break;
            default:
                flags |= ODD;
        }
        if (table.is(state, BlockTable.CLIMBABLE)) {
            flags |= CLIMB;
        }
        double[] boxes = table.boxes(state);
        if (boxes.length > 0) {
            boolean pad = boxes[4] == LILY_PAD;
            flags |= pad ? SOLID | PAD : SOLID;
            slip = Math.max(slip, pad ? VehiclePhysics.BOAT_AIR : table.friction(state));
        }
        return flags;
    }

    @Override
    public double geyser(double x, double y, double z, double half, double height) {
        return geysers.speed(world, x, y, z, half, height);
    }

    @Override
    public double slip() {
        return slip;
    }
}
