package com.rajozost.anticheat.spigot.engine.modern;

import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.ModernGates;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.MainTick;
import com.rajozost.anticheat.spigot.engine.HiddenRock;
import com.rajozost.anticheat.spigot.engine.PacketBlocks;
import com.rajozost.anticheat.spigot.engine.PlayerTracker;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import com.rajozost.anticheat.spigot.engine.TraceCells;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Collections;
import java.util.Map;
import java.util.logging.Level;

/**
 * Paper 1.20-26.x ({@code docs/design/multi-server-version.md}), compiled against the Spigot API 1.17.1 for Java
 * 17 and loaded only on such a server ({@code ServerEngines}), behind {@code -Dcryon.modernServer=true}. A check runs on
 * it once the engine and its bridges have the server's facts that it judges by ({@code CheckRegistry.attachModern}).
 */
public final class ModernEngine implements ServerEngine {

    private static final String TICK_END = "com.destroystokyo.paper.event.server.ServerTickEndEvent";

    private final int protocol;
    private final String release;
    private PacketBlocks blocks;
    /** How fast its items break its blocks can be read. */
    private boolean digs;
    /** {@link CopyableItems} works here. */
    private boolean copies;
    private Map<String, double[]> entitySizes = Collections.emptyMap();
    private BaitBlocks baits;
    private RockBlocks rock;
    /** For 1.8 clients; null without ViaVersion for them here. */
    private OldClientEngine old;
    private ServerTracker tracker;

    public ModernEngine(int protocol, String release) {
        this.protocol = protocol;
        this.release = release;
    }

    @Override
    public int protocol() {
        return protocol;
    }

    @Override
    public String describe() {
        return release + " (protocol " + protocol + ")";
    }

    @Override
    public boolean fullPlatform() {
        return false;
    }

    @Override
    public ServerEngine forClient(int client) {
        return client == Protocols.V1_8 && old != null ? old : this;
    }

    @Override
    public void start(boolean releases) {
        // Else it answers our transactions itself for every client before 1.17.
        System.setProperty("com.viaversion.handlePingsAsInvAcknowledgements", "true");
        ModernItems.load();
        try {
            blocks = new ServerPacketBlocks(protocol);
            for (ClientVersion client : ClientVersion.values()) {
                if (releases && client.isRelease() && Protocols.followedOnModern(client.getProtocolVersion())) {
                    blocks.seenBy(client.getProtocolVersion()); // now, not as the first of them joins
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Bukkit.getLogger().log(Level.WARNING, "[Cryon] Cannot read this server's blocks: no check gets them.", e);
        }
        try {
            ServerDigs.load();
            Armor.load();
            digs = true;
        } catch (RuntimeException | LinkageError e) {
            Bukkit.getLogger().log(Level.WARNING, "[Cryon] Cannot read how fast this server's items break blocks.", e);
        }
        try {
            if (ModernGates.showsLookalikes(protocol, protocol)) {
                CopyableItems.load();
                copies = true;
            }
        } catch (RuntimeException | LinkageError e) {
            Bukkit.getLogger().log(Level.WARNING, "[Cryon] Cannot read what this server's items have of their own: no"
                    + " look-alikes.", e);
        }
        try {
            entitySizes = ServerEntities.sizes();
            baits = blocks == null ? null : new BaitBlocks();
            rock = blocks == null ? null : new RockBlocks();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Bukkit.getLogger().log(Level.WARNING, "[Cryon] Cannot read how large this server's entities or blocks are.", e);
        }
        try {
            ViaClient via = releases ? ViaClient.of(Protocols.V1_8, protocol) : null;
            if (via != null) {
                old = new OldClientEngine(this, OldBlocks.read(via, protocol, ServerBlocks.STATES.length),
                        OldItems.read(via, protocol));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Bukkit.getLogger().log(Level.WARNING, "[Cryon] Cannot read what a 1.8 client sees of this server.", e);
        }
        try {
            tracker = new ServerTracker(old == null ? null : old.opaque());
        } catch (RuntimeException | LinkageError e) {
            Bukkit.getLogger().log(Level.WARNING, "[Cryon] Cannot read whom this server sends its players: nobody is hidden"
                    + " behind walls.", e);
        }
        ServerNames.forget();
    }

    @Override
    public PlayerTracker tracker() {
        return tracker;
    }

    /** Paper's: nothing is sent behind its end. */
    @Override
    public Runnable atTickEnd(Runnable task) {
        Listener listener = new Listener() { };
        try {
            Bukkit.getPluginManager().registerEvent(Class.forName(TICK_END).asSubclass(Event.class), listener,
                    EventPriority.LOWEST, (l, e) -> task.run(), JavaPlugin.getProvidingPlugin(ModernEngine.class));
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("this server has no " + TICK_END, e);
        }
        return () -> HandlerList.unregisterAll(listener);
    }

    @Override
    public HiddenRock rock() {
        return rock;
    }

    @Override
    public int baitState(int block) {
        return baits == null ? -1 : baits.usual(block);
    }

    @Override
    public int air(World world, int x, int y, int z) {
        return baits == null ? -1 : baits.air(world, x, y, z);
    }

    @Override
    public TraceCells traceCells() {
        return blocks == null ? null : new StateCells(blocks);
    }

    @Override
    public Entity hookOut(PlayerFishEvent event) {
        switch (event.getState()) {
            case REEL_IN:
            case CAUGHT_FISH:
            case CAUGHT_ENTITY:
            case IN_GROUND:
                return event.isCancelled() ? event.getHook() : null;
            case FISHING:
                return event.isCancelled() ? null : event.getHook();
            default: // a fish comes, bites or gets away
                return event.getHook();
        }
    }

    @Override
    public Map<String, double[]> entitySizes() {
        return entitySizes;
    }

    @Override
    public boolean picksProjectile(String entityType) {
        Tag<EntityType> picked = Bukkit.getTag(Tag.REGISTRY_ENTITY_TYPES,
                NamespacedKey.minecraft("redirectable_projectile"), EntityType.class);
        if (picked == null) {
            return ServerEngine.super.picksProjectile(entityType); // before 1.20.5
        }
        return picked.getValues().stream().anyMatch(t -> t.getKey().toString().equals(entityType));
    }

    @Override
    public PacketBlocks blocks() {
        return blocks;
    }

    @Override
    public PacketWrapper<?> transaction(short id) {
        return new WrapperPlayServerPing(id);
    }

    @Override
    public PacketWrapper<?> canary(short id) {
        return null;
    }

    @Override
    public void send(User user, PacketWrapper<?> packet) {
        if (plays(user)) {
            user.sendPacket(packet);
        }
    }

    @Override
    public boolean plays(User user) {
        // PacketEvents switches the encoder's state as it writes CONFIGURATION_START, on this same thread.
        return user.getEncoderState() == ConnectionState.PLAY;
    }

    @Override
    public int heldItem(Object bukkitPlayer, int heldSlot) {
        return ModernItems.held(bukkitPlayer, heldSlot);
    }

    @Override
    public int heldItemId(Object bukkitPlayer, int heldSlot) {
        return ModernItems.id(bukkitPlayer, heldSlot);
    }

    @Override
    public int copyable(Object bukkitPlayer, int slot, int itemId) {
        return copies ? CopyableItems.amount(bukkitPlayer, slot, itemId) : 0;
    }

    @Override
    public com.github.retrooper.packetevents.protocol.item.ItemStack copyableStack(Object bukkitPlayer, int slot, int itemId) {
        return copies ? CopyableItems.stack(bukkitPlayer, slot, itemId) : null;
    }

    @Override
    public void resendInventory(Object bukkitPlayer) {
        Plugin plugin = JavaPlugin.getProvidingPlugin(ModernEngine.class);
        if (bukkitPlayer instanceof Player && plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin,
                    MainTick.timed(Perf.Part.OTHER, ((Player) bukkitPlayer)::updateInventory));
        }
    }

    @Override
    public boolean fullCharge(Object bukkitPlayer, int heldSlot) {
        return ModernItems.fullCharge(bukkitPlayer, heldSlot);
    }

    @Override
    public int itemUse(Object bukkitPlayer, int heldSlot) {
        return ModernItems.use(bukkitPlayer, heldSlot);
    }

    @Override
    public int digTarget(ConnectionEvents sink, long now, Player player, int client, int wireSlot, Vector3i p,
                         boolean sure) {
        ServerPacketBlocks seen = sure && digs && blocks != null ? (ServerPacketBlocks) blocks.seenBy(client) : null;
        if (seen != null) {
            ServerDigs.tell(sink, now, player, wireSlot, p, seen.view, client);
        }
        // The block has no 1.8 id: what reads those judges nothing here.
        sink.digTarget(now, p.getX(), p.getY(), p.getZ(), -1, Math.max(0, ModernItems.id(player, wireSlot)), 0);
        return -1;
    }
}
