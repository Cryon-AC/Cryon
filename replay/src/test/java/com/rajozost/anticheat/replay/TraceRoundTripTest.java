package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TraceRoundTripTest {

    private static List<String> attacks(PlayerContext ctx) {
        List<String> out = new ArrayList<>();
        ctx.addAttackListener((p, a) -> out.add(a.toString()));
        return out;
    }

    @Test
    void replayedTraceProducesIdenticalResults() throws Exception {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.seed = 11;
        cfg.baseLatencyMs = 120;
        cfg.jitterMs = 60;
        cfg.ticks = 1200;
        cfg.reach = 3.5;
        replaysLikeLive(cfg);
    }

    /** A modern server's spawns, exact moves, syncs, poses, reach and scale: the same verdicts from the trace. */
    @Test
    void replayedModernTraceProducesIdenticalResults() throws Exception {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.seed = 12;
        cfg.protocol = 774;
        cfg.serverProtocol = 774;
        cfg.tickEnd = true;
        cfg.baseLatencyMs = 120;
        cfg.jitterMs = 60;
        cfg.ticks = 1200;
        cfg.reach = 3.5;
        cfg.teleportChance = 0.12;
        cfg.poseChance = 0.1;
        cfg.attributeChance = 0.1;
        replaysLikeLive(cfg);
    }

    private static void replaysLikeLive(VanillaCombatSimulation.Config cfg) throws Exception {
        UUID uuid = UUID.randomUUID();
        PlayerContext live = new PlayerContext(uuid, "sim");
        List<String> liveAttacks = attacks(live);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "sim", uuid, "round trip")) {
            new VanillaCombatSimulation(cfg).run(new ConnectionEventsTee(writer, live));
        }

        TraceReader reader = new TraceReader(new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals("sim", reader.playerName());
        assertEquals(uuid, reader.uuid());
        PlayerContext replayed = new PlayerContext(uuid, "sim");
        List<String> replayedAttacks = attacks(replayed);
        long records = reader.replay(replayed);

        assertTrue(records > 1000);
        assertTrue(liveAttacks.size() > 10);
        assertEquals(liveAttacks, replayedAttacks);
    }

    @Test
    void gameModeRecordRoundTrips() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "gm", uuid, "")) {
            writer.serverGameMode(1L, 1);
        }
        PlayerContext replayed = new PlayerContext(uuid, "gm");
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(replayed);
        assertEquals(1, replayed.gameMode().latest());
    }

    @Test
    void worldBorderRecordRoundTrips() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "border", uuid, "")) {
            writer.serverWorldBorder(1L, 3, 0.5D, -12.25D, 200.0D, 100.0D, 60_000L, 29999984);
            writer.serverWorldBorder(2L, 2, 3.0D, 4.0D, 0.0D, 0.0D, 0L, 0);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverWorldBorder(long nanos, int action, double centerX, double centerZ, double oldDiameter,
                    double newDiameter, long lerpMillis, int worldSize) {
                seen.add(nanos + " " + action + " " + centerX + " " + centerZ + " " + oldDiameter + " " + newDiameter
                        + " " + lerpMillis + " " + worldSize);
            }
        });
        assertEquals(java.util.Arrays.asList("1 3 0.5 -12.25 200.0 100.0 60000 29999984", "2 2 3.0 4.0 0.0 0.0 0 0"),
                seen);
    }

    @Test
    void chunkRecordRoundTrips() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "chunk", uuid, "")) {
            writer.traceChunk(1L, ConnectionEvents.CHUNK_NEW_WORLD, 0, 0);
            writer.traceChunk(2L, ConnectionEvents.CHUNK_LOAD, -194, 3);
            writer.traceChunk(3L, ConnectionEvents.CHUNK_UPDATE, 7, -8);
            writer.traceChunk(4L, ConnectionEvents.CHUNK_UNLOAD, Integer.MIN_VALUE, Integer.MAX_VALUE);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
                seen.add(nanos + " " + kind + " " + chunkX + " " + chunkZ);
            }
        });
        assertEquals(java.util.Arrays.asList("1 2 0 0", "2 1 -194 3", "3 3 7 -8",
                "4 0 " + Integer.MIN_VALUE + " " + Integer.MAX_VALUE), seen);
    }

    @Test
    void scanRecordRoundTrips() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "scan", uuid, "")) {
            writer.traceScan(3L, true, -12, 0, 7, -4, 255, 15);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
                seen.add(nanos + " " + reset + " " + x0 + " " + y0 + " " + z0 + " " + x1 + " " + y1 + " " + z1);
            }
        });
        assertEquals(java.util.Collections.singletonList("3 true -12 0 7 -4 255 15"), seen);
    }

    @Test
    void entityViewRoundTripsAndWidensASnapshotSpawn() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "view", uuid, "")) {
            writer.traceSelfState(5L, 0.0D, 64.0D, 0.0D, 0.0F, 0.0F, true);
            writer.serverSpawnPlayer(5L, 7, 32, 64 * 32, 0);
            writer.traceEntityView(5L, 7, 0.25D, 64.0D, -0.5D, 1.0D, 64.5D, 0.0D);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void traceEntityView(long nanos, int entityId, double minX, double minY, double minZ, double maxX,
                                        double maxY, double maxZ) {
                seen.add(nanos + " " + entityId + " " + minX + " " + minY + " " + minZ + " " + maxX + " " + maxY + " "
                        + maxZ);
            }
        });
        assertEquals(java.util.Collections.singletonList("5 7 0.25 64.0 -0.5 1.0 64.5 0.0"), seen);

        // Replayed into a context: the spawn's branch covers the box, not just the server position.
        com.rajozost.anticheat.core.PlayerContext ctx = new com.rajozost.anticheat.core.PlayerContext(uuid, "view");
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(ctx);
        com.rajozost.anticheat.core.tracking.TrackedPlayer p = ctx.entities().get(7);
        assertEquals(0.625D, p.branchX(0), 1e-12);
        assertEquals(0.5D * Math.sqrt(0.75D * 0.75D + 0.5D * 0.5D + 0.5D * 0.5D), p.branchRadius(0), 1e-6);
    }

    @Test
    void newClientRecordsRoundTrip() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "flags", uuid, "")) {
            writer.serverEntityFlags(1L, 42, 2);
            writer.serverEntityFlags(2L, 42, 0xAA);
            writer.clientTickEnd(3L);
            writer.clientUseRotation(4L, 1.5D, 64.0D, -2.25D, 90.5F, -12.0F, true);
            writer.clientViaSettings(5L, 0x5A5A);
            writer.clientInput(6L, 0x100);
            writer.clientInput(7L, 0x7F);
            writer.clientInput(8L, 0x1FF);
            writer.clientTickDone(8L);
            writer.serverSpawnObject(9L, 77, ConnectionEvents.OBJECT_ENDER_CRYSTAL, 16, 2080, -48, -800, 0, 12);
            writer.serverSpawnHanging(10L, 78, 4, 3, -30_000_000, 255, 30_000_000, 3);
            writer.serverSpawnHanging(11L, 79, -1, -1, 1, 0, -2, 0);
            writer.socketSample(12L, 11L, ConnectionEvents.PEER_PROXY, Long.MIN_VALUE, Long.MAX_VALUE, -1, -1);
            writer.socketSample(13L, 12L, ConnectionEvents.PEER_PLAYER, -5L, 7L, 31_000, 1_448);
            writer.serverTransactionWaits(14L);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverEntityFlags(long nanos, int entityId, int flags) {
                seen.add(nanos + " " + entityId + " " + flags);
            }

            @Override
            public void clientTickEnd(long nanos) {
                seen.add(nanos + " tick end");
            }

            @Override
            public void clientUseRotation(long nanos, double x, double y, double z, float yaw, float pitch,
                                          boolean onGround) {
                seen.add(nanos + " " + x + " " + y + " " + z + " " + yaw + " " + pitch + " " + onGround);
            }

            @Override
            public void clientTickDone(long nanos) {
                seen.add(nanos + " tick done");
            }

            @Override
            public void clientViaSettings(long nanos, int settings) {
                seen.add(nanos + " via " + settings);
            }

            @Override
            public void clientInput(long nanos, int flags) {
                seen.add(nanos + " input " + flags);
            }

            @Override
            public void socketSample(long nanos, long readNanos, int peer, long writtenNanos, long inOrderSince,
                                     int rttMicros, int queuedBytes) {
                seen.add(nanos + " socket " + readNanos + " " + peer + " " + writtenNanos + " " + inOrderSince + " "
                        + rttMicros + " " + queuedBytes);
            }

            @Override
            public void serverTransactionWaits(long nanos) {
                seen.add(nanos + " window full");
            }

            @Override
            public void serverSpawnHanging(long nanos, int entityId, int width, int height, int x, int y, int z,
                                           int facing) {
                seen.add(nanos + " hanging " + entityId + " " + width + " " + height + " " + x + " " + y + " " + z + " "
                        + facing);
            }

            @Override
            public void serverSpawnObject(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ,
                                          int speedX, int speedY, int speedZ) {
                seen.add(nanos + " object " + entityId + " " + type + " " + fixedX + " " + fixedY + " " + fixedZ + " "
                        + speedX + " " + speedY + " " + speedZ);
            }
        });
        assertEquals(java.util.Arrays.asList("1 42 2", "2 42 170", "3 tick end", "4 1.5 64.0 -2.25 90.5 -12.0 true",
                "5 via 23130", "6 input 256", "7 input 127", "8 input 511", "8 tick done",
                "9 object 77 51 16 2080 -48 -800 0 12", "10 hanging 78 4 3 -30000000 255 30000000 3",
                "11 hanging 79 -1 -1 1 0 -2 0", "12 socket 11 2 -9223372036854775808 9223372036854775807 -1 -1",
                "13 socket 12 1 -5 7 31000 1448", "14 window full"), seen);
    }

    @Test
    void offhandRecordRoundTrips() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "offhand", uuid, "")) {
            writer.clientOffhand(1L, ConnectionEvents.OFFHAND_USE_ON, ConnectionEvents.ITEM_RESPAWN_ANCHOR,
                    ConnectionEvents.USE_NONE, -30_000_000, -64, 30_000_000, 5);
            writer.clientOffhand(2L, ConnectionEvents.OFFHAND_USE, -1, ConnectionEvents.USE_UNKNOWN, 0, 0, 0, 0);
            writer.serverTotemPop(2L);
            writer.serverPiston(2L, -30_000_000, -64, 30_000_000);
            writer.serverRodPull(2L);
            writer.clientBlockSequence(2L, 70_000);
            writer.clientClickPoint(2L, true, -30_000_000, -64, 30_000_000, 5, 1.0F, 0.123456F, 0.5F);
            writer.clientOffhand(3L, ConnectionEvents.OFFHAND_SWAP, -1, ConnectionEvents.USE_NONE, 0, 0, 0, 0);
            writer.serverOffhandTotem(4L, ConnectionEvents.TOTEM_SHOWN | ConnectionEvents.TOTEM_ASKED);
            writer.serverOffhandTotem(5L, 0);
            writer.serverHotbarItems(6L, ConnectionEvents.HOTBAR_SHOWN | ConnectionEvents.HOTBAR_LOOKALIKE);
            writer.serverHotbarItems(7L, ConnectionEvents.HOTBAR_SHOWN | ConnectionEvents.HOTBAR_LOOKALIKE
                    | ConnectionEvents.HOTBAR_GLOWSTONE);
            writer.serverHotbarItems(8L, ConnectionEvents.HOTBAR_GLOWSTONE);
            writer.serverSpareTotems(9L, 1L << 35 | 1L, 35);
            writer.serverSpareTotems(10L, 0L, -1);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void clientOffhand(long nanos, int kind, int item, int use, int x, int y, int z, int face) {
                seen.add(nanos + " " + kind + " " + item + " " + use + " " + x + " " + y + " " + z + " " + face);
            }

            @Override
            public void serverTotemPop(long nanos) {
                seen.add(nanos + " pop");
            }

            @Override
            public void serverRodPull(long nanos) {
                seen.add(nanos + " rod");
            }

            @Override
            public void serverPiston(long nanos, int x, int y, int z) {
                seen.add(nanos + " piston " + x + " " + y + " " + z);
            }

            @Override
            public void serverOffhandTotem(long nanos, int flags) {
                seen.add(nanos + " totem " + flags);
            }

            @Override
            public void serverHotbarItems(long nanos, int flags) {
                seen.add(nanos + " hotbar " + flags);
            }

            @Override
            public void serverSpareTotems(long nanos, long slots, int real) {
                seen.add(nanos + " spare " + slots + " " + real);
            }

            @Override
            public void clientBlockSequence(long nanos, int sequence) {
                seen.add(nanos + " number " + sequence);
            }

            @Override
            public void clientClickPoint(long nanos, boolean offHand, int x, int y, int z, int face, float cursorX,
                                         float cursorY, float cursorZ) {
                seen.add(nanos + " " + offHand + " " + x + " " + y + " " + z + " " + face + " " + cursorX + " "
                        + cursorY + " " + cursorZ);
            }
        });
        assertEquals(java.util.Arrays.asList("1 2 2001 0 -30000000 -64 30000000 5", "2 1 -1 -1 0 0 0 0", "2 pop",
                "2 piston -30000000 -64 30000000", "2 rod", "2 number 70000", "2 true -30000000 -64 30000000 5 1.0 0.123456 0.5",
                "3 4 -1 0 0 0 0 0", "4 totem 9", "5 totem 0", "6 hotbar 3", "7 hotbar 7", "8 hotbar 4",
                "9 spare 34359738369 35", "10 spare 0 -1"), seen);
    }

    @Test
    void attackChargeRecordsRoundTrip() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "charge", uuid, "")) {
            writer.serverViaAttackSpeed(1L, 20.0F);
            writer.serverSlotItem(2L, 0, 36, 276 << 16);
            writer.serverSlotItem(3L, 0, 44, ConnectionEvents.ITEM_EMPTY);
            writer.serverSlotItem(4L, 0, 40, 373 << 16 | 16421);
            writer.serverSlotKnockback(5L, 41);
            writer.clientUsedStack(6L, 267 << 16);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverViaAttackSpeed(long nanos, float speed) {
                seen.add(nanos + " speed " + speed);
            }

            @Override
            public void serverSlotItem(long nanos, int windowId, int slot, int item) {
                seen.add(nanos + " " + windowId + " " + slot + " " + item);
            }

            @Override
            public void serverSlotKnockback(long nanos, int slot) {
                seen.add(nanos + " knockback " + slot);
            }

            @Override
            public void clientUsedStack(long nanos, int item) {
                seen.add(nanos + " used " + item);
            }
        });
        assertEquals(java.util.Arrays.asList("1 speed 20.0", "2 0 36 " + (276 << 16), "3 0 44 -1",
                "4 0 40 " + (373 << 16 | 16421), "5 knockback 41", "6 used " + (267 << 16)), seen);
    }

    @Test
    void fishSignalRecordsRoundTrip() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "fish", uuid, "")) {
            writer.serverFishSignal(1L, ConnectionEvents.FISH_VELOCITY, 77, 0, -1600, 0);
            writer.serverFishSignal(2L, ConnectionEvents.FISH_SOUND, 77, 250, "random.splash".hashCode(), 12);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverFishSignal(long nanos, int kind, int hookId, int b, int c, int d) {
                seen.add(nanos + " " + kind + " " + hookId + " " + b + " " + c + " " + d);
            }
        });
        assertEquals(java.util.Arrays.asList("1 2 77 0 -1600 0",
                "2 1 77 250 " + "random.splash".hashCode() + " 12"), seen);
    }

    @Test
    void mobSpawnRecordRoundTrips() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "mob", uuid, "")) {
            writer.serverSpawnMob(1L, 4242, 120, -3200, 2048, 99);
            writer.serverSlimeSize(2L, 4242, 127);
            writer.serverMobBaby(3L, 4242, true);
            writer.serverEntityLook(4L, 4242, -128, 127);
            writer.serverEntityCue(5L, 4242, 1);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverSpawnMob(long nanos, int entityId, int type, int x, int y, int z) {
                seen.add(nanos + " " + entityId + " " + type + " " + x + " " + y + " " + z);
            }

            @Override
            public void serverSlimeSize(long nanos, int entityId, int size) {
                seen.add(nanos + " " + entityId + " size " + size);
            }

            @Override
            public void serverMobBaby(long nanos, int entityId, boolean baby) {
                seen.add(nanos + " " + entityId + " baby " + baby);
            }

            @Override
            public void serverEntityLook(long nanos, int entityId, int yaw, int pitch) {
                seen.add(nanos + " " + entityId + " look " + yaw + " " + pitch);
            }

            @Override
            public void serverEntityCue(long nanos, int entityId, int cue) {
                seen.add(nanos + " " + entityId + " cue " + cue);
            }
        });
        assertEquals(java.util.Arrays.asList("1 4242 120 -3200 2048 99", "2 4242 size 127", "3 4242 baby true",
                "4 4242 look -128 127", "5 4242 cue 1"), seen);
    }

    @Test
    void fireballSpawnRecordRoundTrips() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "fireball", uuid, "")) {
            writer.serverSpawnObject(1L, 4242, 63, -3200, 2048, 99, -800, 12, 555);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverSpawnObject(long nanos, int entityId, int type, int x, int y, int z, int speedX,
                                          int speedY, int speedZ) {
                seen.add(nanos + " " + entityId + " " + type + " " + x + " " + y + " " + z + " " + speedX + " "
                        + speedY + " " + speedZ);
            }
        });
        assertEquals(java.util.Collections.singletonList("1 4242 63 -3200 2048 99 -800 12 555"), seen);
    }

    @Test
    void rotationOnlyRecordRoundTripsAndOldReadersSeeAMoveOfZero() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "look", uuid, "")) {
            writer.serverEntityRotation(5L, 77, true);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverEntityRotation(long nanos, int entityId, boolean onGround) {
                seen.add(nanos + " " + entityId + " " + onGround);
            }
        });
        assertEquals(java.util.Collections.singletonList("5 77 true"), seen);
        // A sink that only knows moves (the default) gets the S16 as a move of 0, as before the record existed.
        List<String> moves = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverEntityRelativeMove(long nanos, int entityId, int dx, int dy, int dz, boolean onGround) {
                moves.add(entityId + " " + dx + " " + dy + " " + dz + " " + onGround);
            }
        });
        assertEquals(java.util.Collections.singletonList("77 0 0 0 true"), moves);
    }

    @Test
    void clientVersionRecordRoundTripsAndMakesALegacyClient() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "v17", uuid, "")) {
            writer.clientVersion(1L, 5);
        }
        com.rajozost.anticheat.core.PlayerContext ctx = new com.rajozost.anticheat.core.PlayerContext(uuid, "v17");
        assertEquals(47, ctx.protocol());
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(ctx);
        assertEquals(5, ctx.protocol());
        org.junit.jupiter.api.Assertions.assertTrue(ctx.legacyClient());
    }

    @Test
    void serverVersionRecordRoundTripsBeforeTheClientVersion() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "modern", uuid, "")) {
            writer.serverVersion(1L, 774);
            writer.clientVersion(2L, 774);
        }
        PlayerContext ctx = new PlayerContext(uuid, "modern");
        assertEquals(47, ctx.serverProtocol());
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(ctx);
        assertEquals(774, ctx.serverProtocol());
        assertEquals(774, ctx.protocol());
        // A trace without it comes from a 1.8.8 server.
        ByteArrayOutputStream old = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(old, "old", uuid, "")) {
            writer.clientVersion(1L, 5);
        }
        PlayerContext legacy = new PlayerContext(uuid, "old");
        new TraceReader(new ByteArrayInputStream(old.toByteArray())).replay(legacy);
        assertEquals(47, legacy.serverProtocol());
    }

    @Test
    void teleportRecordsWithIdsRoundTrip() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "modern", uuid, "")) {
            writer.serverTeleport(1L, 7, 1.5, 64.0, -2.5, 0.1, -0.2, 0.3, 90.0F, -10.0F, 0x1E0);
            writer.clientTeleportConfirm(2L, 7);
            writer.serverRotation(3L, -45.5F, 12.25F, 0x18);
            writer.serverRespawnKeeps(4L, ConnectionEvents.RESPAWN_KEEPS_DATA);
            writer.serverRespawn(4L);
            writer.serverOwnMotion(5L, true, 0.1, -0.2, 0.3);
            writer.serverSelfUse(6L, 0x85);
            writer.serverEntityBody(7L, 12, 1.5, 64.0, -2.5, 0.5, 2.25);
            writer.serverEntityPushes(7L, 12);
            writer.serverEntityBoat(7L, 13, 0.6875);
            writer.serverRocket(8L, 5001);
            writer.serverUseDone(8L);
            writer.serverEntityStartsAtOnce(8L, 5002);
            writer.digSpeed(9L, 40_000, 8.5F, -1.0F, ConnectionEvents.DIG_DROPS);
            writer.serverSpawnFireball(10L, 5003, 66, 1.5, 64.0, -2.5, 0.1, -0.2, 0.3);
            writer.serverFireballMotion(11L, 5003, true, 0.05, 0.0, 0.0);
        }
        List<String> seen = new ArrayList<>();
        ConnectionEvents sink = (ConnectionEvents) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                    seen.add(method.getName() + Arrays.toString(args));
                    return null;
                });
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(sink);
        assertEquals(Arrays.asList("serverTeleport[1, 7, 1.5, 64.0, -2.5, 0.1, -0.2, 0.3, 90.0, -10.0, 480]",
                "clientTeleportConfirm[2, 7]", "serverRotation[3, -45.5, 12.25, 24]",
                "serverRespawnKeeps[4, 2]", "serverRespawn[4]", "serverOwnMotion[5, true, 0.1, -0.2, 0.3]",
                "serverSelfUse[6, 133]", "serverEntityBody[7, 12, 1.5, 64.0, -2.5, 0.5, 2.25]", "serverEntityPushes[7, 12]",
                "serverEntityBoat[7, 13, 0.6875]",
                "serverRocket[8, 5001]",
                "serverUseDone[8]", "serverEntityStartsAtOnce[8, 5002]", "digSpeed[9, 40000, 8.5, -1.0, 1]",
                "serverSpawnFireball[10, 5003, 66, 1.5, 64.0, -2.5, 0.1, -0.2, 0.3]",
                "serverFireballMotion[11, 5003, true, 0.05, 0.0, 0.0]"), seen);
    }

    /** The contract's events are default methods: one left out of the tee or a recorder would be lost without a word. */
    @Test
    void everyEventReachesTracesAndReplays() throws Exception {
        List<String> missing = new ArrayList<>();
        for (java.lang.reflect.Method event : ConnectionEvents.class.getMethods()) {
            for (Class<?> sink : new Class<?>[]{ConnectionEventsTee.class, TraceWriter.class, ReplayRecorder.class}) {
                if (sink.getMethod(event.getName(), event.getParameterTypes()).getDeclaringClass()
                        == ConnectionEvents.class) {
                    missing.add(sink.getSimpleName() + "." + event.getName());
                }
            }
        }
        assertEquals(new ArrayList<>(), missing);
    }

    @Test
    void flagRecordRoundTripsAndLeavesTheChecksAlone() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        StringBuilder longDetail = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            longDetail.append('x');
        }
        try (TraceWriter writer = new TraceWriter(bytes, "flag", uuid, "")) {
            writer.traceFlag(1L, "ReachA", true, 3, 3.25F, 87, "reach 3.250 > 3.000");
            writer.traceFlag(2L, "TimerB", false, 1, 0.5F, -1, longDetail.toString());
            writer.clientVersion(3L, 5);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void traceFlag(long nanos, String check, boolean confirmed, int count, float magnitude,
                                  int pingMillis, String detail) {
                seen.add(nanos + " " + check + " " + confirmed + " " + count + " " + magnitude + " " + pingMillis
                        + " " + detail.length());
            }
        });
        assertEquals(java.util.Arrays.asList("1 ReachA true 3 3.25 87 19",
                "2 TimerB false 1 0.5 -1 " + TraceWriter.MAX_FLAG_DETAIL), seen);
        // The record after the flags is still read: the context replays the trace as if the flags were not there.
        PlayerContext ctx = new PlayerContext(uuid, "flag");
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(ctx);
        assertEquals(5, ctx.protocol());
    }

    @Test
    void interactRecordsRoundTrip() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "rc", uuid, "")) {
            writer.clientInteractEntity(1L, 1234567, true, -0.4F, 1.25F, 0.0625F);
            writer.clientInteractEntity(2L, 1234567, false, Float.NaN, Float.NaN, Float.NaN);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void clientInteractEntity(long nanos, int entityId, boolean at, float x, float y, float z) {
                seen.add(nanos + " " + entityId + " " + at + " " + x + " " + y + " " + z);
            }
        });
        assertEquals(java.util.Arrays.asList("1 1234567 true -0.4 1.25 0.0625", "2 1234567 false NaN NaN NaN"), seen);
    }

    @Test
    void diggingAndBlockPlaceRecordsRoundTrip() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "dig", uuid, "")) {
            writer.clientDigging(1L, ConnectionEvents.DIG_START);
            writer.clientBlockPlace(2L, ConnectionEvents.PLACE_FACE_USE_ITEM);
            writer.clientDigging(3L, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            writer.digTarget(4L, -12, 64, 300000, -1, 278, 5);
            writer.clientBlockPlace(5L, 1);
            writer.placeTarget(6L, -7, 63, -300000, 0, 16, 255);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void clientDigging(long nanos, int action) {
                seen.add("dig " + nanos + " " + action);
            }

            @Override
            public void clientBlockPlace(long nanos, int face) {
                seen.add("place " + nanos + " " + face);
            }

            @Override
            public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
                seen.add("target " + nanos + " " + x + " " + y + " " + z + " " + blockId + " " + itemId + " " + efficiency);
            }

            @Override
            public void placeTarget(long nanos, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
                seen.add("placeTarget " + nanos + " " + x + " " + y + " " + z + " " + cursorX + " " + cursorY + " "
                        + cursorZ);
            }
        });
        assertEquals(java.util.Arrays.asList("dig 1 0", "place 2 255", "dig 3 5", "target 4 -12 64 300000 -1 278 5",
                "place 5 1", "placeTarget 6 -7 63 -300000 0 16 255"), seen);
    }

    @Test
    void inventoryRecordsRoundTrip() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "inv", uuid, "")) {
            writer.clientStatus(1L, ConnectionEvents.STATUS_OPEN_INVENTORY);
            writer.clientWindowClick(2L, 0, 36, 1, 1);
            writer.clientWindowClick(3L, 0, -999, 0, 4);
            writer.clientCloseWindow(4L, 0);
            writer.clientHeldItemChange(5L, 8);
            writer.serverWindowKind(6L, true);
            writer.serverChestSlots(6L, 54);
            writer.serverOpenWindow(6L, 7);
            writer.serverCloseWindow(7L, 7);
            writer.serverHeldItemChange(8L, 2);
            writer.serverEntityShield(9L, 70_000, true);
            writer.serverEntityShield(9L, 70_000, false);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void clientStatus(long nanos, int action) {
                seen.add("status " + action);
            }

            @Override
            public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
                seen.add("click " + windowId + " " + slot + " " + button + " " + mode);
            }

            @Override
            public void clientCloseWindow(long nanos, int windowId) {
                seen.add("close " + windowId);
            }

            @Override
            public void clientHeldItemChange(long nanos, int slot) {
                seen.add("slot " + slot);
            }

            @Override
            public void serverWindowKind(long nanos, boolean menu) {
                seen.add("menu " + menu);
            }

            @Override
            public void serverChestSlots(long nanos, int slots) {
                seen.add("chest " + slots);
            }

            @Override
            public void serverOpenWindow(long nanos, int windowId) {
                seen.add("open " + windowId);
            }

            @Override
            public void serverCloseWindow(long nanos, int windowId) {
                seen.add("server close " + windowId);
            }

            @Override
            public void serverHeldItemChange(long nanos, int slot) {
                seen.add("server slot " + slot);
            }

            @Override
            public void serverEntityShield(long nanos, int entityId, boolean up) {
                seen.add("shield " + entityId + " " + up);
            }
        });
        assertEquals(java.util.Arrays.asList("status 2", "click 0 36 1 1", "click 0 -999 0 4", "close 0", "slot 8",
                "menu true", "chest 54", "open 7", "server close 7", "server slot 2", "shield 70000 true",
                "shield 70000 false"), seen);
    }

    @Test
    void itemUseRecordsRoundTrip() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "use", uuid, "")) {
            writer.traceItemUse(1L, ConnectionEvents.USE_BLOCK);
            writer.clientBlockPlace(2L, ConnectionEvents.PLACE_FACE_USE_ITEM);
            writer.serverSetSlot(3L, -1, -1);
            writer.serverSetSlot(4L, 0, 44);
            writer.serverWindowItems(5L, 200);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void traceItemUse(long nanos, int kind) {
                seen.add("use " + kind);
            }

            @Override
            public void clientBlockPlace(long nanos, int face) {
                seen.add("place " + face);
            }

            @Override
            public void serverSetSlot(long nanos, int windowId, int slot) {
                seen.add("set " + windowId + " " + slot);
            }

            @Override
            public void serverWindowItems(long nanos, int windowId) {
                seen.add("items " + windowId);
            }
        });
        assertEquals(java.util.Arrays.asList("use 1", "place 255", "set -1 -1", "set 0 44", "items 200"), seen);
    }

    @Test
    void cameraAndSelfStateRecordsRoundTrip() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "cam", uuid, "")) {
            writer.traceSelfState(1L, 1.5, 64.0, -2.25, 45F, -10F, true);
            writer.serverJoinGame(2L, 5);
            writer.serverCamera(3L, 9);
        }
        PlayerContext replayed = new PlayerContext(uuid, "cam");
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(replayed);
        assertEquals(1.5, replayed.self().x());
        assertEquals(-2.25, replayed.self().z());
        assertEquals(45F, replayed.self().yaw());
        assertEquals(-10F, replayed.self().pitch());
        assertEquals(9, replayed.camera().cameraEntityId());
    }

    @Test
    void velocityRecordsRoundTrip() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "vel", uuid, "")) {
            writer.serverEntityVelocity(1L, 7, -3200, 2880, 8000);
            writer.serverExplosion(2L, 0.5F, -0.25F, 1.0F);
            writer.serverEntityEffect(3L, 7, 1, 1);
            writer.serverRemoveEntityEffect(4L, 7, 8);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverEntityVelocity(long nanos, int entityId, int velX, int velY, int velZ) {
                seen.add("velocity " + nanos + " " + entityId + " " + velX + " " + velY + " " + velZ);
            }

            @Override
            public void serverExplosion(long nanos, float motionX, float motionY, float motionZ) {
                seen.add("explosion " + nanos + " " + motionX + " " + motionY + " " + motionZ);
            }

            @Override
            public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
                seen.add("effect " + nanos + " " + entityId + " " + effectId + " " + amplifier);
            }

            @Override
            public void serverRemoveEntityEffect(long nanos, int entityId, int effectId) {
                seen.add("remove " + nanos + " " + entityId + " " + effectId);
            }
        });
        assertEquals(java.util.Arrays.asList("velocity 1 7 -3200 2880 8000", "explosion 2 0.5 -0.25 1.0",
                "effect 3 7 1 1", "remove 4 7 8"), seen);
    }

    @Test
    void blockStatesOfAModernServerRoundTrip() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        double[] box = {0.0D, 0.0D, 0.1D, 1.0D, 0.5D, 1.0D, 0.0D, 0.5D, 0.0D, 0.5D, 1.0D, 1.0D};
        try (TraceWriter writer = new TraceWriter(bytes, "states", UUID.randomUUID(), "")) {
            writer.traceBlockState(1L, 8191, box, new double[0], 0.98F, 0.4F, 0.5F, 0x38, 0xF7FFFFFF);
            writer.traceBlock(1L, 7, -64, -9, 8191);
            writer.traceBlock(1L, 7, -63, -9, com.rajozost.anticheat.core.ConnectionEvents.STATE_UNKNOWN);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void traceBlockState(long nanos, int state, double[] boxes, double[] outline, float friction,
                                        float speed, float jump, int fluid, int traits) {
                assertArrayEquals(box, boxes);
                seen.add("state " + nanos + " " + state + " " + outline.length + " " + friction + " " + speed + " " + jump
                        + " " + fluid + " " + traits);
            }

            @Override
            public void traceBlock(long nanos, int x, int y, int z, int state) {
                seen.add("block " + x + " " + y + " " + z + " " + state);
            }
        });
        assertEquals(java.util.Arrays.asList("state 1 8191 0 0.98 0.4 0.5 56 -134217729", "block 7 -64 -9 8191",
                "block 7 -63 -9 65535"), seen);
    }

    @Test
    void movementWorldRecordsRoundTrip() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "world", UUID.randomUUID(), "")) {
            writer.traceBlock(1L, -30000000 + 5, 255, 29999999, 4095 << 4 | 15);
            writer.serverAbilities(2L, 6, 0.05F, 0.1F);
            writer.serverMovementSpeed(3L, 0.1D, new long[]{1L, -2L}, new long[]{3L, 4L}, new double[]{0.3D, -0.15D},
                    new int[]{2, 2});
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void traceBlock(long nanos, int x, int y, int z, int state) {
                seen.add("block " + nanos + " " + x + " " + y + " " + z + " " + state);
            }

            @Override
            public void serverAbilities(long nanos, int flags, float flySpeed, float walkSpeed) {
                seen.add("abilities " + nanos + " " + flags + " " + flySpeed + " " + walkSpeed);
            }

            @Override
            public void serverMovementSpeed(long nanos, double base, long[] most, long[] least, double[] amounts,
                                            int[] ops) {
                seen.add("speed " + nanos + " " + base + " " + java.util.Arrays.toString(most)
                        + java.util.Arrays.toString(least) + java.util.Arrays.toString(amounts)
                        + java.util.Arrays.toString(ops));
            }
        });
        assertEquals(java.util.Arrays.asList("block 1 -29999995 255 29999999 65535", "abilities 2 6 0.05 0.1",
                "speed 3 0.1 [1, -2][3, 4][0.3, -0.15][2, 2]"), seen);
    }

    @Test
    void vehicleRecords() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "vehicle", UUID.randomUUID(), "")) {
            writer.serverVehicle(1L, 7, ConnectionEvents.VEHICLE_STRIDER, 0.9F, 1.7F, 0.2F, 1.0F, 0.7F, Double.NaN);
            writer.clientVehicleMove(2L, 1.25D, -60.5D, 3.0E7D, 181.5F, -3.0F);
            writer.serverVehicleMove(3L, -1.25D, 64.0D, 0.1D, 90.0F, 0.0F);
            writer.serverVehicleMotion(4L, 7, 0.5D, -0.25D, 1.0E-4D);
            writer.serverVehicleTeleport(5L, 7);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverVehicle(long nanos, int entityId, int kind, float width, float height, float speed,
                                      float step, float jump, double gravity) {
                seen.add(nanos + " " + entityId + " " + kind + " " + width + " " + height + " " + speed + " "
                        + step + " " + jump + " " + gravity);
            }

            @Override
            public void clientVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
                seen.add(nanos + " c " + x + " " + y + " " + z + " " + yaw + " " + pitch);
            }

            @Override
            public void serverVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
                seen.add(nanos + " s " + x + " " + y + " " + z + " " + yaw + " " + pitch);
            }

            @Override
            public void serverVehicleMotion(long nanos, int entityId, double x, double y, double z) {
                seen.add(nanos + " " + entityId + " " + x + " " + y + " " + z);
            }

            @Override
            public void serverVehicleTeleport(long nanos, int entityId) {
                seen.add(nanos + " t " + entityId);
            }
        });
        assertEquals(Arrays.asList("1 7 4 0.9 1.7 0.2 1.0 0.7 NaN", "2 c 1.25 -60.5 3.0E7 181.5 -3.0",
                "3 s -1.25 64.0 0.1 90.0 0.0", "4 7 0.5 -0.25 1.0E-4", "5 t 7"), seen);
    }
}
