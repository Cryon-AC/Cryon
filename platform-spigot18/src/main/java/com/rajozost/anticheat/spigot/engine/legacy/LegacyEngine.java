package com.rajozost.anticheat.spigot.engine.legacy;

import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowConfirmation;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.blocks.WorldBlocks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.NumericBlocks;
import com.rajozost.anticheat.spigot.engine.PlayerTracker;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import com.rajozost.anticheat.spigot.engine.TraceCells;
import com.rajozost.anticheat.spigot.engine.UnsentBlocks;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerFishEvent;

/**
 * The 1.8.8 server (PaperSpigot 1.8.8 and its forks): Cryon's primary target. Classes in this package may use the
 * 1.8 Bukkit API freely ({@code ServerApiGuardTest} exempts them): only a 1.8.8 server ever loads them.
 */
public final class LegacyEngine implements ServerEngine {


    private final DirtyChunks dirty = new DirtyChunks();
    private final NumericBlocks numbers = new LegacyBlocks();

    @Override
    public int protocol() {
        return Protocols.V1_8;
    }

    @Override
    public String describe() {
        return "1.8.8 (protocol 47)";
    }

    @Override
    public TraceCells traceCells() {
        return new IdCells();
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
        return ItemUseKinds.held(bukkitPlayer, heldSlot);
    }

    @Override
    public int heldItemId(Object bukkitPlayer, int heldSlot) {
        return ItemUseKinds.heldId(bukkitPlayer, heldSlot);
    }

    @Override
    public int itemUse(Object bukkitPlayer, int heldSlot) {
        return ItemUseKinds.of(bukkitPlayer, heldSlot);
    }

    @Override
    public boolean lastArrow(Object bukkitPlayer, int heldSlot) {
        return ItemUseKinds.lastArrow(bukkitPlayer, heldSlot);
    }

    @Override
    public int digTarget(ConnectionEvents sink, long now, Player player, int client, int wireSlot, Vector3i p,
                         boolean sure) {
        return DigTargets.write(sink, now, player, wireSlot, p, sure);
    }

    @Override
    public int blockAt(Player player, Vector3i p) {
        return DigTargets.state(player, p) >> 4;
    }

    @Override
    public boolean mayBreakAtOnce(Player player, int wireSlot, int state, int hasteLevel, int protocol) {
        return DigTargets.mayBreakAtOnce(player, wireSlot, state, hasteLevel, protocol);
    }

    @Override
    public void unsentBlocks(World world, UnsentBlocks into) {
        dirty.read(world, into);
    }

    @Override
    public NumericBlocks numbers() {
        return numbers;
    }

    @Override
    public WorldBlocks.Source sections(World world) {
        return NmsSections.of(world, dirty);
    }

    @Override
    public int baitState(int block) {
        return NumericBlocks.bait(block);
    }

    @Override
    public int air(World world, int x, int y, int z) {
        return y > 0 && y < world.getMaxHeight() && world.isChunkLoaded(x >> 4, z >> 4)
                && world.getBlockAt(x, y, z).getType() == Material.AIR ? 0 : -1;
    }

    @Override
    public Entity hookOut(PlayerFishEvent event) {
        // The cast; every other state reels the hook in or loses it.
        return event.getState() == PlayerFishEvent.State.FISHING && !event.isCancelled() ? event.getHook() : null;
    }

    @Override
    public PlayerTracker tracker() {
        try {
            return new NmsTracker(Bukkit.getServer().getClass());
        } catch (ReflectiveOperationException | RuntimeException e) {
            Bukkit.getLogger().warning("[Cryon] This server's entity tracker cannot be read (" + e
                    + "): anti-esp.behind-walls hides nobody.");
            return null;
        }
    }

    @Override
    public Runnable atTickEnd(Runnable task) {
        try {
            return TickEnd.add(task);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Bukkit.getLogger().warning("[Cryon] This server does not let a plugin run at the end of its tick (" + e
                    + "): blocks a command or a plugin sets may make a legit move fail while the server catches up.");
            return null;
        }
    }
}
