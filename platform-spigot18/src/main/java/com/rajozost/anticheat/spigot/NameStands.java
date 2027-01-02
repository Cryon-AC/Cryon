package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAttachEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnLivingEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.rajozost.anticheat.core.shield.DrawnScores;
import com.rajozost.anticheat.core.shield.NameTags;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * The invisible armor stands that carry a renamed player's real name and, near by, the line a server shows below it
 * ({@link NameTags}): they come, follow and go with the player. Viewer's network thread.
 */
final class NameStands {

    private NameStands() {
    }

    /** A renamed player appears: its name stand right after it. */
    static void spawned(PacketSendEvent event, User user, NameTags tags, WrapperPlayServerSpawnPlayer spawn) {
        String real = spawn.getUUID() == null ? null : tags.realName(spawn.getUUID());
        if (real == null) {
            return;
        }
        Vector3d at = spawn.getPosition();
        NameTags.Tag tag = tags.spawned(spawn.getEntityId(), real, Math.max(0, metadataFlags(spawn)), fixed(at.getX()),
                fixed(at.getY()), fixed(at.getZ()));
        tags.refresh(tag, user.getName());
        tag.handle = new NameStand(user, tag.standId);
        WrapperPlayServerSpawnLivingEntity stand = stand(tag.standId, above(tag, tag.standOffset()), standLabel(tag));
        event.getTasksAfterSend().add(() -> user.sendPacketSilently(stand));
    }

    /** The 1.8 spawn packet carries the whole data watcher (deprecated only for 1.15+). */
    @SuppressWarnings("deprecation")
    private static int metadataFlags(WrapperPlayServerSpawnPlayer spawn) {
        return flags(spawn.getEntityMetadata());
    }

    private static WrapperPlayServerSpawnLivingEntity stand(int id, Vector3d at, List<EntityData<?>> meta) {
        meta.add(new EntityData<>(10, EntityDataTypes.BYTE, (byte) NameTags.STAND_FLAGS));
        return new WrapperPlayServerSpawnLivingEntity(id, new UUID(0L, id), EntityTypes.ARMOR_STAND, at, 0F, 0F, 0F,
                Vector3d.zero(), meta);
    }

    private static Vector3d above(NameTags.Tag tag, int offset) {
        return new Vector3d(tag.x / 32.0D, (tag.y + offset) / 32.0D, tag.z / 32.0D);
    }

    /** What the player's metadata packet changes on its stands. */
    static void metadata(PacketSendEvent event, User user, NameTags tags, NameTags.Tag tag, int flags) {
        if (flags < 0) {
            return;
        }
        tags.flags(tag, flags);
        int offset = tag.standOffset();
        if (!tags.refresh(tag, user.getName())) {
            return;
        }
        WrapperPlayServerEntityMetadata label = new WrapperPlayServerEntityMetadata(tag.standId, standLabel(tag));
        event.getTasksAfterSend().add(() -> user.sendPacketSilently(label));
        if (!tag.sentShown() || (flags & NameTags.FLAG_SNEAKING) != 0) {
            // Vanilla draws no line to a name that is hidden or dimmed.
            takeLine(event, user, tag);
        }
        // Sneaking lowers vanilla's label by 0.125: the stand follows.
        ((NameStand) tag.handle).move(event, 0, tag.standOffset() - offset, 0);
    }

    /** A destroyed player takes its stands along, in the same packet. */
    static void destroy(PacketSendEvent event, ShieldView view) {
        WrapperPlayServerDestroyEntities destroy = new WrapperPlayServerDestroyEntities(event);
        int[] ids = destroy.getEntityIds();
        int stands = 0;
        for (int id : ids) {
            view.players.destroyed(id);
            if (view.tags.tag(id) != null) {
                stands += view.tags.tag(id).line != null ? 2 : 1;
            }
        }
        if (stands == 0) {
            return;
        }
        int[] all = Arrays.copyOf(ids, ids.length + stands);
        int n = ids.length;
        for (int id : ids) {
            NameTags.Tag tag = view.tags.destroyed(id);
            if (tag != null) {
                all[n++] = tag.standId;
                if (tag.line != null) {
                    all[n++] = tag.lineId();
                }
            }
        }
        destroy.setEntityIds(all);
        event.markForReEncode(true);
    }

    // ---- the line below the name ----------------------------------------------------------------------------------

    /** Once per tick, when the client answers it: lines come and go with the viewer's distance. */
    static void tick(User user, NameTags tags, DrawnScores scores, double x, double y, double z) {
        for (int slot = 0; slot < tags.tagCapacity(); slot++) {
            NameTags.Tag tag = tags.tagSlot(slot);
            if (tag == null || tag.drawsLine(x, y, z) == (tag.line != null)) {
                continue;
            }
            if (tag.line != null) {
                hide(user, tag);
            } else {
                tag.line = scores.line(tag.realName);
                tag.lineHandle = new NameStand(user, tag.lineId());
                user.sendPacketSilently(stand(tag.lineId(), above(tag, NameTags.LABEL_OFFSET), lineLabel(tag)));
                ((NameStand) tag.handle).moveNow(NameTags.LINE_HEIGHT);
            }
        }
    }

    /** A score, or what is shown below the names, has changed ({@code owner} null: of everyone): after this packet. */
    static void lines(PacketSendEvent event, User user, NameTags tags, DrawnScores scores, String owner) {
        for (int slot = 0; slot < tags.tagCapacity(); slot++) {
            NameTags.Tag tag = tags.tagSlot(slot);
            if (tag == null || tag.line == null || owner != null && !owner.equals(tag.realName)) {
                continue;
            }
            String now = scores.line(tag.realName);
            if (now == null) {
                dropLine(event, user, tag);
            } else if (!now.equals(tag.line)) {
                tag.line = now;
                WrapperPlayServerEntityMetadata label = new WrapperPlayServerEntityMetadata(tag.lineId(), lineLabel(tag));
                event.getTasksAfterSend().add(() -> user.sendPacketSilently(label));
            }
        }
    }

    private static void hide(User user, NameTags.Tag tag) {
        tag.line = null;
        tag.lineHandle = null;
        user.sendPacketSilently(new WrapperPlayServerDestroyEntities(tag.lineId()));
        ((NameStand) tag.handle).moveNow(-NameTags.LINE_HEIGHT);
    }

    /** The line goes, after this packet, and the name comes down. */
    private static void dropLine(PacketSendEvent event, User user, NameTags.Tag tag) {
        if (takeLine(event, user, tag)) {
            ((NameStand) tag.handle).move(event, 0, -NameTags.LINE_HEIGHT, 0);
        }
    }

    private static boolean takeLine(PacketSendEvent event, User user, NameTags.Tag tag) {
        if (tag.line == null) {
            return false;
        }
        tag.line = null;
        tag.lineHandle = null;
        int id = tag.lineId();
        event.getTasksAfterSend().add(() -> user.sendPacketSilently(new WrapperPlayServerDestroyEntities(id)));
        return true;
    }

    private static List<EntityData<?>> lineLabel(NameTags.Tag tag) {
        List<EntityData<?>> meta = new ArrayList<>(4);
        meta.add(new EntityData<>(0, EntityDataTypes.BYTE, (byte) NameTags.FLAG_INVISIBLE));
        meta.add(new EntityData<>(2, EntityDataTypes.STRING, tag.line));
        meta.add(new EntityData<>(3, EntityDataTypes.BYTE, (byte) 1));
        return meta;
    }

    // ---- they follow their player ---------------------------------------------------------------------------------

    /**
     * The stand gets the same relative move as its player, so the client's {@code serverPos} of both stays
     * {@link NameTags.Tag#standOffset()} apart and both interpolate alike (3 steps, living entities). OutboundBridge
     * has decoded the packet; its wrapper is read without a copy.
     */
    static void relativeMove(PacketSendEvent event, NameTags tags) {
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
        NameTags.Tag tag = tags.tag(id);
        if (tag == null) {
            return;
        }
        int fx = fixed(dx);
        int fy = fixed(dy);
        int fz = fixed(dz);
        tag.x += fx;
        tag.y += fy;
        tag.z += fz;
        ((NameStand) tag.handle).move(event, fx, fy, fz);
        if (tag.line != null) {
            ((NameStand) tag.lineHandle).move(event, fx, fy, fz);
        }
    }

    static void teleport(PacketSendEvent event, User user, NameTags tags) {
        Object used = event.getLastUsedWrapper();
        if (!(used instanceof WrapperPlayServerEntityTeleport)) {
            return;
        }
        WrapperPlayServerEntityTeleport t = (WrapperPlayServerEntityTeleport) used;
        NameTags.Tag tag = tags.tag(t.getEntityId());
        if (tag == null) {
            return;
        }
        Vector3d pos = t.getPosition();
        tag.x = fixed(pos.getX());
        tag.y = fixed(pos.getY());
        tag.z = fixed(pos.getZ());
        WrapperPlayServerEntityTeleport standTeleport = new WrapperPlayServerEntityTeleport(tag.standId,
                above(tag, tag.standOffset()), 0F, 0F, false);
        event.getTasksAfterSend().add(() -> user.sendPacketSilently(standTeleport));
        if (tag.line != null) {
            WrapperPlayServerEntityTeleport lineTeleport = new WrapperPlayServerEntityTeleport(tag.lineId(),
                    above(tag, NameTags.LABEL_OFFSET), 0F, 0F, false);
            event.getTasksAfterSend().add(() -> user.sendPacketSilently(lineTeleport));
        }
    }

    /**
     * The server stops moving a player who rides a vehicle (the client places it on the vehicle): the stand rides the
     * player meanwhile, so the name comes along (about 0.45 lower than vanilla). On the way off, the client puts the
     * dismounted stand on the player's head, the stand's own height, and the next moves keep both in step.
     */
    static void attach(PacketSendEvent event, User user, NameTags tags) {
        Object used = event.getLastUsedWrapper();
        if (!(used instanceof WrapperPlayServerAttachEntity)) {
            return;
        }
        WrapperPlayServerAttachEntity a = (WrapperPlayServerAttachEntity) used;
        NameTags.Tag tag = a.isLeash() ? null : tags.tag(a.getAttachedId());
        if (tag == null) {
            return;
        }
        boolean riding = a.getHoldingId() != -1;
        if (riding == tag.riding) {
            return;
        }
        tag.riding = riding;
        if (riding) {
            dropLine(event, user, tag);
        }
        int standId = tag.standId;
        int vehicle = riding ? tag.entityId : -1;
        event.getTasksAfterSend().add(() -> user.sendPacketSilently(
                new WrapperPlayServerAttachEntity(standId, vehicle, false)));
    }

    static int fixed(double blocks) {
        return (int) Math.round(blocks * 32.0D);
    }

    /** Metadata index 0 (sneaking, invisible, ...) of a player, or -1 when the packet does not carry it. */
    static int flags(List<EntityData<?>> entries) {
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
    static List<EntityData<?>> standLabel(NameTags.Tag tag) {
        List<EntityData<?>> meta = new ArrayList<>(4);
        meta.add(new EntityData<>(0, EntityDataTypes.BYTE, (byte) tag.sentFlags()));
        meta.add(new EntityData<>(2, EntityDataTypes.STRING, tag.sentLabel()));
        meta.add(new EntityData<>(3, EntityDataTypes.BYTE, (byte) (tag.sentShown() ? 1 : 0)));
        return meta;
    }
}
