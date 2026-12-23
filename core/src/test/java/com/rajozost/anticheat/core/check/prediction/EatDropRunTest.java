package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.PlayerPhysics;

import org.junit.jupiter.api.Test;

/**
 * PredictionA, legit: a 1.8.9 client sprints diagonally with the right button held on food, jumps now and then and
 * drops the food (Q) in the middle of eating (the owner, 2026-11-24: off 0.02772, keys 0/0).
 * <ul>
 * <li>The drop only sends a C07: the client eats on (slowed) until the server's S2F replaces the stack, runs at full
 * speed and sprints in that tick and right-clicks again the next.</li>
 * <li>The server keeps eating its first use (the drop splits the same stack object) and finishes it 32 ticks after
 * its start unless a new C08 restarted it: S19 (the client finishes its own, newer use and adds the food), S06, S2F.</li>
 * <li>A C08 that reaches the server after that finish sees 20 food there ({@code traceItemUse} NONE), while the client
 * has not processed the S19 yet and starts eating at its old food level. The S06 only follows from the next flying
 * packet ({@code EntityPlayerMP.onUpdateEntity}), so the C08 can come before it.</li>
 * </ul>
 * Downlink 0-2 ticks with spikes, uplink in order, sprint drains a food point now and then.
 */
class EatDropRunTest {

    private static final int HOTBAR_SLOT = 0;
    private static final int HAND_WINDOW_SLOT = 36 + HOTBAR_SLOT;
    private static final int BREAD = 297;
    private static final int EAT_TICKS = 32;
    private static final int FOOD_GAIN = 6;

    private static final int TX = 0;
    private static final int FINISH = 1;
    private static final int STACK = 2;
    private static final int FOOD = 3;

    private static final class Down {
        final int arrive;
        final int type;
        final int value;

        Down(int arrive, int type, int value) {
            this.arrive = arrive;
            this.type = type;
            this.value = value;
        }
    }

    static final class Result {
        final List<String> fails = new ArrayList<>();
        long judged;
        int raceUses;
    }

    static Result run(long seed, int ticks) {
        Random r = new Random(seed);
        ClientHasteTest.World world = new ClientHasteTest.World();
        Result res = new Result();
        PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.PREDICTION_A && res.fails.size() < 10) {
                res.fails.add(v.detail);
            }
        });
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "eat");
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addHealthListener(checks);
        ctx.addTickListener((p, n) -> checks.drain(world));

        long nanos = 1_000_000_000L;
        ctx.serverJoinGame(nanos, 1);
        ctx.serverHeldItemChange(nanos, HOTBAR_SLOT);
        int serverFood = 15;
        int clientFood = serverFood;
        ctx.serverHealth(nanos, 20.0F, serverFood);

        PlayerPhysics client = new PlayerPhysics();
        client.onGround = true;
        client.yaw = 30.0F;

        List<Down> downlink = new ArrayList<>();
        int lastArrive = 0;
        short nextId = -1;
        boolean using = false;
        boolean stackReplaced = false;
        int rightClickDelay = 0;
        int usingTicks = 0;
        // The server's own use: (re)started by a C08 it accepted, finished EAT_TICKS later.
        int serverUseLeft = -1;
        boolean dropPending = false;
        boolean c08Pending = false;
        // EntityPlayerMP sends S06 from the next flying packet's playerTick, after that packet's C08.
        boolean foodSend = false;

        for (int t = 0; t < ticks; t++) {
            nanos += 50_000_000L;
            // ---- client: packets that arrived (in order) ----
            while (!downlink.isEmpty() && downlink.get(0).arrive <= t) {
                Down d = downlink.remove(0);
                if (d.type == TX) {
                    ctx.clientTransaction(nanos, 0, (short) d.value, true);
                } else if (d.type == FINISH) {
                    // S19 status 9: onItemUseFinish on whatever the client eats now, food added locally.
                    if (using) {
                        clientFood = Math.min(20, clientFood + FOOD_GAIN);
                        using = false;
                    }
                } else if (d.type == STACK) {
                    // Ends a use of the old stack; one that starts after this packet uses the new stack.
                    stackReplaced = using;
                } else {
                    clientFood = d.value;
                }
            }
            // ---- client: runTick input (right button held on food, Q now and then) ----
            if (rightClickDelay > 0) {
                rightClickDelay--;
            }
            if (!using && rightClickDelay == 0) {
                // sendUseItem always sends the C08; ItemFood only starts eating while the client's food is below 20.
                c08Pending = true;
                rightClickDelay = 4;
                if (clientFood < 20) {
                    using = true;
                    usingTicks = 0;
                }
            }
            if (using && usingTicks >= 3 && r.nextInt(6) == 0) {
                dropPending = true;
            }
            // ---- client: EntityPlayer.onUpdate (stack replaced: the use ends before the move) ----
            if (stackReplaced) {
                stackReplaced = false;
                using = false;
            }
            if (using) {
                usingTicks++;
            }
            // ---- client: EntityPlayerSP.onLivingUpdate sprint rules ----
            boolean sprint = client.sprinting;
            int sprintAction = -1;
            if (sprint && using) {
                sprint = false;
                sprintAction = ConnectionEvents.ACTION_STOP_SPRINTING;
            } else if (!sprint && !using && clientFood > 6) {
                sprint = true;
                sprintAction = ConnectionEvents.ACTION_START_SPRINTING;
            }
            // ---- server: the client's packets of this tick, in order ----
            if (c08Pending) {
                c08Pending = false;
                int kind = serverFood <= 18 ? ConnectionEvents.USE_CONSUME
                        : serverFood < 20 ? ConnectionEvents.USE_UNCLEAR : ConnectionEvents.USE_NONE;
                if (kind == ConnectionEvents.USE_NONE && using) {
                    res.raceUses++;
                }
                ctx.traceItemUse(nanos, kind);
                ctx.traceUsedItem(nanos, BREAD, 0);
                ctx.clientBlockPlace(nanos, ConnectionEvents.PLACE_FACE_USE_ITEM);
                if (serverFood < 20) {
                    serverUseLeft = EAT_TICKS;
                }
            }
            if (dropPending) {
                ctx.clientDigging(nanos, ConnectionEvents.DIG_DROP_ITEM);
            }
            int delay = r.nextInt(20) == 0 ? 3 + r.nextInt(4) : r.nextInt(3);
            int arrive = Math.max(lastArrive, t + 1 + delay);
            lastArrive = arrive;
            if (foodSend) {
                foodSend = false;
                ctx.serverHealth(nanos, 20.0F, serverFood);
                downlink.add(new Down(arrive, FOOD, serverFood));
            }
            if (sprintAction >= 0) {
                ctx.clientEntityAction(nanos, sprintAction);
            }
            // ---- client: the move and its flying packet ----
            client.airSprinting = client.sprinting;
            client.sprinting = sprint;
            client.moveSpeed = sprint ? (float) (0.1D * 1.3D) : 0.1F;
            client.jumpTicks = 0;
            boolean jump = client.onGround && r.nextInt(8) == 0;
            client.tick(world, 1, r.nextInt(5) == 0 ? 0 : 1, jump, using);
            ctx.clientFlying(nanos, true, client.x, client.y, client.z, true, client.yaw, 0.0F, client.onGround);
            // ---- server tick: its use, the drop's S2F, hunger, a transaction ----
            boolean stack = false;
            if (serverUseLeft > 0 && --serverUseLeft == 0) {
                serverUseLeft = -1;
                serverFood = Math.min(20, serverFood + FOOD_GAIN);
                downlink.add(new Down(arrive, FINISH, 0));
                foodSend = true;
                stack = true;
            }
            if (dropPending) {
                dropPending = false;
                stack = true;
            }
            if (stack) {
                ctx.serverSetSlot(nanos, 0, HAND_WINDOW_SLOT);
                downlink.add(new Down(arrive, STACK, 0));
            }
            if (sprint && r.nextInt(60) == 0 && serverFood > 14) {
                serverFood--;
                ctx.serverHealth(nanos, 20.0F, serverFood);
                downlink.add(new Down(arrive, FOOD, serverFood));
            }
            ctx.serverTransaction(nanos, 0, nextId, false);
            downlink.add(new Down(arrive, TX, nextId));
            nextId--;
        }
        res.judged = checks.judged();
        return res;
    }

    @Test
    void runEatDropIsLegit() {
        int races = 0;
        for (long seed = 1; seed <= 40; seed++) {
            Result res = run(seed, 1500);
            assertEquals(0, res.fails.size(), "seed " + seed + ": " + res.fails);
            assertTrue(res.judged > 1000, "judged " + res.judged);
            races += res.raceUses;
        }
        // The case the live flag came from must actually occur.
        assertTrue(races > 0, "no use started on the client while the server already had 20 food");
    }
}
