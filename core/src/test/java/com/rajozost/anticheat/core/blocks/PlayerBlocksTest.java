package com.rajozost.anticheat.core.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.movement.BlockStates;
import org.junit.jupiter.api.Test;

/** One player beside a server; the transaction of tick {@code n} has sequence {@code n}. */
class PlayerBlocksTest {

    private static final int X = 3;
    private static final int Y = 64;
    private static final int Z = 5;
    private static final int STONE = 1 << 4;
    private static final int WOOL = 35 << 4;
    private static final int SAND = 12 << 4;
    private static final int TRAPDOOR = 96 << 4;

    private final TestWorld server = new TestWorld();
    private WorldBlocks world;
    private PlayerBlocks player;
    private int tick;

    private void join() {
        world = server.copy(-1);
        player = new PlayerBlocks(world);
        player.tickBegins(0, 0);
        next();
    }

    /** Where the client looks. */
    private float pitch;

    /** The tick's packets are written; the next one begins. */
    private void next() {
        int over = tick;
        player.tickBegins(++tick, tick);
        player.flying(0.0F, pitch, Long.MAX_VALUE);
        world.harvest(over, !player.take(world));
        player.drain(world);
    }

    private void send(int state) {
        server.set(X, Y, Z, state);
        player.packet(-1000);
        player.sent(X, Y, Z, state, tick);
    }

    @Test
    void aPacketWrittenAfterTheTickWasReadIsNotInIt() {
        join();
        server.set(X, Y, Z, WOOL);
        player.packet(500);
        player.sent(X, Y, Z, WOOL, tick);
        player.dug(X, Y, Z, true, false, tick, 600);
        next();
        assertEquals(0, at(tick - 1, 499), "read before it was written");
        assertEquals(true, BlockStates.twoStates(at(tick - 1, 500)));
    }

    /** The block, which every other tick with the same answer reads the same unless it says it may be another. */
    private int at(long acked, long nanos) {
        int state = player.state(X, Y, Z, acked, nanos);
        if (!player.timed()) {
            for (long other = 0; other <= 1000; other += 50) {
                int then = player.state(X, Y, Z, acked, other);
                assertTrue(player.timed() || then == state, acked + " at " + nanos + ", " + other);
            }
        }
        return state;
    }

    private static int either(int first, int second) {
        return second == 0 ? first | BlockStates.OR_AIR : first | BlockStates.OR_STATE | second << 16;
    }

    @Test
    void aPacketIsHandledBetweenTwoAnswers() {
        join();
        send(STONE);
        next();
        assertEquals(0, at(0, 0));
        assertEquals(either(0, STONE), at(1, 0));
        assertEquals(STONE, at(2, 0));
        assertEquals(0, player.state(X + 1, Y, Z, 1, 0), "the block beside it");
    }

    /** The client takes the block away in the entity's first tick, a packet before the server says so. */
    @Test
    void sandMayBeGoneFromTheSpawnOfItsEntityUntilTheServerSaysSo() {
        server.set(X, Y, Z, SAND);
        join();
        player.falls(X, Y, Z, SAND >> 4, tick, 500);
        next();
        assertEquals(SAND, at(0, 600), "not handled yet");
        assertEquals(SAND, at(1, 499), "not written yet");
        assertEquals(either(SAND, 0), at(1, 500));
        assertNotEquals(0L, player.decidedBy(X, Y, Z, 1, 500));
        assertEquals(BlockStates.UNKNOWN, player.exact(X, Y, Z, 1, 500));
        send(0);
        next();
        // The tick that handled the spawn moves the player before the entity.
        assertEquals(either(SAND, 0), at(2, 600));
        assertEquals(0, at(3, 600));
        next();
        player.settle(3, 600);
        assertEquals(0, player.size());
    }

    /** A plugin that keeps the block says nothing to the client, which has taken it away. */
    @Test
    void sandThatThePluginKeepsStaysInDoubt() {
        server.set(X, Y, Z, SAND);
        join();
        player.falls(X, Y, Z, SAND >> 4, tick, 500);
        next();
        next();
        player.settle(2, 600);
        assertEquals(either(SAND, 0), at(2, 700));
        send(SAND);
        next();
        next();
        assertEquals(SAND, at(4, 700));
    }

    @Test
    void aFallingBlockTakesNoOtherBlockAway() {
        server.set(X, Y, Z, STONE);
        join();
        player.falls(X, Y, Z, SAND >> 4, tick, 500);
        next();
        assertEquals(STONE, at(1, 600));
        assertEquals(STONE, at(2, 600));
    }

    @Test
    void anAnsweredChangeIsTheWorldsAgain() {
        join();
        send(STONE);
        next();
        next();
        player.settle(1, 0);
        assertEquals(1, player.size());
        player.settle(2, 0);
        assertEquals(0, player.size());
        assertEquals(STONE, at(2, 0));
    }

    @Test
    void twoChangesInFlightAreThreeStates() {
        join();
        send(STONE);
        send(WOOL);
        next();
        assertEquals(BlockStates.UNKNOWN, at(1, 0));
        assertEquals(WOOL, at(2, 0));
    }

    @Test
    void aFinishedDigIsGoneUntilTheServerRefusesIt() {
        server.set(X, Y, Z, STONE);
        join();
        player.dug(X, Y, Z, true, false, 0, 100);
        next();
        assertEquals(STONE, at(0, 99));
        assertEquals(0, at(0, 100));
        send(STONE);
        next();
        assertEquals(0, at(1, 200));
        assertEquals(either(0, STONE), at(2, 200));
        assertEquals(STONE, at(3, 200));
    }

    @Test
    void aDigRightAfterAPacketMayComeBeforeIt() {
        join();
        send(STONE);
        next();
        // It had answered the transaction before the packet, not the one after: the stone came first, or it stays.
        player.dug(X, Y, Z, true, false, 1, 100);
        next();
        assertEquals(either(0, STONE), at(2, 100));
        assertNotEquals(0L, player.decidedBy(X, Y, Z, 2, 100));
    }

    @Test
    void aBlockWithItsDataIsOnlyToldWhenItIsCertain() {
        // Wool: its colour does not matter to the movement.
        int red = 35 << 4 | 14;
        server.set(X, Y, Z, red);
        join();
        assertEquals(red, player.exact(X, Y, Z, 0, 0));
        send(35 << 4 | 1);
        next();
        assertEquals(35 << 4, at(1, 0));
        assertEquals(BlockStates.UNKNOWN, player.exact(X, Y, Z, 1, 0), "red or orange");
        assertEquals(35 << 4 | 1, player.exact(X, Y, Z, 2, 0));
        player.dug(X, Y, Z, true, false, 2, 100);
        next();
        assertEquals(35 << 4 | 1, player.exact(X, Y, Z, 2, 99));
        assertEquals(0, player.exact(X, Y, Z, 2, 100));
    }

    @Test
    void aBlockPlacedMayBeRefused() {
        server.set(X, Y - 1, Z, STONE);
        join();
        player.clicked(X, Y - 1, Z, 1, 1.0F, 1, 0, false, 0, 0, 100);
        next();
        assertEquals(0, at(0, 99));
        assertEquals(either(0, STONE), at(0, 100));
        send(0);
        next();
        assertEquals(0, at(3, 200));
    }

    @Test
    void aClickOpensATrapdoorUnlessItSneaksWithAnItem() {
        server.set(X, Y, Z, TRAPDOOR);
        join();
        player.clicked(X, Y, Z, 1, 0.2F, 280, 0, true, 0, 0, 50);
        next();
        assertEquals(TRAPDOOR, at(0, 50));
        player.clicked(X, Y, Z, 1, 0.2F, 0, 0, true, 0, 0, 100);
        next();
        assertEquals(either(TRAPDOOR, TRAPDOOR | 4), at(0, 100));
    }

    /** {@code ItemSlab.tryPlace}: the same for all three kinds of slabs. */
    @Test
    void aSlabPlacedOnItsOwnKindMayBeADoubleOne() {
        for (int slab : new int[] {44, 126, 182}) {
            int half = slab << 4 | (slab == 182 ? 0 : 1);
            int both = half - 16;
            assertEquals(either(half, both & ~15), merged(half, X, Y, Z, 1, 1.0F), slab + " on its top");
            assertEquals(either(half | 8, both & ~15), merged(half | 8, X, Y, Z, 0, 0.0F), slab + " from below");
            assertEquals(either(half, both & ~15), merged(half, X, Y, Z + 1, 2, 0.8F), slab + " against the wall");
            assertEquals(half, merged(half, X, Y, Z - 1, 2, 0.8F), slab + " elsewhere");
        }
    }

    /** What the block may be after a click with the slab it is made of, on the side of a block at {@code x, y, z}. */
    private int merged(int slab, int x, int y, int z, int face, float hitY) {
        server.set(X, Y, Z + 1, STONE);
        server.set(X, Y, Z - 1, STONE);
        return clicked(slab, x, y, z, face, hitY, slab >>> 4, slab & 7, 0);
    }

    /** What the block, {@code state} before, may be after one click. */
    private int clicked(int state, int x, int y, int z, int face, float hitY, int item, int data, int body) {
        tick = 0;
        server.set(X, Y, Z, state);
        join();
        player.clicked(x, y, z, face, hitY, item, data, false, body, 1, 100);
        next();
        next();
        return at(1, 200);
    }

    /** {@code BlockTNT.onBlockActivated} sets it to air on the client too. */
    @Test
    void aLitTntMayBeGone() {
        int tnt = 46 << 4;
        for (int item : new int[] {259, 385}) {
            assertEquals(tnt | BlockStates.OR_AIR, clicked(tnt, X, Y, Z, 5, 0.5F, item, 0, 0), "clicked with " + item);
        }
        assertEquals(tnt, clicked(tnt, X, Y, Z, 5, 0.5F, 1, 0, 0));
    }

    /** Each on the floor by a client that looks south, {@code {item, damage, block, data}}. */
    private static final int[][] SHAPED = {
            {44, 3, 44, 3}, {126, 2, 126, 2}, {182, 0, 182, 0}, {53, 0, 53, 2}, {180, 0, 180, 2}, {107, 0, 107, 0},
            {187, 0, 187, 0}, {145, 2, 145, 1}, {85, 0, 85, 0}, {113, 0, 113, 0}, {192, 0, 192, 0}, {139, 1, 139, 0},
            {101, 0, 101, 0}, {160, 14, 160, 0}, {54, 0, 54, 0}, {146, 0, 146, 0}, {130, 0, 130, 0}, {29, 0, 29, 0},
            {33, 0, 33, 0}, {116, 0, 116, 0}, {120, 0, 120, 0}, {122, 0, 122, 0}, {151, 0, 151, 0}, {154, 0, 154, 0},
            {171, 9, 171, 0}, {81, 0, 81, 0}, {111, 0, 111, 0}, {88, 0, 88, 0}, {354, 0, 92, 0}, {356, 0, 93, 0},
            {379, 0, 117, 0}, {380, 0, 118, 0}, {390, 0, 140, 0}, {404, 0, 149, 0}, {331, 0, 55, 0}, {287, 0, 132, 0},
            {338, 0, 83, 0}, {295, 0, 59, 0}, {372, 0, 115, 0}, {259, 0, 51, 0}};

    @Test
    void aBlockWithAShapeIsTheOneTheClientSets() {
        for (int[] shaped : SHAPED) {
            server.set(X, Y - 1, Z, STONE);
            assertEquals(either(0, shaped[2] << 4 | shaped[3]),
                    clicked(0, X, Y - 1, Z, 1, 1.0F, shaped[0], shaped[1], 0), "item " + shaped[0]);
        }
    }

    /** The server alone sets what comes from these, and no client holds a block without an item, or an unknown one. */
    @Test
    void anItemThatSetsNoBlockLeavesAllAsItIs() {
        for (int item : new int[] {323, 397, 425, 290, 328, 383, 260, 325, 326, 385, 351, 96, 36, 34, 255, 4000, 32767}) {
            server.set(X, Y - 1, Z, STONE);
            assertEquals(0, clicked(0, X, Y - 1, Z, 1, 1.0F, item, 0, 0), "item " + item);
            assertEquals(STONE, player.state(X, Y - 1, Z, 1, 200), "item " + item);
        }
        assertEquals(BlockStates.UNKNOWN, clicked(0, X, Y - 1, Z, 1, 1.0F, -1, 0, 0), "an item not known");
    }

    /** The packet has the height in sixteenths, cut off: one that it says is the middle was above it, or just there. */
    @Test
    void theHalfThatWasClickedIsToldCutOff() {
        server.set(X, Y, Z + 1, STONE);
        for (int item : new int[] {44, 53, 96}) {
            int data = item == 53 ? 2 : 0;
            int upper = item == 53 ? 4 : 8;
            assertEquals(either(0, item << 4 | data), clicked(0, X, Y, Z + 1, 2, 7 / 16.0F, item, 0, 0), "item " + item);
            assertEquals(either(0, item << 4 | data | upper), clicked(0, X, Y, Z + 1, 2, 9 / 16.0F, item, 0, 0),
                    "item " + item);
            assertEquals(BlockStates.UNKNOWN, clicked(0, X, Y, Z + 1, 2, 8 / 16.0F, item, 0, 0), "item " + item);
            StateSet may = player.read(X, Y, Z, 1, 200);
            assertEquals(3, may.size, "item " + item);
            assertTrue(may.states[1] == (item << 4 | data | upper) && may.states[2] == (item << 4 | data), "item " + item);
            send(item << 4 | data);
            next();
            next();
            assertEquals(item << 4 | data, at(4, 400), "the server's answer, item " + item);
        }
        // What is no lower or upper one is one state.
        assertEquals(either(0, 85 << 4), clicked(0, X, Y, Z + 1, 2, 8 / 16.0F, 85, 0, 0));
    }

    @Test
    void fireAndSeedsGoIntoAirOnly() {
        int grass = 31 << 4 | 1;
        server.set(X, Y - 1, Z, STONE);
        for (int item : new int[] {259, 295}) {
            assertEquals(31 << 4, clicked(grass, X, Y - 1, Z, 1, 1.0F, item, 0, 0), "item " + item);
            assertEquals(31 << 4, clicked(grass, X, Y, Z, 1, 0.5F, item, 0, 0), "item " + item);
        }
        assertEquals(either(31 << 4, 55 << 4), clicked(grass, X, Y, Z, 1, 0.5F, 331, 0, 0));
    }

    /** {@code World.canBlockBePlaced} has a rule for anvils of its own. */
    @Test
    void anAnvilMayTakeThePlaceOfATorch() {
        int torch = 50 << 4 | 5;
        server.set(X, Y - 1, Z, STONE);
        assertEquals(either(50 << 4, 145 << 4 | 1), clicked(torch, X, Y - 1, Z, 1, 1.0F, 145, 0, 0));
        assertEquals(50 << 4, clicked(torch, X, Y - 1, Z, 1, 1.0F, 1, 0, 0));
    }

    /** {@code Minecraft.rightClickMouse} clicks no air: who says so placed nothing. */
    @Test
    void aClickOnAirSetsNothing() {
        assertEquals(0, clicked(0, X, Y - 1, Z, 1, 1.0F, 1, 0, 0));
        assertEquals(0, player.size());
        // It may be a block it does not have any more, or not yet: then the click may have been one.
        tick = 0;
        join();
        player.packet(-1000);
        player.sent(X, Y - 1, Z, STONE, 1);
        player.clicked(X, Y - 1, Z, 1, 1.0F, 1, 0, false, 0, 1, 100);
        next();
        assertEquals(either(0, STONE), at(1, 200));
    }

    /** {@link OwnBody#at}: the cell next to the clicked one is the second, its bit 2. */
    @Test
    void aBlockDoesNotGoWhereItsOwnPlayerStands() {
        server.set(X, Y - 1, Z, STONE);
        assertEquals(0, clicked(0, X, Y - 1, Z, 1, 1.0F, 1, 0, 2));
        assertEquals(either(0, STONE), clicked(0, X, Y - 1, Z, 1, 1.0F, 1, 0, 1));
        int grass = 31 << 4 | 1;
        assertEquals(31 << 4, clicked(grass, X, Y, Z, 1, 0.5F, 1, 0, 1));
        assertEquals(either(31 << 4, STONE), clicked(grass, X, Y, Z, 1, 0.5F, 1, 0, 2));
    }

    /** The server turns a gate by the look of the tick before: both ways it stands across the same side. */
    @Test
    void statesOfOneShapeAreOne() {
        server.set(X, Y - 1, Z, STONE);
        join();
        player.clicked(X, Y - 1, Z, 1, 1.0F, 107, 0, false, 0, 1, 100);
        player.flying(180.0F, 0.0F, 101);
        next();
        assertEquals(either(0, 107 << 4 | 2), at(1, 101));
        send(107 << 4);
        next();
        assertEquals(either(0, 107 << 4 | 2), at(2, 300), "before the packet or after it");
        assertEquals(107 << 4, at(3, 300));
        send(107 << 4 | 1);
        next();
        assertEquals(either(107 << 4, 107 << 4 | 1), at(3, 300));
    }

    /** More than a cell keeps: what is left out may have come or not. */
    @Test
    void aBlockClickedAgainAndAgainStaysTheSameTwo() {
        server.set(X, Y - 1, Z, STONE);
        join();
        for (int i = 0; i < 40; i++) {
            player.clicked(X, Y - 1, Z, 1, 1.0F, 1, 0, false, 0, 1, 100 + i);
            player.clicked(X, Y, Z, 5, 0.5F, 0, 0, false, 0, 1, 100 + i);
        }
        next();
        assertEquals(either(0, STONE), at(1, 200));
        send(0);
        next();
        next();
        assertEquals(0, at(3, 300), "answered");
    }

    @Test
    void manyPacketsForOneBlockLeaveWhatIsOnTheWay() {
        join();
        for (int i = 0; i < 20; i++) {
            send(i % 2 == 0 ? STONE : WOOL);
            next();
        }
        assertEquals(WOOL, at(tick, 300));
        assertEquals(BlockStates.UNKNOWN, at(2, 300), "air, stone and wool are three");
    }

    @Test
    void stairsFaceWhereTheClientLooksInTheTickOfTheClick() {
        server.set(X, Y - 1, Z, STONE);
        join();
        player.clicked(X, Y - 1, Z, 1, 1.0F, 53, 0, false, 0, 0, 100);
        player.drain(world);
        player.flying(90.0F, 0.0F, 101);
        player.drain(world);
        assertEquals(either(0, 53 << 4 | 1), at(0, 101));
        assertEquals(BlockStates.UNKNOWN, at(0, 102), "more may have been done before that tick");
    }

    @Test
    void aBucketPoursWhereTheLookMeetsABlock() {
        server.set(X, Y - 1, Z, STONE);
        join();
        pitch = 90.0F;
        player.used(326, X + 0.5, Y + 2, Z + 0.5, 0, 100);
        next();
        assertEquals(either(0, 8 << 4), at(0, 100));
        assertEquals(STONE, player.state(X, Y - 1, Z, 0, 100));
        for (int[] at : new int[][] {{X, Y + 1, Z}, {X, Y + 2, Z}, {X, Y - 2, Z}, {X + 1, Y, Z}}) {
            assertEquals(0, player.state(at[0], at[1], at[2], 0, 100));
        }
        assertEquals("", answers());
        next();
        next();
        assertEquals(X + "," + Y + "," + Z + "=0 ", answers(), "the server says nothing itself");
    }

    /** The look may meet the block's top or its side: the water is at one of them, not at both. */
    @Test
    void theCellsABucketMayHavePouredIntoAreDecidedEachForItself() {
        server.set(X, Y - 1, Z, STONE);
        join();
        pitch = 45.0F;
        player.used(326, X + 0.5, Y, Z - 1.1, 0, 100);
        next();
        assertEquals(either(0, 8 << 4), at(0, 100));
        assertEquals(either(0, 8 << 4), player.state(X, Y - 1, Z - 1, 0, 100));
        assertNotEquals(player.decidedBy(X, Y, Z, 0, 100), player.decidedBy(X, Y - 1, Z - 1, 0, 100));
    }

    /** Its wall in the next chunk is no wall while the client does not have that chunk: it goes on the other one. */
    @Test
    void aLadderHangsOnAWallTheClientHas() {
        server.set(0, Y - 1, Z, STONE);
        server.set(-1, Y, Z, STONE);
        server.set(0, Y, Z - 1, STONE);
        join();
        player.clicked(0, Y - 1, Z, 1, 1.0F, 65, 0, false, 0, 0, 100);
        next();
        assertEquals(either(0, 65 << 4 | 5), player.state(0, Y, Z, 0, 100));
        player.packet(-1000);
        player.sent(0, Y, Z, 0, tick);
        player.columnSent(-1, 0, false, tick, -1000);
        next();
        next();
        int answered = tick;
        player.clicked(0, Y - 1, Z, 1, 1.0F, 65, 0, false, 0, answered, 200);
        next();
        assertEquals(PlayerBlocks.EMPTY, player.column(-1, Z, answered, 200));
        assertEquals(either(0, 65 << 4 | 3), player.state(0, Y, Z, answered, 200));
    }

    @Test
    void aBucketUsedInTheOpenChangesNothing() {
        for (int item : new int[] {325, 326, 327, 111}) {
            join();
            player.used(item, X + 0.5, Y, Z + 0.5, 0, 100);
            next();
            for (int i = 0; i < 7; i++) {
                assertEquals(0, player.state(X, Y + 1, Z + i, 0, 100));
            }
            assertEquals(0, player.size());
        }
    }

    @Test
    void anEmptyBucketTakesASource() {
        server.set(X, Y, Z, 9 << 4);
        server.set(X, Y - 1, Z, 9 << 4 | 3);
        join();
        pitch = 90.0F;
        player.used(325, X + 0.5, Y + 2, Z + 0.5, 0, 100);
        next();
        assertEquals(9 << 4 | BlockStates.OR_AIR, at(0, 100));
        assertEquals(9 << 4 | 3, player.state(X, Y - 1, Z, 0, 100));
    }

    @Test
    void aLookGoesOverAnEndPortalFrame() {
        server.set(X, Y, Z, 120 << 4);
        server.set(X, Y, Z + 1, 9 << 4);
        join();
        pitch = 34.5F;
        player.used(111, X + 0.5, Y + 1, Z - 1.5, 0, 100);
        next();
        assertEquals(either(0, 111 << 4), player.state(X, Y + 1, Z + 1, 0, 100));
    }

    @Test
    void theBlocksAroundAPlacedBlockStayKnown() {
        server.set(X, Y - 1, Z, STONE);
        join();
        player.clicked(X, Y - 1, Z, 1, 1.0F, 1, 0, false, 0, 0, 100);
        next();
        for (int[] at : new int[][] {{X - 1, Y, Z}, {X + 1, Y, Z}, {X, Y, Z - 1}, {X, Y, Z + 1}, {X, Y + 1, Z}}) {
            assertEquals(0, player.state(at[0], at[1], at[2], 0, 100));
        }
    }

    @Test
    void aBedIsLeftToTheServer() {
        server.set(X, Y - 1, Z, STONE);
        join();
        player.clicked(X, Y - 1, Z, 1, 1.0F, 355, 0, false, 0, 0, 100);
        next();
        for (int[] at : new int[][] {{X, Y, Z}, {X - 1, Y, Z}, {X + 1, Y, Z}, {X, Y, Z - 1}, {X, Y, Z + 1}}) {
            assertEquals(0, player.state(at[0], at[1], at[2], 0, 100));
        }
    }

    @Test
    void theTopOfARefusedDoorIsAnswered() {
        clickOnFloor(324);
        // Looking south: facing west in its data; nothing beside it, so the hinge is on the left.
        assertEquals(either(0, 64 << 4 | 1), at(0, 100));
        assertEquals(either(0, 64 << 4 | 8), player.state(X, Y + 1, Z, 0, 100));
        send(0);
        assertEquals("", answers(), "the server may not have handled the click");
        next();
        next();
        assertEquals(X + "," + (Y + 1) + "," + Z + "=0 ", answers());
        player.packet(-900);
        player.sent(X, Y + 1, Z, 0, tick);
        next();
        next();
        assertEquals(0, player.state(X, Y + 1, Z, tick - 1, 200));
        assertEquals("", answers(), "once");
    }

    @Test
    void aTallPlantThatStandsNeedsNoAnswer() {
        clickOnFloor(175);
        assertEquals(either(0, 175 << 4), at(0, 100));
        send(175 << 4);
        server.set(X, Y + 1, Z, 175 << 4 | 8);
        player.sent(X, Y + 1, Z, 175 << 4 | 8, tick);
        for (int i = 0; i < 4; i++) {
            next();
            assertEquals("", answers());
        }
    }

    @Test
    void aBlockOnlyThisClientWasSentIsNotAnswered() {
        server.set(X, Y - 1, Z, STONE);
        join();
        player.packet(-1000);
        player.sent(X, Y + 1, Z, 31 << 4 | 1, tick);
        next();
        next();
        player.clicked(X, Y - 1, Z, 1, 1.0F, 324, 0, false, 0, tick, 100);
        for (int i = 0; i < 30; i++) {
            next();
            assertEquals("", answers());
        }
    }

    private void clickOnFloor(int item) {
        server.set(X, Y - 1, Z, STONE);
        join();
        player.clicked(X, Y - 1, Z, 1, 1.0F, item, 0, false, 0, 0, 100);
        next();
    }

    private String answers() {
        StringBuilder sent = new StringBuilder();
        player.answer(300, (x, y, z, state) -> sent.append(x).append(',').append(y).append(',').append(z).append('=')
                .append(state).append(' '));
        return sent.toString();
    }

    @Test
    void theFirstLoadOfAColumnThatMayHaveBeenThereShowsItWasNot() {
        join();
        server.set(X, Y, Z, WOOL);
        player.newWorld(tick, false);
        next();
        next();
        long loaded = tick;
        assertEquals(PlayerBlocks.LOADED, player.column(X, Z, loaded, 0), "nothing says otherwise");
        player.columnSent(0, 0, true, loaded, 100);
        next();
        assertEquals(PlayerBlocks.MAYBE, player.column(X, Z, loaded, 99));
        assertEquals(BlockStates.UNKNOWN, at(loaded, 99), "it may have sunk into the blocks to come");
        assertEquals(PlayerBlocks.MAYBE, player.column(X, Z, loaded, 200));
        assertEquals(WOOL, at(loaded + 1, 200));
    }

    @Test
    void aSectionTakesBackWhatTheClientDid() {
        server.set(X, Y, Z, STONE);
        join();
        player.dug(X, Y, Z, true, false, 0, 100);
        player.sectionsSent(0, 0, 1 << (Y >> 4), 1, -1000);
        next();
        assertEquals(0, at(0, 100));
        assertEquals(either(0, STONE), at(1, 100));
        assertEquals(STONE, at(2, 100));
    }

    @Test
    void aSectionTakesBackADigThatArrivesLater() {
        server.set(X, Y, Z, STONE);
        join();
        player.sectionsSent(0, 0, 1 << (Y >> 4), 1, -1000);
        next();
        next();
        player.dug(X, Y, Z, true, false, 0, 100);
        next();
        assertEquals(0, at(0, 100));
        assertEquals(STONE, at(2, 100));
    }

    @Test
    void aSectionBringsWhatChangedInIt() {
        join();
        server.set(X, Y, Z, STONE);
        player.sectionsSent(0, 0, 1 << (Y >> 4), 1, -1000);
        server.setUnsent(X, Y, Z + 1, WOOL);
        next();
        assertEquals(either(0, STONE), at(1, 0));
        assertEquals(STONE, at(2, 0));
        assertEquals(BlockStates.UNKNOWN, player.state(X, Y, Z + 1, 2, 0), "changed after it was sent, or before");
    }

    @Test
    void nothingIsKnownOfASectionTheServerLostTrackOf() {
        join();
        player.sectionsSent(0, 0, 1 << (Y >> 4), 1, -1000);
        server.set(X, Y, Z, STONE);
        server.any = true;
        next();
        server.any = false;
        player.sectionsSent(0, 0, 1 << (Y >> 4), 2, -1000);
        next();
        next();
        assertEquals(BlockStates.UNKNOWN, at(2, 0));
        assertEquals(STONE, at(3, 0));
        assertEquals(0, player.state(X, Y - 16, Z, 2, 0), "the section below it");
    }

    @Test
    void blocksThatChangeTogetherAreDecidedTogether() {
        join();
        player.packet(-1000);
        for (int i = 0; i < 2; i++) {
            server.set(X, Y + i, Z, STONE);
            player.sent(X, Y + i, Z, STONE, 1);
        }
        player.packet(-1000);
        server.set(X, Y + 2, Z, STONE);
        player.sent(X, Y + 2, Z, STONE, 1);
        next();
        assertEquals(player.decidedBy(X, Y, Z, 1, 0), player.decidedBy(X, Y + 1, Z, 1, 0));
        assertNotEquals(player.decidedBy(X, Y, Z, 1, 0), player.decidedBy(X, Y + 2, Z, 1, 0));
    }

    @Test
    void aSectionCopiedNowIsKnownOnceItsTickIsAnswered() {
        join();
        int far = 200;
        server.set(far, Y, Z, STONE);
        // Sent before there was a copy: nothing tells which clients have it by now.
        player.sectionsSent(far >> 4, 0, 1 << (Y >> 4), tick, -1000);
        next();
        world.near(far, Y, Z);
        next();
        assertEquals(BlockStates.UNKNOWN, player.state(far, Y, Z, 1, 0));
        assertEquals(STONE, player.state(far, Y, Z, 2, 0));
    }

    @Test
    void whatTheClientDidWhereThereIsNoCopyIsKept() {
        join();
        int far = 200;
        player.packet(-1000);
        player.sent(far, Y, Z, STONE, tick);
        player.sent(far, Y + 1, Z, STONE, tick);
        next();
        player.dug(far, Y, Z, true, false, tick, 100);
        next();
        next();
        player.settle(tick, 200);
        assertEquals(1, player.size(), "the other one is the server's");
        server.set(far, Y, Z, STONE);
        world.near(far, Y, Z);
        next();
        next();
        assertEquals(0, player.state(far, Y, Z, tick, 200));
    }

    @Test
    void aNewWorldIsReadFromWhenItIsAnswered() {
        join();
        player.dug(X, Y, Z, true, false, 0, 100);
        long sent = tick;
        player.newWorld(sent, false);
        // Noted after it, but done before it was answered.
        player.dug(X, Y, Z, true, false, sent, 110);
        TestWorld nether = new TestWorld();
        nether.set(X, Y, Z, WOOL);
        WorldBlocks other = nether.copy(tick - 1);
        world = other;
        next();
        next();
        assertEquals(BlockStates.UNKNOWN, at(sent, 200));
        assertEquals(WOOL, at(tick, 200));
        assertEquals(BlockStates.UNKNOWN, at(tick + 1, 200), "more may be written before that than is noted yet");
    }

    @Test
    void aColumnIsAirUntilTheClientHasIt() {
        join();
        server.set(X, Y, Z, WOOL);
        player.newWorld(tick, true);
        next();
        next();
        long loaded = tick;
        assertEquals(PlayerBlocks.EMPTY, player.column(X, Z, loaded, 0));
        assertEquals(0, at(loaded, 0));
        player.columnSent(0, 0, true, loaded, 100);
        next();
        assertEquals(0, at(loaded, 99), "read before the column was written");
        assertEquals(WOOL | BlockStates.OR_AIR, at(loaded, 200), "all of it or nothing");
        assertTrue(player.timed(), "the tick before the packet was read with the same answer");
        assertEquals(player.columnDecidedBy(X, Z, loaded, 200), player.decidedBy(X, Y, Z, loaded, 200));
        assertEquals(PlayerBlocks.MAYBE, player.column(X, Z, loaded, 200));
        assertEquals(WOOL, at(loaded + 1, 200));
        player.settle(loaded + 1, 200);
        player.columnSent(0, 0, false, loaded + 1, 300);
        next();
        assertEquals(WOOL, at(loaded + 1, 200));
        assertEquals(PlayerBlocks.MAYBE, player.column(X, Z, loaded + 1, 300));
        assertEquals(PlayerBlocks.EMPTY, player.column(X, Z, loaded + 2, 400));
        player.columnSent(0, 0, true, loaded + 2, 500);
        next();
        assertEquals(PlayerBlocks.MAYBE, player.column(X, Z, loaded + 2, 400), "two changes in flight");
        player.columnSent(0, 0, false, loaded + 3, 600);
        next();
        player.settle(loaded + 4, 700);
        assertEquals(PlayerBlocks.EMPTY, player.column(X, Z, loaded + 4, 700));
        assertEquals(PlayerBlocks.EMPTY, player.column(X + 64, Z, loaded + 4, 700));
    }

    @Test
    void aFloodOfPacketsIsForgottenAndOverSoon() {
        join();
        for (int i = 0; i < 1 << 17; i++) {
            player.sent(X, Y, Z, i % 2 == 0 ? STONE : WOOL, 1);
        }
        next();
        assertEquals(BlockStates.UNKNOWN, at(1, 0));
        for (int i = 0; i < 30; i++) {
            next();
        }
        send(STONE);
        next();
        assertEquals(STONE, at(tick, 0));
    }
}
