package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.sim.CrystalSimulation;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** InteractF on single clicks of a client that picks as {@code GameRenderer.pick} does, and on {@link CrystalSimulation}. */
class ClickPointChecksTest {

    private static final int[] VERSIONS = {Protocols.V1_11, Protocols.V1_12, Protocols.V1_13, Protocols.V1_14,
            Protocols.V1_16, Protocols.V1_18_2, Protocols.V1_19_4, Protocols.V1_20_5, Protocols.V1_21,
            Protocols.V1_21_2, Protocols.V1_21_11, Protocols.V26_1};
    private static final int CRYSTAL = 50;

    private final List<Violation> raised = new ArrayList<>();
    private final Random r = new Random(7);
    private PlayerContext ctx;
    private ClickPointChecks check;
    /** What the client sees; null: not followed. */
    private ClientBlocks seen;
    private int protocol;
    private long now;
    private int number;

    // The client.
    private double x;
    private double y;
    private double z;
    private float yaw;
    private float pitch;
    private double eye;
    // What it looks at.
    private int blockX;
    private int blockY;
    private int blockZ;
    private int face;
    private float cursorX;
    private float cursorY;
    private float cursorZ;

    private void join(int protocol) {
        this.protocol = protocol;
        raised.clear();
        number = 0;
        eye = 1.62F;
        ctx = new PlayerContext(UUID.randomUUID(), "t");
        check = new ClickPointChecks(CheckConfig::defaults, raised::add, seen);
        ctx.serverVersion(now, Protocols.V1_21_11);
        ctx.clientVersion(now, protocol);
        if (protocol >= Protocols.V1_21_2) {
            ctx.clientTickEnd(now);
        }
        ctx.addListeners(check);
        ctx.serverJoinGame(now, 1);
        ctx.serverGameMode(now, ConnectionEvents.GAME_MODE_SURVIVAL);
        x = 0.5D;
        y = 64D;
        z = 0.5D;
        yaw = 10F;
        pitch = 20F;
        ctx.serverTeleport(now, 1, x, y, z, 0D, 0D, 0D, yaw, pitch, 0);
        ctx.clientTeleportConfirm(now, 1);
        ctx.serverTransaction(now, 0, (short) -1, false);
        ctx.clientTransaction(now, 0, (short) -1, true);
        ctx.clientFlying(now, true, x, y, z, true, yaw, pitch, false);
        tick();
        tick();
    }

    private void dig() {
        if (protocol >= Protocols.V1_19) {
            ctx.clientBlockSequence(now, ++number);
        }
        ctx.clientDigging(now, ConnectionEvents.DIG_START);
        ctx.digTarget(now, blockX, blockY, blockZ, -1, 0, 0);
    }

    /** The movement packet that ends a tick. */
    private void tick() {
        now += 50_000_000L;
        ctx.clientFlying(now, true, x, y, z, true, yaw, pitch, true);
        if (protocol >= Protocols.V1_21_2) {
            ctx.clientTickEnd(now);
        }
    }

    /** Turns to somewhere within reach and clicks a block there; false where the look runs past the end of the cell. */
    private void turnAndPick() {
        yaw = -180F + 360F * r.nextFloat();
        pitch = -90F + 180F * r.nextFloat();
        pick(0.2D + 4.2D * r.nextDouble());
    }

    private final Vec3 look = new Vec3();
    private int sine;

    /** The block whose surface the look meets {@code at} blocks away: one is put there. */
    private void pick(double at) {
        LookVector.variant(Protocols.lookFormula(protocol), sine, yaw, pitch, look);
        double px = x + look.x * at;
        double py = y + eye + look.y * at;
        double pz = z + look.z * at;
        double ax = Math.abs(look.x);
        double ay = Math.abs(look.y);
        double az = Math.abs(look.z);
        // On to the next cell across the axis it runs along most: that is where the block stands.
        int axis = ay >= ax && ay >= az ? 1 : ax >= az ? 0 : 2;
        double along = axis == 0 ? look.x : axis == 1 ? look.y : look.z;
        double from = axis == 0 ? px : axis == 1 ? py : pz;
        double plane = along > 0D ? Math.floor(from) : Math.ceil(from);
        double t = (plane - (axis == 0 ? x : axis == 1 ? y + eye : z)) / along;
        px = axis == 0 ? plane : x + look.x * t;
        py = axis == 1 ? plane : y + eye + look.y * t;
        pz = axis == 2 ? plane : z + look.z * t;
        blockX = (int) Math.floor(px) - (axis == 0 && along < 0D ? 1 : 0);
        blockY = (int) Math.floor(py) - (axis == 1 && along < 0D ? 1 : 0);
        blockZ = (int) Math.floor(pz) - (axis == 2 && along < 0D ? 1 : 0);
        face = (axis == 1 ? 0 : axis == 2 ? 2 : 4) + (along < 0D ? 1 : 0);
        cursorX = (float) (px - blockX);
        cursorY = (float) (py - blockY);
        cursorZ = (float) (pz - blockZ);
        if (t <= 0D) {
            pick(at + 1D);
        }
    }

    private void click(boolean offHand) {
        if (protocol >= Protocols.V1_19) {
            ctx.clientBlockSequence(now, ++number);
        }
        ctx.clientClickPoint(now, offHand, blockX, blockY, blockZ, face, cursorX, cursorY, cursorZ);
    }

    private int confirmed() {
        return (int) raised.stream().filter(v -> v.confirmed).count();
    }

    @Test
    void theClicksOfTheGameNeverFail() {
        for (int version : VERSIONS) {
            join(version);
            for (int i = 0; i < 20_000; i++) {
                x += (r.nextDouble() - 0.5D) * 0.5D;
                y += (r.nextDouble() - 0.5D) * 0.5D;
                z += (r.nextDouble() - 0.5D) * 0.5D;
                if (i % 1000 == 0) {
                    x = (r.nextDouble() - 0.5D) * 6.0E7D;
                }
                eye = i % 5 == 0 ? Protocols.sneakEyeHeight(version) : i % 7 == 0 ? 0.4F : 1.62F;
                tick();
                turnAndPick();
                click(false);
                if (i % 3 == 0) {
                    click(true);
                }
                if (i % 4 == 0 && version >= Protocols.V1_19) {
                    ctx.clientBlockSequence(now, ++number); // an item used
                }
                if (i % 2 == 0) {
                    dig();
                }
                tick();
            }
            assertEquals(0, raised.size(), () -> version + ": " + raised.get(0).detail);
            assertEquals(20_000 + 6_667 + 10_000, check.judged());
        }
    }

    /** Set back, the client walks to where it stood: it measures from the last position a tick sent, and sends none. */
    @Test
    void backWhereItStoodBeforeASetback() {
        for (int version : VERSIONS) {
            join(version);
            for (int i = 1; i <= 500; i++) {
                double back = x;
                x += 0.02D + 0.08D * r.nextDouble();
                tick();
                now += 10_000_000L;
                ctx.serverTeleport(now, i, back, y, z, 0D, 0D, 0D, yaw, pitch, 0);
                ctx.serverTransaction(now, 0, (short) -i, false);
                now += 20_000_000L;
                ctx.clientTeleportConfirm(now, i);
                ctx.clientFlying(now, true, back, y, z, true, yaw, pitch, false);
                ctx.clientTransaction(now, 0, (short) -i, true);
                now += 20_000_000L;
                yaw += 1F;
                ctx.clientFlying(now, false, 0D, 0D, 0D, true, yaw, pitch, true);
                if (version >= Protocols.V1_21_2) {
                    ctx.clientTickEnd(now);
                }
                turnAndPick();
                click(false);
                tick();
            }
            assertEquals(0, raised.size(), () -> version + ": " + raised.get(0).detail);
            assertEquals(500, check.judged());
        }
    }

    /** The server refuses a dig, and the block that is back stands in the player: the client puts it back by itself. */
    @Test
    void whereItStoodAsItDugABlockThatIsBack() {
        BlockTable.Builder stone = new BlockTable.Builder();
        double[] cube = {0, 0, 0, 1, 1, 1};
        stone.add(cube, cube, 0.6F, 1F, 1F, 0, 0);
        for (boolean known : new boolean[] {false, true}) {
            ClientBlocks blocks = new ClientBlocks(stone.build(), true);
            seen = known ? blocks : null;
            join(Protocols.V1_21_11);
            for (int i = 1; i <= 100; i++) {
                double stood = x;
                blocks.stands(x, y, z);
                blocks.act(ClientBlocks.GONE, 1, 64, 0, BlockTable.FIRST, BlockStates.UNKNOWN, i, now,
                        ctx.latency().ackedSequence(), ctx.latency().sentSequence());
                x += 0.3D + 0.4D * r.nextDouble();
                tick();
                blocks.answered(i, ctx.latency().sentSequence());
                ctx.serverTransaction(now, 0, (short) -i, false);
                ctx.clientTransaction(now, 0, (short) -i, true);
                x = stood;
                turnAndPick();
                click(false);
                tick();
            }
            if (known) {
                assertEquals(0, raised.size(), () -> raised.get(0).detail);
            } else {
                assertTrue(raised.size() > 50, "" + raised.size());
            }
        }
    }

    /** A new scale and the old one again, both on their way: the client has had the first by now, or not. */
    @Test
    void aScaleThatIsTakenBack() {
        for (int version : new int[] {Protocols.V1_20_5, Protocols.V1_21_11}) {
            join(version);
            int judged = 0;
            for (int i = 0; i < 100; i++) {
                ctx.serverTransaction(now, 0, (short) -10, false);
                ctx.serverEntityAttribute(now, 1, ConnectionEvents.ATTRIBUTE_SCALE, 1.3D);
                ctx.serverEntityAttribute(now, 1, ConnectionEvents.ATTRIBUTE_SCALE, 1D);
                ctx.serverTransaction(now, 0, (short) -11, false);
                eye = i % 2 == 0 ? 1.62F * 1.3F : 1.62F;
                turnAndPick();
                click(false);
                tick();
                assertEquals(judged, check.judged());
                ctx.clientTransaction(now, 0, (short) -10, true);
                ctx.clientTransaction(now, 0, (short) -11, true);
                tick();
                eye = 1.62F;
                turnAndPick();
                click(false);
                tick();
                assertEquals(++judged, check.judged());
            }
            assertEquals(0, raised.size(), () -> version + ": " + raised.get(0).detail);
        }
    }

    @Test
    void aPointPastTheLookFails() {
        for (int version : VERSIONS) {
            join(version);
            for (int i = 0; i < 3; i++) {
                turnAndPick();
                tick();
                turnAndPick();
                // A module that clicks the block it wants, wherever the player looks.
                blockX += 1;
                click(false);
                tick();
            }
            assertEquals(3, raised.size());
            assertTrue(confirmed() > 0);
        }
    }

    @Test
    void theMiddleOfTheBlockIsNotWhereAHandAims() {
        int checked = 0;
        for (int i = 0; i < 200; i++) {
            join(Protocols.V1_21_11);
            for (int k = 0; k < 3; k++) {
                // Looks at the middle of the top of a block, as exactly as floats allow, and says so.
                x += r.nextDouble() * 0.1D;
                tick();
                blockX = 2 + k % 2;
                blockY = 63;
                blockZ = 1 + r.nextInt(2);
                double dx = blockX + 0.5D - x;
                double dz = blockZ + 0.5D - z;
                yaw = (float) -Math.toDegrees(Math.atan2(dx, dz));
                pitch = (float) Math.toDegrees(Math.atan2(1.62F, Math.sqrt(dx * dx + dz * dz)));
                face = 1;
                cursorX = 0.5F;
                cursorY = 1F;
                cursorZ = 0.5F;
                click(false);
                tick();
            }
            checked += confirmed() > 0 ? 1 : 0;
        }
        assertEquals(200, checked);
    }

    /** A module works out where its look meets the block, with {@code Math.sin}; the hand's clicks are the game's. */
    @Test
    void aPointByAnotherSine() {
        int caught = 0;
        for (int i = 0; i < 100; i++) {
            join(Protocols.V1_21_11);
            for (int k = 0; k < 6; k++) {
                turnAndPick();
                if (k % 2 == 1) {
                    sine = 2;
                    pick(3D);
                    sine = 0;
                }
                click(false);
                tick();
            }
            caught += confirmed() > 0 ? 1 : 0;
        }
        assertTrue(caught > 95, "" + caught);
        // Mods with their own sine use it for everything.
        for (int other = 1; other < LookVector.TRIG_VARIANTS; other++) {
            join(Protocols.V1_21_11);
            sine = other;
            for (int k = 0; k < 5000; k++) {
                turnAndPick();
                click(false);
                tick();
            }
            assertEquals(0, raised.size());
        }
    }

    @Test
    void beyondItsReachOrOnAFaceTurnedAway() {
        join(Protocols.V1_21);
        for (int i = 0; i < 3; i++) {
            yaw = 40F + i * 7F;
            pitch = 3F;
            pick(5.8D);
            click(false);
            tick();
        }
        assertEquals(2, confirmed());
        assertTrue(raised.get(0).detail.contains("beyond its reach"), raised.get(0).detail);
        // The server gave it a longer reach.
        join(Protocols.V1_21);
        ctx.serverEntityAttribute(now, 1, ConnectionEvents.ATTRIBUTE_BLOCK_RANGE, 6D);
        for (int i = 0; i < 3; i++) {
            yaw = 40F + i * 7F;
            pitch = 3F;
            pick(5.8D);
            click(false);
            tick();
        }
        assertEquals(0, raised.size());
        join(Protocols.V1_21);
        for (int i = 0; i < 3; i++) {
            turnAndPick();
            face ^= 1;
            click(false);
            tick();
        }
        assertEquals(2, confirmed());
        assertTrue(raised.get(0).detail.contains("turned away"), raised.get(0).detail);
    }

    @Test
    void aPacketMinerLooksElsewhere() {
        for (int version : VERSIONS) {
            join(version);
            yaw = 220F;
            tick();
            for (int i = 0; i < 3; i++) {
                yaw = 40F + i * 100F;
                pitch = 10F;
                pick(3.5D);
                yaw += 180F;
                dig();
                tick();
            }
            assertEquals(3, raised.size());
            assertEquals(2, confirmed());
            assertTrue(raised.get(0).detail.startsWith("dug "), raised.get(0).detail);
        }
        // Out of reach.
        join(Protocols.V1_21_11);
        for (int i = 0; i < 3; i++) {
            yaw = 40F + i * 7F;
            pitch = 3F;
            pick(7D);
            dig();
            tick();
        }
        assertEquals(2, confirmed());
    }

    @Test
    void aPistonMovesThePlayerAfterItsTick() {
        for (int push = 0; push < 6; push++) {
            join(Protocols.V1_21_11);
            for (int i = 0; i < 9; i++) {
                double by = push % 2 == 0 ? 0.51D : -0.3D;
                x += push / 2 == 0 ? by : 0D;
                y += push / 2 == 1 ? by : 0D;
                z += push / 2 == 2 ? by : 0D;
                turnAndPick(); // the last movement packet was before the push
                if (i % 3 == 0) {
                    dig();
                } else {
                    click(false);
                }
                tick();
            }
            assertEquals(0, confirmed(), raised::toString);
            assertTrue(raised.size() >= 6);
        }
    }

    @Test
    void theOffHandClicksAfterTheMainHand() {
        for (int version : new int[]{Protocols.V1_14, Protocols.V1_20_5, Protocols.V1_21_11}) {
            join(version);
            for (int i = 0; i < 2; i++) {
                turnAndPick();
                click(true);
                tick();
            }
            assertEquals(1, confirmed());
        }
        // Up to 1.13 the main hand's block may not fit there, and nothing is sent for it.
        join(Protocols.V1_12);
        turnAndPick();
        click(true);
        tick();
        assertEquals(0, raised.size());
    }

    /** Marlow's Crystal Optimizer 2: the main hand meets the crystal it hides, the off hand the block behind it. */
    @Test
    void theMainHandMetAHiddenCrystal() {
        join(Protocols.V1_21_11);
        ctx.serverEntitySpawn(now, CRYSTAL, ConnectionEvents.SPAWN_END_CRYSTAL, 3.5D, 64D, 0.5D);
        for (int i = 0; i < 5; i++) {
            turnAndPick();
            ctx.clientInteractEntity(now, CRYSTAL, true, 0F, 1F, 0F);
            ctx.clientInteractEntity(now, CRYSTAL, false, 0F, 0F, 0F);
            click(true);
            tick();
        }
        assertEquals(0, raised.size());
    }

    @Test
    void theNumbersOfTheGameCountUp() {
        join(Protocols.V1_21_11);
        for (int i = 0; i < 50; i++) {
            ctx.clientBlockSequence(now, ++number);
        }
        // Another world: from 1 again. A respawn in the same one goes on.
        ctx.serverRespawn(now);
        ctx.clientBlockSequence(now, ++number);
        ctx.clientBlockSequence(now, number = 1);
        ctx.clientBlockSequence(now, ++number);
        tick();
        assertEquals(0, raised.size());
        // A module that writes 0, between the game's own.
        for (int i = 0; i < 3; i++) {
            ctx.clientBlockSequence(now, 0);
            ctx.clientBlockSequence(now, ++number);
            tick();
        }
        assertEquals(3, raised.size());
        assertEquals(1, confirmed());
    }

    /** The server sent the second respawn before the first world's first click arrived: each world counts from 1. */
    @Test
    void twoWorldsInOneRoundTrip() {
        join(Protocols.V1_21_11);
        ctx.clientBlockSequence(now, ++number);
        ctx.clientBlockSequence(now, ++number);
        ctx.serverRespawn(now);
        ctx.serverTransaction(now, 0, (short) -500, false);
        ctx.serverRespawn(now);
        ctx.serverTransaction(now, 0, (short) -501, false);
        ctx.clientBlockSequence(now, 1);
        ctx.clientBlockSequence(now, 2);
        ctx.clientTransaction(now, 0, (short) -500, true);
        ctx.clientTransaction(now, 0, (short) -501, true);
        ctx.clientBlockSequence(now, 1);
        ctx.clientBlockSequence(now, 2);
        tick();
        assertEquals(0, raised.size());
    }

    /** One wrong click counts once. */
    @Test
    void aClickFailsOnce() {
        join(Protocols.V1_21_11);
        turnAndPick();
        ctx.clientBlockSequence(now, 1);
        ctx.clientBlockSequence(now, 0);
        blockY += 1;
        ctx.clientClickPoint(now, true, blockX, blockY, blockZ, face, cursorX, cursorY, cursorZ);
        tick();
        assertEquals(1, raised.size());
        assertEquals(0, confirmed());
    }

    @Test
    void crystalFightsNeverFail() {
        long judged = 0;
        for (int seed = 0; seed < 60; seed++) {
            CrystalSimulation.Config c = new CrystalSimulation.Config();
            c.seed = seed;
            c.protocol = VERSIONS[seed % (VERSIONS.length - 1)];
            c.hand = CrystalSimulation.Hand.values()[seed % 5];
            c.fps = new double[]{30D, 60D, 144D, 240D}[seed / 2 % 4];
            c.oneWay = new double[]{5D, 25D, 75D, 150D}[seed / 3 % 4];
            c.proxy = seed % 4 == 0;
            PlayerContext fight = new PlayerContext(UUID.randomUUID(), "t");
            ClickPointChecks checks = new ClickPointChecks(CheckConfig::defaults, raised::add);
            fight.addListeners(checks);
            new CrystalSimulation(c, fight).run();
            judged += checks.judged();
            assertEquals(0, raised.size(), () -> c.protocol + " " + c.seed + ": " + raised.get(0).detail);
        }
        assertTrue(judged > 15_000, "" + judged);
    }
}
