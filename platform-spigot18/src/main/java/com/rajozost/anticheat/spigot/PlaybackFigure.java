package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.rajozost.anticheat.replay.clip.Figure;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * One player of a watched fight on the watching client: writes its {@link Figure} as packets, past every listener. Nothing
 * is written for what has not changed. Network thread of that client.
 */
final class PlaybackFigure {

    private static final int HURT = 2;
    private static final int FLAGS = 0;
    private static final int SKIN_PARTS = 10;
    /** Farther between two frames is a teleport, never shown as a glide. */
    private static final double JUMP = 8.0D;

    final CopyIdentity identity;
    private final Figure figure;
    private final List<Equipment> gear;
    private boolean shown;
    private int pose;
    // What the client was last sent, as the packets carry it: 1/32 block and 1/256 turn.
    private long sentX;
    private long sentY;
    private long sentZ;
    private int sentYaw;
    private int sentPitch;

    PlaybackFigure(CopyIdentity identity, Figure figure, List<Equipment> gear) {
        this.identity = identity;
        this.figure = figure;
        this.gear = gear;
    }

    boolean shown() {
        return shown;
    }

    /** Stands as in {@code frame}, {@code between} (0 to 1) of the way to the next. */
    void stand(User user, int frame, double between) {
        if (!figure.has(frame, Figure.SHOWN)) {
            hide(user);
            return;
        }
        double x = figure.x(frame);
        double y = figure.y(frame);
        double z = figure.z(frame);
        float yaw = figure.yaw(frame);
        float pitch = figure.pitch(frame);
        if (between > 0.0D && figure.has(frame + 1, Figure.SHOWN)) {
            double dx = figure.x(frame + 1) - x;
            double dy = figure.y(frame + 1) - y;
            double dz = figure.z(frame + 1) - z;
            if (dx * dx + dy * dy + dz * dz < JUMP * JUMP) {
                x += dx * between;
                y += dy * between;
                z += dz * between;
            }
            yaw += turn(yaw, figure.yaw(frame + 1)) * between;
            pitch += (figure.pitch(frame + 1) - pitch) * between;
        }
        if (shown) {
            move(user, x, y, z, yaw, pitch);
            pose(user, figure.pose(frame));
        } else {
            spawn(user, x, y, z, yaw, pitch, figure.pose(frame));
        }
    }

    /** The shortest way from one yaw to another, -180 to 180. */
    static float turn(float from, float to) {
        float d = (to - from) % 360.0F;
        return d >= 180.0F ? d - 360.0F : d < -180.0F ? d + 360.0F : d;
    }

    /** What it did in {@code frame}: its swing, its red flash, and sparks where the flagged player attacked it. */
    void act(User user, int frame) {
        if (!shown) {
            return;
        }
        if (figure.has(frame, Figure.SWING)) {
            user.writePacketSilently(new WrapperPlayServerEntityAnimation(identity.entityId,
                    WrapperPlayServerEntityAnimation.EntityAnimationType.SWING_MAIN_ARM));
        }
        if (figure.has(frame, Figure.ATTACKED)) {
            user.writePacketSilently(new WrapperPlayServerEntityAnimation(identity.entityId,
                    WrapperPlayServerEntityAnimation.EntityAnimationType.CRITICAL_HIT));
        }
        if (figure.has(frame, Figure.HURT)) {
            user.writePacketSilently(new WrapperPlayServerEntityStatus(identity.entityId, HURT));
        }
    }

    void hide(User user) {
        if (shown) {
            shown = false;
            user.writePacketSilently(new WrapperPlayServerDestroyEntities(identity.entityId));
        }
    }

    private void spawn(User user, double x, double y, double z, float yaw, float pitch, int posed) {
        shown = true;
        pose = posed;
        remember(x, y, z, yaw, pitch);
        List<EntityData<?>> data = new ArrayList<>(2);
        data.add(new EntityData<>(FLAGS, EntityDataTypes.BYTE, (byte) posed));
        data.add(new EntityData<>(SKIN_PARTS, EntityDataTypes.BYTE, (byte) 0x7F));
        user.writePacketSilently(new WrapperPlayServerSpawnPlayer(identity.entityId, identity.uuid,
                new Vector3d(x, y, z), yaw, pitch, data));
        for (Equipment piece : gear) {
            user.writePacketSilently(new WrapperPlayServerEntityEquipment(identity.entityId,
                    Collections.singletonList(piece)));
        }
        user.writePacketSilently(new WrapperPlayServerEntityHeadLook(identity.entityId, yaw));
    }

    private void move(User user, double x, double y, double z, float yaw, float pitch) {
        boolean turned = sentYaw != angle(yaw);
        if (!turned && sentPitch == angle(pitch) && sentX == fixed(x) && sentY == fixed(y) && sentZ == fixed(z)) {
            return;
        }
        remember(x, y, z, yaw, pitch);
        user.writePacketSilently(new WrapperPlayServerEntityTeleport(identity.entityId, new Vector3d(x, y, z), yaw, pitch,
                true));
        if (turned) {
            user.writePacketSilently(new WrapperPlayServerEntityHeadLook(identity.entityId, yaw));
        }
    }

    private void pose(User user, int posed) {
        if (posed != pose) {
            pose = posed;
            user.writePacketSilently(new WrapperPlayServerEntityMetadata(identity.entityId,
                    new ArrayList<>(Arrays.<EntityData<?>>asList(
                            new EntityData<>(FLAGS, EntityDataTypes.BYTE, (byte) posed)))));
        }
    }

    private void remember(double x, double y, double z, float yaw, float pitch) {
        sentX = fixed(x);
        sentY = fixed(y);
        sentZ = fixed(z);
        sentYaw = angle(yaw);
        sentPitch = angle(pitch);
    }

    private static long fixed(double blocks) {
        return (long) Math.floor(blocks * 32.0D);
    }

    private static int angle(float degrees) {
        return (int) (degrees * 256.0F / 360.0F) & 0xFF;
    }
}
