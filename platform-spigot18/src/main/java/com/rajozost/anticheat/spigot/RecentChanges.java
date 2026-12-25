package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.util.LongIntMap;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import com.rajozost.anticheat.spigot.engine.UnsentBlocks;
import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Blocks changed by server events in the last {@link BlockSync#WINDOW_NANOS}, per world. Main thread only; entries
 * expire in the order they were added.
 */
final class RecentChanges implements UnsentBlocks {

    private static final class Change {
        final UUID world;
        final long key;
        final long nanos;

        Change(UUID world, long key, long nanos) {
            this.world = world;
            this.key = key;
            this.nanos = nanos;
        }
    }

    private final Map<UUID, Map<Long, Long>> byWorld = new HashMap<>();
    private final ArrayDeque<Change> order = new ArrayDeque<>();
    /** Blocks whose last change was a player breaking or placing them: world -> block key -> that player. */
    private final Map<UUID, Map<Long, UUID>> breakers = new HashMap<>();
    /**
     * For a block one player changed once in the window, the other state a client may still hold: air under a
     * placed block, the block before a break ({@code id << 4 | data}).
     */
    private final Map<UUID, Map<Long, Integer>> before = new HashMap<>();

    /**
     * Blocks whose every change in the window was a piston's ({@link #markPiston}): world -> block keys. PredictionA
     * follows those through the piston's {@code S24} ({@link PistonCells}).
     */
    private final Map<UUID, Map<Long, Boolean>> pistonOnly = new HashMap<>();

    /**
     * Blocks changed and not yet written to any client as this tick's drains start, and columns with whole sections of
     * them ({@code chunk key} to the sections' bits). A command or a plugin's task sets blocks without an event, and the
     * server writes them only in its next world tick: until then nothing else tells that the client has the old ones.
     * One set for all worlds: a block at the same place in another world is not known for the same one drain.
     */
    private LongIntMap unsent = new LongIntMap();
    private LongIntMap unsentSections = new LongIntMap();
    /** The same as the last tick's drains started: written since, but maybe after a click this tick's drains judge. */
    private LongIntMap unsentBefore = new LongIntMap();
    private LongIntMap unsentSectionsBefore = new LongIntMap();

    /** Once per tick, before {@link ServerEngine#unsentBlocks} is asked again. */
    void clearUnsent() {
        LongIntMap blocks = unsentBefore;
        unsentBefore = unsent;
        unsent = blocks;
        LongIntMap sections = unsentSectionsBefore;
        unsentSectionsBefore = unsentSections;
        unsentSections = sections;
        if (unsent.size() != 0) {
            unsent.clear();
        }
        if (unsentSections.size() != 0) {
            unsentSections.clear();
        }
    }

    @Override
    public void block(int x, int y, int z) {
        unsent.put(key(x, y, z), 1, 0);
    }

    @Override
    public void sections(int chunkX, int chunkZ, int sections) {
        long key = key(chunkX, 0, chunkZ);
        unsentSections.put(key, unsentSections.get(key, 0) | sections, 0);
    }

    /** True if the block changed and no client has been sent it. */
    boolean unsent(int x, int y, int z) {
        return in(unsent, unsentSections, x, y, z);
    }

    /** True if the block was {@link #unsent} in this tick's drains or the last's: at some time between the two. */
    boolean unsentLately(int x, int y, int z) {
        return unsent(x, y, z) || in(unsentBefore, unsentSectionsBefore, x, y, z);
    }

    private static boolean in(LongIntMap blocks, LongIntMap sections, int x, int y, int z) {
        return blocks.size() != 0 && blocks.get(key(x, y, z), 0) != 0
                || sections.size() != 0 && y >= 0 && y < 256
                        && (sections.get(key(x >> 4, 0, z >> 4), 0) >> (y >> 4) & 1) != 0;
    }

    void mark(Block block, long now) {
        mark(block, null, now, -1);
    }

    void markPiston(Block block, long now) {
        UUID world = block.getWorld().getUID();
        long key = key(block.getX(), block.getY(), block.getZ());
        Map<Long, Long> blocks = byWorld.get(world);
        Long last = blocks == null ? null : blocks.get(key);
        boolean onlyPistons = last == null || now - last >= BlockSync.WINDOW_NANOS || pistonOnly(world, key);
        mark(block, null, now, -1);
        if (onlyPistons) {
            Map<Long, Boolean> keys = pistonOnly.get(world);
            if (keys == null) {
                keys = new HashMap<>();
                pistonOnly.put(world, keys);
            }
            keys.put(key, Boolean.TRUE);
        }
    }

    private boolean pistonOnly(UUID world, long key) {
        Map<Long, Boolean> keys = pistonOnly.get(world);
        return keys != null && keys.containsKey(key);
    }

    /** True if every change of the block in the window was a piston's. */
    boolean pistonOnly(World world, int x, int y, int z) {
        return !pistonOnly.isEmpty() && pistonOnly(world.getUID(), key(x, y, z));
    }

    /** {@code prior}: the block's state before this change, -1 if not known. */
    void markBy(Block block, UUID breaker, long now, int prior) {
        mark(block, breaker, now, prior);
    }

    private void mark(Block block, UUID breaker, long now, int prior) {
        UUID world = block.getWorld().getUID();
        long key = key(block.getX(), block.getY(), block.getZ());
        Map<Long, Long> blocks = byWorld.get(world);
        if (blocks == null) {
            blocks = new HashMap<>();
            byWorld.put(world, blocks);
        }
        Long last = blocks.put(key, now);
        Map<Long, Boolean> pistonKeys = pistonOnly.get(world);
        if (pistonKeys != null && pistonKeys.remove(key) != null && pistonKeys.isEmpty()) {
            pistonOnly.remove(world);
        }
        if (last != null && now - last < BlockSync.WINDOW_NANOS) {
            // A second change in the window: the state between is not kept.
            prior = -1;
        }
        Map<Long, Integer> was = before.get(world);
        if (prior >= 0) {
            if (was == null) {
                was = new HashMap<>();
                before.put(world, was);
            }
            was.put(key, prior);
        } else if (was != null) {
            was.remove(key);
        }
        order.addLast(new Change(world, key, now));
        Map<Long, UUID> by = breakers.get(world);
        if (breaker != null) {
            if (by == null) {
                by = new HashMap<>();
                breakers.put(world, by);
            }
            by.put(key, breaker);
        } else if (by != null) {
            by.remove(key);
        }
    }

    /** As {@link #changed}, except that a block the player {@code self} broke or placed last does not count. */
    boolean changedByOther(World world, int x, int y, int z, long now, UUID self) {
        if (!changed(world, x, y, z, now)) {
            return false;
        }
        Map<Long, UUID> by = breakers.get(world.getUID());
        return by == null || !self.equals(by.get(key(x, y, z)));
    }

    /** The state a client may still hold instead of the world's ({@link #markBy}'s prior), -1 if not known. */
    int prior(World world, int x, int y, int z) {
        Map<Long, Integer> was = before.get(world.getUID());
        Integer s = was == null ? null : was.get(key(x, y, z));
        return s == null ? -1 : s;
    }

    /** When the block last changed (only for a block {@link #changed} now). */
    long changedAt(World world, int x, int y, int z) {
        return byWorld.get(world.getUID()).get(key(x, y, z));
    }

    boolean changed(World world, int x, int y, int z, long now) {
        if (byWorld.isEmpty()) {
            // The common case: no block event in the last window, so no boxed key per block lookup.
            return false;
        }
        Map<Long, Long> blocks = byWorld.get(world.getUID());
        Long at = blocks == null ? null : blocks.get(key(x, y, z));
        return at != null && now - at < BlockSync.WINDOW_NANOS;
    }

    void prune(long now) {
        Change c;
        while ((c = order.peekFirst()) != null && now - c.nanos >= BlockSync.WINDOW_NANOS) {
            order.pollFirst();
            Map<Long, Long> blocks = byWorld.get(c.world);
            Long at = blocks == null ? null : blocks.get(c.key);
            // Only if no later change of the same block renewed the entry.
            if (at != null && at == c.nanos) {
                blocks.remove(c.key);
                Map<Long, UUID> by = breakers.get(c.world);
                if (by != null && by.remove(c.key) != null && by.isEmpty()) {
                    breakers.remove(c.world);
                }
                Map<Long, Integer> was = before.get(c.world);
                if (was != null && was.remove(c.key) != null && was.isEmpty()) {
                    before.remove(c.world);
                }
                Map<Long, Boolean> keys = pistonOnly.get(c.world);
                if (keys != null && keys.remove(c.key) != null && keys.isEmpty()) {
                    pistonOnly.remove(c.world);
                }
                if (blocks.isEmpty()) {
                    byWorld.remove(c.world);
                }
            }
        }
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }
}
