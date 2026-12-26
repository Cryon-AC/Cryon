package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.movement.PlayerPhysics;

import org.junit.jupiter.api.Test;

/**
 * The server's echoes of the player's own sprint changes under lag (#173). After every sprint change the 1.8.9 server
 * processes ({@code C0B}, or a sprinting hit that stops its sprint) its tracker sends the player its flag byte
 * ({@code S1C}) and then its movement speed ({@code S20}) in the same tick. The client's S1C sets the sprint flag without
 * {@code setSprinting}, its S20 replaces the modifiers; with jitter the two can be processed in different frames. A
 * fighter that stopped its sprint with a hit and does not hold the sprint key is started again by an S1C with the sprint
 * bit on and moves one tick without the modifier; one that holds the key can be stopped by an S1C with the bit off and
 * move with it. PredictionA explains every tick; a client that keeps the sprint modifier while it reports the
 * stop after its hits is still caught.
 */
class SprintEchoLagTest {

    private static final long SPRINT_MOST = ClientAttributeLagTest.SPRINT_MOST;
    private static final long SPRINT_LEAST = ClientAttributeLagTest.SPRINT_LEAST;
    private static final int TARGET = 2;
    private static final float SPRINT =
            (float) (ClientAttributeLagTest.BASE * (1.0D + ClientAttributeLagTest.SPRINT_AMOUNT));
    /** The 1.8.9 client: sprint flag (DataWatcher), attribute, the state its C0B last sent. */
    private static final class Client {
        final PlayerPhysics p = new PlayerPhysics();
        final ClientAttributeLagTest.Attribute attr = new ClientAttributeLagTest.Attribute();
        boolean sprint;
        boolean serverSprintState;

        /** {@code EntityLivingBase.setSprinting}: the flag, and the modifier follows every call. */
        void setSprinting(boolean s) {
            sprint = s;
            attr.remove(SPRINT_MOST, SPRINT_LEAST);
            if (s) {
                attr.set(SPRINT_MOST, SPRINT_LEAST, ClientAttributeLagTest.SPRINT_AMOUNT, 2);
            }
        }
    }

    private interface Packet {
        void apply(Client c);
    }

    /** One simulated connection: server, wire, 1.8.9 client, and the checks under test. */
    private static final class Sim {
        private final ClientHasteTest.World world = new ClientHasteTest.World();
        private final List<String> failures = new ArrayList<>();
        private final PredictionChecks prediction = new PredictionChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.PREDICTION_A) {
                failures.add(v.check.id() + " " + v.detail);
            }
        });
        private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        private final Client client = new Client();
        private final ArrayDeque<Object[]> inFlight = new ArrayDeque<>();
        private final Random net;
        private final int delay;
        private final int jitter;
        private long nanos = 1_000_000_000L;
        private int tick;
        private int lastArrival;
        private short id = -1;

        // The server's player: sprint flag and attribute; what its tracker sends at the end of the tick.
        private boolean serverSprint;
        private final ClientAttributeLagTest.Attribute serverAttr = new ClientAttributeLagTest.Attribute();
        private boolean flagsDirty;
        private boolean attrDirty;

        /** Moves with the sprint modifier while it reports the stop after its hits (KeepSprint). */
        private boolean keepModifier;
        /** Every hit is made with a Knockback item. */
        private boolean knockbackItem;
        /** Walks from its first hit on. */
        private boolean walks;
        /** The share of its sideways motion the client keeps in a sprinting hit, and in one with a Knockback item. */
        private double kept = 0.6D;
        private double keptWalking = 0.6D;
        private int slowedHits;
        /** Transactions the server writes each tick before its tracker does. */
        private int early;
        /** Hits without a sprint that an echo stopped after the client had last reported it. */
        private int unseenStops;
        /** Client ticks moved with a modifier other than the flag says (the case under test happened). */
        private int mismatched;

        Sim(int delay, int jitter, long seed) {
            this(delay, jitter, seed, 0);
        }

        Sim(int delay, int jitter, long seed, int version) {
            this.delay = delay;
            this.jitter = jitter;
            this.net = new Random(seed * 31 + 7);
            ctx.addListeners(prediction);
            ctx.addTickListener((pc, n) -> {
                prediction.drain(world);
            });
            if (version != 0) {
                ctx.clientVersion(0L, version);
            }
            // The stream reports the server's flag echoes (live since 2026-12-19).
            ctx.serverSelfFlags(0L, -1);
            ctx.serverJoinGame(0L, 1);
            ctx.serverSpawnPlayer(0L, TARGET, 16, 0, 80);
            client.p.x = 0.5;
            client.p.y = 0.0;
            client.p.z = 0.5;
            client.p.onGround = true;
        }

        /** Down the wire: processed {@code delay} ticks later plus jitter, never before one written earlier. */
        private void send(Packet p) {
            int arrival = tick + delay + (jitter > 0 ? net.nextInt(jitter + 1) : 0);
            arrival = Math.max(arrival, lastArrival);
            lastArrival = arrival;
            inFlight.addLast(new Object[]{arrival, p});
        }

        private void transaction() {
            ctx.serverTransaction(nanos, 0, id, false);
            short sent = id--;
            send(c -> ctx.clientTransaction(nanos, 0, sent, true));
        }

        /** The server's {@code setSprinting}: the flag changes only on a change, the attribute is flagged on every call. */
        private void serverSetSprinting(boolean s) {
            serverAttr.remove(SPRINT_MOST, SPRINT_LEAST);
            if (s) {
                serverAttr.set(SPRINT_MOST, SPRINT_LEAST, ClientAttributeLagTest.SPRINT_AMOUNT, 2);
            }
            attrDirty = true;
            if (serverSprint != s) {
                serverSprint = s;
                flagsDirty = true;
            }
        }

        /** {@code EntityTrackerEntry.sendMetadataToAllAssociatedPlayers}: S1C, then S20, to the player itself too. */
        private void flush() {
            if (flagsDirty) {
                flagsDirty = false;
                boolean on = serverSprint;
                ctx.serverSelfFlags(nanos, on ? 8 : 0);
                send(c -> c.sprint = on);
            }
            if (attrDirty) {
                attrDirty = false;
                boolean on = serverAttr.has(SPRINT_MOST, SPRINT_LEAST);
                ctx.serverMovementSpeed(nanos, ClientAttributeLagTest.BASE,
                        on ? new long[]{SPRINT_MOST} : new long[0], on ? new long[]{SPRINT_LEAST} : new long[0],
                        on ? new double[]{ClientAttributeLagTest.SPRINT_AMOUNT} : new double[0],
                        on ? new int[]{2} : new int[0]);
                send(c -> {
                    c.attr.remove(SPRINT_MOST, SPRINT_LEAST);
                    if (on) {
                        c.attr.set(SPRINT_MOST, SPRINT_LEAST, ClientAttributeLagTest.SPRINT_AMOUNT, 2);
                    }
                });
            }
        }

        /**
         * A fighter running forward on flat ground: hits every 6-14 ticks, lets the sprint key go for 0-8 ticks after a hit
         * (a W-tap with the sprint key), now and then lets go of W for a tick.
         */
        private void run(int ticks, long seed) {
            Random r = new Random(seed);
            if (knockbackItem) {
                ctx.serverHeldItemChange(nanos, 0);
                ctx.serverSlotKnockback(nanos, 36);
                ctx.serverSetSlot(nanos, 0, 36);
            }
            int nextHit = 10;
            int keyBack = 0;
            for (int i = 0; i < ticks; i++) {
                // ---- server tick: its tracker, then the transaction.
                for (int e = 0; e < early; e++) {
                    transaction();
                }
                flush();
                transaction();
                // ---- client frame: the packets that arrived, then the tick.
                while (!inFlight.isEmpty() && (int) inFlight.peekFirst()[0] <= tick) {
                    ((Packet) inFlight.removeFirst()[1]).apply(client);
                }
                boolean forward = r.nextInt(40) != 0;
                boolean attack = i >= nextHit;
                if (attack) {
                    nextHit = i + 6 + r.nextInt(9);
                    keyBack = i + r.nextInt(9);
                }
                boolean sprintKey = i >= keyBack && (!walks || i < 10);
                // Minecraft.runTick: the hit before the player's tick. A sprinting hit slows and stops the sprint, here
                // and on the server.
                if (attack) {
                    ctx.clientSwing(nanos);
                    ctx.clientAttack(nanos, TARGET);
                    unseenStops += client.serverSprintState && !client.sprint ? 1 : 0;
                    if (client.sprint || knockbackItem) {
                        double left = client.sprint ? kept : keptWalking;
                        client.p.motionX *= left;
                        client.p.motionZ *= left;
                        slowedHits++;
                        client.setSprinting(false);
                    }
                    if (serverSprint) {
                        serverSetSprinting(false);
                    }
                }
                // EntityPlayerSP.onLivingUpdate.
                if (!client.sprint && forward && sprintKey) {
                    client.setSprinting(true);
                } else if (client.sprint && !forward) {
                    client.setSprinting(false);
                }
                if (client.sprint != client.attr.has(SPRINT_MOST, SPRINT_LEAST)) {
                    mismatched++;
                }
                client.p.yaw = 0.0F;
                client.p.airSprinting = client.p.sprinting;
                client.p.sprinting = client.sprint;
                client.p.sneaking = false;
                // The cheat moves with the sprint modifier whatever its flag and the server's S20 say.
                client.p.moveSpeed = keepModifier ? SPRINT : client.attr.value();
                client.p.tick(world, forward ? 1 : 0, 0, false, false);
                // onUpdateWalkingPlayer: C0B, then the flying packet. The server applies the C0B at once.
                if (client.sprint != client.serverSprintState) {
                    client.serverSprintState = client.sprint;
                    ctx.clientEntityAction(nanos, client.sprint ? ConnectionEvents.ACTION_START_SPRINTING
                            : ConnectionEvents.ACTION_STOP_SPRINTING);
                    serverSetSprinting(client.sprint);
                }
                ctx.clientFlying(nanos, true, client.p.x, client.p.y, client.p.z, true, 0.0F, 0.0F, client.p.onGround);
                nanos += 50_000_000L;
                tick++;
            }
        }
    }

    @Test
    void echoesThatCrossTheClientsOwnSprintChangesPass() {
        int mismatches = 0;
        for (int delay = 0; delay <= 7; delay++) {
            for (int jitter = 0; jitter <= 3; jitter++) {
                for (long seed = 1; seed <= 3; seed++) {
                    Sim t = new Sim(delay, jitter, seed);
                    t.run(800, seed * 100 + delay * 10 + jitter);
                    String what = "delay " + delay + " jitter " + jitter + " seed " + seed;
                    assertEquals(0, t.failures.size(), what + ": " + t.failures);
                    assertTrue(t.prediction.judged() > 600, what + " judged " + t.prediction.judged());
                    mismatches += t.mismatched;
                }
            }
        }
        // The client moved with a modifier its flag does not show (an echo between its own changes) many times.
        assertTrue(mismatches > 100, "mismatched ticks " + mismatches);
    }

    /**
     * 1.9+: the server writes the echo of a stop 4 to 6 transactions after the client reported it. A hit in the tick that
     * reads it is made without the sprint the client last reported and slows nothing.
     */
    @Test
    void aLateEchoBeforeAHitIsNoKeepSprint() {
        int unseen = 0;
        for (int version : new int[]{340, 758, 767}) {
            for (int early = 3; early <= 5; early++) {
                for (int delay = 0; delay <= 6; delay += 2) {
                    Sim t = new Sim(delay, 1, early, version);
                    t.early = early;
                    t.run(1500, version + early * 10 + delay);
                    String what = version + ", " + early + " early, delay " + delay;
                    assertEquals(0, t.failures.size(), what + ": " + t.failures);
                    assertTrue(t.prediction.judged() > 1000, what + " judged " + t.prediction.judged());
                    unseen += t.unseenStops;
                }
            }
        }
        assertTrue(unseen > 20, "unseen stops " + unseen);
    }

    @Test
    void keepingTheModifierAfterTheStopIsCaught() {
        for (int delay = 0; delay <= 6; delay += 3) {
            Sim t = new Sim(delay, 1, 1);
            t.keepModifier = true;
            t.run(800, 5 + delay);
            long prediction = t.failures.stream().filter(f -> f.startsWith("PredictionA")).count();
            assertTrue(prediction > 20, "delay " + delay + ": PredictionA " + prediction);
        }
    }

    /**
     * An item with Knockback slows every hit, sprinting or not and at any charge, up to 1.20.6. A 1.9+ client is held to it
     * while it sprints: a walk is too slow to prove that no tick without a packet hides before it.
     */
    @Test
    void everyHitWithAKnockbackItemSlows() {
        for (int version : new int[]{0, 340, 758, 766}) {
            for (int delay = 0; delay <= 6; delay += 3) {
                Sim legit = knockbackSwings(version, delay, 0.6D);
                assertEquals(0, legit.failures.size(), version + ", delay " + delay + ": " + legit.failures);
                assertTrue(legit.prediction.judged() > 600, version + " judged " + legit.prediction.judged());
                Sim keeps = knockbackSwings(version, delay, 1.0D);
                String what = version + ", delay " + delay + ": " + keeps.failures.size() + " of " + keeps.slowedHits;
                assertTrue(keeps.failures.size() * 10 >= keeps.slowedHits * (version == 0 ? 9 : 5), what);
                assertTrue(keeps.failures.stream().allMatch(f -> f.contains(InputRule.HIT.cheat)), what);
            }
        }
    }

    private static Sim knockbackSwings(int version, int delay, double kept) {
        Sim t = new Sim(delay, 1, 1, version);
        t.knockbackItem = true;
        t.walks = version == 0;
        t.kept = version == 0 ? 0.6D : kept;
        t.keptWalking = kept;
        t.run(800, 5 + delay);
        return t;
    }

    /** Nor may it slow for an item 1.21 leaves to the server, nor for one without Knockback while it walks. */
    @Test
    void noOtherHitHasToSlow() {
        Sim modern = new Sim(2, 1, 1, 767);
        modern.knockbackItem = true;
        modern.keptWalking = 1.0D;
        modern.run(800, 5);
        assertEquals(0, modern.failures.size(), modern.failures.toString());
        Sim walker = new Sim(2, 1, 1);
        walker.walks = true;
        walker.run(800, 5);
        assertEquals(0, walker.failures.size(), walker.failures.toString());
    }

    /** KeepSprint: more or less kept than vanilla's 60 % is no slowdown the client can have, and neither is none. */
    @Test
    void keepingTheSpeedOfAHitIsCaught() {
        for (int delay = 0; delay <= 6; delay += 3) {
            for (int kept = 0; kept <= 100; kept += 10) {
                if (kept == 60) {
                    continue;
                }
                Sim t = new Sim(delay, 1, 1);
                t.kept = kept / 100.0D;
                t.run(800, 5 + delay);
                String what = "delay " + delay + ", kept " + kept + " %: " + t.failures.size() + " of " + t.slowedHits;
                assertTrue(t.failures.size() * 10 >= t.slowedHits * 7, what);
                if (kept == 100) {
                    assertTrue(t.failures.stream().allMatch(f -> f.contains(InputRule.HIT.cheat)), t.failures.toString());
                }
            }
        }
    }
}
