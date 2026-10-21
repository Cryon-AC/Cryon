package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataType;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.nbt.NBT;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTList;
import com.github.retrooper.packetevents.protocol.nbt.NBTShort;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.adventure.AdventureSerializer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateScore;
import com.rajozost.anticheat.core.shield.EquipmentSpoof;
import com.rajozost.anticheat.core.shield.MetadataSpoof;
import com.rajozost.anticheat.core.shield.PlayerEntities;
import com.rajozost.anticheat.core.shield.ShieldSettings;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Anti-ESP / anti-Nametags: rewrites what one viewer is told about other players, so ESP, Nametags and ArmorHUD
 * modules learn nothing useful (see {@code docs/checks/anti-esp.md}). Called by {@link OutboundBridge} for every
 * packet after the bridge has fed the real values to the core, on the viewer's network thread, and touches no
 * Bukkit API.
 *
 * <p>PacketEvents hands every connection its own decoded copy of the packet (it decodes the bytes this connection
 * is about to send), so a rewrite never reaches another viewer, and the server's packet object is never touched.
 * A packet is only re-encoded when something actually changed.
 *
 * <p>Only other players are shielded: entity ids spawned as players ({@code S0C}) other than the viewer's own. Mobs
 * and the viewer itself (whose health arrives through {@code S06 UpdateHealth}) are never touched.
 */
final class EspShield {

    private final SessionRegistry sessions;
    private final CheckService checks;
    private final Logger logger;
    private final Function<String, UUID> online;
    /** Reflection for the tab display name: its Adventure type may be relocated inside PacketEvents. */
    private final Method fromLegacy;
    private final Method getDisplayName;
    private final Method setDisplayName;
    private volatile boolean failureLogged;

    EspShield(SessionRegistry sessions, CheckService checks, Logger logger) {
        this.sessions = sessions;
        this.checks = checks;
        this.logger = logger;
        this.online = sessions::onlineUuid;
        Method from = null;
        Method get = null;
        Method set = null;
        try {
            from = AdventureSerializer.class.getMethod("fromLegacyFormat", String.class);
            get = WrapperPlayServerPlayerInfo.PlayerData.class.getMethod("getDisplayName");
            set = WrapperPlayServerPlayerInfo.PlayerData.class.getMethod("setDisplayName", from.getReturnType());
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("Anti-ESP: tab display names unavailable (" + e + "); show-real-name-in-tab is ignored.");
            from = null;
        }
        this.fromLegacy = from;
        this.getDisplayName = get;
        this.setDisplayName = set;
    }

    void onPacketSend(PacketSendEvent event, Session session, PacketTypeCommon type) {
        try {
            rewrite(event, session, type);
        } catch (RuntimeException e) {
            // A packet the shield cannot handle goes out unchanged rather than breaking the connection.
            if (!failureLogged) {
                failureLogged = true;
                logger.log(Level.WARNING, "Anti-ESP could not rewrite " + type + "; it is sent unchanged (logged once)", e);
            }
        }
    }

    private void rewrite(PacketSendEvent event, Session session, PacketTypeCommon type) {
        PlayerEntities players = session.playerEntities();
        int self = session.context().selfEntityId();
        ShieldSettings s = checks.shield();

        if (type == PacketType.Play.Server.SPAWN_PLAYER) {
            spawnPlayer(event, players, self, s);
        } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
            for (int id : new WrapperPlayServerDestroyEntities(event).getEntityIds()) {
                players.destroyed(id);
            }
        } else if (type == PacketType.Play.Server.RESPAWN || type == PacketType.Play.Server.JOIN_GAME) {
            players.clear();
        } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
            if ((s.health() || s.effects()) && players.isOtherPlayer(peekEntityId(event), self)) {
                WrapperPlayServerEntityMetadata meta = new WrapperPlayServerEntityMetadata(event);
                List<EntityData<?>> spoofed = metadata(meta.getEntityMetadata(), s);
                if (spoofed != null) {
                    meta.setEntityMetadata(spoofed);
                    event.markForReEncode(true);
                }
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
            if (s.equipment() && players.isOtherPlayer(peekEntityId(event), self)) {
                equipment(event, new WrapperPlayServerEntityEquipment(event), s.keepGlint(), s.leatherArmor());
            }
        } else if (type == PacketType.Play.Server.PLAYER_INFO) {
            if (session.spoofNames()) {
                playerInfo(event, session, s.showRealNameInTab());
            }
        } else if (type == PacketType.Play.Server.TEAMS) {
            if (session.spoofNames()) {
                teams(event, session);
            }
        } else if (type == PacketType.Play.Server.UPDATE_SCORE) {
            if (session.spoofNames()) {
                WrapperPlayServerUpdateScore score = new WrapperPlayServerUpdateScore(event);
                String name = score.getEntityName();
                String spoofed = session.pseudonyms().name(name, viewerName(session), online);
                if (spoofed != name) {
                    score.setEntityName(spoofed);
                    event.markForReEncode(true);
                }
            }
        }
    }

    /**
     * The leading var-int entity id of a 1.8 metadata or equipment packet, read without decoding the rest: most of
     * these packets are about mobs and are left alone. The reader index is restored. Only valid while no wrapper has
     * read the buffer yet (a wrapper leaves the reader index at the end); -1 otherwise.
     */
    private static int peekEntityId(PacketSendEvent event) {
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
    private static void spawnPlayer(PacketSendEvent event, PlayerEntities players, int self, ShieldSettings s) {
        WrapperPlayServerSpawnPlayer spawn = new WrapperPlayServerSpawnPlayer(event);
        players.spawned(spawn.getEntityId());
        if ((s.health() || s.effects()) && players.isOtherPlayer(spawn.getEntityId(), self)) {
            List<EntityData<?>> spoofed = metadata(spawn.getEntityMetadata(), s);
            if (spoofed != null) {
                spawn.setEntityMetadata(spoofed);
                event.markForReEncode(true);
            }
        }
    }

    // ---- health and effects ---------------------------------------------------------------------------------------

    /** A new list with the replaced entries, or null when nothing changes. The decoded entries are not modified. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<EntityData<?>> metadata(List<EntityData<?>> entries, ShieldSettings s) {
        if (entries == null) {
            return null;
        }
        List<EntityData<?>> out = null;
        for (int i = 0; i < entries.size(); i++) {
            EntityData<?> d = entries.get(i);
            Object value = d.getValue();
            Object spoofed = MetadataSpoof.replacement(d.getIndex(), value, s);
            if (spoofed != value) {
                if (out == null) {
                    out = new ArrayList<>(entries);
                }
                out.set(i, new EntityData(d.getIndex(), (EntityDataType) d.getType(), spoofed));
            }
        }
        return out;
    }

    // ---- equipment ------------------------------------------------------------------------------------------------

    private static void equipment(PacketSendEvent event, WrapperPlayServerEntityEquipment packet, boolean keepGlint,
                                  boolean leatherArmor) {
        List<Equipment> items = packet.getEquipment();
        List<Equipment> out = new ArrayList<>(items.size());
        boolean changed = false;
        for (Equipment e : items) {
            ItemStack item = e.getItem();
            ItemStack stripped = strip(item, keepGlint, leatherArmor && e.getSlot() != EquipmentSlot.MAIN_HAND);
            changed |= stripped != item;
            out.add(new Equipment(e.getSlot(), stripped));
        }
        if (changed) {
            packet.setEquipment(out);
            event.markForReEncode(true);
        }
    }

    /** The stripped copy of an item, or the item itself when stripping changes nothing. */
    private static ItemStack strip(ItemStack item, boolean keepGlint, boolean leatherArmor) {
        if (item == null || item.isEmpty()) {
            return item;
        }
        ItemType type = item.getType();
        if (leatherArmor) {
            // Through Object: ResourceLocation's Adventure supertype is not on the compile classpath.
            Object name = type.getName();
            String leather = EquipmentSpoof.leatherFor(String.valueOf(name));
            ItemType disguise = leather(leather);
            if (disguise != null) {
                type = disguise;
            }
        }
        int damage = EquipmentSpoof.damage(item.getType().getMaxDurability(), item.getLegacyData());
        NBTCompound tag = item.getNBT();
        NBTCompound stripped = new NBTCompound();
        boolean enchanted = false;
        if (tag != null) {
            for (Map.Entry<String, NBT> e : tag.getTags().entrySet()) {
                if (EquipmentSpoof.keepRootTag(e.getKey())) {
                    stripped.setTag(e.getKey(), e.getValue().copy());
                }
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
            enchanted = nonEmptyList(tag, EquipmentSpoof.ENCHANTMENTS)
                    || nonEmptyList(tag, EquipmentSpoof.STORED_ENCHANTMENTS);
        }
        if (EquipmentSpoof.glint(enchanted, keepGlint)) {
            NBTCompound glint = new NBTCompound();
            glint.setTag("id", new NBTShort(EquipmentSpoof.GLINT_ID));
            glint.setTag("lvl", new NBTShort(EquipmentSpoof.GLINT_LEVEL));
            NBTList<NBTCompound> list = NBTList.createCompoundList();
            list.addTag(glint);
            stripped.setTag(EquipmentSpoof.ENCHANTMENTS, list);
        }
        NBTCompound next = stripped.isEmpty() ? null : stripped;
        NBTCompound before = tag == null || tag.isEmpty() ? null : tag;
        if (type == item.getType() && damage == item.getLegacyData() && Objects.equals(before, next)) {
            return item;
        }
        return ItemStack.builder()
                .type(type)
                .amount(item.getAmount())
                .legacyData(damage)
                .nbt(next)
                .version(item.getVersion())
                .registryHolder(item.getRegistryHolder())
                .build();
    }

    private static ItemType leather(String name) {
        if (name == null) {
            return null;
        }
        switch (name) {
            case "minecraft:leather_helmet":
                return ItemTypes.LEATHER_HELMET;
            case "minecraft:leather_chestplate":
                return ItemTypes.LEATHER_CHESTPLATE;
            case "minecraft:leather_leggings":
                return ItemTypes.LEATHER_LEGGINGS;
            case "minecraft:leather_boots":
                return ItemTypes.LEATHER_BOOTS;
            default:
                return null;
        }
    }

    private static boolean nonEmptyList(NBTCompound tag, String name) {
        NBT list = tag.getTagOrNull(name);
        return list instanceof NBTList && !((NBTList<?>) list).isEmpty();
    }

    // ---- names ----------------------------------------------------------------------------------------------------

    private void playerInfo(PacketSendEvent event, Session session, boolean showRealName) {
        WrapperPlayServerPlayerInfo info = new WrapperPlayServerPlayerInfo(event);
        if (info.getAction() != WrapperPlayServerPlayerInfo.Action.ADD_PLAYER) {
            // Every other action names players by UUID only.
            return;
        }
        UUID viewer = session.user().getUUID();
        boolean changed = false;
        for (WrapperPlayServerPlayerInfo.PlayerData entry : info.getPlayerDataList()) {
            UserProfile profile = entry.getUserProfile();
            UUID target = profile == null ? null : profile.getUUID();
            // Only real connected players other than the viewer: NPCs and fake tab entries keep their names.
            if (target == null || target.equals(viewer) || sessions.get(target) == null) {
                continue;
            }
            String real = profile.getName();
            String pseudonym = session.pseudonyms().of(target, n -> online.apply(n) != null);
            // A new profile: same UUID and skin textures, other name. The decoded entry belongs to this viewer.
            entry.setUserProfile(new UserProfile(target, pseudonym, profile.getTextureProperties()));
            if (showRealName && real != null) {
                showInTab(entry, real);
            }
            changed = true;
        }
        if (changed) {
            event.markForReEncode(true);
        }
    }

    /** Sets the tab display name to the real name, unless the server already set one. */
    private void showInTab(WrapperPlayServerPlayerInfo.PlayerData entry, String real) {
        if (fromLegacy == null) {
            return;
        }
        try {
            if (getDisplayName.invoke(entry) == null) {
                setDisplayName.invoke(entry, fromLegacy.invoke(null, real));
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("tab display name", e);
        }
    }

    private void teams(PacketSendEvent event, Session session) {
        WrapperPlayServerTeams teams = new WrapperPlayServerTeams(event);
        WrapperPlayServerTeams.TeamMode mode = teams.getTeamMode();
        if (mode != WrapperPlayServerTeams.TeamMode.CREATE && mode != WrapperPlayServerTeams.TeamMode.ADD_ENTITIES
                && mode != WrapperPlayServerTeams.TeamMode.REMOVE_ENTITIES) {
            return;
        }
        Collection<String> players = teams.getPlayers();
        if (players == null || players.isEmpty()) {
            return;
        }
        List<String> spoofed = session.pseudonyms().names(players, viewerName(session), online);
        if (spoofed != null) {
            teams.setPlayers(spoofed);
            event.markForReEncode(true);
        }
    }

    private static String viewerName(Session session) {
        return session.user().getName();
    }
}
