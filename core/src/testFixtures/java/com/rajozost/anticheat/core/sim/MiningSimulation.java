package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Random;

/**
 * Tick-stepped simulation of one 1.8.9 client that stands in a closed stone room and digs its floor, walls and ceiling
 * with an iron pickaxe, for Nuker, Interact and FastBreak end to end. Deterministic for a seed.
 *
 * <p>The client is 1.8.9's. {@code Minecraft.runTick} picks the block once at the start of the tick (along the yaw of the
 * previous tick and the live pitch, up to 4.5), then {@code clickMouse} swings and calls
 * {@code PlayerControllerMP.clickBlock}, and {@code sendClickBlockToController} runs {@code onPlayerDamageBlock} while the
 * button is held ({@code resetBlockRemoving} when it is not): START with the face the look enters, FINISH once the damage
 * reaches 1, 5 ticks without damage after a break, ABORT for the old block when the crosshair leaves it (new face) or the
 * button is let go (face 0). A broken block is air on the client at once and on the server when the FINISH arrives; the
 * server puts it back 20-40 s later. Every {@code C07} comes with its raw fields and {@code digTarget}, every block of the
 * room and every change with {@code traceBlock}, in a box the platform read ({@code traceScan}).
 *
 * <p>{@link Digger}: the hand on the mouse, or a module that digs with packets of its own.
 */
public final class MiningSimulation {

    /** Who digs. */
    public enum Digger {
        /**
         * By hand: looks at a block, holds the button until it is broken (one in eight is given up) and looks for the
         * next. The hand trembles, so the crosshair moves on to the block beside it now and then.
         */
        HAND,
        /**
         * Nuker: turns the look the server sees to the nearest block left, digs it for as long as the pickaxe needs and
         * goes on. Every packet names the bottom of the block.
         */
        NUKER_DOWN,
        /** The same Nuker with the top of the block in every packet. */
        NUKER_UP,
        /**
         * Packet mine with instant rebreak: digs one block, then sends a FINISH for the same place every 10th tick, so
         * that it breaks again as soon as the server puts it back.
         */
        REBREAK,
        /** The Nuker with the face it sees in every packet, so that only what it aims at and digs gives it away. */
        SCANNER,
        /** The same with its look rounded to whole steps of the mouse. */
        SCANNER_ROUNDED,
        /**
         * A macro on a fixed route: the button held down, and every 2-3 s a quarter turn to the next of four rotations,
         * over a few ticks.
         */
        ROUTE
    }

    public static final int SELF = 1;
    private static final long TICK = 50_000_000L;
    private static final int STONE = 1 << 4;
    private static final int IRON_PICKAXE = 257;
    /** {@code Block.getPlayerRelativeBlockHardness} of stone with that pickaxe, on the ground. */
    private static final float DAMAGE = 6.0F / 1.5F / 30.0F;

    /** The room: a shell of stone, x and z from -3 to 3, y from 63 (floor) to 67 (ceiling). */
    private static final int HALF = 3;
    private static final int SIDE = 2 * HALF + 1;
    private static final int FLOOR = 63;
    private static final int HEIGHT = 5;
    private static final double EYE_X = 0.5D;
    private static final double EYE_Y = FLOOR + 1.0D + 1.62F;
    private static final double EYE_Z = 0.5D;
    private static final double REACH = 4.5D;

    private final ConnectionEvents sink;
    private final Digger digger;
    private final int ticks;
    /** Round trip and jitter per packet, ms. */
    public double pingMs = 40.0D;
    public double jitterMs = 10.0D;
    /** AutoMineA's baits: a block only this client is shown, every 30-60 s, for 20 server ticks. */
    public boolean baits;
    private final Random hand;
    private final Random net;

    // ---- results ---------------------------------------------------------------------------------------------------
    /** Blocks broken, digs given up or left for the block beside. */
    public int broken;
    public int aborted;

    // ---- the room --------------------------------------------------------------------------------------------------
    private final boolean[] clientStone = new boolean[SIDE * HEIGHT * SIDE];
    private final boolean[] serverStone = new boolean[SIDE * HEIGHT * SIDE];
    /** Server tick at which a broken block comes back ({@link Integer#MAX_VALUE}: none). */
    private final int[] backAt = new int[SIDE * HEIGHT * SIDE];
    /** Broken since the server's last tick: written and sent in the next. */
    private final ArrayDeque<Integer> changed = new ArrayDeque<>();

    // ---- the network -----------------------------------------------------------------------------------------------
    /** To the client: due time, and a transaction id, or a block that came back ({@code BLOCK + cell}). */
    private final ArrayDeque<long[]> down = new ArrayDeque<>();
    private static final long BLOCK = 1L << 32;
    /** A bait taken back: {@code BAIT_GONE + cell}. */
    private static final long BAIT_GONE = 1L << 33;
    private long nextServer;
    private int serverTick;
    private long lastDown;
    private short transaction = -1;

    // ---- the client ------------------------------------------------------------------------------------------------
    private float yaw;
    private float pitch = 20.0F;
    /** The mouse sensitivity's {@code f1}, and movement below one count the mouse has not reported yet. */
    private final float f1;
    private double restYaw;
    private double restPitch;
    private int tick;

    /** {@code objectMouseOver}: the block and the face the look enters it through; no block with cell -1. */
    private int pickCell = -1;
    private int pickFace;
    private final Vec3 look = new Vec3();

    // PlayerControllerMP.
    private boolean hitting;
    private int current = -1;
    private float damage;
    private int hitDelay;
    private int leftClickCounter;

    public MiningSimulation(long seed, int ticks, Digger digger, ConnectionEvents sink) {
        this.sink = sink;
        this.digger = digger;
        this.ticks = ticks;
        this.hand = new Random(seed);
        this.net = new Random(seed * 31L + 7L);
        float f = (0.2F + hand.nextFloat() * 0.8F) * 0.6F + 0.2F;
        this.f1 = f * f * f * 8.0F;
        Arrays.fill(backAt, Integer.MAX_VALUE);
        for (int cell = 0; cell < clientStone.length; cell++) {
            boolean shell = Math.abs(x(cell)) == HALF || Math.abs(z(cell)) == HALF || y(cell) == FLOOR
                    || y(cell) == FLOOR + HEIGHT - 1;
            clientStone[cell] = shell;
            serverStone[cell] = shell;
        }
    }

    private static int cell(int x, int y, int z) {
        return ((x + HALF) * SIDE + z + HALF) * HEIGHT + y - FLOOR;
    }

    private static int x(int cell) {
        return cell / HEIGHT / SIDE - HALF;
    }

    private static int y(int cell) {
        return cell % HEIGHT + FLOOR;
    }

    private static int z(int cell) {
        return cell / HEIGHT % SIDE - HALF;
    }

    /** The block the player stands on: nobody digs that. */
    private static final int UNDER_FEET = cell(0, FLOOR, 0);

    public void run() {
        long start = 1_000_000_000L;
        sink.serverJoinGame(start, SELF);
        sink.serverGameMode(start, ConnectionEvents.GAME_MODE_SURVIVAL);
        sink.serverHealth(start, 20.0F, 20);
        sink.traceScan(start, false, -HALF - 1, FLOOR - 3, -HALF - 1, HALF + 1, FLOOR + HEIGHT + 2, HALF + 1);
        for (int cell = 0; cell < serverStone.length; cell++) {
            if (serverStone[cell]) {
                sink.traceBlock(start, x(cell), y(cell), z(cell), STONE);
            }
        }
        nextServer = start + TICK;
        long lastUp = start;
        float headYaw = yaw;
        float sentYaw = Float.NaN;
        float sentPitch = Float.NaN;
        int positionTicks = 20;
        for (tick = 0; tick < ticks; tick++) {
            long now = start + (tick + 1) * TICK;
            long at = Math.max(lastUp + 1_000, now + half());
            lastUp = at;
            server(at);
            while (!down.isEmpty() && down.peek()[0] <= now) {
                long what = down.poll()[1];
                if (what >= BAIT_GONE) {
                    clientStone[(int) (what - BAIT_GONE)] = false;
                } else if (what >= BLOCK) {
                    clientStone[(int) (what - BLOCK)] = true;
                } else {
                    sink.clientTransaction(at, 0, (short) what, true);
                }
            }
            if (digger == Digger.HAND || digger == Digger.ROUTE) {
                boolean click = digger == Digger.HAND ? moveHand() : moveRoute();
                pick(headYaw, pitch);
                click(at, click);
            } else {
                module(at);
            }
            // EntityPlayerSP.onUpdateWalkingPlayer, standing still.
            boolean hasPos = positionTicks >= 20;
            boolean hasLook = yaw != sentYaw || pitch != sentPitch;
            positionTicks = hasPos ? 1 : positionTicks + 1;
            sentYaw = yaw;
            sentPitch = pitch;
            sink.clientFlying(at, hasPos, EYE_X, FLOOR + 1.0D, EYE_Z, hasLook, yaw, pitch, true);
            headYaw = yaw;
        }
    }

    private long half() {
        return (long) ((pingMs / 2.0D + net.nextDouble() * jitterMs) * 1_000_000.0D);
    }

    // ---- the server ------------------------------------------------------------------------------------------------

    /** The server's ticks up to {@code until}: the block changes, then the tick's transaction. */
    private void server(long until) {
        while (nextServer <= until) {
            serverTick++;
            while (!changed.isEmpty()) {
                int cell = changed.poll();
                sink.traceBlock(nextServer, x(cell), y(cell), z(cell), 0);
                backAt[cell] = serverTick + 400 + net.nextInt(400);
            }
            for (int cell = 0; cell < backAt.length; cell++) {
                if (backAt[cell] <= serverTick) {
                    backAt[cell] = Integer.MAX_VALUE;
                    serverStone[cell] = true;
                    sink.traceBlock(nextServer, x(cell), y(cell), z(cell), STONE);
                    toClient(BLOCK + cell);
                }
            }
            if (baits) {
                bait();
            }
            sink.serverTransaction(nextServer, 0, transaction, false);
            toClient(transaction);
            transaction = (short) (transaction == -30_000 ? -1 : transaction - 1);
            nextServer += TICK;
        }
    }

    private int baitCell = -1;
    private int baitAt = 600;

    /** Shows the client a block in the air under the ceiling, behind its look, or takes it back. */
    private void bait() {
        if (serverTick < baitAt) {
            return;
        }
        if (baitCell >= 0) {
            bait(ConnectionEvents.BAIT_GONE, 0, BAIT_GONE + baitCell);
            baitCell = -1;
            baitAt = serverTick + 600 + net.nextInt(600);
            return;
        }
        LookVector.vanilla(yaw, pitch, look);
        int bx = net.nextInt(2 * HALF - 1) - HALF + 1;
        int bz = net.nextInt(2 * HALF - 1) - HALF + 1;
        double dy = FLOOR + 3.5D - EYE_Y;
        if (look.x * (bx + 0.5D - EYE_X) + look.y * dy + look.z * (bz + 0.5D - EYE_Z) > -1.0D) {
            return;
        }
        baitCell = cell(bx, FLOOR + 3, bz);
        baitAt = serverTick + 20;
        bait(ConnectionEvents.BAIT_SHOWN, STONE, BLOCK + baitCell);
    }

    private void bait(int action, int state, long what) {
        sink.serverBlockBait(nextServer, action, x(baitCell), y(baitCell), z(baitCell), state);
        toClient(what);
    }

    private void toClient(long what) {
        lastDown = Math.max(lastDown, nextServer + half());
        down.add(new long[]{lastDown, what});
    }

    /** A {@code C07}: the raw fields, the action, and the block the platform reads there for a START or FINISH. */
    private void dig(long at, int action, int cell, int face) {
        sink.clientRawFields(at, ConnectionEvents.RAW_DIG, action, x(cell), y(cell), z(cell), face);
        sink.clientDigging(at, action);
        if (action == ConnectionEvents.DIG_ABORT) {
            aborted++;
            return;
        }
        sink.digTarget(at, x(cell), y(cell), z(cell), serverStone[cell] ? STONE >> 4 : 0, IRON_PICKAXE, 0);
        if (action == ConnectionEvents.DIG_FINISH && serverStone[cell]) {
            serverStone[cell] = false;
            changed.add(cell);
            broken++;
        }
    }

    // ---- the pick --------------------------------------------------------------------------------------------------

    /** {@code Entity.rayTrace(4.5, 1.0F)}: the first block along the look and the face it is entered through. */
    private void pick(float alongYaw, float alongPitch) {
        LookVector.vanilla(alongYaw, alongPitch, look);
        double nearest = REACH;
        pickCell = -1;
        for (int cell = 0; cell < clientStone.length; cell++) {
            if (!clientStone[cell]) {
                continue;
            }
            // Entry into the slabs of the three axes; the last one entered is the face.
            double tx = ((look.x > 0.0D ? x(cell) : x(cell) + 1) - EYE_X) / look.x;
            double ty = ((look.y > 0.0D ? y(cell) : y(cell) + 1) - EYE_Y) / look.y;
            double tz = ((look.z > 0.0D ? z(cell) : z(cell) + 1) - EYE_Z) / look.z;
            double in = Math.max(tx, Math.max(ty, tz));
            double out = Math.min(tx + 1.0D / Math.abs(look.x),
                    Math.min(ty + 1.0D / Math.abs(look.y), tz + 1.0D / Math.abs(look.z)));
            if (in >= 0.0D && in <= out && in < nearest) {
                nearest = in;
                pickCell = cell;
                // Faces: 0 down, 1 up, 2 north (-z), 3 south, 4 west (-x), 5 east.
                pickFace = in == ty ? look.y > 0.0D ? 0 : 1 : in == tz ? look.z > 0.0D ? 2 : 3 : look.x > 0.0D ? 4 : 5;
            }
        }
    }

    // ---- the client's clicks ---------------------------------------------------------------------------------------

    private boolean held;

    /** {@code runTick}'s clicks: a new press ({@code clickMouse}), then the held button. */
    private void click(long at, boolean pressed) {
        if (leftClickCounter > 0) {
            leftClickCounter--;
        }
        if (pressed && leftClickCounter <= 0) {
            sink.clientSwing(at);
            if (pickCell >= 0) {
                clickBlock(at);
            } else {
                leftClickCounter = 10;
            }
        }
        // sendClickBlockToController.
        if (!held) {
            leftClickCounter = 0;
        }
        if (leftClickCounter > 0) {
            return;
        }
        if (held && pickCell >= 0) {
            onPlayerDamageBlock(at);
            sink.clientSwing(at);
        } else if (hitting) {
            // resetBlockRemoving.
            dig(at, ConnectionEvents.DIG_ABORT, current, 0);
            hitting = false;
            damage = 0.0F;
        }
    }

    private void clickBlock(long at) {
        if (hitting && current == pickCell) {
            return;
        }
        if (hitting) {
            dig(at, ConnectionEvents.DIG_ABORT, current, pickFace);
        }
        dig(at, ConnectionEvents.DIG_START, pickCell, pickFace);
        hitting = true;
        current = pickCell;
        damage = 0.0F;
    }

    private void onPlayerDamageBlock(long at) {
        if (hitDelay > 0) {
            hitDelay--;
        } else if (hitting && current == pickCell) {
            damage += DAMAGE;
            if (damage >= 1.0F) {
                hitting = false;
                dig(at, ConnectionEvents.DIG_FINISH, current, pickFace);
                clientStone[current] = false;
                damage = 0.0F;
                hitDelay = 5;
            }
        } else {
            clickBlock(at);
        }
    }

    // ---- the hand --------------------------------------------------------------------------------------------------

    private boolean turning;
    private float goalYaw;
    private float goalPitch;
    private int nextAt = 20;
    private int letGoAt;
    private int brokenBefore;

    /** The mouse between two ticks. Returns whether the button is pressed anew. */
    private boolean moveHand() {
        double wantYaw = 0.0D;
        double wantPitch = 0.0D;
        boolean press = false;
        if (held) {
            if (broken > brokenBefore) {
                // Lets go when it sees the block break.
                brokenBefore = broken;
                letGoAt = Math.min(letGoAt, tick + hand.nextInt(6));
            }
            if (tick >= letGoAt || pickCell == UNDER_FEET) {
                held = false;
                nextAt = tick + 4 + hand.nextInt(20);
            }
        } else if (turning) {
            wantYaw = (goalYaw - yaw) * (0.3D + 0.2D * hand.nextDouble());
            wantPitch = (goalPitch - pitch) * (0.3D + 0.2D * hand.nextDouble());
            if (Math.abs(goalYaw - yaw) < 1.5F && Math.abs(goalPitch - pitch) < 1.5F) {
                turning = false;
                press = pickCell != UNDER_FEET;
                held = press;
                brokenBefore = broken;
                letGoAt = hand.nextInt(8) == 0 ? tick + 1 + hand.nextInt(6) : Integer.MAX_VALUE;
            }
        } else if (tick >= nextAt) {
            // The next block: one it can see from here, not the one it stands on.
            goalYaw = yaw + (hand.nextFloat() * 2.0F - 1.0F) * 120.0F;
            goalPitch = hand.nextFloat() * 150.0F - 75.0F;
            pick(goalYaw, goalPitch);
            turning = pickCell >= 0 && pickCell != UNDER_FEET;
        }
        // Whole mouse counts (Entity.setAngles), with a tremor.
        restYaw += (wantYaw + hand.nextGaussian() * 0.15D) / (f1 * 0.15D);
        restPitch += (wantPitch + hand.nextGaussian() * 0.15D) / (f1 * 0.15D);
        int countsYaw = (int) restYaw;
        int countsPitch = (int) restPitch;
        restYaw -= countsYaw;
        restPitch -= countsPitch;
        yaw = (float) ((double) yaw + (double) ((float) countsYaw * f1) * 0.15D);
        pitch = (float) ((double) pitch + (double) ((float) countsPitch * f1) * 0.15D);
        pitch = Math.max(-90.0F, Math.min(90.0F, pitch));
        return press;
    }

    // ---- the macro -------------------------------------------------------------------------------------------------

    private static final float[] ROUTE_YAWS = {0.0F, 90.0F, 180.0F, 270.0F};
    private static final float ROUTE_PITCH = 25.0F;
    private int leg;

    /** Turns a third of the way each tick, then sets the leg's rotation. Presses the button once. */
    private boolean moveRoute() {
        if (tick >= nextAt) {
            leg++;
            nextAt = tick + 40 + hand.nextInt(20);
        }
        float goal = ROUTE_YAWS[leg % ROUTE_YAWS.length] + 360.0F * (leg / ROUTE_YAWS.length);
        yaw = Math.abs(goal - yaw) < 2.0F ? goal : yaw + (goal - yaw) / 3.0F;
        pitch = ROUTE_PITCH;
        boolean press = !held;
        held = true;
        return press;
    }

    // ---- the modules -----------------------------------------------------------------------------------------------

    private int target = -1;
    private int targetFace;
    private int startedAt;

    private void module(long at) {
        if (target < 0) {
            if (tick < nextAt) {
                return;
            }
            aim();
            startedAt = tick + 1;
            return;
        }
        if (digger == Digger.REBREAK && broken > 0) {
            if (tick % 10 == 0) {
                sink.clientSwing(at);
                dig(at, ConnectionEvents.DIG_FINISH, target, targetFace);
            }
            return;
        }
        int face = digger == Digger.NUKER_DOWN ? 0 : digger == Digger.NUKER_UP ? 1 : targetFace;
        sink.clientSwing(at);
        if (tick == startedAt) {
            dig(at, ConnectionEvents.DIG_START, target, face);
        } else if ((tick - startedAt + 1) * DAMAGE >= 1.0F) {
            dig(at, ConnectionEvents.DIG_FINISH, target, face);
            clientStone[target] = false;
            if (digger != Digger.REBREAK) {
                target = -1;
                nextAt = tick + 6;
            }
        }
    }

    /** Turns to the nearest block whose middle or face it sees; the look stays where it is with nothing left. */
    private void aim() {
        double nearest = Double.MAX_VALUE;
        float atYaw = yaw;
        float atPitch = pitch;
        for (int cell = 0; cell < clientStone.length; cell++) {
            if (!clientStone[cell] || cell == UNDER_FEET) {
                continue;
            }
            double dx = x(cell) + 0.5D - EYE_X;
            double dy = y(cell) + 0.5D - EYE_Y;
            double dz = z(cell) + 0.5D - EYE_Z;
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (distance >= nearest) {
                continue;
            }
            // The short way round from here: a yaw that jumps a whole turn is another check's (BadPacketsV).
            float toYaw = yaw + (float) Math.IEEEremainder(Math.toDegrees(Math.atan2(dz, dx)) - 90.0D - yaw, 360.0D);
            float toPitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
            pick(toYaw, toPitch);
            if (pickCell == cell) {
                nearest = distance;
                target = cell;
                targetFace = pickFace;
                atYaw = toYaw;
                atPitch = toPitch;
            }
        }
        yaw = digger == Digger.SCANNER_ROUNDED ? inSteps(yaw, atYaw) : atYaw;
        pitch = digger == Digger.SCANNER_ROUNDED ? inSteps(pitch, atPitch) : atPitch;
    }

    /** As close to {@code to} as whole mouse counts take the angle {@code from}. */
    private float inSteps(float from, float to) {
        double step = f1 * 0.15D;
        return (float) (from + Math.rint((to - from) / step) * step);
    }
}
