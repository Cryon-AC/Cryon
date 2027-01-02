package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataType;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.nbt.NBT;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTList;
import com.github.retrooper.packetevents.protocol.nbt.NBTType;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.shield.AttributeSpoof;
import com.rajozost.anticheat.core.shield.EquipmentSpoof;
import com.rajozost.anticheat.core.shield.MetadataSpoof;
import com.rajozost.anticheat.core.shield.NameTags;
import com.rajozost.anticheat.core.shield.PlayerEntities;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import com.rajozost.anticheat.core.shield.ShownPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Anti-ESP / anti-Nametags: rewrites what one viewer is told about other players, so ESP, Nametags and ArmorHUD modules
 * learn nothing useful (see {@code docs/checks/anti-esp.md}). Called by {@link OutboundBridge} for every packet after
 * the bridge has fed the real values to the core, on the viewer's network thread, and touches no Bukkit API.
 */
final class EspShield {

    private final SessionRegistry sessions;
    private final Supplier<ShieldSettings> settings;
    private final Logger logger;
    /** What connections without a session were sent of the scoreboard ({@link #beforeSession}); normally for a moment. */
    private final ConcurrentHashMap<User, ShieldView> early = new ConcurrentHashMap<>();
    /** Null without the tab display names. */
    private final TabNames texts;
    private final ScoreShield scores;
    private final NameShield names;
    private volatile boolean failureLogged;

    EspShield(SessionRegistry sessions, Supplier<ShieldSettings> settings, Logger logger) {
        this.sessions = sessions;
        this.settings = settings;
        this.logger = logger;
        texts = TabNames.find(logger);
        scores = new ScoreShield(sessions, texts);
        names = new NameShield(sessions, texts, scores, logger);
    }

    void onPacketSend(PacketSendEvent event, Session session, PacketTypeCommon type) {
        try {
            rewrite(event, session, type);
        } catch (RuntimeException e) {
            failed(type, e);
        }
    }

    /** A packet the shield cannot handle goes out unchanged rather than breaking the connection. */
    private void failed(PacketTypeCommon type, RuntimeException e) {
        if (!failureLogged) {
            failureLogged = true;
            logger.log(Level.WARNING, "Anti-ESP could not rewrite " + type + "; it is sent unchanged (logged once)", e);
        }
    }

    /**
     * A packet to a connection without a session. The server sends the main scoreboard with the login, the session starts
     * in the join event after it: the teams the labels depend on (a name tag the server hides stays hidden) and the
     * scores are read from the first packet on. Whether this is a 1.7 client, which keeps the real names, is known later
     * ({@link #rewrite}).
     */
    void beforeSession(PacketSendEvent event, PacketTypeCommon type) {
        boolean teams = type == PacketType.Play.Server.TEAMS;
        if (!teams && !ScoreShield.isScoreboard(type)) {
            return;
        }
        try {
            ShieldSettings s = settings.get();
            if (!s.names() || texts == null) {
                return;
            }
            ShieldView view = early.computeIfAbsent(event.getUser(), u -> new ShieldView());
            if (teams) {
                NameShield.readTeam(event, view.tags);
            } else {
                scores.packet(event, event.getUser(), view, type, s.health());
            }
        } catch (RuntimeException e) {
            failed(type, e);
        }
    }

    /** The connection is gone (with or without a session); any thread. */
    void forget(User user) {
        early.remove(user);
    }

    private ShieldView view(Session session) {
        ShieldView view = session.shieldView();
        if (view == null) {
            view = early.remove(session.user());
            if (view == null) {
                view = new ShieldView();
            }
            session.shieldView(view);
            session.context().addListeners(new Tick(session, view));
        }
        return view;
    }

    /** Once per tick: what depends on how far the viewer is from the others. */
    private final class Tick implements PlayerContext.TransactionListener {
        private final Session session;
        private final ShieldView view;

        Tick(Session session, ShieldView view) {
            this.session = session;
            this.view = view;
        }

        @Override
        public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
            if (view.drawn.belowName() == null || !names(session)) {
                return;
            }
            try {
                SelfState self = player.self();
                NameStands.tick(session.user(), view.tags, view.drawn, self.x() * 32.0D, self.y() * 32.0D,
                        self.z() * 32.0D);
            } catch (RuntimeException e) {
                failed(PacketType.Play.Server.UPDATE_SCORE, e);
            }
        }
    }

    private void rewrite(PacketSendEvent event, Session session, PacketTypeCommon type) {
        ShieldView view = view(session);
        PlayerEntities players = view.players;
        int self = session.context().selfEntityId();
        ShieldSettings s = settings.get();
        boolean names = names(session);
        if (!names && view.scores.any()) {
            // A 1.7 client after all: it knows the others by their real names and draws their scores. Ahead of this
            // packet, which may be a newer score.
            User user = session.user();
            view.scores.revealAll((objective, owner, value) -> user.sendPacketSilently(ScoreShield.score(objective, owner, value)));
        }

        if (type == PacketType.Play.Server.SPAWN_PLAYER) {
            spawnPlayer(event, session, view, self, s, names);
        } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
            NameStands.destroy(event, view);
        } else if (type == PacketType.Play.Server.RESPAWN) {
            players.clear();
            view.tags.entitiesCleared();
        } else if (type == PacketType.Play.Server.JOIN_GAME) {
            players.clear();
            view.tags.clear();
            view.scores.clear();
            view.drawn.clear();
            if (names) {
                this.names.sort(event, session.user(), view.tags);
            }
        } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
            int id = entityId(event);
            if (!players.isOtherPlayer(id, self)) {
                return;
            }
            NameTags.Tag tag = names ? view.tags.tag(id) : null;
            if (s.health() || s.effects() || tag != null) {
                WrapperPlayServerEntityMetadata meta = new WrapperPlayServerEntityMetadata(event);
                List<EntityData<?>> entries = meta.getEntityMetadata();
                if (tag != null) {
                    NameStands.metadata(event, session.user(), view.tags, tag, NameStands.flags(entries));
                }
                List<EntityData<?>> spoofed = metadata(entries, s, players.shown(id));
                if (spoofed != null && spoofed.isEmpty()) {
                    // Nothing but values the client holds already. The packet alone would tell that the real ones changed.
                    event.setCancelled(true);
                } else if (spoofed != null) {
                    meta.setEntityMetadata(spoofed);
                    event.markForReEncode(true);
                }
            }
        } else if (type == PacketType.Play.Server.ENTITY_STATUS) {
            Object used = event.getLastUsedWrapper();
            if (used instanceof WrapperPlayServerEntityStatus && ((WrapperPlayServerEntityStatus) used).getStatus() == 3) {
                ShownPlayer shown = players.shown(((WrapperPlayServerEntityStatus) used).getEntityId());
                if (shown != null) {
                    shown.died();
                }
            }
        } else if (type == PacketType.Play.Server.UPDATE_ATTRIBUTES) {
            if (s.health() || s.effects()) {
                attributes(event, players, self, s);
            }
        } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE
                || type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
            if (names) {
                NameStands.relativeMove(event, view.tags);
            }
        } else if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
            if (names) {
                NameStands.teleport(event, session.user(), view.tags);
            }
        } else if (type == PacketType.Play.Server.ATTACH_ENTITY) {
            if (names) {
                NameStands.attach(event, session.user(), view.tags);
            }
        } else if (type == PacketType.Play.Server.ENTITY_EFFECT) {
            // OutboundBridge has already decoded effects (the buffer is consumed), so the wrapper is reused here.
            if (s.effects() && players.isOtherPlayer(new WrapperPlayServerEntityEffect(event).getEntityId(), self)) {
                event.setCancelled(true);
            }
        } else if (type == PacketType.Play.Server.REMOVE_ENTITY_EFFECT) {
            if (s.effects()
                    && players.isOtherPlayer(new WrapperPlayServerRemoveEntityEffect(event).getEntityId(), self)) {
                event.setCancelled(true);
            }
        } else if (type == PacketType.Play.Server.ENTITY_EQUIPMENT) {
            if (s.equipment() && players.isOtherPlayer(entityId(event), self)) {
                equipment(event, new WrapperPlayServerEntityEquipment(event));
            }
        } else if (type == PacketType.Play.Server.PLAYER_INFO) {
            if (names) {
                this.names.playerInfo(event, session, view, s.fakeName());
            }
        } else if (type == PacketType.Play.Server.TEAMS) {
            if (names) {
                this.names.teams(event, session, view.tags);
            }
        } else if (names && ScoreShield.isScoreboard(type)) {
            scores.packet(event, session.user(), view, type, s.health());
        }
    }

    /**
     * Whether this client gets the made-up names: fixed at login, not for 1.7 clients (ViaRewind replaces armor
     * stands with holograms that do not follow a vehicle, so the real name would hang where the player spawned), and
     * not without the tab display name (every entry would read the fake name).
     */
    private boolean names(Session session) {
        return session.spoofNames() && texts != null && !session.context().legacyClient();
    }

    /** The entity of a metadata or equipment packet, also when another listener or the bridge has decoded it. */
    static int entityId(PacketSendEvent event) {
        Object used = event.getLastUsedWrapper();
        return used instanceof WrapperPlayServerEntityMetadata ? ((WrapperPlayServerEntityMetadata) used).getEntityId()
                : used instanceof WrapperPlayServerEntityEquipment
                ? ((WrapperPlayServerEntityEquipment) used).getEntityId() : peekEntityId(event);
    }

    /**
     * The leading var-int entity id of a 1.8 metadata or equipment packet, read without decoding the rest: most of
     * these packets are about mobs and are left alone. The reader index is restored. Only valid while no wrapper has
     * read the buffer yet (a wrapper leaves the reader index at the end); -1 otherwise.
     */
    static int peekEntityId(PacketSendEvent event) {
        if (event.getLastUsedWrapper() != null) {
            return -1;
        }
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        try {
            return ByteBufHelper.readVarInt(buf);
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /** The 1.8 spawn packet carries the whole data watcher, health included (deprecated only for 1.15+). */
    @SuppressWarnings("deprecation")
    private void spawnPlayer(PacketSendEvent event, Session session, ShieldView view, int self, ShieldSettings s,
                             boolean names) {
        WrapperPlayServerSpawnPlayer spawn = new WrapperPlayServerSpawnPlayer(event);
        PlayerEntities players = view.players;
        int id = spawn.getEntityId();
        if (session.user() instanceof WireUser) {
            players.spawnedPlain(id);
        } else {
            players.spawned(id);
        }
        if (!players.isOtherPlayer(id, self)) {
            return;
        }
        if (names) {
            NameStands.spawned(event, session.user(), view.tags, spawn);
        }
        if (s.health() || s.effects()) {
            List<EntityData<?>> spoofed = metadata(spawn.getEntityMetadata(), s, players.shown(id));
            if (spoofed != null) {
                spawn.setEntityMetadata(spoofed);
                event.markForReEncode(true);
            }
        }
    }

    // ---- health and effects ---------------------------------------------------------------------------------------

    /**
     * The entries to send, maybe none, or null when nothing changes. The decoded entries are not modified; {@code shown}
     * takes note of what the client holds then.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<EntityData<?>> metadata(List<EntityData<?>> entries, ShieldSettings s, ShownPlayer shown) {
        if (entries == null) {
            return null;
        }
        List<EntityData<?>> out = null;
        for (int i = 0; i < entries.size(); i++) {
            EntityData<?> d = entries.get(i);
            Object value = d.getValue();
            Object sent = MetadataSpoof.entry(d.getIndex(), value, s, shown);
            if (sent != value && out == null) {
                out = new ArrayList<>(entries.subList(0, i));
            }
            if (sent != MetadataSpoof.OMIT && out != null) {
                out.add(sent == value ? d : new EntityData(d.getIndex(), (EntityDataType) d.getType(), sent));
            }
        }
        return out;
    }

    /** {@code S20} of another player without the attributes that name an effect ({@link AttributeSpoof}). */
    private static void attributes(PacketSendEvent event, PlayerEntities players, int self, ShieldSettings s) {
        // OutboundBridge has decoded it (the buffer is consumed): the new wrapper takes its values.
        WrapperPlayServerUpdateAttributes packet = new WrapperPlayServerUpdateAttributes(event);
        if (!players.isOtherPlayer(packet.getEntityId(), self)) {
            return;
        }
        List<WrapperPlayServerUpdateAttributes.Property> all = packet.getProperties();
        List<WrapperPlayServerUpdateAttributes.Property> kept = new ArrayList<>(all.size());
        for (WrapperPlayServerUpdateAttributes.Property p : all) {
            if (!AttributeSpoof.hidden(p.getKey(), s)) {
                kept.add(p);
            }
        }
        if (kept.isEmpty()) {
            event.setCancelled(true);
        } else if (kept.size() < all.size()) {
            packet.setProperties(kept);
            event.markForReEncode(true);
        }
    }

    // ---- equipment ------------------------------------------------------------------------------------------------

    private static void equipment(PacketSendEvent event, WrapperPlayServerEntityEquipment packet) {
        List<Equipment> items = packet.getEquipment();
        List<Equipment> out = new ArrayList<>(items.size());
        boolean changed = false;
        for (Equipment e : items) {
            ItemStack item = e.getItem();
            ItemStack stripped = strip(item);
            changed |= stripped != item;
            out.add(new Equipment(e.getSlot(), stripped));
        }
        if (changed) {
            packet.setEquipment(out);
            event.markForReEncode(true);
        }
    }

    /** The stripped copy of an item, or the item itself when stripping changes nothing. */
    static ItemStack strip(ItemStack item) {
        if (item == null || item.isEmpty()) {
            return item;
        }
        int damage = EquipmentSpoof.damage(item.getType().getMaxDurability(), item.getLegacyData());
        int amount = EquipmentSpoof.amount(item.getAmount());
        NBTCompound tag = item.getNBT();
        NBTCompound stripped = new NBTCompound();
        if (tag != null) {
            for (Map.Entry<String, NBT> e : tag.getTags().entrySet()) {
                if (EquipmentSpoof.keepRootTag(e.getKey())) {
                    stripped.setTag(e.getKey(), e.getValue().copy());
                }
            }
            NBT ench = tag.getTagOrNull(EquipmentSpoof.ENCH);
            if (EquipmentSpoof.glint(ench != null && ench.getType() == NBTType.LIST)) {
                stripped.setTag(EquipmentSpoof.ENCH, NBTList.createCompoundList());
            }
            NBTCompound display = tag.getCompoundTagOrNull(EquipmentSpoof.DISPLAY);
            if (display != null) {
                NBTCompound kept = new NBTCompound();
                for (Map.Entry<String, NBT> e : display.getTags().entrySet()) {
                    if (EquipmentSpoof.keepDisplayTag(e.getKey())) {
                        kept.setTag(e.getKey(), e.getValue().copy());
                    }
                }
                if (!kept.isEmpty()) {
                    stripped.setTag(EquipmentSpoof.DISPLAY, kept);
                }
            }
        }
        NBTCompound next = stripped.isEmpty() ? null : stripped;
        NBTCompound before = tag == null || tag.isEmpty() ? null : tag;
        if (damage == item.getLegacyData() && amount == item.getAmount() && Objects.equals(before, next)) {
            return item;
        }
        return ItemStack.builder()
                .type(item.getType())
                .amount(amount)
                .legacyData(damage)
                .nbt(next)
                .version(item.getVersion())
                .registryHolder(item.getRegistryHolder())
                .build();
    }
}
