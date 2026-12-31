package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.PacketBlocks;
import com.rajozost.anticheat.spigot.engine.WorldBlocks;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static com.rajozost.anticheat.spigot.engine.modern.ServerNames.type;

/**
 * {@link PacketBlocks} by {@link ServerBlocks} as the clients of one release have them, and what each item sets, asked of
 * the server once at startup.
 */
final class ServerPacketBlocks implements PacketBlocks {

    final ClientView view;
    private final int server;
    /** Those of the other releases: this one for a release that has every block as the server's; empty if not known. */
    private final Map<Integer, Optional<ServerPacketBlocks>> others = new ConcurrentHashMap<>();
    private final short[] placed;
    private final short[] blocks;
    private final Set<Short> doors = new HashSet<>();
    private final short[] poured;
    private final int mud;
    private final int piston;
    private final int stickyPiston;

    /** The server's, of protocol {@code server}, as its own release has them. */
    ServerPacketBlocks(int server) throws ReflectiveOperationException {
        this(server, ClientView.own(server));
    }

    private ServerPacketBlocks(int server, ClientView view) throws ReflectiveOperationException {
        this.server = server;
        this.view = view;
        Material[] all = Material.values();
        placed = new short[all.length];
        blocks = new short[all.length];
        poured = new short[all.length];
        Method item = ServerNames.method(ServerBlocks.MAGIC, "getItem", Material.class);
        Class<?> blockItem = type("net.minecraft.world.item.BlockItem");
        Class<?> wallItem = type("net.minecraft.world.item.StandingAndWallBlockItem");
        Class<?> waterItem = type("net.minecraft.world.item."
                + (server >= Protocols.V26_4 ? "PlaceOnFluidBlockItem" : "PlaceOnWaterBlockItem"));
        Class<?> bucket = type("net.minecraft.world.item.BucketItem");
        Method block = ServerNames.method(blockItem, "getBlock");
        int water = ServerBlockReader.onlyState("water", view);
        for (Material m : all) {
            int i = m.ordinal();
            placed[i] = NOTHING;
            blocks[i] = (short) BlockStates.UNKNOWN;
            poured[i] = NOTHING;
            Object it = m.isLegacy() || !m.isItem() ? null : item.invoke(null, m);
            if (waterItem.isInstance(it)) {
                poured[i] = (short) ServerBlockReader.onlyState(block.invoke(it), view);
            } else if (wallItem.isInstance(it)) {
                placed[i] = (short) BlockStates.UNKNOWN;
            } else if (blockItem.isInstance(it)) {
                Object b = block.invoke(it);
                // For a block it does not know, the client's item is another too: which one, nobody says here.
                if (ServerBlockReader.known(b, view)) {
                    int only = ServerBlockReader.onlyState(b, view);
                    blocks[i] = (short) ClientBlocks.stateOf(ServerBlockReader.blockOf(b));
                    placed[i] = only != BlockStates.UNKNOWN ? (short) only : blocks[i];
                } else {
                    placed[i] = (short) BlockStates.UNKNOWN;
                }
                if (ServerBlockReader.door(b)) {
                    doors.add(placed[i]);
                }
            } else if (bucket.isInstance(it)) {
                poured[i] = (short) (m == Material.BUCKET ? 0
                        : m == Material.LAVA_BUCKET ? ServerBlockReader.onlyState("lava", view) : water);
            }
        }
        mud = ServerBlockReader.onlyState("mud", view);
        piston = ServerBlockReader.blockId("piston");
        stickyPiston = ServerBlockReader.blockId("sticky_piston");
    }

    @Override
    public PacketBlocks seenBy(int client) {
        return client == server ? this : others.computeIfAbsent(client, this::other).orElse(null);
    }

    private Optional<ServerPacketBlocks> other(int client) {
        ClientView other = ClientView.of(client, server);
        try {
            return other == null ? Optional.empty()
                    : Optional.of(other.equals(view) ? this : new ServerPacketBlocks(server, other));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot read this server's items", e);
        }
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
        return view.state(id);
    }

    @Override
    public int stateOfBlock(int id) {
        int of = view.block(id);
        return of < 0 ? BlockStates.UNKNOWN : ClientBlocks.stateOf(of);
    }

    @Override
    public int at(Object bukkitPlayer, int x, int y, int z) {
        return at(bukkitPlayer, x, y, z, false);
    }

    @Override
    public int stateOfBlockAt(Object bukkitPlayer, int x, int y, int z) {
        return at(bukkitPlayer, x, y, z, true);
    }

    private int at(Object bukkitPlayer, int x, int y, int z, boolean block) {
        if (!(bukkitPlayer instanceof Player)) {
            return BlockStates.UNKNOWN;
        }
        World world = ((Player) bukkitPlayer).getWorld();
        int lowest = world.getMinHeight() >> 4;
        try {
            Object[] sections = ServerBlocks.sections(ServerBlocks.level(world), x >> 4, z >> 4);
            if (sections == null) {
                return BlockStates.UNKNOWN;
            }
            int id = ServerBlocks.id(sections, lowest, x, y, z);
            return block ? stateOfBlock(id) : view.state(id, y);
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
    public int blockPlacedBy(Object bukkitPlayer, int slot) {
        Material held = ModernItems.type(bukkitPlayer, slot);
        return held == null ? BlockStates.UNKNOWN : blocks[held.ordinal()];
    }

    @Override
    public boolean door(int placed) {
        // One the client does not know may be a door to it.
        return placed == BlockStates.UNKNOWN ? view.shows() : placed < NOTHING && doors.contains((short) placed);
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
