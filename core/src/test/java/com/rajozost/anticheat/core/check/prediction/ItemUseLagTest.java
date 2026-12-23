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
import com.rajozost.anticheat.core.movement.PredictionWorld;

import org.junit.jupiter.api.Test;

/**
 * PredictionA on a block-hitting 1.8.9 client ({@link PlayerPhysics}) over 0-400 ms of ping, with what the server sends
 * back between its sprints and its sword blocks: the echo of its flag byte ({@code S1C}) and its movement speed
 * ({@code S20}), Speed that a kit or an armour class renews every second (an S20 with the sprint modifier as the server
 * has it then, no S1C), and explosions, several within one round trip.
 */
class ItemUseLagTest {

    private static final long SPRINT_MOST = 0x662A6B8DDA3E4C1CL;
    private static final long SPRINT_LEAST = 0x881396EA6097278DL;
    private static final long SPEED_MOST = 0x91AEAA56376B4498L;
    private static final long SPEED_LEAST = 0x935B2F7F68070635L;
    private static final double SPRINT_AMOUNT = 0.30000001192092896D;
    private static final double SPEED_AMOUNT = 0.20000000298023224D;
    private static final double BASE = 0.10000000149011612D;
    private static final int SELF = 1;
    private static final PredictionWorld FLAT = new PredictionWorld() {
        @Override
        public int state(int x, int y, int z) {
            return y < 0 ? 1 << 4 : 0;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public int depthStrider() {
            return 0;
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    };

    private static float attribute(int speedLevel, boolean sprintModifier) {
        double d = BASE * (1.0D + SPEED_AMOUNT * speedLevel);
        return (float) (sprintModifier ? d * (1.0D + SPRINT_AMOUNT) : d);
    }

    /** One connection: the server's player, the wire, the client and PredictionA. */
    private static final class Sim {
        final List<String> failures = new ArrayList<>();
        final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.PREDICTION_A) {
                failures.add(v.detail);
            }
        });
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        final PlayerPhysics p = new PlayerPhysics();
        final ArrayDeque<Object[]> down = new ArrayDeque<>();
        final Random r;
        final int delay;
        final int jitter;
        /** Speed level of the kit, renewed every this many ticks (0: never). */
        int speed;
        int renewEvery;
        /** Explosions: about one tick in this many gets one (0: none), the next one two ticks later. */
        int explosionEvery;
        boolean noSlow;
        /** The server replaces the stack in hand (a hit wears the sword) every this many ticks (0: never). */
        int wearEvery;
        /** Cheat: another slot, back and a new use before every move while it blocks. */
        boolean respoof;
        /** A pick block click (another slot) right after the use click, about one block in this many (0: never). */
        int pickEvery;
        int slot;
        boolean itemInUse;
        boolean stackReplaced;

        long nanos = 1_000_000_000L;
        int tick;
        int lastArrival;
        short id = -1;
        boolean serverSprint;
        boolean flagsDirty;
        boolean speedDirty;

        boolean sprint;
        boolean sentSprint;
        boolean sprintModifier;
        int clientSpeed;
        /** Ticks blocked with the server's sprint modifier: the case under test. */
        int modifierWhileUsing;

        Sim(long seed, int delay, int jitter) {
            this.r = new Random(seed);
            this.delay = delay;
            this.jitter = jitter;
            ctx.addTickListener(checks);
            ctx.addMotionListener(checks);
            ctx.addItemUseListener(checks);
            ctx.addFlagListener(checks);
            ctx.addTickListener((c, n) -> checks.drain(FLAT));
            ctx.serverSelfFlags(0L, -1);
            ctx.serverJoinGame(0L, SELF);
            ctx.serverHeldItemChange(0L, 0);
            p.x = 0.5D;
            p.z = 0.5D;
            p.onGround = true;
        }

        void send(Runnable onClient) {
            int arrival = Math.max(lastArrival, tick + delay + (jitter > 0 ? r.nextInt(jitter + 1) : 0));
            lastArrival = arrival;
            down.addLast(new Object[]{arrival, onClient});
        }

        /** {@code EntityTrackerEntry}: the changed flag byte, then the changed attributes, to the player itself too. */
        void flush() {
            if (flagsDirty) {
                flagsDirty = false;
                boolean on = serverSprint;
                ctx.serverSelfFlags(nanos, on ? 8 : 0);
                send(() -> sprint = on);
            }
            if (speedDirty) {
                speedDirty = false;
                boolean on = serverSprint;
                int level = speed;
                int n = (on ? 1 : 0) + (level > 0 ? 1 : 0);
                long[] most = new long[n];
                long[] least = new long[n];
                double[] amounts = new double[n];
                int[] ops = new int[n];
                int k = 0;
                if (level > 0) {
                    most[k] = SPEED_MOST;
                    least[k] = SPEED_LEAST;
                    amounts[k] = SPEED_AMOUNT * level;
                    ops[k++] = 2;
                }
                if (on) {
                    most[k] = SPRINT_MOST;
                    least[k] = SPRINT_LEAST;
                    amounts[k] = SPRINT_AMOUNT;
                    ops[k] = 2;
                }
                ctx.serverMovementSpeed(nanos, BASE, most, least, amounts, ops);
                send(() -> {
                    sprintModifier = on;
                    clientSpeed = level;
                });
            }
        }

        void setSprinting(boolean s) {
            sprint = s;
            sprintModifier = s;
        }

        void use() {
            ctx.traceItemUse(nanos, ConnectionEvents.USE_BLOCK);
            ctx.clientBlockPlace(nanos, ConnectionEvents.PLACE_FACE_USE_ITEM);
            itemInUse = true;
        }

        void run(int ticks) {
            boolean using = false;
            int phase = 0;
            int strafe = 1;
            float yaw = 0.0F;
            int secondBoom = -1;
            int syncedSlot = slot;
            int lastPick = -100;
            speedDirty = true;
            for (int i = 0; i < ticks; i++, tick++, nanos += 50_000_000L) {
                // ---- server tick
                if (renewEvery > 0 && i % renewEvery == 0 && speed > 0) {
                    ctx.serverEntityEffect(nanos, SELF, 1, speed - 1);
                    speedDirty = true;
                }
                flush();
                if (explosionEvery > 0 && (i == secondBoom || r.nextInt(explosionEvery) == 0)) {
                    secondBoom = i == secondBoom ? -1 : i + 2;
                    float bx = (float) (r.nextGaussian() * 0.4D);
                    float bz = (float) (r.nextGaussian() * 0.4D);
                    ctx.serverExplosion(nanos, bx, 0.1F, bz);
                    send(() -> {
                        p.motionX += bx;
                        p.motionY += 0.1F;
                        p.motionZ += bz;
                    });
                }
                short sent = id--;
                ctx.serverTransaction(nanos, 0, sent, false);
                send(() -> ctx.clientTransaction(nanos, 0, sent, true));

                if (wearEvery > 0 && i % wearEvery == wearEvery - 1) {
                    int worn = ctx.hand().heldSlot();
                    ctx.serverSetSlot(nanos, 0, 36 + worn);
                    send(() -> stackReplaced |= itemInUse && worn == slot);
                }

                // ---- client frame: what arrived, then the tick.
                while (!down.isEmpty() && (int) down.peekFirst()[0] <= tick) {
                    ((Runnable) down.pollFirst()[1]).run();
                }
                // Sprint for 4-14 ticks, then block for 6-20, strafing all the while.
                if (--phase <= 0) {
                    using = !using;
                    phase = using ? 6 + r.nextInt(15) : 4 + r.nextInt(11);
                    if (r.nextInt(3) == 0) {
                        strafe = r.nextInt(3) - 1;
                    }
                }
                // updateController syncs the slot; then runTick: release, or the use click (also with the key held).
                if (syncedSlot != slot) {
                    syncedSlot = slot;
                    ctx.clientHeldItemChange(nanos, slot);
                }
                boolean picked = false;
                if (itemInUse && !using) {
                    ctx.clientDigging(nanos, ConnectionEvents.DIG_RELEASE_USE_ITEM);
                    itemInUse = false;
                } else if (itemInUse && respoof) {
                    ctx.clientHeldItemChange(nanos, 1 - slot);
                    ctx.clientHeldItemChange(nanos, slot);
                    use();
                } else if (!itemInUse && using) {
                    use();
                    picked = pickEvery > 0 && i - lastPick > 40 && r.nextInt(pickEvery) == 0;
                }
                // EntityPlayer.onUpdate, before the move: another stack in hand ends the use.
                if (picked) {
                    lastPick = i;
                    slot = 1 - slot;
                    itemInUse = false;
                }
                if (stackReplaced) {
                    stackReplaced = false;
                    itemInUse = false;
                }
                yaw += (float) (r.nextGaussian() * 8.0D);
                boolean slowed = itemInUse && !noSlow;
                // EntityPlayerSP.onLivingUpdate, before the move.
                p.airSprinting = p.sprinting;
                if (!sprint && !slowed) {
                    setSprinting(true);
                }
                if (sprint && slowed) {
                    setSprinting(false);
                }
                if (slowed && sprintModifier) {
                    modifierWhileUsing++;
                }
                p.sprinting = sprint;
                p.moveSpeed = attribute(clientSpeed, sprintModifier);
                p.yaw = yaw;
                p.tick(FLAT, 1, strafe, false, slowed);
                if (sprint != sentSprint) {
                    sentSprint = sprint;
                    ctx.clientEntityAction(nanos, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                            : ConnectionEvents.ACTION_STOP_SPRINTING);
                    serverSprint = sprint;
                    flagsDirty = true;
                    speedDirty = true;
                }
                ctx.clientFlying(nanos, true, p.x, p.y, p.z, true, yaw, 0.0F, p.onGround);
            }
        }
    }

    @Test
    void renewedSpeedWithTheServersSprintPasses() {
        int seen = 0;
        for (int delay = 0; delay <= 8; delay++) {
            for (long seed = 1; seed <= 6; seed++) {
                Sim s = new Sim(seed * 100 + delay, delay, (int) (seed % 3));
                s.speed = (int) (seed % 3);
                s.renewEvery = 20;
                s.run(2400);
                seen += s.modifierWhileUsing;
                assertTrue(s.checks.judged(InputRule.ITEM) > 500, "judged " + s.checks.judged(InputRule.ITEM));
                assertEquals(0, s.failures.size(), "delay " + delay + " seed " + seed + " confirmed "
                        + s.checks.violations() + ": " + s.failures);
            }
        }
        assertTrue(seen > 100, "ticks with the server's modifier while blocking: " + seen);
    }

    @Test
    void explosionsWithinOneRoundTripPass() {
        for (int delay = 0; delay <= 8; delay++) {
            for (long seed = 1; seed <= 6; seed++) {
                Sim s = new Sim(seed * 100 + delay, delay, (int) (seed % 3));
                s.explosionEvery = 50;
                s.run(2400);
                assertTrue(s.checks.judged(InputRule.ITEM) > 200, "judged " + s.checks.judged(InputRule.ITEM));
                assertEquals(0, s.failures.size(), "delay " + delay + " seed " + seed + " confirmed "
                        + s.checks.violations() + ": " + s.failures);
            }
        }
    }

    @Test
    void noSlowIsStillConfirmed() {
        for (int delay = 0; delay <= 8; delay += 4) {
            for (int speed = 0; speed <= 2; speed++) {
                Sim s = new Sim(7 + delay, delay, 1);
                s.speed = speed;
                s.renewEvery = 20;
                s.explosionEvery = 200;
                s.noSlow = true;
                s.run(1200);
                assertTrue(s.checks.violations() > 100, "delay " + delay + " Speed " + speed + ": "
                        + s.checks.violations());
            }
        }
    }

    @Test
    void aWornSwordAndPickBlockClicksPass() {
        for (int delay = 0; delay <= 8; delay++) {
            for (long seed = 1; seed <= 6; seed++) {
                Sim s = new Sim(seed * 100 + delay, delay, (int) (seed % 3));
                s.wearEvery = 1 + (int) (seed * 2);
                s.pickEvery = 4;
                s.run(2400);
                assertEquals(0, s.failures.size(), "delay " + delay + " seed " + seed + " confirmed "
                        + s.checks.violations() + ": " + s.failures);
            }
        }
    }

    /** A use goes on until the client processed the packet that ends it, so a fight leaves fewer ticks unjudged. */
    @Test
    void ticksBeforeAWornSwordArrivesAreJudged() {
        for (int delay = 2; delay <= 6; delay++) {
            Sim s = new Sim(delay, delay, 0);
            s.wearEvery = 5;
            s.noSlow = true;
            s.run(2400);
            assertTrue(s.checks.judged(InputRule.ITEM) > 500, "delay " + delay + " judged " + s.checks.judged(InputRule.ITEM));
            assertTrue(s.failures.size() > 100, "delay " + delay + " flags " + s.failures.size());
        }
    }

    @Test
    void anotherSlotAndBackBeforeEveryMoveIsNoSwitch() {
        for (int delay = 0; delay <= 4; delay++) {
            Sim s = new Sim(delay, delay, 0);
            s.noSlow = true;
            s.respoof = true;
            s.run(2400);
            assertTrue(s.failures.size() > 800, "delay " + delay + " flags " + s.failures.size());
        }
    }
}
