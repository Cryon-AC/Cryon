package com.rajozost.anticheat.spigot.engine.modern;

import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowConfirmation;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.blocks.WorldBlocks;
import com.rajozost.anticheat.core.movement.BreakSpeed;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.NumericBlocks;
import com.rajozost.anticheat.spigot.engine.OpaqueIds;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import com.rajozost.anticheat.spigot.engine.TraceCells;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.inventory.ItemStack;

/**
 * This server as ViaVersion, ViaBackwards and ViaRewind show it to a 1.8 client: a 1.8.8 server, with its own blocks and
 * items in 1.8's numbers. Such a client is judged as there, by what is on its side of them ({@code ClientWire}).
 */
final class OldClientEngine implements ServerEngine {

    private static final Enchantment EFFICIENCY = Enchantment.getByKey(NamespacedKey.minecraft("efficiency"));

    /** The client's world is no higher. */
    private static final int HIGHEST = 255;

    private final ModernEngine server;
    /** By the server's block states. */
    private final char[] blocks;
    private final OldItems items;
    private final OldNumbers numbers;

    OldClientEngine(ModernEngine server, char[] blocks, OldItems items) {
        this.server = server;
        this.blocks = blocks;
        this.items = items;
        this.numbers = new OldNumbers(blocks, items);
    }

    /** By the server's block states: what such a client is shown hides what is behind it. */
    boolean[] opaque() {
        boolean[] opaque = new boolean[blocks.length];
        for (int i = 0; i < opaque.length; i++) {
            opaque[i] = OpaqueIds.holds(blocks[i] >> 4);
        }
        return opaque;
    }

    @Override
    public int protocol() {
        return Protocols.V1_8;
    }

    @Override
    public String describe() {
        return "1.8 through ViaVersion";
    }

    @Override
    public boolean fullPlatform() {
        return true;
    }

    @Override
    public PacketWrapper<?> transaction(short id) {
        return new WrapperPlayServerWindowConfirmation(0, id, false);
    }

    @Override
    public PacketWrapper<?> canary(short id) {
        return new WrapperPlayServerWindowConfirmation(0, id, true);
    }

    @Override
    public void send(User user, PacketWrapper<?> packet) {
        user.sendPacket(packet);
    }

    @Override
    public int heldItem(Object bukkitPlayer, int heldSlot) {
        return items.held(bukkitPlayer, heldSlot);
    }

    @Override
    public int heldItemId(Object bukkitPlayer, int heldSlot) {
        return items.id(bukkitPlayer, heldSlot);
    }

    @Override
    public int itemUse(Object bukkitPlayer, int heldSlot) {
        return items.use(bukkitPlayer, heldSlot);
    }

    @Override
    public boolean lastArrow(Object bukkitPlayer, int heldSlot) {
        return items.lastArrow(bukkitPlayer, heldSlot);
    }

    @Override
    public int digTarget(ConnectionEvents sink, long now, Player player, int client, int wireSlot, Vector3i p,
                         boolean sure) {
        int state = numbers.state(player.getWorld(), p.getX(), p.getY(), p.getZ());
        sink.digTarget(now, p.getX(), p.getY(), p.getZ(), sure ? state >> 4 : -1,
                Math.max(0, items.id(player, wireSlot)), efficiency(player, wireSlot));
        return state;
    }

    @Override
    public int blockAt(Player player, Vector3i p) {
        int state = numbers.state(player.getWorld(), p.getX(), p.getY(), p.getZ());
        return state < 0 ? -1 : state >> 4;
    }

    @Override
    public boolean mayBreakAtOnce(Player player, int wireSlot, int state, int hasteLevel, int protocol) {
        return state < 0 || BreakSpeed.mayBreakAtOnce(state >>> 4, Math.max(0, items.id(player, wireSlot)),
                efficiency(player, wireSlot), hasteLevel, protocol);
    }

    private static int efficiency(Player player, int slot) {
        ItemStack item = ModernItems.stack(player.getInventory(), slot);
        return item == null ? 0 : item.getEnchantmentLevel(EFFICIENCY);
    }

    @Override
    public NumericBlocks numbers() {
        return numbers;
    }

    @Override
    public boolean holdsBack(Player player) {
        return ServerBlocks.holdsBack(player);
    }

    @Override
    public Runnable atTickEnd(Runnable task) {
        return server.atTickEnd(task);
    }

    @Override
    public WorldBlocks.Source sections(World world) {
        return new OldSections(world, blocks);
    }

    @Override
    public int baitState(int block) {
        return NumericBlocks.bait(block);
    }

    @Override
    public int air(World world, int x, int y, int z) {
        return y > 0 && y <= HIGHEST && numbers.state(world, x, y, z) == 0 ? 0 : -1;
    }

    @Override
    public Entity hookOut(PlayerFishEvent event) {
        return server.hookOut(event);
    }

    @Override
    public TraceCells traceCells() {
        return new OldCells(blocks);
    }
}
