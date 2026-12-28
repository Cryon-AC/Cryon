package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.spigot.engine.PacketBlocks;
import com.rajozost.anticheat.spigot.engine.WorldBlocks;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

/** {@link PacketBlocks} by {@link ServerBlocks}, and what each item sets, asked of the server once at startup. */
final class ServerPacketBlocks implements PacketBlocks {

    private final short[] placed;
    private final Set<Short> doors = new HashSet<>();
    private final short[] poured;
    private final int mud;
    private final int piston;
    private final int stickyPiston;

    ServerPacketBlocks() throws ReflectiveOperationException {
        ServerBlocks.load();
        Material[] all = Material.values();
        placed = new short[all.length];
        poured = new short[all.length];
        Method item = Class.forName("org.bukkit.craftbukkit.util.CraftMagicNumbers").getMethod("getItem", Material.class);
        Class<?> blockItem = ServerBlockReader.type("net.minecraft.world.item.BlockItem");
        Class<?> wallItem = ServerBlockReader.type("net.minecraft.world.item.StandingAndWallBlockItem");
        Class<?> waterItem = ServerBlockReader.type("net.minecraft.world.item.PlaceOnWaterBlockItem");
        Class<?> bucket = ServerBlockReader.type("net.minecraft.world.item.BucketItem");
        Method block = blockItem.getMethod("getBlock");
        int water = ServerBlockReader.onlyState("water");
        for (Material m : all) {
            int i = m.ordinal();
            placed[i] = NOTHING;
            poured[i] = NOTHING;
            Object it = m.isLegacy() || !m.isItem() ? null : item.invoke(null, m);
            if (waterItem.isInstance(it)) {
                poured[i] = (short) ServerBlockReader.onlyState(block.invoke(it));
            } else if (wallItem.isInstance(it)) {
                placed[i] = (short) BlockStates.UNKNOWN;
            } else if (blockItem.isInstance(it)) {
                Object b = block.invoke(it);
                int only = ServerBlockReader.onlyState(b);
                placed[i] = (short) (only != BlockStates.UNKNOWN ? only
                        : ClientBlocks.stateOf(ServerBlockReader.blockOf(b)));
                if (ServerBlockReader.door(b)) {
                    doors.add(placed[i]);
                }
            } else if (bucket.isInstance(it)) {
                poured[i] = (short) (m == Material.BUCKET ? 0
                        : m == Material.LAVA_BUCKET ? ServerBlockReader.onlyState("lava") : water);
            }
        }
        mud = ServerBlockReader.onlyState("mud");
        piston = ServerBlockReader.blockId("piston");
        stickyPiston = ServerBlockReader.blockId("sticky_piston");
    }

    @Override
    public BlockTable table() {
        return ServerBlocks.TABLE;
    }

    @Override
    public WorldBlocks reader() {
        return new WorldReader();
    }

    @Override
    public int state(int id) {
        return ServerBlocks.state(id);
    }

    @Override
    public int at(Object bukkitPlayer, int x, int y, int z) {
        return at(bukkitPlayer, x, y, z, false);
    }

    @Override
    public int stateOfBlockAt(Object bukkitPlayer, int x, int y, int z) {
        return at(bukkitPlayer, x, y, z, true);
    }

    private static int at(Object bukkitPlayer, int x, int y, int z, boolean block) {
        if (!(bukkitPlayer instanceof Player)) {
            return BlockStates.UNKNOWN;
        }
        World world = ((Player) bukkitPlayer).getWorld();
        int lowest = world.getMinHeight() >> 4;
        try {
            Object[] sections = ServerBlocks.sections(ServerBlocks.level(world), x >> 4, z >> 4);
            return sections == null ? BlockStates.UNKNOWN : !block ? ServerBlocks.state(sections, lowest, x, y, z)
                    : ClientBlocks.stateOf(ServerBlocks.block(sections, lowest, x, y, z));
        } catch (RuntimeException e) {
            // The main thread was making room for one more block in the section (MissingPaletteEntryException and others).
            return BlockStates.UNKNOWN;
        }
    }

    @Override
    public boolean unsent(Object bukkitPlayer, int x, int y, int z) {
        if (!(bukkitPlayer instanceof Player)) {
            return true;
        }
        World world = ((Player) bukkitPlayer).getWorld();
        try {
            Object[] changed = ServerBlocks.changed(ServerBlocks.level(world), x >> 4, z >> 4);
            return changed != null && ServerBlocks.changed(changed, world.getMinHeight() >> 4, x, y, z);
        } catch (IndexOutOfBoundsException | NullPointerException e) {
            // The main thread was adding a cell to the set, or sending it.
            return true;
        }
    }

    @Override
    public boolean holdsBack(Player player) {
        return ServerBlocks.holdsBack(player);
    }

    @Override
    public void sendAgain(Player player, int x, int y, int z) {
        Block block = player.getWorld().getBlockAt(x, y, z);
        player.sendBlockChange(block.getLocation(), block.getBlockData());
    }

    @Override
    public int remains(int state) {
        return ServerBlocks.remains(state);
    }

    @Override
    public boolean piston(int blockId) {
        return blockId == piston || blockId == stickyPiston;
    }

    @Override
    public int placedBy(Object bukkitPlayer, int slot) {
        Material held = ModernItems.type(bukkitPlayer, slot);
        return held == null ? NOTHING : placed[held.ordinal()];
    }

    @Override
    public boolean door(int placed) {
        return placed < NOTHING && doors.contains((short) placed);
    }

    @Override
    public int turnedBy(Object bukkitPlayer, int slot) {
        Material held = ModernItems.type(bukkitPlayer, slot);
        return held == Material.POTION || held == Material.SPLASH_POTION || held == Material.LINGERING_POTION ? mud
                : NOTHING;
    }

    @Override
    public int pouredBy(Object bukkitPlayer, int slot) {
        Material held = ModernItems.type(bukkitPlayer, slot);
        return held == null ? NOTHING : poured[held.ordinal()];
    }
}
