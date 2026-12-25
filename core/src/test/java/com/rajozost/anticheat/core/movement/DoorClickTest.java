package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.wall.BlockSync;
import org.junit.jupiter.api.Test;

/**
 * A player walks into a closed wooden door, right-clicks it and walks through. The 1.8.9 client opens the door at the
 * click ({@code BlockDoor.onBlockActivated}) before the server has seen it; {@link BlockSync#clientState} knows the
 * door shut before the click, open after it until the echo, and the world's state once the client has handled that.
 * Legit use is judged with no failure at any downlink delay; a client that walks through a door it did not open (no
 * click, a click that cannot open it, or one sent after the walk) fails.
 */
class DoorClickTest {

    private static final long TICK = 50_000_000L;
    /** The world exists long before the walk: chunk data and old changes settled. */
    private static final long START = 100 * TICK;
    private static final int STONE = 1 << 4;
    /** {@code TickQueue.LOOKAHEAD}. */
    private static final int LOOKAHEAD = 3;
    private static final int DOOR_Z = 3;
    /** Facing 1: shut, its box lies along x at the door block's low z; open (left hinge), along x = 1. */
    private static final int SHUT = 64 << 4 | 1;
    private static final int UPPER = 64 << 4 | 8;
    private static final int IRON = 71 << 4 | 1;
    private static final int IRON_UPPER = 71 << 4 | 8;

    private enum Mode {
        /** Clicks by hand: the server opens the door and echoes it. */
        LEGIT,
        /** Clicks by hand where the server refuses (protection): open on the client until it handles the echo. */
        REFUSED,
        /** Clicks the upper half where the server handles no click (spawn protection): only that half is sent back. */
        UPPER_IGNORED,
        /** Opens it on its own screen with no click. */
        NO_CLICK,
        /** Sneaks with an item: the click does not activate the door, the client opens it anyway. */
        SNEAK_ITEM,
        /** Opens it five ticks before it sends the click. */
        LATE_CLICK,
        /** An iron door, opened on its own screen with a click. */
        IRON_DOOR,
        /** An iron door a plugin opens on the click: shut on the client until it handles the block change. */
        PLUGIN_DOOR,
        /** As {@link #PLUGIN_DOOR}, but opened on its own screen five ticks before it sends the click. */
        PLUGIN_DOOR_EARLY
    }

    private static final class Result {
        int judged;
        int failed;
        double maxZ;
    }

    private static Result walk(Mode mode, int delay, int clickTick) {
        BlockSync sync = new BlockSync();
        sync.clear(0);
        sync.chunkLoaded(0, 0, 0, 0);
        boolean plugin = mode == Mode.PLUGIN_DOOR || mode == Mode.PLUGIN_DOOR_EARLY;
        boolean iron = plugin || mode == Mode.IRON_DOOR;
        int shut = iron ? IRON : SHUT;
        int open = shut | 4;
        int upper = iron ? IRON_UPPER : UPPER;
        int[] serverDoor = {shut};
        boolean[] clientOpen = {false};
        long[] acked = {0};
        long[] tickNanos = {0};
        BlockStates client = (x, y, z) -> {
            if (y <= 0) {
                return STONE;
            }
            if (x == 0 && z == DOOR_Z && y == 1) {
                return clientOpen[0] ? open : shut;
            }
            return x == 0 && z == DOOR_Z && y == 2 ? upper : 0;
        };
        BlockSync.WorldStates world = (x, y, z) -> {
            if (y <= 0) {
                return STONE;
            }
            if (x == 0 && z == DOOR_Z && y == 1) {
                return serverDoor[0];
            }
            return x == 0 && z == DOOR_Z && y == 2 ? upper : 0;
        };
        BlockStates server = (x, y, z) ->
                sync.clientState(x, y, z, world.state(x, y, z), null, acked[0], tickNanos[0], tickNanos[0]);
        PlayerPhysics p = new PlayerPhysics();
        p.x = 0.5;
        p.y = 1.0;
        p.z = 0.5;
        p.onGround = true;
        p.yaw = 0.0F;
        p.moveSpeed = 0.1F;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        Result out = new Result();
        int sendTick = mode == Mode.LATE_CLICK || mode == Mode.PLUGIN_DOOR_EARLY ? clickTick + 5 : clickTick;
        // Long after the click: every change has settled by its time.
        int stand = mode == Mode.UPPER_IGNORED ? clickTick + 70 : 0;
        double[][] sent = new double[81 + stand][];
        for (int i = 1; i <= 80 + stand; i++) {
            long now = START + i * TICK;
            tickNanos[0] = now;
            long seq = 10 + i;
            acked[0] = seq - delay;
            // The client's click (rightClickMouse runs before the tick's movement).
            if (i == clickTick && mode != Mode.NO_CLICK && mode != Mode.PLUGIN_DOOR) {
                clientOpen[0] = !clientOpen[0];
            } else if (mode == Mode.NO_CLICK && i == clickTick) {
                clientOpen[0] = true;
            }
            if (i == sendTick && mode == Mode.UPPER_IGNORED) {
                sync.blockClicked(0, 1, DOOR_Z, BlockSync.ACTIVATE_BELOW, seq, now - 1, acked[0]);
                sync.blockClicked(0, 2, DOOR_Z, BlockSync.ACTIVATE_HERE, seq, now - 1, acked[0]);
                sync.blockClicked(0, 3, DOOR_Z, BlockSync.ACTIVATE_NONE, seq, now - 1, acked[0]);
                sync.reconcile(world);
                sync.blockSent(0, 2, DOOR_Z, upper, seq, now + TICK / 5, acked[0]);
            } else if (i == sendTick && mode != Mode.NO_CLICK) {
                // Read before the tick's flying; the bridge marks the clicked door, the floor under it and the
                // upper half (ClientBlockChanges with an empty hand, or sneaking with an item).
                int here = mode == Mode.SNEAK_ITEM ? BlockSync.ACTIVATE_NONE : BlockSync.ACTIVATE_HERE;
                long read = now - 1;
                sync.blockClicked(0, 0, DOOR_Z, here == BlockSync.ACTIVATE_HERE ? BlockSync.ACTIVATE_BELOW : here,
                        seq, read, acked[0]);
                sync.blockClicked(0, 1, DOOR_Z, here, seq, read, acked[0]);
                sync.blockClicked(0, 2, DOOR_Z, BlockSync.ACTIVATE_NONE, seq, read, acked[0]);
                // The server handles it on its next tick: the event sees the door before it opens.
                int prior = serverDoor[0];
                boolean opens = plugin || mode == Mode.LEGIT || mode == Mode.LATE_CLICK;
                if (here == BlockSync.ACTIVATE_HERE) {
                    sync.activationSeen(0, 1, DOOR_Z, prior);
                }
                if (opens) {
                    serverDoor[0] = prior ^ 4;
                }
                // PlayerConnection sends the clicked block back, PlayerChunkMap the change.
                sync.blockSent(0, 1, DOOR_Z, serverDoor[0], seq, now + TICK / 5, acked[0]);
            }
            if (i == sendTick + delay && (mode == Mode.LEGIT || mode == Mode.REFUSED
                    || mode == Mode.PLUGIN_DOOR)) {
                // The echo, handled before the tick's movement (a cheat here ignores it).
                clientOpen[0] = (serverDoor[0] & 4) != 0;
            }
            p.sprinting = false;
            p.airSprinting = false;
            p.sneaking = false;
            p.tick(client, i > stand ? 1 : 0, 0, false, false);
            out.maxZ = Math.max(out.maxZ, p.z);
            sent[i] = new double[] {p.x, p.y, p.z, p.onGround ? 1 : 0};
            // Judged LOOKAHEAD ticks later, as PredictionA does: the server's world may be ahead of the tick by then.
            int judge = i - LOOKAHEAD;
            if (judge < 1) {
                continue;
            }
            acked[0] = 10 + judge - delay;
            tickNanos[0] = START + judge * TICK;
            t.unknown = false;
            t.reset = false;
            t.noJudge = false;
            t.velocity = 0;
            t.exact = true;
            t.x = sent[judge][0];
            t.y = sent[judge][1];
            t.z = sent[judge][2];
            t.yaw = 0.0F;
            t.onGround = sent[judge][3] != 0;
            t.sprinting = false;
            t.sneaking = false;
            t.itemUse = 0;
            t.attacks = 0;
            predictor.tick(server, t);
            if (predictor.judged()) {
                out.judged++;
                if (predictor.offset() > predictor.tolerance()) {
                    out.failed++;
                }
            }
        }
        return out;
    }

    @Test
    void legitDoorUseIsJudgedWithoutFailureAtAnyDelay() {
        // Clicked on the way (tick 6) and after pushing against the shut door for a while (tick 25).
        for (int click : new int[] {6, 12, 25}) {
            for (int delay = 0; delay <= 6; delay++) {
                Result r = walk(Mode.LEGIT, delay, click);
                assertTrue(r.maxZ > DOOR_Z + 1, "walked through at click " + click + ", delay " + delay);
                assertEquals(0, r.failed, "click " + click + ", delay " + delay);
                assertTrue(r.judged > 60, "judged " + r.judged + " at click " + click + ", delay " + delay);
            }
        }
    }

    @Test
    void anIronDoorAPluginOpensIsShutOnTheClientUntilItHandlesTheChange() {
        // Clicks 3-5 ticks before it reaches the door, on the way through, and pushing against it.
        for (int click : new int[] {8, 9, 10, 11, 12, 25}) {
            for (int delay = 0; delay <= 6; delay++) {
                Result r = walk(Mode.PLUGIN_DOOR, delay, click);
                assertTrue(r.maxZ > DOOR_Z + 1, "walked through at click " + click + ", delay " + delay);
                assertEquals(0, r.failed, "click " + click + ", delay " + delay);
                assertTrue(r.judged > 60, "judged " + r.judged + " at click " + click + ", delay " + delay);
            }
        }
    }

    @Test
    void aRefusedDoorIsJudgedWithoutFailureWhileTheClientHasItOpen() {
        for (int delay = 0; delay <= 6; delay++) {
            Result r = walk(Mode.REFUSED, delay, 25);
            assertEquals(0, r.failed, "delay " + delay);
            assertTrue(r.judged > 60, "judged " + r.judged + " at delay " + delay);
        }
    }

    @Test
    void aDoorClickedOnItsUpperHalfThatTheServerIgnoresStaysOpenOnTheClient() {
        for (int delay = 0; delay <= 6; delay += 2) {
            Result r = walk(Mode.UPPER_IGNORED, delay, 5);
            assertTrue(r.maxZ > DOOR_Z + 1, "walked through at delay " + delay);
            assertEquals(0, r.failed, "delay " + delay);
            assertTrue(r.judged > 120, "judged " + r.judged + " at delay " + delay);
        }
    }

    @Test
    void walkingThroughADoorTheClientCouldNotHaveOpenedFails() {
        for (Mode mode : new Mode[] {Mode.NO_CLICK, Mode.SNEAK_ITEM, Mode.LATE_CLICK, Mode.IRON_DOOR,
                Mode.PLUGIN_DOOR_EARLY}) {
            for (int delay = 0; delay <= 6; delay += 2) {
                // Opened on the client while it pushes against the shut door.
                Result r = walk(mode, delay, 20);
                assertTrue(r.failed > 0, mode + " at delay " + delay + ": judged " + r.judged);
            }
        }
    }
}
