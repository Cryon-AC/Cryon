package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.Random;
import java.util.UUID;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.punish.SetbackFlight;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * PredictionA's setback, played out: a server that sets back on every PredictionA failure (to
 * {@link PredictionChecks#takeSetbackTarget}, {@code S08} then {@code S12} with the target's motion) and a 1.8.9 client
 * that processes them {@code delay} ticks later. A cheat must gain nothing over a legit client with the same keys; a
 * legit client is never set back, at any delay, with knockback.
 */
class PredictionSetbackTest {

    enum Cheat { NONE, SPEED, FLY, ANTI_KB, HIGH_JUMP, SPEED_SMALL, BHOP, LOW_GRAVITY, STEP }

    interface Packet {
        void apply(PlayerPhysics c);
    }

    private int protocol = Protocols.V1_8;
    private final ClientHasteTest.World world = new ClientHasteTest.World() {
        @Override
        public int protocol() {
            return protocol;
        }
    };
    /**
     * Ticks a setback leaves the 3x3x3 cells around its target unknown to the prediction (not to the client): what a
     * block resync written as plain block changes would do ({@code BlockSync} keeps a sent block unknown until the
     * client answered the transaction after it and {@code WINDOW_NANOS}, 3 s, passed). 0: the resync goes through
     * {@code BlockSync.resent} and settled blocks stay known.
     */
    int resyncUnknownTicks;
    private int unknownUntil = Integer.MIN_VALUE;
    private int unknownX;
    private int unknownY;
    private int unknownZ;
    /** The server's view of the world for PredictionA: the client's, but unknown around a resync. */
    private final PredictionWorld serverWorld = new PredictionWorld() {
        @Override
        public int state(int x, int y, int z) {
            if (tick < unknownUntil && Math.abs(x - unknownX) <= 1 && Math.abs(y - unknownY) <= 1
                    && Math.abs(z - unknownZ) <= 1) {
                return BlockStates.UNKNOWN;
            }
            return world.state(x, y, z);
        }

        @Override
        public int protocol() {
            return protocol;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    };
    /** The world as the client moves in it, by its own version's physics. */
    private BlockStates clientWorld = world;
    private int failures;
    private String firstFailure;
    private boolean setbackAsked;
    private boolean sprintSent;
    /** Built once: {@code CheckConfig.defaults()} builds a new config per call (the plugin holds one). */
    private static final CheckConfig CONFIG = CheckConfig.defaults();
    final PredictionChecks checks = new PredictionChecks(() -> CONFIG, v -> {
        if (v.check == CheckType.PREDICTION_A) {
            if (failures++ == 0) {
                firstFailure = v.detail;
            }
            setbackAsked = true;
        }
    });
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    final PlayerPhysics client = new PlayerPhysics();
    private final ArrayDeque<Object[]> inFlight = new ArrayDeque<>();
    private final double[] target = new double[7];
    private long nanos = 1_000_000_000L;
    private int tick;
    private short id = -1;
    int delay;
    Cheat cheat = Cheat.NONE;
    boolean setbacks = true;
    /** The cheat is on from this tick: before it the prediction settles on a legit start. */
    int cheatFrom;
    /** The cheat is off from this tick. */
    int cheatTo = Integer.MAX_VALUE;
    /** With the cheat the client lets go of its keys. */
    boolean letsGo;
    private int lastSetbackTick = -1;
    /** The client jumps now and then (else it only stands or runs). */
    boolean jumps = true;
    /**
     * The tick's transaction goes out before the setback and the knockback, as on the server for a setback
     * ({@code Pinger} runs before {@code WallService}) and a knockback from the world tick: their {@code S12} is then
     * only "maybe" applied in the frame the client answers it, and certain from the next. Without it the transaction
     * goes last, as after an attack's knockback (written while the attack packet is handled, before the scheduler):
     * "maybe" a tick before it can arrive. The tests run both.
     */
    boolean pingerFirst;
    int setbackCount;
    double maxY;
    /**
     * Main-thread cost of PredictionA's drains in this run (the server's side): this thread's CPU time (not wall time:
     * the other test forks share the CPU, and wall time counts their turns too), bytes allocated, calls.
     */
    long drainNanos;
    long drainAlloc;
    long drains;
    private static final com.sun.management.ThreadMXBean ALLOC =
            (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
    /** Highest setback target: where the server put the client. */
    double maxTargetY = Double.NEGATIVE_INFINITY;
    /** The client's way along x, setbacks included (LiveLagTest's path: a hop to a target counts as its line). */
    double pathX;
    private double lastPathX = Double.NaN;

    PredictionSetbackTest() {
        ctx.addListeners(checks);
        ctx.addTickListener((pc, n) -> {
            long a0 = ALLOC.getThreadAllocatedBytes(Thread.currentThread().getId());
            long t0 = ALLOC.getCurrentThreadCpuTime();
            checks.drain(serverWorld);
            drainNanos += ALLOC.getCurrentThreadCpuTime() - t0;
            drainAlloc += ALLOC.getThreadAllocatedBytes(Thread.currentThread().getId()) - a0;
            drains++;
            if (pc.pendingTeleports() == 0) {
                serverX = pc.self().x();
            }
            if (!setbackAsked) {
                legalX = pc.self().x();
                legalY = pc.self().y();
                legalZ = pc.self().z();
            }
        });
        ctx.serverJoinGame(0L, 1);
        client.x = 0.5;
        client.y = 0.0;
        client.z = 0.5;
        client.onGround = true;
    }

    /** 1.21.2+ through ViaVersion on the server, which ends its ticks. */
    void modern(int protocol) {
        ctx.clientVersion(0L, protocol);
        ctx.clientTickEnd(0L);
        this.protocol = protocol;
        client.protocol = protocol;
    }

    /** Where the client was at its last tick without a failure: the target for a client PredictionA holds none for. */
    private double legalX = 0.5D;
    private double legalY;
    private double legalZ = 0.5D;

    /** Where the server has the client: it takes no move while a teleport is on its way. */
    private double serverX = 0.5D;
    /** The farthest from there a target was, and the setbacks that went there instead ({@code setbackBeyond}). */
    private double farthestTarget;
    private int beyond;

    /** The client leaves out the flying packet of its first tick after each answer, as if it had hidden the tick. */
    boolean hidesTicks;
    private boolean answered;

    /**
     * #172: extra ticks a packet sent in a tick may wait on top of {@link #delay}, each way (0 to the value, by a hash
     * of the tick and {@link #lineSeed}, so a cheat and its legit twin get the same lag tick for tick), and the share
     * of ticks in percent held 4-8 ticks more, as a TCP retransmission. Both keep the order: a held packet holds
     * everything behind it.
     */
    int jitterDown;
    int jitterUp;
    int stallPercent;
    long lineSeed;
    private int lastDown;
    private int lastUp;
    private final ArrayDeque<Object[]> uplink = new ArrayDeque<>();

    private int lag(int t, int salt, int jitter) {
        long h = t * 0x9E3779B97F4A7C15L ^ (salt + 7919L * lineSeed) * 0xC2B2AE3D27D4EB4FL;
        h ^= h >>> 31;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 29;
        h ^= h >>> 32;
        int extra = jitter > 0 ? (int) Math.floorMod(h, (long) (jitter + 1)) : 0;
        if (stallPercent > 0 && Math.floorMod(h >>> 8, 100L) < stallPercent) {
            extra += 4 + (int) Math.floorMod(h >>> 20, 5L);
        }
        return extra;
    }

    private void send(Packet p) {
        int at = Math.max(lastDown, tick + delay + lag(tick, 0x51ED, jitterDown));
        lastDown = at;
        inFlight.addLast(new Object[]{at, p});
    }

    /** Client to server: at once, or after {@link #jitterUp} and stalls, in order. */
    private void up(Runnable r) {
        int at = Math.max(lastUp, tick + lag(tick, 0x9E37, jitterUp));
        lastUp = at;
        if (at <= tick && uplink.isEmpty()) {
            r.run();
        } else {
            uplink.addLast(new Object[]{at, r});
        }
    }

    /**
     * A 1.9+ client (its protocol) that stands and looks around now and then, 0: the 1.8.9 client that runs. It sends nothing for a tick that
     * neither turned it nor moved it farther than the threshold (a position after 20 such ticks), and the server drains every tick, not only
     * when a packet comes.
     */
    int idleProtocol;
    /** The standing client turns for this many of every 40 ticks (after its first 15, which it always turns). */
    int lookTicks = 15;
    private double reportedX = Double.NaN;
    private double reportedY;
    private double reportedZ;
    private boolean reportedGround;
    private int sinceReport;

    private boolean reports(PlayerPhysics c) {
        double dx = c.x - reportedX;
        double dy = c.y - reportedY;
        double dz = c.z - reportedZ;
        sinceReport++;
        return !(dx * dx + dy * dy + dz * dz <= Protocols.movementThresholdSquared(idleProtocol)) || sinceReport >= 20;
    }

    private void flushUp() {
        while (!uplink.isEmpty() && (int) uplink.peekFirst()[0] <= tick) {
            ((Runnable) uplink.removeFirst()[1]).run();
        }
    }

    /**
     * #172: knockback on a fixed schedule instead of every {@code knockbackEvery} ticks: the gaps in ticks (10 lands
     * each arc first, 8 and 9 hit it on the way down, as a fighter's combo does), the direction turned after every
     * {@link #knockbackTurn} (0: never). As LiveLagTest's {@code LagVeloFixed6}.
     */
    static final int[] KNOCKBACK_GAPS = {10, 10, 8, 8, 12, 10, 9, 14};
    boolean knockbackSchedule;
    int knockbackTurn;
    private int knockbackWait;
    int knockbacks;
    private double knockbackSign = 1.0D;

    /** The server's knockback: S12, as {@code EntityTrackerEntry} sends it. */
    private void velocity(double x, double y, double z) {
        int ix = (int) (x * 8000.0D);
        int iy = (int) (y * 8000.0D);
        int iz = (int) (z * 8000.0D);
        ctx.serverEntityVelocity(nanos, 1, ix, iy, iz);
        send(c -> {
            if (cheat == Cheat.ANTI_KB) {
                return;
            }
            c.motionX = ix / 8000.0D;
            c.motionY = iy / 8000.0D;
            c.motionZ = iz / 8000.0D;
        });
    }

    /**
     * S08 (absolute place, the look left alone as the plugin's {@code SetbackRotation} does): the client moves there,
     * clears its motion and answers with C06 (on-ground false).
     */
    private void teleport(double x, double y, double z) {
        serverX = x;
        ctx.serverPlayerPosLook(nanos, x, y, z, 0.0F, 0.0F, PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH);
        send(c -> {
            c.x = x;
            c.y = y;
            c.z = z;
            c.motionX = 0.0D;
            c.motionY = 0.0D;
            c.motionZ = 0.0D;
            answered = true;
            float yaw = c.yaw;
            up(() -> {
                ctx.clientFlying(nanos, true, x, y, z, true, yaw, 0.0F, false);
                noteAnswers();
            });
        });
    }

    /**
     * #340: another setback check (FlyA) asks for a setback a tick after each gliding tick, also those the client sent
     * while a setback was on its way (PredictionA does not judge them): to the ground, as {@code Setbacks.guard}
     * does while PredictionA, which judges a few ticks late, holds no target yet; else to PredictionA's target.
     */
    boolean groundSetbacks;
    int groundSetbackCount;
    private boolean glideSeen;
    private boolean glideAsked;
    private final SetbackFlight flight = new SetbackFlight();
    private long processedSeen;

    /** As {@code Session.noteTeleportAnswers}. */
    private void noteAnswers() {
        long processed = ctx.teleportAnswers() + ctx.unansweredTeleports();
        if (processed != processedSeen) {
            processedSeen = processed;
            checks.teleportProcessed();
            flight.processed(processed);
        }
    }

    /** Server tick: the setback asked for, then the knockback of the scenario, then the transaction. */
    private void serverTick(int i, int knockbackEvery) {
        if (pingerFirst) {
            transaction();
        }
        boolean fly = groundSetbacks && glideAsked;
        if (fly && !checks.holdsSetback() && !flight.inFlight()) {
            groundSetbackCount++;
            teleport(ctx.self().x(), 0.0D, ctx.self().z());
            long processed = ctx.teleportAnswers() + ctx.unansweredTeleports();
            flight.written(flight.sent(), processed + ctx.pendingTeleports(), processed);
        }
        glideAsked = glideSeen;
        glideSeen = false;
        if (setbackAsked || fly) {
            setbackAsked = false;
            if (protocol != Protocols.V1_8 && ctx.pendingTeleports() == 0) {
                setbackCount++;
                teleport(legalX, legalY, legalZ);
            }
            boolean stale = flight.inFlight() || checks.setbackStale();
            if (setbacks && !stale && checks.setbackBeyond()) {
                beyond++;
                teleport(serverX, 0.0D, ctx.self().z());
                long processed = ctx.teleportAnswers() + ctx.unansweredTeleports();
                flight.written(flight.sent(), processed + ctx.pendingTeleports(), processed);
            } else if (setbacks && !stale && checks.takeSetbackTarget(target)) {
                setbackCount++;
                farthestTarget = Math.max(farthestTarget, Math.abs(target[0] - serverX));
                lastSetbackTick = tick;
                maxTargetY = Math.max(maxTargetY, target[1]);
                if (resyncUnknownTicks > 0) {
                    unknownUntil = tick + delay + resyncUnknownTicks;
                    unknownX = (int) Math.floor(target[0]);
                    unknownY = (int) Math.floor(target[1]);
                    unknownZ = (int) Math.floor(target[2]);
                }
                teleport(target[0], target[1], target[2]);
                // S12 after S08: the client applies the motion the teleport cleared (the anti-KB cheat ignores it
                // too, as it ignores every S12 for itself).
                if (target[3] != 0.0D || target[4] != 0.0D || target[5] != 0.0D) {
                    velocity(target[3], target[4], target[5]);
                }
            }
        }
        if (knockbackSchedule) {
            if (--knockbackWait <= 0) {
                knockbackWait = KNOCKBACK_GAPS[knockbacks % KNOCKBACK_GAPS.length];
                if (knockbackTurn > 0 && knockbacks > 0 && knockbacks % knockbackTurn == 0) {
                    knockbackSign = -knockbackSign;
                }
                knockbacks++;
                velocity(0.4D * knockbackSign, 0.36D, 0.0D);
            }
        } else if (knockbackEvery > 0 && i % knockbackEvery == knockbackEvery / 2) {
            velocity(0.4D, 0.36D, 0.0D);
        }
        if (!pingerFirst) {
            transaction();
        }
    }

    private void transaction() {
        ctx.serverTransaction(nanos, 0, id, false);
        short sent = id--;
        send(c -> up(() -> ctx.clientTransaction(nanos, 0, sent, true)));
    }

    /** The client holds forward with sprint (walks when {@code walk}), jumps now and then, turns a little. */
    void run(int ticks, long seed, int knockbackEvery, boolean walk) {
        Random r = new Random(seed);
        boolean jump = false;
        Cheat chosen = cheat;
        if (idleProtocol != 0) {
            ctx.clientVersion(nanos, idleProtocol);
            clientWorld = new ModernBlocks().of(serverWorld, idleProtocol);
        }
        for (int i = 0; i < ticks; i++) {
            if (idleProtocol != 0) {
                checks.drain(serverWorld, nanos);
            }
            cheat = i >= cheatFrom && i < cheatTo ? chosen : Cheat.NONE;
            flushUp();
            serverTick(i, knockbackEvery);
            while (!inFlight.isEmpty() && (int) inFlight.peekFirst()[0] <= tick) {
                ((Packet) inFlight.removeFirst()[1]).apply(client);
            }
            if (r.nextInt(12) == 0) {
                jump = !jump && jumps;
            }
            boolean look = idleProtocol == 0 || i < 15 || i % 40 < lookTicks;
            if (look) {
                client.yaw += (float) (r.nextGaussian() * 4.0);
            }
            boolean sprint = !walk && !(letsGo && i >= cheatTo);
            client.airSprinting = client.sprinting;
            client.sprinting = sprint;
            client.sneaking = false;
            client.moveSpeed = (float) (sprint ? 0.1D * 1.3D : 0.1D) * (cheat == Cheat.SPEED ? 1.3F : cheat == Cheat.SPEED_SMALL ? 1.03F : 1.0F);
            client.jumpBoost = 0;
            client.jumpTicks = 0;
            if (sprint != sprintSent) {
                sprintSent = sprint;
                ctx.clientEntityAction(nanos, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                        : ConnectionEvents.ACTION_STOP_SPRINTING);
            }
            boolean wasGround = client.onGround;
            double before = client.y;
            client.tick(clientWorld, walk || letsGo && i >= cheatTo ? 0 : 1, 0, jump, false);
            if (cheat == Cheat.FLY && groundSetbacks) {
                // As the live bot's glide: it lands when a setback puts it on the ground, and jumps again.
                if (!client.onGround && client.motionY < 0.0D && client.y < before) {
                    client.y = before;
                    client.motionY = 0.0D;
                }
            } else if (cheat == Cheat.FLY && !client.onGround && client.motionY < 0.0D) {
                client.motionY = 0.0D; // glide: no fall
            }
            if (cheat == Cheat.HIGH_JUMP && wasGround && !client.onGround && client.motionY > 0.0D) {
                client.y += 0.3D; // higher jump
            }
            if (cheat == Cheat.BHOP && wasGround && !client.onGround && client.motionY > 0.0D) {
                double rad = Math.toRadians(client.yaw);
                client.motionX -= Math.sin(rad) * 0.1D; // extra push on every jump
                client.motionZ += Math.cos(rad) * 0.1D;
            }
            if (cheat == Cheat.LOW_GRAVITY && !client.onGround) {
                client.motionY += 0.03D; // falls slower, jumps float
            }
            if (cheat == Cheat.STEP && wasGround && client.onGround && i % 25 == 0) {
                client.y += 0.6D; // steps up a block that is not there
            }
            maxY = Math.max(maxY, client.y);
            if (lastPathX == lastPathX) {
                pathX += Math.abs(client.x - lastPathX);
            }
            lastPathX = client.x;
            double fx = client.x;
            double fy = client.y;
            double fz = client.z;
            float fyaw = client.yaw;
            boolean fg = client.onGround;
            boolean gliding = cheat == Cheat.FLY && !fg && fy == before;
            boolean idle = idleProtocol != 0;
            boolean position = !idle || reports(client);
            if (position) {
                reportedX = fx;
                reportedY = fy;
                reportedZ = fz;
                sinceReport = 0;
            }
            boolean skipped = !position && !look && fg == reportedGround;
            reportedGround = fg;
            boolean hidden = hidesTicks && answered;
            answered = false;
            up(() -> {
                if (skipped || hidden) {
                    return;
                }
                ctx.clientFlying(nanos, position, fx, fy, fz, look, fyaw, 0.0F, fg);
                noteAnswers();
                glideSeen |= gliding;
            });
            nanos += 50_000_000L;
            tick++;
        }
        cheat = chosen;
    }

    double distance() {
        return Math.hypot(client.x - 0.5, client.z - 0.5);
    }

    @ParameterizedTest(name = "transaction first: {0}")
    @ValueSource(booleans = {false, true})
    void legitIsNeverSetBack(boolean pingerFirst) {
        for (int d = 0; d <= 5; d++) {
            PredictionSetbackTest t = new PredictionSetbackTest();
            t.delay = d;
            t.pingerFirst = pingerFirst;
            t.run(1200, 100 + d, 60, false);
            assertEquals(0, t.failures, "delay " + d + ": " + t.firstFailure);
            assertEquals(0, t.setbackCount, "delay " + d);
            assertTrue(t.checks.judged() > 900, "delay " + d + " judged " + t.checks.judged());
        }
    }

    @ParameterizedTest(name = "transaction first: {0}")
    @ValueSource(booleans = {false, true})
    void speedGainsNothing(boolean pingerFirst) {
        for (int d = 0; d <= 4; d++) {
            PredictionSetbackTest legit = new PredictionSetbackTest();
            legit.delay = d;
            legit.pingerFirst = pingerFirst;
            legit.run(600, 200 + d, 0, false);
            PredictionSetbackTest cheat = new PredictionSetbackTest();
            cheat.delay = d;
            cheat.pingerFirst = pingerFirst;
            cheat.cheat = Cheat.SPEED;
            cheat.run(600, 200 + d, 0, false);
            PredictionSetbackTest free = new PredictionSetbackTest();
            free.delay = d;
            free.pingerFirst = pingerFirst;
            free.cheat = Cheat.SPEED;
            free.setbacks = false;
            free.run(600, 200 + d, 0, false);
            assertTrue(cheat.setbackCount > 10, "delay " + d + " setbacks " + cheat.setbackCount);
            assertTrue(cheat.maxY <= legit.maxY + 1E-3, "delay " + d + ": jumped in the air to " + cheat.maxY);
            assertTrue(free.distance() > legit.distance() * 1.05D, "the cheat works without setbacks");
            assertTrue(cheat.distance() <= legit.distance() + 1E-6, "delay " + d + ": cheat " + cheat.distance()
                    + " legit " + legit.distance());
        }
    }

    /** A teleport keeps the client's on-ground flag: put back into the air after it landed, it can jump from there. */
    @Test
    void whoIsSetBackDoesNotJumpInTheAir() {
        StringBuilder seen = new StringBuilder();
        boolean jumped = false;
        for (Cheat c : new Cheat[]{Cheat.SPEED, Cheat.FLY}) {
            for (int d = 2; d <= 10; d += 2) {
                PredictionSetbackTest legit = new PredictionSetbackTest();
                legit.run(600, 200 + d, 0, false);
                PredictionSetbackTest cheat = new PredictionSetbackTest();
                cheat.delay = d;
                cheat.jitterDown = 1;
                cheat.jitterUp = 1;
                cheat.lineSeed = d;
                cheat.cheat = c;
                cheat.run(600, 200 + d, 0, false);
                assertTrue(cheat.setbackCount > 10, c + " delay " + d + " setbacks " + cheat.setbackCount);
                jumped |= cheat.maxY > legit.maxY + 1E-6;
                seen.append(c).append(" delay ").append(d).append(": up to ").append(cheat.maxY)
                        .append(", a legit jump ").append(legit.maxY).append('\n');
            }
        }
        assertFalse(jumped, seen.toString());
    }

    /**
     * #486: an answer that takes longer than {@link SetbackTarget#SETBACK_HOLD_TICKS}. The client cheats on where the
     * server takes no move of it, so a target from there would hand it the way: through a wall, the wall.
     */
    @ParameterizedTest(name = "answer after {0} ticks")
    @ValueSource(ints = {30, 45, 60, 90})
    void aSlowLineIsSetBackOnlyToWhereTheServerLetIt(int delay) {
        PredictionSetbackTest t = new PredictionSetbackTest();
        t.delay = delay;
        t.cheat = Cheat.SPEED;
        t.cheatFrom = 100;
        t.run(700, 486 + delay, 0, false);
        assertTrue(t.setbackCount > 1, "setbacks " + t.setbackCount);
        // It is judged up to four ticks late, so it may lie behind.
        assertTrue(t.farthestTarget < 1.6D, "a target " + t.farthestTarget + " from where the server has it");
        assertEquals(delay > SetbackTarget.SETBACK_HOLD_TICKS, t.beyond > 0, "to the safe position " + t.beyond);
    }

    @ParameterizedTest(name = "transaction first: {0}")
    @ValueSource(booleans = {false, true})
    void flyAndHighJumpGainNoHeight(boolean pingerFirst) {
        for (Cheat c : new Cheat[]{Cheat.FLY, Cheat.HIGH_JUMP}) {
            for (int d = 0; d <= 4; d++) {
                PredictionSetbackTest legit = new PredictionSetbackTest();
                legit.delay = d;
                legit.pingerFirst = pingerFirst;
                legit.run(600, 300 + d, 0, false);
                PredictionSetbackTest cheat = new PredictionSetbackTest();
                cheat.delay = d;
                cheat.pingerFirst = pingerFirst;
                cheat.cheat = c;
                cheat.run(600, 300 + d, 0, false);
                assertTrue(cheat.setbackCount > 5, c + " delay " + d + " setbacks " + cheat.setbackCount);
                // The client may stand at most a few held-back ticks of its own cheat above a legit jump.
                assertTrue(cheat.maxY <= legit.maxY + (c == Cheat.HIGH_JUMP ? 0.31D : 0.05D),
                        c + " delay " + d + ": cheat " + cheat.maxY + " legit " + legit.maxY);
                // In the end it is on the ground, where a legit client is.
                assertTrue(cheat.client.y < 1.3D, c + " delay " + d + " y " + cheat.client.y);
            }
        }
    }

    /**
     * A 1.21.2+ client whose tick ViaVersion hides behind a teleport's answer ({@link PlayerContext#answersHideTicks})
     * may have ended that tick only where it last said it was: neither a cheat that leaves out a packet after every
     * setback nor one that sends them all gets far.
     */
    @ParameterizedTest(name = "transaction first: {0}")
    @ValueSource(booleans = {false, true})
    void aTickHiddenAfterEverySetbackGainsNothing(boolean pingerFirst) {
        for (int d = 0; d <= 4; d++) {
            PredictionSetbackTest legit = hiding(null, d, pingerFirst, false);
            assertEquals(0, legit.failures, "legit, delay " + d);
            for (Cheat c : new Cheat[]{Cheat.FLY, Cheat.SPEED, Cheat.SPEED_SMALL}) {
                for (boolean hides : new boolean[]{false, true}) {
                    PredictionSetbackTest cheat = hiding(c, d, pingerFirst, hides);
                    String at = c + ", delay " + d + ", hides " + hides;
                    assertTrue(cheat.failures >= 100, at + ": failures " + cheat.failures);
                    assertTrue(cheat.distance() < 0.6D * legit.distance(),
                            at + ": " + cheat.distance() + " of " + legit.distance());
                }
            }
        }
    }

    private static PredictionSetbackTest hiding(Cheat c, int delay, boolean pingerFirst, boolean hides) {
        PredictionSetbackTest t = new PredictionSetbackTest();
        t.modern(Protocols.V1_21_11);
        t.delay = delay;
        t.pingerFirst = pingerFirst;
        t.hidesTicks = hides;
        if (c != null) {
            t.cheat = c;
            t.cheatFrom = 40;
        }
        t.run(600, 1100 + delay, 0, false);
        return t;
    }

    /** #340: a target from before a setback to the ground is not sent once the client stands there: it jumped from it. */
    @ParameterizedTest(name = "transaction first: {0}")
    @ValueSource(booleans = {false, true})
    void aSetbackToTheGroundIsNotFollowedByAnOlderTarget(boolean pingerFirst) {
        int ground = 0;
        for (int d = 0; d <= 8; d++) {
            for (int seed = 0; seed < 10; seed++) {
                PredictionSetbackTest legit = new PredictionSetbackTest();
                legit.delay = d;
                legit.pingerFirst = pingerFirst;
                legit.run(600, 900 + seed, 0, false);
                PredictionSetbackTest cheat = new PredictionSetbackTest();
                cheat.delay = d;
                cheat.pingerFirst = pingerFirst;
                cheat.cheat = Cheat.FLY;
                cheat.groundSetbacks = true;
                cheat.run(600, 900 + seed, 0, false);
                ground += cheat.groundSetbackCount;
                assertTrue(cheat.maxY <= legit.maxY + 0.05D, "delay " + d + " seed " + seed + ": cheat " + cheat.maxY
                        + " legit " + legit.maxY + ", " + cheat.groundSetbackCount + " to the ground, "
                        + cheat.setbackCount + " to a target");
            }
        }
        assertTrue(ground > 500, "setbacks to the ground " + ground);
    }

    @ParameterizedTest(name = "transaction first: {0}")
    @ValueSource(booleans = {false, true})
    void antiKnockbackTakesTheKnockbackAnyway(boolean pingerFirst) {
        for (int d = 0; d <= 8; d++) {
            PredictionSetbackTest legit = new PredictionSetbackTest();
            legit.delay = d;
            legit.pingerFirst = pingerFirst;
            legit.run(1000, 400 + d, 100, true);
            PredictionSetbackTest cheat = new PredictionSetbackTest();
            cheat.delay = d;
            cheat.pingerFirst = pingerFirst;
            cheat.cheat = Cheat.ANTI_KB;
            cheat.run(1000, 400 + d, 100, true);
            PredictionSetbackTest free = new PredictionSetbackTest();
            free.delay = d;
            free.pingerFirst = pingerFirst;
            free.cheat = Cheat.ANTI_KB;
            free.setbacks = false;
            free.run(1000, 400 + d, 100, true);
            assertTrue(cheat.setbackCount >= 10, "delay " + d + " setbacks " + cheat.setbackCount);
            double legitX = legit.client.x;
            double freeX = free.client.x;
            assertTrue(legitX > freeX + 3.0D, "knockback moves a legit client: " + legitX + " vs " + freeX);
            // The setback puts the client where the knockback took it: most of the legit push is kept, at any delay.
            // Since #172 the target runs the knockback on over the round trip (0.79-0.98 on these seeds at 0-8 ticks);
            // before, each round trip pulled it one tick further and the share fell with the delay (0.31 at 4 ticks).
            // The rest: the target moves without keys over the round trip (the legit client walks on).
            assertTrue(cheat.client.x - freeX >= 0.75D * (legitX - freeX), "delay " + d + ": cheat x "
                    + cheat.client.x + ", legit " + legitX + ", without setbacks " + freeX);
            assertTrue(cheat.client.x <= legitX + 1E-6, "delay " + d + ": pushed further than legit, " + cheat.client.x
                    + " vs " + legitX);
        }
    }

    /**
     * #78: every movement cheat this harness can play ends no further and no higher than a legit client with the same
     * keys (net 0 blocks ahead after the setbacks), at 0-4 ticks of delay, and works without setbacks.
     */
    @ParameterizedTest(name = "transaction first: {0}")
    @ValueSource(booleans = {false, true})
    void movementCheatsEndNoFurtherThanLegit(boolean pingerFirst) {
        for (Cheat c : new Cheat[]{Cheat.SPEED_SMALL, Cheat.BHOP, Cheat.LOW_GRAVITY, Cheat.STEP}) {
            for (int d = 0; d <= 4; d++) {
                PredictionSetbackTest legit = new PredictionSetbackTest();
                legit.delay = d;
                legit.pingerFirst = pingerFirst;
                legit.run(600, 500 + d, 0, false);
                PredictionSetbackTest cheat = new PredictionSetbackTest();
                cheat.delay = d;
                cheat.pingerFirst = pingerFirst;
                cheat.cheat = c;
                cheat.cheatFrom = 40;
                cheat.run(600, 500 + d, 0, false);
                PredictionSetbackTest free = new PredictionSetbackTest();
                free.delay = d;
                free.pingerFirst = pingerFirst;
                free.cheat = c;
                free.cheatFrom = 40;
                free.setbacks = false;
                free.run(600, 500 + d, 0, false);
                assertTrue(free.failures > 0, c + " delay " + d + ": the cheat is not caught at all");
                assertTrue(cheat.setbackCount > 0, c + " delay " + d + " setbacks " + cheat.setbackCount);
                // A step up a block that is not there gains height only with a jump right after it.
                assertTrue(c == Cheat.STEP || free.distance() > legit.distance() + 0.1D
                        || free.maxY > legit.maxY + 0.1D, c + ": the cheat works without setbacks");
                assertTrue(cheat.distance() <= legit.distance() + 1E-6, c + " delay " + d + ": cheat "
                        + cheat.distance() + " legit " + legit.distance());
                // The server never puts it above a legit jump. The client's own held-back ticks may be: it plays on
                // for its delay before the setback reaches it.
                assertTrue(cheat.maxTargetY <= legit.maxY + 1E-6, c + " delay " + d + ": target y "
                        + cheat.maxTargetY + " legit " + legit.maxY);
            }
        }
    }

    /**
     * #78, why the setback's block resync announces every cell to {@code BlockSync.resent}: written as plain block
     * changes, the 27 blocks around the target stay unknown to the prediction for 3 s, every tick there touches an
     * unknown block, is not judged and relearns its motion, so the client plays on from the setback with the cheat.
     * Measured (600 ticks, delay 0/2/4), unsettled against settled: Speed 1.3 goes ten times as far with 28-42 % of the
     * setbacks, low gravity 46-81 % farther and up to 1.8 blocks high (a jump is 1.25). With the resync kept settled
     * (the shipped path, {@code resyncUnknownTicks} 0) the same cheats end no further than legit.
     */
    @ParameterizedTest(name = "transaction first: {0}")
    @ValueSource(booleans = {false, true})
    void aResyncThatUnsettlesTheBlocksWouldHandTheCheatTicks(boolean pingerFirst) {
        int gained = 0;
        StringBuilder seen = new StringBuilder();
        for (Cheat c : new Cheat[]{Cheat.SPEED, Cheat.LOW_GRAVITY}) {
            for (int d = 0; d <= 4; d += 2) {
                PredictionSetbackTest legit = new PredictionSetbackTest();
                legit.delay = d;
                legit.pingerFirst = pingerFirst;
                legit.run(600, 700 + d, 0, false);
                PredictionSetbackTest settled = new PredictionSetbackTest();
                settled.delay = d;
                settled.pingerFirst = pingerFirst;
                settled.cheat = c;
                settled.cheatFrom = 40;
                settled.run(600, 700 + d, 0, false);
                PredictionSetbackTest unsettled = new PredictionSetbackTest();
                unsettled.delay = d;
                unsettled.pingerFirst = pingerFirst;
                unsettled.cheat = c;
                unsettled.cheatFrom = 40;
                unsettled.resyncUnknownTicks = 60;
                unsettled.run(600, 700 + d, 0, false);
                assertTrue(settled.distance() <= legit.distance() + 1E-6, c + " delay " + d + ": settled resync "
                        + settled.distance() + " legit " + legit.distance());
                assertTrue(settled.maxTargetY <= legit.maxY + 1E-6, c + " delay " + d + ": settled target y "
                        + settled.maxTargetY + " legit " + legit.maxY);
                // Fewer setbacks for the same cheat and farther on: ticks the check could not judge.
                if (unsettled.distance() > settled.distance() + 1.0D && unsettled.setbackCount < settled.setbackCount) {
                    gained++;
                }
                seen.append(String.format(java.util.Locale.ROOT,
                        "%s d%d: legit %.2f / y %.3f, settled %.2f / %d setbacks, unsettled %.2f / y %.3f / %d setbacks%n",
                        c, d, legit.distance(), legit.maxY, settled.distance(), settled.setbackCount,
                        unsettled.distance(), unsettled.maxY, unsettled.setbackCount));
            }
        }
        System.out.print(seen);
        assertEquals(6, gained, "an unsettling resync gains in only " + gained + " of 6 runs:\n" + seen);
    }

    /**
     * #78: a knockback written while a setback is in flight reaches the client before the setback's S08, which zeroes
     * it. The S12 after the setback carries it, so an anti-knockback client in a chain of setbacks (each one caused by
     * ignoring the S12 after the last) still has to take every knockback.
     */
    @ParameterizedTest(name = "transaction first: {0}")
    @ValueSource(booleans = {false, true})
    void knockbackDuringASetbackIsNotLost(boolean pingerFirst) {
        for (int d = 4; d <= 5; d++) {
            // Knockback at ticks 50 and 150: the first starts a chain of setbacks that is still running at the second.
            PredictionSetbackTest before = new PredictionSetbackTest();
            before.delay = d;
            before.pingerFirst = pingerFirst;
            before.cheat = Cheat.ANTI_KB;
            before.run(150, 404, 100, true);
            PredictionSetbackTest after = new PredictionSetbackTest();
            after.delay = d;
            after.pingerFirst = pingerFirst;
            after.cheat = Cheat.ANTI_KB;
            after.run(240, 404, 100, true);
            PredictionSetbackTest legitBefore = new PredictionSetbackTest();
            legitBefore.delay = d;
            legitBefore.pingerFirst = pingerFirst;
            legitBefore.run(150, 404, 100, true);
            PredictionSetbackTest legitAfter = new PredictionSetbackTest();
            legitAfter.delay = d;
            legitAfter.pingerFirst = pingerFirst;
            legitAfter.run(240, 404, 100, true);
            double legitPush = legitAfter.client.x - legitBefore.client.x;
            double cheatPush = after.client.x - before.client.x;
            // Without the S12 carrying it: 0.01 of 2.19 at 4 ticks. Since #172 0.73-0.96.
            assertTrue(cheatPush >= 0.6D * legitPush, "delay " + d + ": pushed " + cheatPush + ", legit " + legitPush);
            assertTrue(cheatPush <= legitPush + 1E-6, "delay " + d + ": pushed " + cheatPush + ", legit " + legitPush);
        }
    }
    /**
     * #172: a client that refuses every knockback (no keys, no jumps: the live lag test's dummy) and is hit every 10
     * ticks, at 0-8 ticks of delay (0-400 ms). Before, each setback put it where the first refused tick ended, so each
     * round trip pulled it one tick of the push further, and a hit while that chain was still on the way up started
     * from there: pushed 18-47 % of a legit client's distance, held 28-71 blocks above it. Now the target is where a
     * legit client that took the knockback stands when the setback reaches it (98.8-99.8 %, both packet orders), never
     * above or beyond it.
     */
    @ParameterizedTest(name = "transaction first: {0}")
    @ValueSource(booleans = {false, true})
    void refusedKnockbackIsUndoneAtTheClientsTime(boolean pingerFirst) {
        for (int d = 0; d <= 8; d++) {
            PredictionSetbackTest legit = new PredictionSetbackTest();
            legit.delay = d;
            legit.pingerFirst = pingerFirst;
            legit.jumps = false;
            legit.run(1000, 600 + d, 10, true);
            PredictionSetbackTest cheat = new PredictionSetbackTest();
            cheat.delay = d;
            cheat.pingerFirst = pingerFirst;
            cheat.jumps = false;
            cheat.cheat = Cheat.ANTI_KB;
            cheat.run(1000, 600 + d, 10, true);
            double legitPush = legit.client.x - 0.5D;
            double cheatPush = cheat.client.x - 0.5D;
            assertTrue(legitPush > 100.0D, "delay " + d + ": legit pushed " + legitPush);
            assertTrue(cheatPush >= 0.95D * legitPush, "delay " + d + ": pushed " + cheatPush + ", legit " + legitPush);
            assertTrue(cheatPush <= legitPush + 1E-6, "delay " + d + ": pushed " + cheatPush + ", legit " + legitPush);
            assertTrue(cheat.maxTargetY <= legit.maxY + 1E-6, "delay " + d + ": target y " + cheat.maxTargetY
                    + ", legit at most " + legit.maxY);
            assertTrue(cheat.maxY <= legit.maxY + 1E-6, "delay " + d + ": y " + cheat.maxY + ", legit at most "
                    + legit.maxY);
            assertEquals(cheat.checks.setbackTargets(), cheat.checks.projectedTargets(), "delay " + d);
        }
    }

    /**
     * #370: a 1.9-1.21.1 client that stands still sends one packet a second, so its packets do not count its ticks. The
     * target of a refused knockback, run on tick by packet, stayed in the air while a legit client landed, and the next
     * knockback lifted it from there. By the clock no target is above a legit client's highest point.
     */
    @ParameterizedTest(name = "protocol {0}, transaction first: {1}")
    @CsvSource({"340,false", "340,true", "754,false", "754,true", "763,false", "763,true"})
    void refusedKnockbackOfAStandingNewerClientLiftsNoHigherThanLegit(int protocol, boolean pingerFirst) {
        for (int d = 0; d <= 6; d++) {
            PredictionSetbackTest legit = standing(protocol, d, pingerFirst, Cheat.NONE);
            PredictionSetbackTest cheat = standing(protocol, d, pingerFirst, Cheat.ANTI_KB);
            assertEquals(0, legit.setbackCount, "delay " + d + ": " + legit.firstFailure);
            assertTrue(cheat.setbackCount > 10, "delay " + d + ": setbacks " + cheat.setbackCount);
            // At 0 ms the knockback and the packet of the tick that takes it share an instant: the target may be the
            // knockback's first tick ahead.
            double early = d == 0 ? 0.36D : 1E-6;
            assertTrue(cheat.maxTargetY <= legit.maxY + early, "delay " + d + ": target y " + cheat.maxTargetY
                    + ", legit at most " + legit.maxY);
            assertTrue(cheat.maxY <= legit.maxY + early, "delay " + d + ": y " + cheat.maxY + ", legit at most "
                    + legit.maxY);
            assertTrue(cheat.client.x >= 0.95D * legit.client.x, "delay " + d + ": pushed to " + cheat.client.x
                    + ", legit " + legit.client.x);
        }
    }

    /**
     * #370: the same client over a jittery line, until its first setback (here there is none). A reminder at the
     * position it already stood at, after ticks that left it out, was taken for a possible end of a hidden jump: that
     * loosened the next ticks by half a block, a refused knockback passed within it and loosened them again (0-2 of 149
     * failed for a client that looks around, and on the real server one was never set back in 60 s; now 68 or more).
     */
    @ParameterizedTest(name = "looks {0} of 40 ticks")
    @ValueSource(ints = {0, 8, 20, 40})
    void refusedKnockbackOfAStandingNewerClientDoesNotHideTheNext(int lookTicks) {
        for (Cheat cheat : new Cheat[]{Cheat.NONE, Cheat.ANTI_KB}) {
            for (int d = 0; d <= 6; d++) {
                PredictionSetbackTest t = new PredictionSetbackTest();
                t.setbacks = false;
                t.lookTicks = lookTicks;
                t.jitterUp = 2;
                t.jitterDown = 2;
                t.stallPercent = 2;
                t.lineSeed = d;
                stand(t, 754, d, false, cheat);
                if (cheat == Cheat.NONE) {
                    assertEquals(0, t.failures, "delay " + d + ": " + t.firstFailure);
                } else {
                    assertTrue(t.failures >= t.knockbacks / 3, "delay " + d + ": " + t.failures + " failures, "
                            + t.knockbacks + " knockbacks");
                }
            }
        }
    }

    /**
     * #370, live test of 1.12.2 at 300 ms: a glide that ended landed before its last setback, into the air, arrived. A
     * teleport leaves the client's on-ground alone, so it moved (1.8) or slowed down (1.9+: the friction before the
     * move, seen only a tick later) as on the ground in the tick after the answer. Judged as in the air, that legit
     * tick failed and set it back into the air again, for seconds.
     */
    @ParameterizedTest(name = "protocol {0}, lets go {1}")
    @CsvSource({"0, false", "0, true", "340, false", "340, true", "754, false", "754, true", "763, false", "763, true",
            "769, false", "769, true"})
    void setbacksEndWithTheCheat(int protocol, boolean letsGo) {
        int late = 0;
        String first = null;
        for (int d = 1; d <= 6; d++) {
            for (int seed = 0; seed < 20; seed++) {
                PredictionSetbackTest t = new PredictionSetbackTest();
                t.idleProtocol = protocol;
                t.lookTicks = 20;
                t.delay = d;
                t.cheat = Cheat.FLY;
                t.cheatFrom = 60;
                t.cheatTo = 160 + seed;
                t.letsGo = letsGo;
                t.run(400, 700 + seed, 0, false);
                // The last glide's packets, its setback and that one's answer.
                if (t.lastSetbackTick > t.cheatTo + 4 * d + 6) {
                    late++;
                    first = first != null ? first : "delay " + d + " seed " + seed + ": " + (t.lastSetbackTick - t.cheatTo)
                            + " ticks after";
                }
            }
        }
        assertEquals(0, late, first);
    }

    private static PredictionSetbackTest standing(int protocol, int delay, boolean pingerFirst, Cheat cheat) {
        PredictionSetbackTest t = new PredictionSetbackTest();
        stand(t, protocol, delay, pingerFirst, cheat);
        return t;
    }

    private static void stand(PredictionSetbackTest t, int protocol, int delay, boolean pingerFirst, Cheat cheat) {
        t.idleProtocol = protocol;
        t.delay = delay;
        t.pingerFirst = pingerFirst;
        t.jumps = false;
        t.cheat = cheat;
        t.cheatFrom = 60;
        t.knockbackSchedule = true;
        t.run(1500, 900 + delay, 0, true);
    }

    /**
     * #172: knockback on a fighter's schedule (gaps of 8-14 ticks, as LiveLagTest's fixed pair) over a lagging line:
     * up to 2 ticks of jitter each way and 2 % of ticks held 4-8 ticks more (a retransmission), the same lag tick for
     * tick for the anti-knockback client and its legit twin. Each setback chain replays from the last state of a legit
     * client hit the same way that the server knew exactly (not from the answer to the last setback): the
     * anti-knockback client is pushed as far as its twin (97-101 %; it was 88-103 %, as each S08 that came a tick late
     * or early, and each guessed arrival of a knockback, shifted every arc after it), and no target is above the
     * twin's highest point (it was up to 1.3 blocks above). Turned every 6 pushes (the live pair), the way per push is
     * measured: a target is placed once a round trip, so it cuts the corner where a push turns (82-97 %, lowest with
     * the most lag; it was 78-96 % and above the twin too); LiveLagTest's floor is 70 % (live setbacks come less
     * often).
     */
    @ParameterizedTest(name = "transaction first: {0}, turned every {1}")
    @CsvSource({"false, 0", "true, 0", "false, 6", "true, 6"})
    void refusedKnockbackOverAJitteryLineIsPushedAsFarAsLegit(boolean pingerFirst, int turn) {
        int[][] lines = {{1, 1, 0}, {2, 0, 0}, {0, 2, 0}, {0, 0, 2}, {2, 2, 2}};
        StringBuilder report = new StringBuilder();
        for (int[] line : lines) {
            for (int d = 4; d <= 8; d += 2) {
                for (long seed = 0; seed < 2; seed++) {
                    PredictionSetbackTest[] pair = new PredictionSetbackTest[2];
                    for (int c = 0; c < 2; c++) {
                        PredictionSetbackTest t = new PredictionSetbackTest();
                        t.delay = d;
                        t.jitterUp = line[0];
                        t.jitterDown = line[1];
                        t.stallPercent = line[2];
                        t.lineSeed = seed;
                        t.pingerFirst = pingerFirst;
                        t.jumps = false;
                        t.knockbackSchedule = true;
                        t.knockbackTurn = turn;
                        if (c == 1) {
                            t.cheat = Cheat.ANTI_KB;
                        }
                        t.run(1200, 900 + d, 0, true);
                        pair[c] = t;
                    }
                    PredictionSetbackTest legit = pair[0];
                    PredictionSetbackTest cheat = pair[1];
                    String what = String.format(java.util.Locale.ROOT, "jitter up %d down %d, stalls %d %%, delay %d,"
                            + " seed %d", line[0], line[1], line[2], d, seed);
                    double legitPush = turn == 0 ? legit.client.x - 0.5D : legit.pathX / legit.knockbacks;
                    double cheatPush = turn == 0 ? cheat.client.x - 0.5D : cheat.pathX / cheat.knockbacks;
                    report.append(String.format(java.util.Locale.ROOT, "%s: %s %.2f vs %.2f (%.1f %%), highest"
                            + " target %.3f vs legit %.3f%n", what, turn == 0 ? "pushed" : "way per push", cheatPush,
                            legitPush, 100.0D * cheatPush / legitPush, cheat.maxTargetY, legit.maxY));
                    assertEquals(0, legit.failures, what + ": " + legit.firstFailure);
                    assertEquals(legit.knockbacks, cheat.knockbacks, what);
                    assertTrue(turn == 0 ? legitPush > 200.0D : legitPush > 1.5D, what + ": legit pushed " + legitPush);
                    assertTrue(cheat.setbackCount > 50, what + ": setbacks " + cheat.setbackCount);
                    double floor = turn == 0 ? 0.97D : 0.80D;
                    assertTrue(cheatPush >= floor * legitPush && cheatPush <= 1.02D * legitPush,
                            what + ": pushed " + cheatPush + ", legit " + legitPush);
                    assertTrue(cheat.maxTargetY <= legit.maxY + 1E-6, what + ": target y " + cheat.maxTargetY
                            + ", legit at most " + legit.maxY);
                }
            }
        }
        System.out.print(report);
    }

    /**
     * #172: a knockback that reaches a client while another cheat's setbacks are under way (glide, low gravity,
     * speed, high jump; hit every 20 ticks while sprinting, no jumps of its own) starts where a legit client takes it.
     * Before, each target was one tick past the last, so the knockback's arc ran at one tick per round trip and the
     * next hit started from it on the way up: glide and low gravity were held 4-25 blocks above the legit client at
     * 1-6 ticks of delay. Now no target is above a legit jump (the closest input may jump in the knockback's tick),
     * and none ends further than the legit client.
     */
    @ParameterizedTest(name = "transaction first: {0}")
    @ValueSource(booleans = {false, true})
    void knockbackDuringOtherCheatsStartsWhereALegitClientTakesIt(boolean pingerFirst) {
        double jumpTop = legitJumpTop();
        for (Cheat c : new Cheat[]{Cheat.FLY, Cheat.LOW_GRAVITY, Cheat.SPEED, Cheat.HIGH_JUMP}) {
            for (int d = 0; d <= 6; d++) {
                PredictionSetbackTest legit = new PredictionSetbackTest();
                legit.delay = d;
                legit.pingerFirst = pingerFirst;
                legit.jumps = false;
                legit.run(600, 800 + d, 20, false);
                PredictionSetbackTest cheat = new PredictionSetbackTest();
                cheat.delay = d;
                cheat.pingerFirst = pingerFirst;
                cheat.jumps = false;
                cheat.cheat = c;
                cheat.cheatFrom = 40;
                cheat.run(600, 800 + d, 20, false);
                assertTrue(cheat.setbackCount > 10, c + " delay " + d + " setbacks " + cheat.setbackCount);
                assertTrue(cheat.checks.projectedTargets() > 0, c + " delay " + d);
                assertTrue(cheat.maxTargetY <= jumpTop + 1E-6, c + " delay " + d + ": target y " + cheat.maxTargetY
                        + ", a legit jump " + jumpTop + ", the legit client " + legit.maxY);
                assertTrue(cheat.distance() <= legit.distance() + 1E-6, c + " delay " + d + ": " + cheat.distance()
                        + " vs legit " + legit.distance());
            }
        }
    }

    /** The top of a 1.8.9 jump from flat ground (1.2492). */
    private double legitJumpTop() {
        PlayerPhysics p = new PlayerPhysics();
        p.x = 0.5D;
        p.z = 0.5D;
        p.onGround = true;
        double top = 0.0D;
        for (int i = 0; i < 20; i++) {
            p.tick(world, 0, 0, i == 0, false);
            top = Math.max(top, p.y);
        }
        return top;
    }
}
