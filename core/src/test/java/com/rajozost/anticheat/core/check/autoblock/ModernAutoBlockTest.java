package com.rajozost.anticheat.core.check.autoblock;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.version.SwordBlocking;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AutoBlockA/B for 1.9+ clients: a simulated client blocking with a sword through ViaVersion's translation (its
 * shield patch in the three modes of its settings, the patch off, the blocking sword of 1.21.4+), over networks with
 * ping and jitter, against block auras sending the same through the same translation.
 *
 * <p>The client follows the decompiled clients (1.9.4, 1.12.2, 1.16.5, 1.21.3, 26.1): {@code handleKeybinds} releases
 * only while using and drops the tick's clicks then, else runs every buffered press through {@code startUseItem}, and
 * repeats it while the key is held, no item is used and {@code rightClickDelay} (4) ran out; {@code startUseItem}
 * sends {@code USE_ITEM} for each hand with a non-empty stack until one starts a use (a sword starts none before
 * 1.21.4, a shield always). An off-hand use ends without a packet when the off-hand stack changes ({@code
 * updatingUsingItem}: by identity up to 1.12.2, by item from 1.13). ViaVersion follows {@code WorldPacketRewriter1_9}
 * (ViaVersion 5.13): its shield packets are queued on the event loop, behind a transaction write half the time. The server
 * sends its flag byte when it starts or stops blocking, which ViaVersion turns into the client's hand state: that starts
 * or stops the client's use whatever its key says ({@code LocalPlayer.onSyncedDataUpdated}).
 */
class ModernAutoBlockTest {

    private static final long MS = 1_000_000L;

    /** ViaVersion's handling of sword right clicks. */
    enum Via {
        SHIELD(SwordBlocking.SHIELD_PATCH | SwordBlocking.SWORD_ITEM),
        NO_DELAY(SwordBlocking.SHIELD_PATCH | SwordBlocking.SWORD_ITEM),
        SHOW_SHIELD(SwordBlocking.SHIELD_PATCH | SwordBlocking.SWORD_ITEM),
        OFF(SwordBlocking.SWORD_ITEM);

        final int features;

        Via(int features) {
            this.features = features;
        }
    }

    /** What the simulated client does beyond vanilla. */
    enum Cheat {
        NONE,
        /** "Packet" AutoBlock: sends the block again every tick it blocks, without a release. */
        REBLOCK,
        /** Unblocks and blocks again inside one tick, around its hits. */
        UNBLOCK_REBLOCK,
        /** Sends a release before its hits, whether or not it blocks. */
        RELEASE_SPAM
    }

    /** One run: a client of {@code protocol} blocking for {@code seconds} behind {@code via} at the given network. */
    static final class Sim {
        final int protocol;
        final Via via;
        final Cheat cheat;
        final int upMs;
        final int downMs;
        final int jitterMs;
        final Random random;
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final Map<CheckType, Integer> failed = new EnumMap<>(CheckType.class);
        final Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
        final AutoBlockChecks checks;

        /** Server-bound and client-bound packets in flight, by arrival time (FIFO per direction). */
        private final PriorityQueue<long[]> toServer = new PriorityQueue<>((a, b) -> a[0] != b[0]
                ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
        private final ArrayDeque<long[]> toClient = new ArrayDeque<>();
        private long seqNo;
        private long lastUp;
        private long lastDown;
        private short nextTx = -1;

        // Server-bound packet kinds.
        private static final int UP_USE_MAIN = 1;
        private static final int UP_USE_OFF = 2;
        private static final int UP_RELEASE = 3;
        private static final int UP_FLYING = 4;
        private static final int UP_ANSWER = 5;
        // Client-bound packet kinds.
        private static final int DOWN_TRANSACTION = 1;
        private static final int DOWN_OFFHAND = 2;
        private static final int DOWN_FLAGS = 3;

        // Client state.
        private boolean identityUse;
        private long offhand; // 0 empty, else the shield stack's identity
        private long nextStack = 1;
        private int using; // 0 none, 1 main hand (sword), 2 off hand (shield)
        private long usingStack;
        private int rightClickDelay;
        private boolean keyDown;
        private int presses;
        private int keyTicksLeft;
        private double z;
        // ViaVersion's tracker.
        private boolean viaBlocking;
        private boolean viaSecondHand;
        private boolean pingerQueued;
        private int viaPending = -1;
        // The server's item use, and the flag byte it last sent.
        private boolean serverBlocking;
        private boolean serverFlag;
        long flagStops;
        long releases;
        long releasesByFlag;
        private boolean usedByFlag;

        long c08s;

        Sim(int protocol, Via via, Cheat cheat, int upMs, int downMs, int jitterMs, long seed) {
            this.protocol = protocol;
            this.via = via;
            this.cheat = cheat;
            this.upMs = upMs;
            this.downMs = downMs;
            this.jitterMs = jitterMs;
            this.random = new Random(seed);
            this.checks = new AutoBlockChecks(CheckConfig::defaults, v -> {
                failed.merge(v.check, 1, Integer::sum);
                if (v.confirmed) {
                    confirmed.merge(v.check, 1, Integer::sum);
                }
            }, via.features);
            this.identityUse = protocol < 393;
            ctx.clientVersion(0, protocol);
            ctx.addListeners(checks);
            ctx.addListeners(new BadPacketsChecks(CheckConfig::defaults, v -> failed.merge(v.check, 1, Integer::sum)));
            ctx.serverJoinGame(0, 1);
            if (via == Via.SHOW_SHIELD && protocol < 769) {
                offhand = nextStack++; // synced with the sword in hand from the join
                viaSecondHand = true;
            }
        }

        int failures(CheckType type) {
            return failed.getOrDefault(type, 0);
        }

        private long up(long sent) {
            lastUp = Math.max(lastUp, sent + (upMs + random.nextInt(jitterMs + 1)) * MS);
            return lastUp;
        }

        private long down(long sent) {
            lastDown = Math.max(lastDown, sent + (downMs + random.nextInt(jitterMs + 1)) * MS);
            return lastDown;
        }

        private void send(long sent, int kind, long value) {
            toServer.add(new long[] {up(sent), seqNo++, kind, value});
        }

        /** Runs {@code ticks} client ticks (the server's tick has the same length). */
        void run(int ticks) {
            long clientPhase = random.nextInt(50) * MS;
            for (int tick = 0; tick < ticks; tick++) {
                long serverTick = tick * 50 * MS;
                long clientTick = serverTick + clientPhase;
                deliverToServer(serverTick);
                // Server tick: one transaction per player (Pinger), then the entity tracker's flag byte.
                short id = nextTx--;
                ctx.serverTransaction(serverTick, 0, id, false);
                toClient.add(new long[] {down(serverTick), DOWN_TRANSACTION, id});
                if (serverFlag != serverBlocking) {
                    serverFlag = serverBlocking;
                    ctx.serverSelfFlags(serverTick, serverFlag ? 0x10 : 0);
                    toClient.add(new long[] {down(serverTick), DOWN_FLAGS, serverFlag ? 1 : 0});
                }
                pingerQueued = random.nextBoolean();
                deliverToServer(clientTick);
                clientTick(clientTick);
            }
            deliverToServer(Long.MAX_VALUE);
        }

        private void deliverToServer(long until) {
            while (!toServer.isEmpty() && toServer.peek()[0] <= until) {
                long[] p = toServer.poll();
                long t = p[0];
                switch ((int) p[2]) {
                    case UP_USE_MAIN:
                    case UP_USE_OFF:
                        viaUseItem(t, p[2] == UP_USE_MAIN ? 0 : 1);
                        flushVia(t);
                        break;
                    case UP_RELEASE:
                        if (viaBlocking) {
                            viaBlocking = false;
                            if (via != Via.SHOW_SHIELD) {
                                viaOffhand(false);
                            }
                        }
                        serverBlocking = false;
                        ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
                        flushVia(t);
                        break;
                    case UP_FLYING:
                        ctx.clientFlying(t, true, 0.5, 64, p[3] / 1000.0, true, 0F, 0F, true);
                        break;
                    default:
                        ctx.clientTransaction(t, 0, (short) p[3], true);
                }
            }
        }

        /** ViaVersion 5.13 {@code USE_ITEM} for a client holding a sword (the server's main hand). */
        private void viaUseItem(long t, int hand) {
            boolean patch = via != Via.OFF && protocol < 769;
            if (patch) {
                boolean show = via == Via.SHOW_SHIELD;
                if (hand == 0 && !viaBlocking) {
                    viaBlocking = true;
                    if (!show && !viaSecondHand) {
                        viaOffhand(true);
                    }
                }
                boolean mainHand = via == Via.NO_DELAY;
                if (mainHand && hand == 1 || !mainHand && hand == 0) {
                    return; // cancelled
                }
            }
            c08s++;
            serverBlocking = true;
            ctx.traceItemUse(t, ConnectionEvents.USE_BLOCK);
            ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
        }

        /** {@code EntityTracker1_9.setSecondHand}: queued on the event loop ({@link #flushVia}). */
        private void viaOffhand(boolean shield) {
            viaSecondHand = shield;
            viaPending = shield ? 1 : 0;
        }

        /**
         * After the server (and the checks) saw the translated packet: ViaVersion's queued shield packet goes out,
         * behind a transaction write when the Pinger's task was queued before it.
         */
        private void flushVia(long t) {
            if (viaPending < 0) {
                return;
            }
            if (pingerQueued) {
                short id = nextTx--;
                ctx.serverTransaction(t, 0, id, false);
                toClient.add(new long[] {down(t), DOWN_TRANSACTION, id});
                pingerQueued = false;
            }
            toClient.add(new long[] {down(t), DOWN_OFFHAND, viaPending});
            viaPending = -1;
        }

        private void clientTick(long t) {
            // Frame start: the packets that arrived, in order; transactions are answered at once.
            while (!toClient.isEmpty() && toClient.peek()[0] <= t) {
                long[] p = toClient.poll();
                if (p[1] == DOWN_TRANSACTION) {
                    send(t, UP_ANSWER, p[2]);
                } else if (p[1] == DOWN_FLAGS) {
                    if (p[2] == 1 && using == 0) {
                        using = 1;
                        usedByFlag = true;
                    } else if (p[2] == 0 && using != 0) {
                        using = 0;
                        flagStops++;
                    }
                } else {
                    offhand = p[2] == 1 ? nextStack++ : 0;
                }
            }
            if (rightClickDelay > 0) {
                rightClickDelay--;
            }
            player();
            if (cheat == Cheat.RELEASE_SPAM && using == 0 && random.nextInt(4) == 0) {
                send(t, UP_RELEASE, 0);
            }
            // handleKeybinds
            if (using != 0) {
                if (!keyDown) {
                    send(t, UP_RELEASE, 0);
                    using = 0;
                    releases++;
                    releasesByFlag += usedByFlag ? 1 : 0;
                }
                presses = 0;
                if (cheat == Cheat.REBLOCK && using != 0) {
                    send(t, protocol >= 769 || via == Via.NO_DELAY || via == Via.OFF ? UP_USE_MAIN : UP_USE_OFF, 0);
                }
                if (cheat == Cheat.UNBLOCK_REBLOCK && using != 0 && random.nextInt(3) == 0) {
                    send(t, UP_RELEASE, 0);
                    using = 0;
                    startUseItem(t);
                }
            } else {
                for (; presses > 0; presses--) {
                    startUseItem(t);
                }
                if (keyDown && rightClickDelay == 0 && using == 0) {
                    startUseItem(t);
                }
            }
            // Player tick: updatingUsingItem.
            if (using == 2 && (offhand == 0 || identityUse && offhand != usingStack)) {
                using = 0;
            }
            z += 0.2;
            send(t, UP_FLYING, Math.round(z * 1000));
        }

        private void startUseItem(long t) {
            rightClickDelay = 4;
            usedByFlag = false;
            send(t, UP_USE_MAIN, 0);
            if (protocol >= 769) {
                using = 1; // 1.21.4+: the sword blocks itself (ViaVersion 5.2.1+)
                return;
            }
            if (offhand != 0) {
                send(t, UP_USE_OFF, 0);
                using = 2;
                usingStack = offhand;
            }
        }

        /** A blockhitter: holds the block for a few ticks, lets go for a few, taps again, sometimes twice a tick. */
        private void player() {
            if (keyTicksLeft-- > 0) {
                return;
            }
            if (keyDown) {
                keyDown = false;
                keyTicksLeft = random.nextInt(7); // 0: pressed again the next tick
            } else {
                keyDown = true;
                presses = random.nextInt(8) == 0 ? 2 : 1;
                keyTicksLeft = 1 + random.nextInt(12);
            }
        }
    }

    private static final int[][] NETWORKS = {{0, 0, 0}, {25, 25, 5}, {75, 75, 30}, {150, 150, 80}};

    @Test
    void legitBlockhittingThroughViaVersionPasses() {
        long judged = 0;
        for (int protocol : new int[] {110, 340, 754, 768, 769, 774}) {
            for (Via via : Via.values()) {
                for (int[] net : NETWORKS) {
                    for (long seed = 1; seed <= 3; seed++) {
                        Sim sim = new Sim(protocol, via, Cheat.NONE, net[0], net[1], net[2], seed);
                        sim.run(2_400);
                        String run = protocol + " " + via + " " + net[0] + " ms seed " + seed;
                        assertEquals(0, sim.failures(CheckType.AUTOBLOCK_A), run);
                        assertEquals(0, sim.failures(CheckType.AUTOBLOCK_B), run);
                        assertEquals(0, sim.failures(CheckType.BADPACKETS_I), run);
                        assertTrue(sim.c08s > 100, run);
                        judged += sim.checks.judgedClicks();
                    }
                }
            }
        }
        assertTrue(judged > 10_000, "judged " + judged);
    }

    @Test
    void reblockAuraIsCaughtThroughViaVersion() {
        for (int protocol : new int[] {110, 340, 754, 769, 774}) {
            for (Via via : new Via[] {Via.SHIELD, Via.NO_DELAY, Via.SHOW_SHIELD}) {
                for (int[] net : NETWORKS) {
                    Sim sim = new Sim(protocol, via, Cheat.REBLOCK, net[0], net[1], net[2], 7);
                    sim.run(1_200);
                    String run = protocol + " " + via + " " + net[0] + " ms";
                    assertTrue(sim.confirmed.getOrDefault(CheckType.AUTOBLOCK_A, 0) > 0, run + ": " + sim.failed);
                }
            }
        }
    }

    @Test
    void releasesWithoutAUseAreCaughtThroughTheFlagBytes() {
        // Each flag byte that starts a use excuses one release: an unblock before every hit is many more.
        for (int protocol : new int[] {340, 754, 769, 774}) {
            for (int[] net : NETWORKS) {
                Sim sim = new Sim(protocol, Via.SHIELD, Cheat.RELEASE_SPAM, net[0], net[1], net[2], 11);
                sim.run(1_200);
                assertTrue(sim.failures(CheckType.BADPACKETS_I) > 20, protocol + " " + net[0] + " ms: " + sim.failed);
            }
        }
    }

    @Test
    void shieldPatchOffTracksNoSwordBlock() {
        // A 1.9-1.21.3 sword starts nothing on the client: its C08 every 4 ticks while the key is held is vanilla.
        Sim sim = new Sim(340, Via.OFF, Cheat.REBLOCK, 25, 25, 5, 3);
        sim.run(1_200);
        assertEquals(0, sim.failures(CheckType.AUTOBLOCK_A), sim.failed.toString());
    }

    @Test
    void unblockReblockInOneTickIsCaught() {
        for (int protocol : new int[] {340, 754, 769}) {
            Sim sim = new Sim(protocol, Via.NO_DELAY, Cheat.UNBLOCK_REBLOCK, 25, 25, 0, 5);
            sim.run(1_200);
            assertTrue(sim.confirmed.getOrDefault(CheckType.AUTOBLOCK_B, 0) > 0, protocol + ": " + sim.failed);
        }
    }

    @Test
    void releaseAndBlockAroundASkippedTickAreNotOneTick() {
        // 1.12.2 standing still: release in one tick, block in the next, the first of them without a flying packet.
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        Map<CheckType, Integer> failed = new EnumMap<>(CheckType.class);
        AutoBlockChecks checks = new AutoBlockChecks(CheckConfig::defaults, v -> failed.merge(v.check, 1,
                Integer::sum), SwordBlocking.SHIELD_PATCH);
        ctx.clientVersion(0, 340);
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        long t = 0;
        float yaw = 0F;
        for (int i = 0; i < 40; i++) {
            t += 50 * MS;
            ctx.clientFlying(t, true, 0.5, 64, 0.5, true, yaw += 1F, 0F, true);
        }
        for (int i = 0; i < 6; i++) {
            ctx.clientDigging(t + 51 * MS, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            ctx.traceItemUse(t + 99 * MS, ConnectionEvents.USE_BLOCK);
            ctx.clientBlockPlace(t + 99 * MS, ConnectionEvents.PLACE_FACE_USE_ITEM);
            t += 100 * MS;
            ctx.clientFlying(t, false, 0, 0, 0, true, yaw += 1F, 0F, true);
            for (int k = 0; k < 6; k++) {
                t += 50 * MS;
                ctx.clientFlying(t, false, 0, 0, 0, true, yaw += 1F, 0F, true);
            }
        }
        assertEquals(0, failed.getOrDefault(CheckType.AUTOBLOCK_B, 0), failed.toString());
        assertEquals(0L, checks.judgedTicks(), "no span with a release was proven one tick");
        // The same a tick apart each, once the gaps are a second behind: one tick, B fails.
        for (int i = 0; i < 40; i++) {
            t += 50 * MS;
            ctx.clientFlying(t, false, 0, 0, 0, true, yaw += 1F, 0F, true);
        }
        for (int i = 0; i < 3; i++) {
            ctx.clientDigging(t + 10 * MS, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            ctx.traceItemUse(t + 20 * MS, ConnectionEvents.USE_BLOCK);
            ctx.clientBlockPlace(t + 20 * MS, ConnectionEvents.PLACE_FACE_USE_ITEM);
            t += 50 * MS;
            ctx.clientFlying(t, false, 0, 0, 0, true, yaw += 1F, 0F, true);
            for (int k = 0; k < 4; k++) {
                t += 50 * MS;
                ctx.clientFlying(t, false, 0, 0, 0, true, yaw += 1F, 0F, true);
            }
        }
        assertEquals(3, failed.getOrDefault(CheckType.AUTOBLOCK_B, 0), failed.toString());
    }

    @Test
    void idlePacketSplittingBufferedPressesIsNoTick() {
        // The translator's idle packet (on its own clock) between two presses of one tick: no reblock.
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        Map<CheckType, Integer> failed = new EnumMap<>(CheckType.class);
        AutoBlockChecks checks = new AutoBlockChecks(CheckConfig::defaults, v -> failed.merge(v.check, 1,
                Integer::sum), SwordBlocking.SHIELD_PATCH | SwordBlocking.SWORD_ITEM);
        ctx.clientVersion(0, 769);
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        long t = 0;
        for (int i = 0; i < 20; i++) {
            t += 50 * MS;
            ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 0F, true);
        }
        for (int i = 0; i < 6; i++) {
            ctx.traceItemUse(t + MS, ConnectionEvents.USE_BLOCK);
            ctx.clientBlockPlace(t + MS, ConnectionEvents.PLACE_FACE_USE_ITEM);
            ctx.clientFlying(t + 2 * MS, false, 0, 0, 0, false, 0F, 0F, true); // idle packet, unchanged ground
            ctx.traceItemUse(t + 3 * MS, ConnectionEvents.USE_BLOCK);
            ctx.clientBlockPlace(t + 3 * MS, ConnectionEvents.PLACE_FACE_USE_ITEM);
            t += 50 * MS;
            ctx.clientFlying(t, true, 0.5, 64, 0.5 + 0.1 * i, true, 0F, 0F, true);
            ctx.clientDigging(t + 10 * MS, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            t += 50 * MS;
            ctx.clientFlying(t, true, 0.5, 64, 0.55 + 0.1 * i, true, 0F, 0F, true);
        }
        assertEquals(0, failed.getOrDefault(CheckType.AUTOBLOCK_A, 0), failed.toString());
        assertTrue(checks.judgedClicks() > 0);
    }

    @Test
    void featureBitsPickTheSwordBlock() {
        int all = SwordBlocking.SHIELD_PATCH | SwordBlocking.SWORD_ITEM;
        assertEquals(SwordBlocking.VANILLA, SwordBlocking.of(47, 0));
        assertEquals(SwordBlocking.VANILLA, SwordBlocking.of(5, 0));
        assertEquals(SwordBlocking.VIA_SHIELD, SwordBlocking.of(340, all));
        assertEquals(SwordBlocking.VIA_SHIELD, SwordBlocking.of(768, all));
        assertEquals(SwordBlocking.VIA_SWORD, SwordBlocking.of(769, all));
        assertEquals(SwordBlocking.VIA_SWORD, SwordBlocking.of(774, SwordBlocking.SWORD_ITEM));
        assertEquals(SwordBlocking.VIA_SHIELD, SwordBlocking.of(769, SwordBlocking.SHIELD_PATCH)); // ViaVersion 5.2.0
        assertEquals(SwordBlocking.NONE, SwordBlocking.of(340, SwordBlocking.SWORD_ITEM));
        assertEquals(SwordBlocking.NONE, SwordBlocking.of(340, 0));
        assertEquals(SwordBlocking.NONE, SwordBlocking.of(774, 0));
    }
}
