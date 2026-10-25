package com.rajozost.anticheat.core.check.noslow;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.geometry.VanillaMath;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * NoSlowA against a small simulated 1.8.9 client on flat open ground: random keys, turns, jumps and sprint, sword
 * blocks released after a while, food that the server finishes after 32 ticks (its S19 and S2F arrive with the
 * downlink), attacks between uses and right before a use in the same tick, through a jittery network. Legitimate
 * clients must never fail; NoSlow and NoItemRelease clients must be confirmed.
 */
class NoSlowChecksTest {

    private static final long MS = 1_000_000L;
    private static final long TICK = 50 * MS;
    private static final double GROUND = 64.0D;
    private static final int TARGET = 42;
    private static final int HOTBAR_SLOT = 0;
    private static final MotionView PLAIN = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }
    };

    enum Client { VANILLA, NO_SLOW, NO_ITEM_RELEASE }

    static final class Result {
        long uses;
        long judged;
        long failed;
        int confirmed;
        final List<String> details = new ArrayList<>();
    }

    private static final class Event implements Comparable<Event> {
        final long nanos;
        final long order;
        final Runnable action;

        Event(long nanos, long order, Runnable action) {
            this.nanos = nanos;
            this.order = order;
            this.action = action;
        }

        @Override
        public int compareTo(Event o) {
            return nanos != o.nanos ? Long.compare(nanos, o.nanos) : Long.compare(order, o.order);
        }
    }

    static Result simulate(long seed, int seconds, Client client, int downMs, int jitterMs) {
        Random rnd = new Random(seed);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        Result r = new Result();
        NoSlowChecks checks = new NoSlowChecks(CheckConfig::defaults, v -> {
            r.failed++;
            if (r.details.size() < 5) {
                r.details.add(v.toString());
            }
        });
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addFlagListener(checks);
        ctx.addTickListener((p, n) -> checks.drain(PLAIN));

        PriorityQueue<Event> wire = new PriorityQueue<>();
        long[] order = {0};
        List<long[]> downlink = new ArrayList<>();
        long lastDown = 0;
        long lastUp = 0;
        short txId = -1;

        wire.add(new Event(0, order[0]++, () -> ctx.serverJoinGame(0, 7)));
        wire.add(new Event(0, order[0]++, () -> ctx.serverHeldItemChange(0, HOTBAR_SLOT)));
        // The target stands far away: nobody pushes anybody.
        wire.add(new Event(0, order[0]++, () -> ctx.serverSpawnPlayer(0, TARGET, 3200, (int) (GROUND * 32), 3200)));
        long end = seconds * 1000L * MS;
        for (long t = MS; t < end; t += TICK) {
            long sent = t;
            short id = txId--;
            wire.add(new Event(sent, order[0]++, () -> ctx.serverTransaction(sent, 0, id, false)));
            long arrive = Math.max(lastDown, sent + (downMs + rnd.nextInt(jitterMs + 1)) * MS);
            lastDown = arrive;
            downlink.add(new long[]{arrive, id});
        }
        // Downlink indices before which the server's "finished eating" (S19, then S2F) arrives.
        Set<Integer> finishes = new HashSet<>();
        // Downlink indices before which an S2F for a hotbar slot arrives (the sword lost durability on a hit).
        Map<Integer, Integer> handUpdates = new HashMap<>();

        double x = 0;
        double y = GROUND;
        double z = 0;
        double mx = 0;
        double my = 0;
        double mz = 0;
        boolean onGround = true;
        double lastX = x;
        double lastY = y;
        double lastZ = z;
        int sinceSent = 0;
        float yaw = 0;
        int next = 0;
        boolean sprinting = false;
        boolean serverSprint = false;
        // The client uses its item / the server thinks so (they differ only for NoItemRelease).
        boolean using = false;
        boolean serverUsing = false;
        boolean eating = false;
        int useTicks = 0;
        int slot = HOTBAR_SLOT;
        // Minecraft.runTick sends C09 from updateController, at the start of the tick after the slot changed.
        int pendingSlot = -1;
        for (long ct = 17 * MS; ct < end; ct += TICK) {
            List<Runnable> out = new ArrayList<>();
            while (next < downlink.size() && downlink.get(next)[0] <= ct) {
                if (finishes.remove(next) && eating) {
                    using = false;
                    serverUsing = false;
                    eating = false;
                }
                Integer updated = handUpdates.remove(next);
                if (updated != null && updated == slot && using && client == Client.VANILLA) {
                    // The stack in hand was replaced: the client stops using it without a C07 and, with the key
                    // still held, uses it again below.
                    using = false;
                    serverUsing = false;
                    eating = false;
                }
                short id = (short) downlink.get(next++)[1];
                out.add(() -> ctx.clientTransaction(0, 0, id, true));
            }
            long arrive = Math.max(lastUp, ct + (downMs + rnd.nextInt(jitterMs + 1)) * MS);
            lastUp = arrive;

            yaw += (float) (rnd.nextGaussian() * 15);
            int forward = rnd.nextInt(10) == 0 ? 0 : 1;
            int strafe = rnd.nextInt(3) - 1;
            if (pendingSlot >= 0) {
                int c09 = pendingSlot;
                out.add(() -> ctx.clientHeldItemChange(0, c09));
                pendingSlot = -1;
            }
            // Minecraft.runTick: release or clicks, never both; attacks before the use key.
            if (using) {
                useTicks++;
                if (rnd.nextInt(60) == 0) {
                    // A number key or the wheel: EntityPlayer.onUpdate sees another stack in hand and stops using it
                    // before this tick's move, without a C07; the C09 follows in the next tick.
                    slot = HOTBAR_SLOT + 1 - slot;
                    pendingSlot = slot;
                    // The server stops eating too: no "finished" follows.
                    finishes.clear();
                    using = false;
                    serverUsing = false;
                    eating = false;
                } else if (!eating && rnd.nextInt(25) == 0) {
                    using = false;
                    if (client != Client.NO_ITEM_RELEASE) {
                        serverUsing = false;
                        out.add(() -> ctx.clientDigging(0, ConnectionEvents.DIG_RELEASE_USE_ITEM));
                    }
                }
            } else {
                if (rnd.nextInt(8) == 0) {
                    out.add(() -> ctx.clientSwing(0));
                    out.add(() -> ctx.clientAttack(0, TARGET));
                    // The server damages the sword in the tick that handles the hit and sends the new stack.
                    long update = arrive + TICK;
                    int idx = (int) ((update - MS + TICK - 1) / TICK);
                    int hit = slot;
                    if (idx < downlink.size()) {
                        handUpdates.put(idx, hit);
                        wire.add(new Event(update, order[0]++, () -> ctx.serverSetSlot(0, 0, 36 + hit)));
                    }
                    if (sprinting) {
                        mx *= 0.6D;
                        mz *= 0.6D;
                        sprinting = false;
                    }
                }
                if (rnd.nextInt(12) == 0) {
                    boolean food = rnd.nextInt(4) == 0;
                    int kind = food ? ConnectionEvents.USE_CONSUME : ConnectionEvents.USE_BLOCK;
                    out.add(() -> ctx.traceItemUse(0, kind));
                    out.add(() -> ctx.clientBlockPlace(0, ConnectionEvents.PLACE_FACE_USE_ITEM));
                    using = true;
                    serverUsing = true;
                    eating = food;
                    useTicks = 0;
                    r.uses++;
                    if (food) {
                        // The server handles the C08 in its next tick and finishes 32 ticks later.
                        long finish = arrive + 33 * TICK;
                        int idx = (int) ((finish - MS + TICK - 1) / TICK);
                        int eaten = slot;
                        if (idx < downlink.size()) {
                            finishes.add(idx);
                            wire.add(new Event(finish, order[0]++,
                                    () -> ctx.serverSetSlot(0, 0, 36 + eaten)));
                        }
                    }
                }
            }
            boolean slowed = using && client != Client.NO_SLOW;
            if (slowed) {
                sprinting = false;
            } else if (forward == 1 && !sprinting) {
                sprinting = true;
            } else if (forward != 1) {
                sprinting = false;
            }
            if (Math.abs(mx) < 0.005D) {
                mx = 0;
            }
            if (Math.abs(mz) < 0.005D) {
                mz = 0;
            }
            float f = yaw * (float) Math.PI / 180.0F;
            double sin = VanillaMath.sin(f);
            double cos = VanillaMath.cos(f);
            if (onGround && rnd.nextInt(6) == 0) {
                my = 0.42F;
                if (sprinting) {
                    mx -= sin * 0.2F;
                    mz += cos * 0.2F;
                }
            }
            double accel = onGround ? (sprinting ? 0.13D : 0.1D) : (sprinting ? 0.026D : 0.02D);
            double input = slowed ? 0.2D * 0.98D : 0.98D;
            double s = strafe * input;
            double fw = forward * input;
            double len = Math.sqrt(s * s + fw * fw);
            if (len >= 1.0E-4D) {
                len = Math.max(1.0D, len);
                s *= accel / len;
                fw *= accel / len;
                mx += s * cos - fw * sin;
                mz += fw * cos + s * sin;
            }
            double friction = onGround ? 0.6D * 0.91D : 0.91D;
            x += mx;
            z += mz;
            y += my;
            if (y <= GROUND) {
                y = GROUND;
                my = 0;
                onGround = true;
            } else {
                onGround = false;
            }
            mx *= friction;
            mz *= friction;
            my = (my - 0.08D) * 0.98D;
            if (sprinting != serverSprint) {
                serverSprint = sprinting;
                int action = sprinting ? PlayerContext.ACTION_START_SPRINTING : PlayerContext.ACTION_STOP_SPRINTING;
                out.add(() -> ctx.clientEntityAction(0, action));
            }
            boolean moved = (x - lastX) * (x - lastX) + (y - lastY) * (y - lastY) + (z - lastZ) * (z - lastZ) > 9.0E-4D
                    || ++sinceSent >= 20;
            if (moved) {
                lastX = x;
                lastY = y;
                lastZ = z;
                sinceSent = 0;
            }
            double fx = x;
            double fy = y;
            double fz = z;
            float fyaw = yaw;
            boolean g = onGround;
            out.add(() -> ctx.clientFlying(0, moved, fx, fy, fz, true, fyaw, 0, g));
            for (Runnable action : out) {
                wire.add(new Event(arrive, order[0]++, action));
            }
        }
        while (!wire.isEmpty()) {
            wire.poll().action.run();
        }
        checks.drain(PLAIN);
        r.judged = checks.judged();
        r.confirmed = checks.violations();
        return r;
    }

    @Test
    void legitimateClientsNeverFail() {
        int[][] networks = {{10, 0}, {40, 30}, {100, 120}, {150, 250}};
        for (int[] n : networks) {
            for (long seed = 1; seed <= 20; seed++) {
                Result r = simulate(seed, 60, Client.VANILLA, n[0], n[1]);
                // At 150+250 ms most uses race a server update; slot switches end some more.
                assertTrue(r.judged > 50, "too few ticks judged: " + r.judged);
                assertEquals(0, r.failed, "net " + n[0] + "+" + n[1] + " seed " + seed + ": " + r.details);
            }
        }
    }

    @Test
    void cheatsAreConfirmed() {
        for (Client c : new Client[]{Client.NO_SLOW, Client.NO_ITEM_RELEASE}) {
            for (int[] n : new int[][]{{10, 0}, {100, 120}}) {
                Result r = simulate(3, 60, c, n[0], n[1]);
                System.out.printf("%s net %d+%d: %d uses, %d judged, %d failed, %d confirmed%n", c, n[0], n[1],
                        r.uses, r.judged, r.failed, r.confirmed);
                assertTrue(r.confirmed > 0, c + " not confirmed");
            }
        }
    }

    @Test
    void unknownUsesAreNotJudged() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "old");
        NoSlowChecks checks = new NoSlowChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(checks);
        ctx.addItemUseListener(checks);
        ctx.serverJoinGame(0, 7);
        double x = 0;
        for (int i = 0; i < 40; i++) {
            if (i == 5) {
                // No traceItemUse before it: an older trace.
                ctx.clientBlockPlace(0, ConnectionEvents.PLACE_FACE_USE_ITEM);
            }
            x += 0.28D;
            ctx.clientFlying(0, true, x, GROUND, 0, true, -90F, 0, true);
        }
        checks.drain(PLAIN);
        assertEquals(1, checks.unknownUses());
        assertEquals(0, checks.judged());
    }
}
