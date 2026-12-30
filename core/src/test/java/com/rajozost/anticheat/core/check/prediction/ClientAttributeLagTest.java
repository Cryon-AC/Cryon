package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.movement.PlayerPhysics;

import org.junit.jupiter.api.Test;

/**
 * The movement speed attribute and Jump Boost as the 1.8.9 client really holds them, over 0-250 ms of ping. A simulated
 * client runs the 1.8.9 rules written out here on their own (not with the classes under test): the attribute changes
 * only when the client processes an {@code S20} ({@code handleEntityProperties}: base, removeAllModifiers, the server's
 * list) or calls setSprinting; potions never touch it on the client ({@code onNewPotionEffect} is server-only);
 * {@code S07} gives a new entity with the default attribute, no effects and the old sprint flag. The server echoes an
 * S20 after every sprint change it processes, as {@code EntityTrackerEntry} does. PredictionA must explain every tick.
 */
class ClientAttributeLagTest {

    static final long SPRINT_MOST = 0x662A6B8DDA3E4C1CL;
    static final long SPRINT_LEAST = 0x881396EA6097278DL;
    static final long SPEED_MOST = 0x91AEAA56376B4498L;
    static final long SPEED_LEAST = 0x935B2F7F68070635L;
    static final long SLOW_MOST = 0x7107DE5E7CE84030L;
    static final long SLOW_LEAST = 0x940E514C1F160890L;
    static final double SPRINT_AMOUNT = 0.30000001192092896D;
    static final double SPEED_AMOUNT = 0.20000000298023224D;
    static final double SLOW_AMOUNT = -0.15000000596046448D;
    static final double BASE = 0.10000000149011612D;

    /** One attribute modifier. */
    static final class Mod {
        final long most;
        final long least;
        final double amount;
        final int op;

        Mod(long most, long least, double amount, int op) {
            this.most = most;
            this.least = least;
            this.amount = amount;
            this.op = op;
        }
    }

    /** {@code ModifiableAttributeInstance} as both sides keep it. */
    static final class Attribute {
        double base = BASE;
        final List<Mod> mods = new ArrayList<>();

        void set(long most, long least, double amount, int op) {
            remove(most, least);
            mods.add(new Mod(most, least, amount, op));
        }

        void remove(long most, long least) {
            mods.removeIf(m -> m.most == most && m.least == least);
        }

        boolean has(long most, long least) {
            for (Mod m : mods) {
                if (m.most == most && m.least == least) {
                    return true;
                }
            }
            return false;
        }

        float value() {
            double d0 = base;
            for (Mod m : mods) {
                if (m.op == 0) {
                    d0 += m.amount;
                }
            }
            double d1 = d0;
            for (Mod m : mods) {
                if (m.op == 1) {
                    d1 += d0 * m.amount;
                }
            }
            // Op 2 in a fixed order: potions, then sprint (any order gives the same float here).
            for (Mod m : mods) {
                if (m.op == 2 && !(m.most == SPRINT_MOST && m.least == SPRINT_LEAST)) {
                    d1 *= 1.0D + m.amount;
                }
            }
            for (Mod m : mods) {
                if (m.most == SPRINT_MOST && m.least == SPRINT_LEAST) {
                    d1 *= 1.0D + m.amount;
                }
            }
            return (float) Math.max(0.0D, d1);
        }
    }

    /** What the server does in a tick (the scenario). */
    final class Server {
        final Attribute attr = new Attribute();
        boolean sprint;
        boolean dirty;

        void potion(long most, long least, double amountPerLevel, int amplifier) {
            if (amplifier < 0) {
                attr.remove(most, least);
            } else {
                attr.set(most, least, amountPerLevel * (amplifier + 1), 2);
            }
            dirty = true;
        }

        void flush() {
            if (!dirty) {
                return;
            }
            dirty = false;
            int n = attr.mods.size();
            long[] most = new long[n];
            long[] least = new long[n];
            double[] amounts = new double[n];
            int[] ops = new int[n];
            for (int i = 0; i < n; i++) {
                Mod m = attr.mods.get(i);
                most[i] = m.most;
                least[i] = m.least;
                amounts[i] = m.amount;
                ops[i] = m.op;
            }
            double base = attr.base;
            ctx.serverMovementSpeed(nanos, base, most, least, amounts, ops);
            send(c -> {
                c.attr.base = base;
                c.attr.mods.clear();
                for (int i = 0; i < n; i++) {
                    c.attr.mods.add(new Mod(most[i], least[i], amounts[i], ops[i]));
                }
            });
        }
    }

    /** The 1.8.9 client: physics, attribute, effects, sprint flag. */
    static final class Client {
        final PlayerPhysics p = new PlayerPhysics();
        Attribute attr = new Attribute();
        int jumpBoost;
        boolean boosted;
        boolean sprint;
        boolean serverSprintState;

        void setSprinting(boolean s) {
            sprint = s;
            attr.remove(SPRINT_MOST, SPRINT_LEAST);
            if (s) {
                attr.set(SPRINT_MOST, SPRINT_LEAST, SPRINT_AMOUNT, 2);
            }
        }
    }

    interface Packet {
        void apply(Client c);
    }

    private final ClientHasteTest.World world = new ClientHasteTest.World();
    private final List<String> failures = new ArrayList<>();
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        // This client jumps in every tick it can, which no key does.
        if (v.check == CheckType.PREDICTION_A && !v.detail.startsWith(InputRule.JUMP.cheat)) {
            failures.add(v.check + " " + v.detail);
        }
    });
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final Server server = new Server();
    private final Client client = new Client();
    private final ArrayDeque<Object[]> inFlight = new ArrayDeque<>();
    private long nanos = 1_000_000_000L;
    private int tick;
    private int delay;
    /** Speed hack: the attribute the client moves with, times this. */
    private float cheatSpeed = 1.0F;
    private short id = -1;
    /** Extra delay of up to this many ticks per packet, in order (never before one written earlier). */
    private int jitter;
    private final Random jitterRandom = new Random(5L);
    private int lastArrival;
    /** Client ticks in which the client does not press jump (to stand on the ground for the next one). */
    private IntPredicate calm = k -> false;
    /**
     * HighJump only while the client has answered the transaction written before an effect change but not handled the
     * change ({@link #window}): it jumps with 5 more levels of Jump Boost than it holds.
     */
    private boolean highJumpCheat;
    /** The transaction after which the next effect change was written, and whether the client is between the two. */
    private short windowAfter;
    private boolean window;
    private int windowJumps;
    private int windowFailures;
    private int windowEnd = -1;

    ClientAttributeLagTest() {
        ctx.addListeners(checks);
        ctx.addTickListener((pc, n) -> checks.drain(world));
        ctx.serverJoinGame(0L, 1);
        client.p.x = 0.5;
        client.p.y = 0.0;
        client.p.z = 0.5;
        client.p.onGround = true;
    }

    private void send(Packet p) {
        int arrival = tick + delay + (jitter > 0 ? jitterRandom.nextInt(jitter + 1) : 0);
        arrival = Math.max(arrival, lastArrival);
        lastArrival = arrival;
        inFlight.addLast(new Object[]{arrival, p});
    }

    /** The effect changes of this server tick start a window: from the last transaction's answer to their handling. */
    private void markWindow() {
        short after = (short) (id + 1);
        windowAfter = after;
        send(c -> window = false);
    }

    /**
     * Runs the scenario: {@code script} is called each server tick (before the server's transaction); the client holds
     * forward with sprint, jumps now and then, turns, and processes packets {@code delay} ticks after they were sent.
     */
    private void run(int ticks, long seed, IntConsumer script) {
        Random r = new Random(seed);
        boolean jump = false;
        for (int i = 0; i < ticks; i++) {
            // ---- server tick
            script.accept(i);
            server.flush();
            ctx.serverTransaction(nanos, 0, id, false);
            short sent = id--;
            send(c -> {
                ctx.clientTransaction(nanos, 0, sent, true);
                if (sent == windowAfter) {
                    window = true;
                }
            });
            // ---- client: packets that arrived, then its tick
            while (!inFlight.isEmpty() && (int) inFlight.peekFirst()[0] <= tick) {
                ((Packet) inFlight.removeFirst()[1]).apply(client);
            }
            if (r.nextInt(12) == 0) {
                jump = !jump;
            }
            boolean cheatJump = highJumpCheat && window && client.p.onGround;
            boolean press = cheatJump || !calm.test(tick) && jump;
            boolean forward = r.nextInt(40) != 0;
            // EntityPlayerSP.onLivingUpdate with the sprint key held: start when forward, stop without.
            if (!client.sprint && forward) {
                client.setSprinting(true);
            } else if (client.sprint && (!forward || client.p.collidedHorizontally)) {
                client.setSprinting(false);
            }
            client.p.yaw += (float) (r.nextGaussian() * 10.0);
            client.p.airSprinting = client.p.sprinting;
            client.p.sprinting = client.sprint;
            client.p.sneaking = false;
            client.p.moveSpeed = client.attr.value() * cheatSpeed;
            client.p.jumpBoost = client.jumpBoost + (cheatJump ? 5 : 0);
            client.p.jumpTicks = 0;
            client.p.tick(world, forward ? 1 : 0, 0, press, false);
            if (cheatJump) {
                windowJumps++;
                windowEnd = tick + 4;
            }
            if (client.sprint != client.serverSprintState) {
                client.serverSprintState = client.sprint;
                ctx.clientEntityAction(nanos, client.sprint ? ConnectionEvents.ACTION_START_SPRINTING
                        : ConnectionEvents.ACTION_STOP_SPRINTING);
                // The server: setSprinting changes its attribute, the tracker echoes an S20.
                server.sprint = client.sprint;
                server.attr.remove(SPRINT_MOST, SPRINT_LEAST);
                if (client.sprint) {
                    server.attr.set(SPRINT_MOST, SPRINT_LEAST, SPRINT_AMOUNT, 2);
                }
                server.dirty = true;
            }
            int before = failures.size();
            ctx.clientFlying(nanos, true, client.p.x, client.p.y, client.p.z, true, client.p.yaw, 0.0F,
                    client.p.onGround);
            if (tick <= windowEnd) {
                windowFailures += failures.size() - before;
            }
            nanos += 50_000_000L;
            tick++;
        }
    }

    private void potion(int effect, int amplifier) {
        ctx.serverEntityEffect(nanos, 1, effect, amplifier);
        if (effect == 8) {
            // The client holds the S1D amplifier as a signed byte; isPotionActive(jump) adds (amplifier + 1) * 0.1.
            // PotionEffect.combine: the stronger one stays.
            send(c -> {
                c.jumpBoost = c.boosted ? Math.max(c.jumpBoost, amplifier + 1) : amplifier + 1;
                c.boosted = true;
            });
        }
        if (effect == 1) {
            server.potion(SPEED_MOST, SPEED_LEAST, SPEED_AMOUNT, amplifier);
        } else if (effect == 2) {
            server.potion(SLOW_MOST, SLOW_LEAST, SLOW_AMOUNT, amplifier);
        }
    }

    private void removePotion(int effect) {
        ctx.serverRemoveEntityEffect(nanos, 1, effect);
        if (effect == 8) {
            send(c -> {
                c.jumpBoost = 0;
                c.boosted = false;
            });
        } else if (effect == 1) {
            server.potion(SPEED_MOST, SPEED_LEAST, SPEED_AMOUNT, -1);
        } else if (effect == 2) {
            server.potion(SLOW_MOST, SLOW_LEAST, SLOW_AMOUNT, -1);
        }
    }

    /** S07: a new client entity (default attribute, no effects, the old sprint flag), and a new server entity. */
    private void respawn() {
        ctx.serverRespawn(nanos);
        server.attr.mods.removeIf(m -> !(m.most == SPRINT_MOST && m.least == SPRINT_LEAST));
        send(c -> {
            c.attr = new Attribute();
            c.jumpBoost = 0;
            c.boosted = false;
            // setDimensionAndSpawnPlayer copies the DataWatcher (the flag), not the modifier.
            c.serverSprintState = false;
        });
        teleport(client.p.x, client.p.y, client.p.z);
    }

    /** S08 (absolute): the client moves there, clears its motion and answers with C06 (on-ground false). */
    private void teleport(double x, double y, double z) {
        ctx.serverPlayerPosLook(nanos, x, y, z, 0.0F, 0.0F, 0);
        send(c -> {
            c.p.x = x;
            c.p.y = y;
            c.p.z = z;
            c.p.motionX = 0.0D;
            c.p.motionY = 0.0D;
            c.p.motionZ = 0.0D;
            c.p.yaw = 0.0F;
            ctx.clientFlying(nanos, true, x, y, z, true, 0.0F, 0.0F, false);
        });
    }

    private void judgedAndClean(String what) {
        assertEquals(0, failures.size(), what + " delay " + delay + ": " + failures);
        assertTrue(checks.judged() > 200, what + " delay " + delay + " judged " + checks.judged());
    }

    @Test
    void speedAndSlownessArriveWithTheAttributes() {
        for (delay = 0; delay <= 5; delay++) {
            ClientAttributeLagTest t = new ClientAttributeLagTest();
            t.delay = delay;
            t.run(600, delay, i -> {
                if (i == 50) {
                    t.potion(1, 1);
                } else if (i == 150) {
                    t.potion(1, 0);
                } else if (i == 250) {
                    t.removePotion(1);
                } else if (i == 300) {
                    t.potion(2, 1);
                } else if (i == 400) {
                    t.potion(2, 9); // Slowness X: the attribute clamps at 0
                } else if (i == 480) {
                    t.removePotion(2);
                }
            });
            t.judgedAndClean("speed/slowness");
        }
    }

    @Test
    void pluginWalkSpeedArrivesWithTheAttributes() {
        for (delay = 0; delay <= 5; delay++) {
            ClientAttributeLagTest t = new ClientAttributeLagTest();
            t.delay = delay;
            t.run(500, 10 + delay, i -> {
                if (i == 50 || i == 250) {
                    t.server.attr.base = 0.2F; // Player.setWalkSpeed(0.4F) -> capabilities, then the attribute base
                    t.server.dirty = true;
                } else if (i == 150 || i == 350) {
                    t.server.attr.base = 0.1F;
                    t.server.dirty = true;
                }
            });
            t.judgedAndClean("walk speed");
        }
    }

    @Test
    void jumpBoostOfAnyAmplifier() {
        for (delay = 0; delay <= 5; delay++) {
            ClientAttributeLagTest t = new ClientAttributeLagTest();
            t.delay = delay;
            t.run(600, 20 + delay, i -> {
                if (i == 50) {
                    t.potion(8, 1);
                } else if (i == 200) {
                    t.potion(8, (byte) 250); // a signed byte, -6: weaker than II
                } else if (i == 260) {
                    t.removePotion(8);
                    t.potion(8, (byte) 250); // "no jump"
                } else if (i == 350) {
                    t.removePotion(8);
                    t.potion(8, (byte) 128);
                } else if (i == 450) {
                    t.removePotion(8);
                }
            });
            t.judgedAndClean("jump boost");
        }
    }

    @Test
    void worldChangeLeavesTheClientWithoutItsModifiers() {
        for (delay = 0; delay <= 5; delay++) {
            ClientAttributeLagTest t = new ClientAttributeLagTest();
            t.delay = delay;
            t.run(600, 30 + delay, i -> {
                if (i == 40) {
                    t.potion(1, 1);
                    t.potion(8, 1);
                } else if (i == 150 || i == 400) {
                    // Changing worlds (or a BungeeCord switch) while sprinting with Speed II and Jump Boost II: the
                    // server re-sends the effects (S1D), but its attribute did not change, so no S20 follows.
                    t.respawn();
                    t.ctx.serverEntityEffect(t.nanos, 1, 1, 1);
                    t.ctx.serverEntityEffect(t.nanos, 1, 8, 1);
                    t.send(c -> c.jumpBoost = 2);
                } else if (i == 300) {
                    // Death with Jump Boost: the new entity has no effects and the server sends none.
                    t.respawn();
                }
            });
            t.judgedAndClean("respawn");
        }
    }

    @Test
    void unexplainedSpeedIsStillSeen() {
        // The client moves with Speed II the server never gave it.
        ClientAttributeLagTest t = new ClientAttributeLagTest();
        t.delay = 2;
        t.cheatSpeed = 1.4F;
        t.run(200, 99, i -> { });
        assertTrue(t.failures.size() > 50, "failures " + t.failures.size());
    }

    /** Speed and Jump Boost changed in the same server tick: an S20 and an S1D the client may each have handled. */
    private static final int[] TOGETHER = {50, 150, 250, 350, 450};

    private void together(int i) {
        if (i == 50) {
            potion(1, 1);
            potion(8, 1);
        } else if (i == 150) {
            potion(1, 0);
            potion(8, 3);
        } else if (i == 250) {
            removePotion(1);
            removePotion(8);
        } else if (i == 350) {
            potion(2, 1);
            potion(8, 0);
        } else if (i == 450) {
            removePotion(2);
            removePotion(8);
        } else {
            return;
        }
        markWindow();
    }

    /** Before an effect change: 15 client ticks without the jump key, so the client stands on the ground. */
    private boolean beforeChange(int clientTick) {
        for (int i : TOGETHER) {
            int k = i + delay;
            if (clientTick >= k - 16 && clientTick < k) {
                return true;
            }
        }
        return false;
    }

    @Test
    void speedAndJumpBoostTogether() {
        for (delay = 0; delay <= 5; delay++) {
            for (int j = 0; j <= 2; j += 2) {
                ClientAttributeLagTest t = new ClientAttributeLagTest();
                t.delay = delay;
                t.jitter = j;
                t.run(600, 40 + delay * 3 + j, t::together);
                assertEquals(0, t.failures.size(), "together delay " + delay + " jitter " + j + ": " + t.failures);
                assertTrue(t.checks.judged() > 520, "delay " + delay + " jitter " + j + " judged " + t.checks.judged());
            }
        }
    }

    @Test
    void highJumpWhileBothChangeFails() {
        // At 0 ticks the client handles the transaction before the change in the server tick before it is written:
        // no window.
        for (delay = 1; delay <= 5; delay++) {
            ClientAttributeLagTest t = new ClientAttributeLagTest();
            t.delay = delay;
            t.highJumpCheat = true;
            t.calm = t::beforeChange;
            t.run(600, 60 + delay, t::together);
            assertTrue(t.windowJumps >= 3, "delay " + delay + " jumps " + t.windowJumps);
            assertTrue(t.windowFailures >= t.windowJumps, "delay " + delay + ": " + t.windowFailures
                    + " failures for " + t.windowJumps + " high jumps " + t.failures);
        }
    }

    /** Until 2026-12-28 the oldest of more than 32 on their way counted as processed: a client without it failed. */
    @Test
    void attributesEveryTickBehindAFreeze() {
        for (delay = 0; delay <= 50; delay += 10) {
            ClientAttributeLagTest t = new ClientAttributeLagTest();
            t.delay = delay;
            t.run(600, 80 + delay, i -> {
                if (i % 200 == 50) {
                    t.potion(1, 1);
                } else if (i % 200 == 150) {
                    t.removePotion(1);
                }
                t.server.dirty = true;
            });
            assertEquals(0, t.failures.size(), "delay " + delay + ": " + t.failures);
        }
    }
}
