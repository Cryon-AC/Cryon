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
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import com.rajozost.anticheat.spigot.engine.TraceCells;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * This server as ViaVersion, ViaBackwards and ViaRewind show it to a 1.8 client: a 1.8.8 server, with its own blocks and
 * items in 1.8's numbers. Such a client is judged as there, by what is on its side of them ({@code ClientWire}).
 */
final class OldClientEngine implements ServerEngine {

    private static final Enchantment EFFICIENCY = Enchantment.getByKey(NamespacedKey.minecraft("efficiency"));
    private static final String TICK_END = "com.destroystokyo.paper.event.server.ServerTickEndEvent";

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

    /** Paper's: nothing is sent behind its end. */
    @Override
    public Runnable atTickEnd(Runnable task) {
        Listener listener = new Listener() { };
        try {
            Bukkit.getPluginManager().registerEvent(Class.forName(TICK_END).asSubclass(Event.class), listener,
                    EventPriority.LOWEST, (l, e) -> task.run(), JavaPlugin.getProvidingPlugin(OldClientEngine.class));
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("this server has no " + TICK_END, e);
        }
        return () -> HandlerList.unregisterAll(listener);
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
