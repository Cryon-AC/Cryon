package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sight.RayShapes;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What differs between the releases of a ViaVersion client in WallA to WallE, each on its own: the outlines (a pane's
 * post, joins ViaVersion does not send), the sneaking eye, the pick border and the boxes of sneaking players. The
 * attacker stands at (0.5, 64, 0) and looks along +x, the border between two rows of blocks, at a target at (3.5, 64, 0).
 */
class WallVersionTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 7;
    private static final int COVER = 8;
    private static final int SNEAKING = 2;
    private static final int START_SNEAKING = 0;
    private static final int START_SPRINTING = 3;
    private static final int STOP_SPRINTING = 4;

    /** One attack by a client of {@code protocol}, whose sprint state is known. */
    private static final class Fight {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final WallChecks walls = new WallChecks(CheckConfig::defaults, raised::add);
        final EntityWallChecks players = new EntityWallChecks(CheckConfig::defaults, raised::add);
        final ShapedWorld world = new ShapedWorld();
        long now;
        short transaction = -1;
        int sent;

        Fight(int protocol, int links) {
            world.protocol = protocol;
            world.links = links;
            ctx.addListeners(walls);
            ctx.addListeners(players);
            ctx.clientVersion(now, protocol);
            ctx.serverJoinGame(now, 1);
            ctx.serverPlayerPosLook(now, 0.5, 64, 0, -90F, 0F, 0);
            ctx.clientFlying(now += MS, true, 0.5, 64, 0, true, -90F, 0F, false);
            ctx.serverSpawnPlayer(now, TARGET, 112, 64 * 32, 0);
            ctx.clientEntityAction(now += MS, START_SPRINTING);
            settle();
            ctx.clientEntityAction(now += MS, STOP_SPRINTING);
            roundTrip();
        }

        void cover(double x, double z) {
            ctx.serverSpawnPlayer(now, COVER, (int) Math.round(x * 32), 64 * 32, (int) Math.round(z * 32));
            roundTrip();
        }

        void roundTrip() {
            short id = transaction--;
            ctx.serverTransaction(now += MS, 0, id, false);
            ctx.clientTransaction(now += MS, 0, id, true);
            settle();
        }

        /** A few ticks, a step back and forth, so that every release sends every one of them. */
        void settle() {
            for (int i = 0; i < 10; i++) {
                tick();
            }
        }

        void tick() {
            double x = (sent++ & 1) == 0 ? 0.5 : 0.4;
            ctx.clientFlying(now += 50 * MS, true, x, 64, 0, true, -90F, 0F, true);
        }

        void attack() {
            attack(() -> { });
        }

        void attack(Runnable beforeConfirmation) {
            ctx.clientSwing(now += MS);
            ctx.clientAttack(now += MS, TARGET);
            tick();
            long at = now + WallChecks.SETTLE_NANOS;
            walls.drain(world, at, WallChecks.NEVER, 1, 1);
            beforeConfirmation.run();
            walls.drain(world, at + 50 * MS, WallChecks.NEVER, 2, 2);
        }

        void row(int state, int height) {
            for (int y = 64; y < 64 + height; y++) {
                for (int z = -3; z <= 4; z++) {
                    world.set(2, y, z, state);
                }
            }
        }
    }

    @Test
    void aWindowOfPanesHidesTheTargetWhereTheClientHasItsJoins() {
        for (int protocol : new int[]{47, 107, 340, 404, 498, 774}) {
            for (int links : new int[]{RayShapes.LINKS_ALL, RayShapes.LINKS_NONE}) {
                Fight f = new Fight(protocol, links);
                f.row(102 << 4, 2);
                f.attack();
                // Without the joins a 1.13+ client sees posts two sixteenths wide with gaps between them.
                boolean window = protocol < Protocols.V1_13 || links == RayShapes.LINKS_ALL;
                assertEquals(window ? 1 : 0, f.walls.failures(CheckType.WALL_D), Protocols.name(protocol) + ", links " + links);
                assertEquals(1, f.walls.judged(CheckType.WALL_D));
            }
        }
    }

    @Test
    void theSneakingEyeOfTheReleaseLooksUnderATopSlab() {
        // Upside-down slabs at eye height: bottom at 65.5. An eye 1.54 or 1.62 high meets them along the look; 1.27
        // looks under them.
        for (int protocol : new int[]{47, 340, 404, 498, 774}) {
            Fight f = new Fight(protocol, RayShapes.LINKS_ALL);
            for (int z = -3; z <= 4; z++) {
                f.world.set(2, 65, z, 44 << 4 | 8);
            }
            f.ctx.clientEntityAction(f.now += MS, START_SNEAKING);
            f.settle();
            f.attack();
            assertEquals(protocol >= Protocols.V1_14 ? 0 : 1, f.walls.failures(CheckType.WALL_D), Protocols.name(protocol));
        }
    }

    @Test
    void anotherPlayersBoxIsPickedWithoutABorderFrom1_9() {
        // The cover's side is 0.05 past the look along +x: inside 1.8's pick border of 0.1, outside 1.9's box.
        for (int protocol : new int[]{47, 107, 340, 404, 774}) {
            Fight f = new Fight(protocol, RayShapes.LINKS_ALL);
            f.cover(1.75, 0.34375);
            f.attack();
            assertEquals(protocol < Protocols.V1_9 ? 1 : 0, f.players.aimedFailures(), Protocols.name(protocol));
        }
    }

    @Test
    void aSneakingPlayerCoversWhatTheReleaseGivesIt() {
        // Along the look at height 1.62: under 1.8 and 1.65, over 1.5 (1.14+).
        for (int protocol : new int[]{47, 107, 404, 498, 774}) {
            Fight f = new Fight(protocol, RayShapes.LINKS_ALL);
            f.cover(1.75, 0);
            f.ctx.serverEntityFlags(f.now, COVER, SNEAKING);
            f.roundTrip();
            f.attack();
            long failures = f.players.failures() + f.players.aimedFailures();
            assertEquals(protocol >= Protocols.V1_14 ? 0 : 1, failures, Protocols.name(protocol));
        }
    }

    @Test
    void aSprinting1_13ClientSwimsOnlyInWater() {
        // Upside-down slabs in front of the standing eye; the swimming eye (0.4) looks under them.
        for (int protocol : new int[]{47, 340, 404, 498, 774}) {
            for (boolean water : new boolean[]{false, true}) {
                Fight f = new Fight(protocol, RayShapes.LINKS_ALL);
                for (int z = -3; z <= 4; z++) {
                    f.world.set(2, 65, z, 44 << 4 | 8);
                }
                if (water) {
                    f.world.set(0, 64, -1, 9 << 4);
                }
                f.ctx.clientEntityAction(f.now += MS, START_SPRINTING);
                f.settle();
                f.attack();
                assertEquals(protocol >= Protocols.V1_13 && water ? 0 : 1, f.walls.failures(CheckType.WALL_D),
                        Protocols.name(protocol) + ", water " + water);
            }
        }
    }

    /**
     * A look only a lower eye has free, by a client that neither sprints nor sneaks: its own under a block that leaves no
     * room to stand. 1.9-1.13.2 keep the sneaking eye there (1.54), 1.13 also the swimming one it came in with.
     */
    @Test
    void aClientWithoutRoomLooksFromItsEye() {
        for (int protocol : new int[]{47, 107, 340, 404, 498, 774}) {
            for (boolean room : new boolean[]{true, false}) {
                Fight f = new Fight(protocol, RayShapes.LINKS_ALL);
                for (int z = -3; z <= 4; z++) {
                    f.world.set(2, 65, z, 44 << 4 | 8);
                }
                if (!room) {
                    f.world.set(0, 65, 0, 1 << 4);
                }
                f.attack();
                assertEquals(protocol >= Protocols.V1_13 && !room ? 0 : 1, f.walls.failures(CheckType.WALL_D),
                        Protocols.name(protocol) + ", room " + room);
            }
        }
    }

    @Test
    void waterSeenOnlyAtTheConfirmationPasses() {
        Fight f = new Fight(774, RayShapes.LINKS_ALL);
        for (int z = -3; z <= 4; z++) {
            f.world.set(2, 65, z, 44 << 4 | 8);
        }
        f.ctx.clientEntityAction(f.now += MS, START_SPRINTING);
        f.settle();
        f.attack(() -> f.world.set(0, 64, -1, 9 << 4));
        assertEquals(0, f.walls.failures(CheckType.WALL_D));
        assertEquals(1, f.walls.judged(CheckType.WALL_D));
    }
}
