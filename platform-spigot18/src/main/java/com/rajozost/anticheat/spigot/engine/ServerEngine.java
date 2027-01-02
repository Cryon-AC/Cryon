package com.rajozost.anticheat.spigot.engine;

import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.blocks.WorldBlocks;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerFishEvent;

import java.util.Collections;
import java.util.Map;

/**
 * Everything that depends on the server's own version, chosen once at startup by {@link ServerEngines#select}
 * ({@code docs/design/multi-server-version.md}). Only one implementation is loaded on a server, so calls through this
 * interface cost what a direct call costs once the JIT has inlined them; nothing branches on the server version per
 * packet or per tick.
 */
public interface ServerEngine {

    /** The server's protocol ({@code Protocols}; 47 for 1.8.8): every session gets it as its server version. */
    int protocol();

    /** One line for the startup log. */
    String describe();

    /**
     * True if the whole plugin runs on this server: the world services ({@code WallService} and the checks it drains),
     * the probes and baits, anti-ESP, the menu, the commands and every check. False runs only the packet
     * bridges and the pings (sessions and latency, no check), while the engine is being built (phase 2).
     */
    boolean fullPlatform();

    /**
     * The engine for a session whose client is of {@code protocol}: on a modern server a 1.8 one, which this server's
     * ViaVersion shows a 1.8.8 server, is judged as there.
     */
    default ServerEngine forClient(int protocol) {
        return this;
    }

    /** {@code heldSlot} of the calls below for the item in the off hand (a modern server's {@code Inventory.SLOT_OFFHAND}). */
    int SLOT_OFFHAND = 40;

    /**
     * Main thread, once, as the plugin is enabled: builds what the calls on the network threads read.
     *
     * @param releases whether clients of another release than the server's can join
     */
    default void start(boolean releases) {
    }

    /**
     * One own transaction with {@code id} (-1 .. -32767), which the client answers in order with everything before
     * it: an {@code S32} the client must answer on 1.8.8, a ping on 1.17+. Main thread or network thread.
     */
    PacketWrapper<?> transaction(short id);

    /**
     * BadPacketsQ's canary with {@code id}: a transaction the vanilla client reads and does not answer; null where the
     * server has none (1.17+ pings are always answered).
     */
    PacketWrapper<?> canary(short id);

    /**
     * Sends an own {@link #transaction} or {@link #canary}, on the connection's network thread, unless the client does
     * not {@linkplain #plays play}.
     */
    void send(User user, PacketWrapper<?> packet);

    /**
     * Whether a packet of the game written now reaches a client that has it, on the connection's network thread: a modern
     * server can send a player back to the configuration phase, and a packet of another phase ends the connection. Ask
     * before every packet written silently, which PacketEvents does not look at.
     */
    default boolean plays(User user) {
        return true;
    }

    /**
     * The held item as {@code id << 16 | damage} in 1.8 ids (0 for an empty hand; newer items: {@code
     * ConnectionEvents.ITEM_MODERN}), -1 if not known. A modern server's damage is 0, but for a potion of Instant Health
     * and a player's head, which have 1.8's. {@code heldSlot} is the hotbar slot from the client's last {@code C09} or
     * the server's last {@code S09}, or -1. Network thread.
     */
    int heldItem(Object bukkitPlayer, int heldSlot);

    /** The held item's 1.8 id (0 for an empty hand), -1 if not known; as {@link #heldItem}. */
    int heldItemId(Object bukkitPlayer, int heldSlot);

    /**
     * How many of an item ({@link #heldItemId}) the slot has, if all they have of their own is of {@link CopiedComponents};
     * else 0. As {@link #heldItem}.
     */
    default int copyable(Object bukkitPlayer, int slot, int itemId) {
        return 0;
    }

    /** Those, as the server's packets have them; null for none. Only for the moments when one is written: it costs more. */
    default ItemStack copyableStack(Object bukkitPlayer, int slot, int itemId) {
        return null;
    }

    /** Has the server write the player's whole inventory to the client, from the main thread. Network thread. */
    default void resendInventory(Object bukkitPlayer) {
    }

    /**
     * Whether a client attacks with the held item only once it is fully charged ({@code minimum_attack_charge}), as with
     * every spear that no plugin or data pack changed; as {@link #heldItem}.
     */
    default boolean fullCharge(Object bukkitPlayer, int heldSlot) {
        return false;
    }

    /** What using the held item does ({@code ConnectionEvents.USE_*}); as {@link #heldItem}. */
    int itemUse(Object bukkitPlayer, int heldSlot);

    /** A 1.8.8 server: a shot with the held bow takes the player's last arrow. As {@link #heldItem}. */
    default boolean lastArrow(Object bukkitPlayer, int heldSlot) {
        return false;
    }

    /**
     * Writes {@link ConnectionEvents#digTarget} for a dig START or FINISH at {@code p} before the server handles it;
     * returns the block state the server's world holds there ({@code id << 4 | data}), -1 if not known. {@code client}:
     * the player's protocol; {@code sure}: the client surely has that block there, else it is told as not known.
     * Network thread.
     */
    int digTarget(ConnectionEvents sink, long now, Player player, int client, int wireSlot, Vector3i p, boolean sure);

    /** A 1.8.8 server: the id of the block in the player's world, -1 if not known. Network thread. */
    default int blockAt(Player player, Vector3i p) {
        return -1;
    }

    /**
     * True if a dig START at a block the server's world holds {@code state} at ({@link #digTarget}'s answer) may have
     * broken it at once on a survival client of {@code protocol} with up to {@code hasteLevel} levels of Haste, or if
     * that is not known. Network thread.
     */
    default boolean mayBreakAtOnce(Player player, int wireSlot, int state, int hasteLevel, int protocol) {
        return true;
    }

    /**
     * Main thread: every block of {@code world} that has changed and that the server has not written to anyone yet. A
     * server that follows each client's blocks ({@link #blocks}) knows them there and gives none here.
     */
    default void unsentBlocks(World world, UnsentBlocks into) {
    }

    /** Its blocks and items in 1.8's numbers; null where no client is judged by those ({@link #fullPlatform}). */
    default NumericBlocks numbers() {
        return null;
    }

    /**
     * Main thread: whether the server has written less to the player's connection than the last tick handed to it, for a
     * reason of its own.
     */
    default boolean holdsBack(Player player) {
        return false;
    }

    /** Main thread: the world's own blocks as they are, or null where they cannot be read section by section. */
    default WorldBlocks.Source sections(World world) {
        return null;
    }

    /**
     * Main thread: runs {@code task} every tick after the worlds have handed their block changes to the connections.
     * Returns what ends it, or null where the server has no such place or does not need one ({@link #blocks}).
     */
    default Runnable atTickEnd(Runnable task) {
        return null;
    }

    /** Who is sent which player, or null: then nobody is hidden behind walls. */
    default PlayerTracker tracker() {
        return null;
    }

    /** The server's own blocks for the packets about them, or null: then no client's blocks are followed. */
    default PacketBlocks blocks() {
        return null;
    }

    /**
     * Main thread: what a block change names for one more of the block last dug ({@code AutoMineChecks.lastBlock}), -1
     * unless it is a whole block that stays where it is put.
     */
    default int baitState(int block) {
        return -1;
    }

    /** Main thread: what a block change names for the air in that cell, -1 if it holds anything else or is not loaded. */
    default int air(World world, int x, int y, int z) {
        return -1;
    }

    /** The rock in which XRayA hides its ores, or null on a server without them. */
    default HiddenRock rock() {
        return null;
    }

    /** The player's hook if it is out after this event, else null. */
    Entity hookOut(PlayerFishEvent event);

    /** Reads the blocks around one player for its traces; null while this server's cannot be read. */
    TraceCells traceCells();

    /** Width and height of each entity type by its name ({@code minecraft:pig}); one that is not told is not in it. */
    default Map<String, double[]> entitySizes() {
        return Collections.emptyMap();
    }

    /**
     * Whether a player's crosshair picks the projectile {@code entityType} ({@code minecraft:fireball}), so that a hit
     * sends it back: the tag {@code redirectable_projectile} (1.20.5+), which a data pack may change.
     */
    default boolean picksProjectile(String entityType) {
        return entityType.equals("minecraft:fireball");
    }
}
