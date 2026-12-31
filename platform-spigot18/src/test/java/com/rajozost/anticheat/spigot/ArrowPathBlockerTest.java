package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnLivingEntity;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.sight.PathCube;
import io.netty.buffer.ByteBuf;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The arrow path blocker on the wire of a 1.8.8 server. */
class ArrowPathBlockerTest {

    private static final int BOW = 261;
    private static final int ID = 77;

    private final SlotWire wire = new SlotWire();
    private final ArrowPathBlocker blocker = wire.session.arrowPath;
    private final List<PacketWrapper<?>> own = new ArrayList<>();
    private boolean on = true;

    private static final int ARROWS_LAND = 60;
    private short transaction;

    ArrowPathBlockerTest() throws ReflectiveOperationException {
        // What the main thread asks Bukkit.
        set("fits", true);
        set("entityId", ID);
        ModernWire.Api.silent = own::add;
        wire.session.context().addListeners(blocker); // as CheckRegistry does
        ticks(ARROWS_LAND);
    }

    @AfterEach
    void nobodyListens() {
        ModernWire.Api.silent = packet -> { };
    }

    private void set(String field, Object value) throws ReflectiveOperationException {
        Field f = ArrowPathBlocker.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(blocker, value);
    }

    /** As Pinger does. */
    private void serverTick() {
        blocker.begin(on);
        short id = --transaction;
        wire.session.sink().serverTransaction(wire.now, 0, id, false);
        wire.transactions.add(id);
    }

    private void ticks(int n) {
        for (int i = 0; i < n; i++) {
            serverTick();
            wire.answer();
            wire.clientTick();
        }
    }

    private void draw() {
        wire.session.sink().traceItemUse(wire.now, ConnectionEvents.USE_BOW);
        wire.session.sink().clientBlockPlace(wire.now, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    private void release() {
        wire.receive(PacketType.Play.Client.PLAYER_DIGGING, buf -> buf.writeByte(5).writeLong(0L).writeByte(0));
    }

    private void look(float yaw) {
        wire.session.sink().clientFlying(wire.now, false, 0D, 0D, 0D, true, yaw, 0F, true);
    }

    /** The names of what the client was sent since the last call. */
    private List<String> told() {
        List<String> told = new ArrayList<>();
        for (PacketWrapper<?> p : own) {
            told.add(p.getClass().getSimpleName().replace("WrapperPlayServer", ""));
        }
        own.clear();
        return told;
    }

    /** An arrow 24 blocks ahead of the player (who looks towards +z), {@code vz} blocks a tick. */
    private static ByteBuf arrow(ByteBuf buf, int type, double x, double vz) {
        return buf.writeByte(5).writeByte(type).writeInt((int) (x * 32)).writeInt(64 * 32).writeInt(24 * 32).writeByte(0)
                .writeByte(0).writeInt(1).writeShort(0).writeShort(0).writeShort((int) (vz * 8000));
    }

    private static final List<String> SHOWN = Collections.singletonList("SpawnLivingEntity");
    private static final List<String> GONE = Collections.singletonList("DestroyEntities");
    private static final List<String> NOTHING = Collections.emptyList();

    @Test
    void itIsThereWhileTheBowIsDrawnAndGoneBeforeTheServerShoots() {
        look(0F);
        ticks(5);
        assertEquals(NOTHING, told());
        draw();
        ticks(2);
        WrapperPlayServerSpawnLivingEntity cube = (WrapperPlayServerSpawnLivingEntity) own.get(0);
        assertEquals(ID, cube.getEntityId());
        assertEquals(0.5D, cube.getPosition().getX(), 0.01D);
        assertTrue(cube.getPosition().getZ() - PathCube.HALF - 0.5D > PathCube.CLEAR, "at " + cube.getPosition());
        assertEquals(SHOWN, told());
        ticks(30);
        assertEquals(NOTHING, told());
        release();
        assertEquals(GONE, told());
        ticks(5);
        assertEquals(NOTHING, told());
    }

    @Test
    void itFollowsTheLook() {
        look(0F);
        draw();
        ticks(3);
        assertEquals(SHOWN, told());
        look(4F);
        ticks(1);
        assertEquals(NOTHING, told());
        look(20F);
        ticks(1);
        assertEquals(Arrays.asList("DestroyEntities", "SpawnLivingEntity"), told());
    }

    @Test
    void itIsGoneBeforeAnArrowThatMayMeetIt() {
        look(0F);
        draw();
        ticks(3);
        told();
        wire.write(PacketType.Play.Server.SPAWN_ENTITY, buf -> arrow(buf, 60, 60D, -3D)); // past the player
        wire.write(PacketType.Play.Server.SPAWN_ENTITY, buf -> arrow(buf, 60, 0D, 3D)); // away from it
        wire.write(PacketType.Play.Server.SPAWN_ENTITY, buf -> arrow(buf, 2, 0D, -3D)); // no arrow
        assertEquals(NOTHING, told());
        wire.write(PacketType.Play.Server.SPAWN_ENTITY, buf -> arrow(buf, 60, 0D, -3D));
        assertEquals(GONE, told());
        ticks(6);
        assertEquals(NOTHING, told());
        ticks(5);
        assertEquals(SHOWN, told());
    }

    /** Its game stands still: what it is sent now it reads together with the arrow, which has not flown yet. */
    @Test
    void itWaitsForAClientThatStandsStill() {
        look(0F);
        draw();
        ticks(3);
        told();
        wire.write(PacketType.Play.Server.SPAWN_ENTITY, buf -> arrow(buf, 60, 0D, -3D));
        assertEquals(GONE, told());
        for (int i = 0; i < 30; i++) {
            serverTick();
        }
        assertEquals(NOTHING, told());
        ticks(11);
        assertEquals(SHOWN, told());
    }

    @Test
    void itIsGoneBeforeThePlayerIsThrown() {
        look(0F);
        draw();
        ticks(3);
        told();
        wire.write(PacketType.Play.Server.ENTITY_VELOCITY, buf -> buf.writeByte(2).writeShort(1).writeShort(1).writeShort(1));
        assertEquals(NOTHING, told());
        wire.write(PacketType.Play.Server.ENTITY_VELOCITY, buf -> buf.writeByte(1).writeShort(1).writeShort(1).writeShort(1));
        assertEquals(GONE, told());
    }

    @Test
    void offMeansOff() {
        on = false;
        look(0F);
        draw();
        ticks(10);
        assertEquals(NOTHING, told());
        on = true;
        ticks(ARROWS_LAND - 1); // arrows shot before it was on
        assertEquals(NOTHING, told());
        ticks(1);
        assertEquals(SHOWN, told());
        on = false;
        ticks(1);
        assertEquals(GONE, told());
    }

    /** A module that aims at everything: the server and the checks never hear of the cube as a target. */
    @Test
    void aHitOnItGoesNowhere() {
        look(0F);
        draw();
        ticks(3);
        long before = wire.session.context().latency().sentSequence();
        // InboundBridge has no CheckService here: an attack that came through would end in FailureLog and be no hidden one.
        wire.receive(PacketType.Play.Client.INTERACT_ENTITY, buf -> buf.writeByte(ID).writeByte(1));
        assertEquals(1, wire.session.context().clicks().movementAttacksThisTick());
        assertEquals(before, wire.session.context().latency().sentSequence());
    }
}
