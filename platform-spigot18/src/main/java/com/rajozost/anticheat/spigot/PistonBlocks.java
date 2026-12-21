package com.rajozost.anticheat.spigot;

import java.lang.reflect.Field;
import java.util.List;

/**
 * How many of a piston event's blocks ({@code BlockPistonEvent.getBlocks}) the piston moves: CraftBukkit 1.8.8 lists
 * the {@code BlockPistonStructureHelper}'s moved blocks first, then the ones the move breaks, in a list that keeps both
 * helper lists ({@code BlockPiston.a(World, BlockPosition, EnumDirection, boolean)}: an anonymous {@code AbstractList}
 * over the final locals {@code moved} and {@code broken}). The client breaks the second kind instead of moving it.
 */
final class PistonBlocks {

    private static volatile Class<?> listClass;
    private static volatile Field movedField;

    private PistonBlocks() {
    }

    /** The number of moved blocks at the front of {@code blocks}, or -1 if this server's list does not tell. */
    static int moved(List<?> blocks) {
        if (blocks.isEmpty()) {
            return 0;
        }
        try {
            Field f = movedField;
            if (f == null || listClass != blocks.getClass()) {
                f = blocks.getClass().getDeclaredField("val$moved");
                f.setAccessible(true);
                movedField = f;
                listClass = blocks.getClass();
            }
            Object moved = f.get(blocks);
            if (!(moved instanceof List)) {
                return -1;
            }
            int n = ((List<?>) moved).size();
            return n <= blocks.size() ? n : -1;
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Another list (another server build): the move is not known, PredictionA does not judge it.
            return -1;
        }
    }
}
