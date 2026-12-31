package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnLivingEntity;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.sight.ArrowFlights;
import com.rajozost.anticheat.core.sight.PathCube;
import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * {@code arrow-path-blocker}: mods that draw where a drawn bow will hit end their line at the first entity in its way. While
 * a player draws a bow, its client alone has an invisible magma cube ahead ({@link PathCube}), so the line ends there.
 *
 * <p>A client's arrows bounce off it too, so it is gone before the client hears of an arrow that could meet it: the
 * player's own (the release takes it back at once, before the server shoots) and others' ({@link ArrowFlights}). A magma
 * cube, because it never burns, not even in lava: flames would show. It judges nobody.
 *
 * <p>A player without a drawn bow costs a volatile read a tick.
 */
final class ArrowPathBlocker implements PlayerContext.ItemUseListener, PlayerContext.TickListener {

    private static final double TICK_NANOS = 50_000_000D;
    /** Blocks a tick a player may come to run at within a round trip: more than sprint-jumping. */
    private static final double RUN = 0.4D;
    /** Farther away it covers too little; reached above about 700 ms, or at an elytra's speed. */
    private static final double FARTHEST = 14D;
    private static final byte ARROW = 60;
    private static final int LONGEST_PAUSE = 60;
    /** The cube goes this many ticks before an arrow comes, and a round trip more. */
    private static final int AHEAD = 12;
    /** 1.8's metadata: the invisible flag, silent, and a slime's size. */
    private static final List<EntityData<?>> UNSEEN = Arrays.asList(
            new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x20), new EntityData<>(4, EntityDataTypes.BYTE, (byte) 1),
            new EntityData<>(16, EntityDataTypes.BYTE, (byte) PathCube.SIZE));

    private final Session session;
    /** Network thread writes. */
    private volatile boolean drawing;
    /** Main thread writes: what Bukkit knows of the player allows it, and the cube's id, 0 before the first draw. */
    private volatile boolean fits;
    private volatile int entityId;
    // Network thread.
    private final PathCube cube = new PathCube();
    private final ArrowFlights arrows = new ArrowFlights();
    private boolean on;
    private boolean shown;
    private int pause;
    private long acked;
    private boolean moved;
    private double lastX;
    private double lastY;
    private double lastZ;

    ArrowPathBlocker(Session session) {
        this.session = session;
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        drawing = kind == ConnectionEvents.USE_BOW;
        moved = false;
        hide();
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        drawing = false;
        hide();
    }

    @Override
    public void onItemUseMayEnd(PlayerContext player) {
        // It most likely goes on, and a cube too many is in nobody's way.
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (!player.skipsTicks()) {
            arrows.tick(player.latency().ackedSequence());
        }
    }

    /** Main thread, once a tick, before {@link #begin}. {@link Pinger} asks {@link WatchOnly} first. */
    void check() {
        if (!drawing) {
            return;
        }
        if (entityId == 0) {
            entityId = CopyIdentity.nextEntityId();
        }
        Player player = Bukkit.getPlayer(session.context().uuid());
        fits = player != null && !player.isDead() && !player.isInsideVehicle() && !player.hasPermission(Permissions.BYPASS)
                && (player.getGameMode() == GameMode.SURVIVAL || player.getGameMode() == GameMode.ADVENTURE);
    }

    /** Network thread, right before the transaction that begins a server tick; {@code on}: the setting. */
    void begin(boolean on) {
        if (on && !this.on) {
            pause = LONGEST_PAUSE; // the arrows already in the air were not followed
            arrows.clear();
        }
        this.on = on;
        if (pause > 0) {
            pause--;
        }
        PlayerContext player = session.context();
        long answered = player.latency().ackedSequence();
        if (player.skipsTicks() && answered != acked) {
            arrows.tick(answered); // it does not tell of every tick, but it runs
        }
        acked = answered;
        if (!drawing) {
            return;
        }
        SelfState self = player.self();
        double speed = moved ? length(self.x() - lastX, self.y() - lastY, self.z() - lastZ) : FARTHEST;
        moved = self.hasPosition() && self.hasLook();
        lastX = self.x();
        lastY = self.y();
        lastZ = self.z();
        double need = PathCube.CLEAR + (later(System.nanoTime()) + 1D) * Math.max(RUN, speed);
        // 1.7's mobs push each other about; a boat it touched would drift away from where the server has it.
        if (!on || !fits || pause > 0 || need > FARTHEST || player.legacyClient() || player.boats().any()) {
            hide();
            return;
        }
        double eye = self.y() + (self.sneaking() ? Protocols.sneakEyeHeight(player.protocol()) : SelfState.EYE_HEIGHT);
        if (shown && cube.holds(self.x(), eye, self.z(), self.yaw(), self.pitch(), need)) {
            if (inAnArrowsWay()) {
                hide();
            }
            return;
        }
        // Anew instead of a teleport, which the client would slide through the blocks between.
        hide();
        cube.place(self.x(), eye, self.z(), self.yaw(), self.pitch(), need);
        if (!inAnArrowsWay()) {
            show();
        }
    }

    /** Ticks until the client reads what is written now, seen from its newest move here. */
    private double later(long now) {
        LatencyTracker latency = session.context().latency();
        return Math.max(0L, Math.max(latency.medianRttNanos(), latency.oldestPendingAgeNanos(now))) / TICK_NANOS + 1D;
    }

    /** Network thread, before the server's packet is written. */
    void before(PacketSendEvent event, PacketTypeCommon type) {
        if (!on) {
            return;
        }
        if (type == PacketType.Play.Server.SPAWN_ENTITY) {
            arrow((ByteBuf) event.getByteBuf());
        } else if (type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK || type == PacketType.Play.Server.EXPLOSION
                || type == PacketType.Play.Server.RESPAWN || type == PacketType.Play.Server.ENTITY_VELOCITY
                && new WrapperPlayServerEntityVelocity(event).getEntityId() == session.context().selfEntityId()) {
            // It may throw the player into the cube before the server hears of the move.
            pause = Math.max(pause, (int) Math.min(LONGEST_PAUSE, later(System.nanoTime()) + 1D));
            hide();
        }
    }

    /** An arrow in a 1.8 {@code S0E}, read as {@link ObjectSpawns#spawn} does. */
    private void arrow(ByteBuf buf) {
        int at = buf.readerIndex();
        while (buf.getByte(at++) < 0) {
            // The entity id.
        }
        if (buf.getByte(at) != ARROW) {
            return;
        }
        boolean speed = buf.getInt(at + 15) > 0;
        arrows.add(session.context().latency().sentSequence(), buf.getInt(at + 1) / 32D, buf.getInt(at + 5) / 32D, buf.getInt(at + 9) / 32D,
                speed ? buf.getShort(at + 19) / 8000D : 0D, speed ? buf.getShort(at + 21) / 8000D : 0D,
                speed ? buf.getShort(at + 23) / 8000D : 0D);
        if (shown && inAnArrowsWay()) {
            hide();
        }
    }

    private boolean inAnArrowsWay() {
        return arrows.meet(cube, AHEAD + (int) Math.min(LONGEST_PAUSE, later(System.nanoTime())));
    }

    private static double length(double x, double y, double z) {
        return Math.sqrt(x * x + y * y + z * z);
    }

    private void show() {
        shown = true;
        session.user().writePacketSilently(new WrapperPlayServerSpawnLivingEntity(entityId, new UUID(0L, entityId),
                EntityTypes.MAGMA_CUBE, new Vector3d(cube.x(), cube.y(), cube.z()), 0F, 0F, 0F, Vector3d.zero(), UNSEEN));
    }

    private void hide() {
        if (!shown) {
            return;
        }
        shown = false;
        User user = session.user();
        if (session.engine().plays(user)) {
            user.sendPacketSilently(new WrapperPlayServerDestroyEntities(entityId));
        }
    }

    /** Network thread: a click on an entity; true if it was on the cube, which the server does not have. */
    boolean takes(WrapperPlayClientInteractEntity click, PacketReceiveEvent event, long now) {
        if (entityId == 0 || click.getEntityId() != entityId) {
            return false;
        }
        event.setCancelled(true);
        if (click.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
            session.sink().clientHiddenAttack(now, entityId);
        }
        return true;
    }

    /** Main thread: the client stays when the plugin goes. */
    void stop() {
        User user = session.user();
        if (user != null) {
            ChannelHelper.runInEventLoop(user.getChannel(), () -> {
                on = false;
                drawing = false;
                hide();
            });
        }
    }
}
