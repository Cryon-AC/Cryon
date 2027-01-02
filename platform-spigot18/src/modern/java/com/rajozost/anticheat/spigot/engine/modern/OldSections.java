package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.blocks.WorldBlocks;
import org.bukkit.World;

import java.util.Collection;

/** One world's sections in the blocks a 1.8 client is shown, for the copy its checks read. Main thread. */
final class OldSections implements WorldBlocks.Source {

    private static final int SIDE = 16;

    private final World world;
    private final int minSection;
    /** By the server's block states. */
    private final char[] blocks;
    private final char[] ids = new char[SIDE * SIDE * SIDE];
    /** The section that {@link #ids} are of, if {@link #read} since {@link #begin}. */
    private int lastX;
    private int lastY;
    private int lastZ;
    private boolean read;
    private boolean any;
    private Object level;

    OldSections(World world, char[] blocks) {
        this.world = world;
        this.minSection = world.getMinHeight() >> 4;
        this.blocks = blocks;
    }

    @Override
    public void begin() {
        level = ServerBlocks.level(world);
        read = false;
    }

    /** Every block sent of a section asks for it: made once for all of them. */
    @Override
    public char[] section(int sectionX, int sectionY, int sectionZ) {
        if (!read || sectionX != lastX || sectionY != lastY || sectionZ != lastZ) {
            Object[] sections = ServerBlocks.sections(level, sectionX, sectionZ);
            if (sections == null) {
                return null;
            }
            read = false;
            any = false;
            for (int i = 0; i < ids.length; i++) {
                ids[i] = blocks[ServerBlocks.id(sections, minSection, i & 15, sectionY << 4 | i >> 8, i >> 4 & 15)];
                any |= ids[i] != 0;
            }
            lastX = sectionX;
            lastY = sectionY;
            lastZ = sectionZ;
            read = true;
        }
        return any ? ids : WorldBlocks.EMPTY;
    }

    @Override
    public int unsent(int sectionX, int sectionY, int sectionZ, short[] out) {
        Object[] changed = ServerBlocks.changed(level, sectionX, sectionZ);
        int i = sectionY - minSection;
        if (changed == null || i < 0 || i >= changed.length || changed[i] == null) {
            return 0;
        }
        Collection<?> cells = (Collection<?>) changed[i];
        if (cells.size() > out.length) {
            return WorldBlocks.ANY;
        }
        int n = 0;
        for (Object cell : cells) {
            int at = (Short) cell; // x << 8 | z << 4 | y
            out[n++] = (short) ((at & 15) << 8 | at & 0xF0 | at >> 8 & 15);
        }
        return n;
    }
}
