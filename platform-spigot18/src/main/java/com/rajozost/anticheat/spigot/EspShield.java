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
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.protocol.util.LegacyComponent;
import com.github.retrooper.packetevents.protocol.util.LegacyComponent;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.adventure.AdventureSerializer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAttachEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnLivingEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.rajozost.anticheat.core.shield.EquipmentSpoof;
import com.rajozost.anticheat.core.shield.MetadataSpoof;
import com.rajozost.anticheat.core.shield.NameTags;
import com.rajozost.anticheat.core.shield.PlayerEntities;
import com.rajozost.anticheat.core.shield.ShieldSettings;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Anti-ESP / anti-Nametags: rewrites what one viewer is told about other players, so ESP, Nametags and ArmorHUD modules
 * learn nothing useful (see {@code docs/checks/anti-esp.md}). Called by {@link OutboundBridge} for every packet after
 * the bridge has fed the real values to the core, on the viewer's network thread, and touches no Bukkit API.
 */
final class EspShield {

    /** The client-only team that hides the fake name's nametag. */
    static final String HIDE_TEAM = "cryon-names";

    private final SessionRegistry sessions;
    private final CheckService checks;
    private final Logger logger;
    /** Reflection for the tab display name: its Adventure type may be relocated inside PacketEvents. */
    private final Method fromLegacy;
    private final Method getDisplayName;
    private final Method setDisplayName;
    private final Constructor<WrapperPlayServerPlayerInfo.PlayerData> newPlayerData;
    private volatile boolean failureLogged;

    EspShield(SessionRegistry sessions, CheckService checks, Logger logger) {
        this.sessions = sessions;
        this.checks = checks;
        this.logger = logger;
        Method from = null;
        Method get = null;
        Method set = null;
        Constructor<WrapperPlayServerPlayerInfo.PlayerData> data = null;
        try {
            from = AdventureSerializer.class.getMethod("fromLegacyFormat", String.class);
            get = WrapperPlayServerPlayerInfo.PlayerData.class.getMethod("getDisplayName");
            set = WrapperPlayServerPlayerInfo.PlayerData.class.getMethod("setDisplayName", from.getReturnType());
            data = WrapperPlayServerPlayerInfo.PlayerData.class.getConstructor(from.getReturnType(), UserProfile.class,
                    GameMode.class, int.class);
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("Anti-ESP: tab display names unavailable (" + e + "); anti-esp.names is ignored.");
            from = null;
        }
        this.fromLegacy = from;
        this.getDisplayName = get;
        this.setDisplayName = set;
        this.newPlayerData = data;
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
        boolean names = names(session);

        if (type == PacketType.Play.Server.SPAWN_PLAYER) {
            spawnPlayer(event, session, players, self, s, names);
        } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
            destroy(event, session, players);
        } else if (type == PacketType.Play.Server.RESPAWN) {
            players.clear();
            session.nameTags().entitiesCleared();
        } else if (type == PacketType.Play.Server.JOIN_GAME) {
            players.clear();
            session.nameTags().clear();
        } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
            int id = peekEntityId(event);
            if (!players.isOtherPlayer(id, self)) {
                return;
            }
            NameTags.Tag tag = names ? session.nameTags().tag(id) : null;
            if (s.health() || s.effects() || tag != null) {
                WrapperPlayServerEntityMetadata meta = new WrapperPlayServerEntityMetadata(event);
                List<EntityData<?>> entries = meta.getEntityMetadata();
                if (tag != null) {
                    int flags = flags(entries);
                    if (flags >= 0) {
                        session.nameTags().flags(tag, flags);
                        int offset = tag.standOffset();
                        if (session.nameTags().refresh(tag, viewerName(session))) {
                            User user = session.user();
                            int standId = tag.standId;
                            List<EntityData<?>> standMeta = standLabel(tag);
                            event.getTasksAfterSend().add(() -> user.sendPacketSilently(
                                    new WrapperPlayServerEntityMetadata(standId, standMeta)));
                            if (tag.standOffset() != offset) {
                                // Sneaking lowers vanilla's label by 0.125: the stand follows.
                                stand(tag).move(event, 0, tag.standOffset() - offset, 0);
                            }
                        }
                    }
                }
                List<EntityData<?>> spoofed = metadata(entries, s);
                if (spoofed != null) {
                    meta.setEntityMetadata(spoofed);
                    event.markForReEncode(true);
                }
            }
        } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE
                || type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
            if (names) {
                relativeMove(event, session);
            }
        } else if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
            if (names) {
                teleport(event, session);
            }
        } else if (type == PacketType.Play.Server.ATTACH_ENTITY) {
            if (names) {
                attach(event, session);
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
                equipment(event, new WrapperPlayServerEntityEquipment(event));
            }
        } else if (type == PacketType.Play.Server.PLAYER_INFO) {
            if (names) {
                playerInfo(event, session, s.fakeName());
            }
        } else if (type == PacketType.Play.Server.TEAMS) {
            if (names) {
                teams(event, session, s.fakeName());
            }
        }
    }

    /**
     * Whether this client gets the shared fake name: fixed at login, not for 1.7 clients (ViaRewind replaces armor
     * stands with holograms that do not follow a vehicle, so the real name would hang where the player spawned), and
     * not without the tab display name (every entry would read the fake name).
     */
    private boolean names(Session session) {
        return session.spoofNames() && fromLegacy != null && !session.context().legacyClient();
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
    private void spawnPlayer(PacketSendEvent event, Session session, PlayerEntities players, int self,
                             ShieldSettings s, boolean names) {
        WrapperPlayServerSpawnPlayer spawn = new WrapperPlayServerSpawnPlayer(event);
        int id = spawn.getEntityId();
        players.spawned(id);
        if (!players.isOtherPlayer(id, self)) {
            return;
        }
        if (names) {
            NameTags tags = session.nameTags();
            String real = spawn.getUUID() == null ? null : tags.realName(spawn.getUUID());
            if (real != null) {
                int flags = flags(spawn.getEntityMetadata());
                Vector3d at = spawn.getPosition();
                NameTags.Tag tag = tags.spawned(id, real, Math.max(0, flags), fixed(at.getX()), fixed(at.getY()),
                        fixed(at.getZ()));
                tags.refresh(tag, viewerName(session));
                User user = session.user();
                tag.handle = new NameStand(user, tag.standId);
                List<EntityData<?>> meta = standLabel(tag);
                meta.add(new EntityData<>(10, EntityDataTypes.BYTE, (byte) NameTags.STAND_FLAGS));
                Vector3d standAt = new Vector3d(tag.x / 32.0D, (tag.y + tag.standOffset()) / 32.0D, tag.z / 32.0D);
                event.getTasksAfterSend().add(() -> user.sendPacketSilently(new WrapperPlayServerSpawnLivingEntity(
                        tag.standId, new UUID(0L, tag.standId), EntityTypes.ARMOR_STAND, standAt, 0F, 0F, 0F,
                        Vector3d.zero(), meta)));
            }
        }
        if (s.health() || s.effects()) {
            List<EntityData<?>> spoofed = metadata(spawn.getEntityMetadata(), s);
            if (spoofed != null) {
                spawn.setEntityMetadata(spoofed);
                event.markForReEncode(true);
            }
        }
    }

    /** A destroyed player takes its name stand along, in the same packet. */
    private static void destroy(PacketSendEvent event, Session session, PlayerEntities players) {
        WrapperPlayServerDestroyEntities destroy = new WrapperPlayServerDestroyEntities(event);
        int[] ids = destroy.getEntityIds();
        int stands = 0;
        for (int id : ids) {
            players.destroyed(id);
            if (session.nameTags().tag(id) != null) {
                stands++;
            }
        }
        if (stands == 0) {
            return;
        }
        int[] all = java.util.Arrays.copyOf(ids, ids.length + stands);
        int n = ids.length;
        for (int id : ids) {
            NameTags.Tag tag = session.nameTags().destroyed(id);
            if (tag != null) {
                all[n++] = tag.standId;
            }
        }
        destroy.setEntityIds(all);
        event.markForReEncode(true);
    }

    // ---- the name stand follows its player ------------------------------------------------------------------------

    /**
     * The stand gets the same relative move as its player, so the client's {@code serverPos} of both stays
     * {@link NameTags.Tag#standOffset()} apart and both interpolate alike (3 steps, living entities). OutboundBridge
     * has decoded the packet; its wrapper is read without a copy.
     */
    private static void relativeMove(PacketSendEvent event, Session session) {
        Object used = event.getLastUsedWrapper();
        int id;
        double dx;
        double dy;
        double dz;
        if (used instanceof WrapperPlayServerEntityRelativeMove) {
            WrapperPlayServerEntityRelativeMove m = (WrapperPlayServerEntityRelativeMove) used;
            id = m.getEntityId();
            dx = m.getDeltaX();
            dy = m.getDeltaY();
            dz = m.getDeltaZ();
        } else if (used instanceof WrapperPlayServerEntityRelativeMoveAndRotation) {
            WrapperPlayServerEntityRelativeMoveAndRotation m = (WrapperPlayServerEntityRelativeMoveAndRotation) used;
            id = m.getEntityId();
            dx = m.getDeltaX();
            dy = m.getDeltaY();
            dz = m.getDeltaZ();
        } else {
            return;
        }
        NameTags.Tag tag = session.nameTags().tag(id);
        if (tag == null) {
            return;
        }
        int fx = fixed(dx);
        int fy = fixed(dy);
        int fz = fixed(dz);
        tag.x += fx;
        tag.y += fy;
        tag.z += fz;
        stand(tag).move(event, fx, fy, fz);
    }

    private static void teleport(PacketSendEvent event, Session session) {
        Object used = event.getLastUsedWrapper();
        if (!(used instanceof WrapperPlayServerEntityTeleport)) {
            return;
        }
        WrapperPlayServerEntityTeleport t = (WrapperPlayServerEntityTeleport) used;
        NameTags.Tag tag = session.nameTags().tag(t.getEntityId());
        if (tag == null) {
            return;
        }
        Vector3d pos = t.getPosition();
        tag.x = fixed(pos.getX());
        tag.y = fixed(pos.getY());
        tag.z = fixed(pos.getZ());
        User user = session.user();
        WrapperPlayServerEntityTeleport standTeleport = new WrapperPlayServerEntityTeleport(tag.standId,
                new Vector3d(tag.x / 32.0D, (tag.y + tag.standOffset()) / 32.0D, tag.z / 32.0D), 0F, 0F, false);
        event.getTasksAfterSend().add(() -> user.sendPacketSilently(standTeleport));
    }

    /**
     * The server stops moving a player who rides a vehicle (the client places it on the vehicle): the stand rides the
     * player meanwhile, so the name comes along (about 0.45 lower than vanilla). On the way off, the client puts the
     * dismounted stand on the player's head, the stand's own height, and the next moves keep both in step.
     */
    private static void attach(PacketSendEvent event, Session session) {
        Object used = event.getLastUsedWrapper();
        if (!(used instanceof WrapperPlayServerAttachEntity)) {
            return;
        }
        WrapperPlayServerAttachEntity a = (WrapperPlayServerAttachEntity) used;
        NameTags.Tag tag = a.isLeash() ? null : session.nameTags().tag(a.getAttachedId());
        if (tag == null) {
            return;
        }
        boolean riding = a.getHoldingId() != -1;
        if (riding == tag.riding) {
            return;
        }
        tag.riding = riding;
        User user = session.user();
        int standId = tag.standId;
        int vehicle = riding ? tag.entityId : -1;
        event.getTasksAfterSend().add(() -> user.sendPacketSilently(
                new WrapperPlayServerAttachEntity(standId, vehicle, false)));
    }

    private static NameStand stand(NameTags.Tag tag) {
        return (NameStand) tag.handle;
    }

    private static int fixed(double blocks) {
        return (int) Math.round(blocks * 32.0D);
    }

    /** Metadata index 0 (sneaking, invisible, ...) of a player, or -1 when the packet does not carry it. */
    private static int flags(List<EntityData<?>> entries) {
        if (entries != null) {
            for (int i = 0; i < entries.size(); i++) {
                EntityData<?> d = entries.get(i);
                if (d.getIndex() == 0 && d.getValue() instanceof Byte) {
                    return ((Byte) d.getValue()) & 0xFF;
                }
            }
        }
        return -1;
    }

    /** The stand's flags, name and name visibility as last refreshed ({@link NameTags#refresh}). */
    private static List<EntityData<?>> standLabel(NameTags.Tag tag) {
        List<EntityData<?>> meta = new ArrayList<>(4);
        meta.add(new EntityData<>(0, EntityDataTypes.BYTE, (byte) tag.sentFlags()));
        meta.add(new EntityData<>(2, EntityDataTypes.STRING, tag.sentLabel()));
        meta.add(new EntityData<>(3, EntityDataTypes.BYTE, (byte) (tag.sentShown() ? 1 : 0)));
        return meta;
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
        if (damage == item.getLegacyData() && Objects.equals(before, next)) {
            return item;
        }
        return ItemStack.builder()
                .type(item.getType())
                .amount(item.getAmount())
                .legacyData(damage)
                .nbt(next)
                .version(item.getVersion())
                .registryHolder(item.getRegistryHolder())
                .build();
    }


    // ---- names ----------------------------------------------------------------------------------------------------

    private void playerInfo(PacketSendEvent event, Session session, String fakeName) {
        WrapperPlayServerPlayerInfo info = new WrapperPlayServerPlayerInfo(event);
        WrapperPlayServerPlayerInfo.Action action = info.getAction();
        NameTags tags = session.nameTags();
        if (action == WrapperPlayServerPlayerInfo.Action.REMOVE_PLAYER) {
            for (WrapperPlayServerPlayerInfo.PlayerData entry : info.getPlayerDataList()) {
                if (entry.getUserProfile() != null) {
                    tags.tabRemoved(entry.getUserProfile().getUUID());
                }
            }
            return;
        }
        boolean add = action == WrapperPlayServerPlayerInfo.Action.ADD_PLAYER;
        if (!add && action != WrapperPlayServerPlayerInfo.Action.UPDATE_DISPLAY_NAME) {
            return;
        }
        UUID viewer = session.user().getUUID();
        boolean changed = false;
        for (WrapperPlayServerPlayerInfo.PlayerData entry : info.getPlayerDataList()) {
            UserProfile profile = entry.getUserProfile();
            UUID target = profile == null ? null : profile.getUUID();
            boolean serverDisplay = displayName(entry) != null;
            if (add) {
                // Only real connected players other than the viewer: NPCs and fake tab entries keep their names.
                if (target == null || target.equals(viewer) || sessions.get(target) == null
                        || profile.getName() == null) {
                    continue;
                }
                tags.tabAdded(target, profile.getName(), serverDisplay);
                // Same UUID and skin textures, the shared name. The decoded entry belongs to this viewer.
                entry.setUserProfile(new UserProfile(target, fakeName, profile.getTextureProperties()));
                changed = true;
            } else {
                if (target == null || tags.realName(target) == null) {
                    continue;
                }
                tags.serverDisplayName(target, serverDisplay);
            }
            String label = tags.tabLabelToSend(target);
            if (label != null) {
                setDisplayName(entry, label);
                changed = true;
            }
        }
        if (changed) {
            event.markForReEncode(true);
            if (add && tags.hideTeamToSend()) {
                hideFakeName(event, session, fakeName);
            }
        }
    }

    /**
     * Once per scoreboard: a team of the fake name alone, nametag visibility {@code never}, so vanilla does not draw
     * the fake name over the players (Nametags modules ignore it). Sent after this packet, so after the join.
     */
    private void hideFakeName(PacketSendEvent event, Session session, String fakeName) {
        WrapperPlayServerTeams.ScoreBoardTeamInfo info = emptyTeam();
        if (info == null) {
            if (!failureLogged) {
                failureLogged = true;
                logger.warning("Anti-ESP: cannot build a team with this PacketEvents; the fake name shows over players");
            }
            return;
        }
        User user = session.user();
        event.getTasksAfterSend().add(() -> user.sendPacketSilently(new WrapperPlayServerTeams(HIDE_TEAM,
                WrapperPlayServerTeams.TeamMode.CREATE, info, Collections.singletonList(fakeName))));
    }

    /** A team without name, prefix or suffix, its nametags hidden; null if this PacketEvents cannot build one. */
    private static WrapperPlayServerTeams.ScoreBoardTeamInfo emptyTeam() {
        try {
            for (Constructor<?> k : WrapperPlayServerTeams.ScoreBoardTeamInfo.class.getConstructors()) {
                if (k.getParameterTypes().length == 7 && k.getParameterTypes()[0] == LegacyComponent.class) {
                    // LegacyComponent's other constructor names Adventure's Component, which is not on the compile path.
                    LegacyComponent none = LegacyComponent.class.getConstructor(String.class).newInstance("");
                    return (WrapperPlayServerTeams.ScoreBoardTeamInfo) k.newInstance(none, none, none,
                            WrapperPlayServerTeams.NameTagVisibility.NEVER, WrapperPlayServerTeams.CollisionRule.ALWAYS,
                            null, WrapperPlayServerTeams.OptionData.NONE);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
        return null;
    }

    /**
     * Teams are read, never rewritten: the server's teams keep naming real players (the fake name is in none, so a
     * Teams module finds no teammate). A change can move a label or hide a name, so stands and tab entries are
     * refreshed after the packet.
     */
    private void teams(PacketSendEvent event, Session session, String fakeName) {
        WrapperPlayServerTeams teams = new WrapperPlayServerTeams(event);
        NameTags tags = session.nameTags();
        String name = teams.getTeamName();
        WrapperPlayServerTeams.ScoreBoardTeamInfo info = teams.getTeamInfo().orElse(null);
        switch (teams.getTeamMode()) {
            case CREATE:
                if (info == null) {
                    return;
                }
                tags.createTeam(name, legacy(info.getLegacyPrefix()), legacy(info.getLegacySuffix()),
                        visibility(info), seeFriendlyInvisibles(info), teams.getPlayers());
                break;
            case REMOVE:
                tags.removeTeam(name);
                break;
            case UPDATE:
                if (info == null) {
                    return;
                }
                tags.updateTeam(name, legacy(info.getLegacyPrefix()), legacy(info.getLegacySuffix()),
                        visibility(info), seeFriendlyInvisibles(info));
                break;
            case ADD_ENTITIES:
                tags.addMembers(name, teams.getPlayers());
                break;
            case REMOVE_ENTITIES:
                tags.removeMembers(name, teams.getPlayers());
                break;
            default:
                return;
        }
        refreshAll(event, session, fakeName);
    }

    /** Sends, after the current packet, every stand label and tab name that changed. */
    private void refreshAll(PacketSendEvent event, Session session, String fakeName) {
        NameTags tags = session.nameTags();
        String viewerName = viewerName(session);
        List<WrapperPlayServerEntityMetadata> stands = null;
        for (int slot = 0; slot < tags.tagCapacity(); slot++) {
            NameTags.Tag tag = tags.tagSlot(slot);
            if (tag != null && tags.refresh(tag, viewerName)) {
                if (stands == null) {
                    stands = new ArrayList<>();
                }
                stands.add(new WrapperPlayServerEntityMetadata(tag.standId, standLabel(tag)));
            }
        }
        List<WrapperPlayServerPlayerInfo.PlayerData> tab = null;
        for (UUID uuid : tags.tabEntries()) {
            String label = tags.tabLabelToSend(uuid);
            if (label != null) {
                if (tab == null) {
                    tab = new ArrayList<>();
                }
                tab.add(tabEntry(uuid, fakeName, label));
            }
        }
        if (stands == null && tab == null) {
            return;
        }
        User user = session.user();
        List<WrapperPlayServerEntityMetadata> standPackets = stands;
        List<WrapperPlayServerPlayerInfo.PlayerData> tabEntries = tab;
        event.getTasksAfterSend().add(() -> {
            if (standPackets != null) {
                for (WrapperPlayServerEntityMetadata p : standPackets) {
                    user.sendPacketSilently(p);
                }
            }
            if (tabEntries != null) {
                user.sendPacketSilently(new WrapperPlayServerPlayerInfo(
                        WrapperPlayServerPlayerInfo.Action.UPDATE_DISPLAY_NAME, tabEntries));
            }
        });
    }

    private static String legacy(LegacyComponent text) {
        return text == null ? "" : text.getLegacy();
    }

    private static NameTags.Visibility visibility(WrapperPlayServerTeams.ScoreBoardTeamInfo info) {
        WrapperPlayServerTeams.NameTagVisibility v = info.getTagVisibility();
        return v == null ? NameTags.Visibility.ALWAYS : NameTags.Visibility.of(v.getId());
    }

    private static boolean seeFriendlyInvisibles(WrapperPlayServerTeams.ScoreBoardTeamInfo info) {
        WrapperPlayServerTeams.OptionData o = info.getOptionData();
        return o != null && (o.getByteValue() & 0x02) != 0;
    }

    // Adventure's Component is not on the compile path (PacketEvents may relocate it): reflection.

    private Object displayName(WrapperPlayServerPlayerInfo.PlayerData entry) {
        try {
            return getDisplayName.invoke(entry);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("tab display name", e);
        }
    }

    private void setDisplayName(WrapperPlayServerPlayerInfo.PlayerData entry, String legacyText) {
        try {
            setDisplayName.invoke(entry, fromLegacy.invoke(null, legacyText));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("tab display name", e);
        }
    }

    private WrapperPlayServerPlayerInfo.PlayerData tabEntry(UUID uuid, String fakeName, String legacyText) {
        try {
            return newPlayerData.newInstance(fromLegacy.invoke(null, legacyText), new UserProfile(uuid, fakeName),
                    GameMode.SURVIVAL, 0);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("tab display name", e);
        }
    }

    private static String viewerName(Session session) {
        return session.user().getName();
    }
}
