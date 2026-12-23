package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link DigState#digging()} follows {@code PlayerControllerMP.isHittingBlock}, so later swings count as clicks. */
class DigClickTest {

    private static final int STONE = 1;
    private static final int TALL_GRASS = 31;
    private static final int SLIME = 165;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Integer> clicks = new ArrayList<>();
    private long t = 10;

    private void start(boolean legacy) {
        if (legacy) {
            ctx.clientVersion(0, 5);
        }
        ctx.addTickListener((p, nanos) -> clicks.add(p.clicks().clicksThisTick()));
        ctx.serverJoinGame(0, 1);
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 30F, true);
    }

    private void dig(int action, int blockId) {
        ctx.clientDigging(t++, action);
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH) {
            ctx.digTarget(t++, 1, 63, 1, blockId, 0, 0);
        }
    }

    /** Ticks with one swing each, past the block-hit window after the last dig packet; their clicks. */
    private int clicksOverIdleTicks() {
        clicks.clear();
        for (int i = 0; i < 10; i++) {
            ctx.clientSwing(t++);
            tick();
        }
        return clicks.stream().mapToInt(Integer::intValue).sum();
    }

    @Test
    void instantBreakDoesNotStopClickCounting() {
        start(false);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, TALL_GRASS);
        tick();
        assertFalse(ctx.digs().digging(), "clickBlock breaks hardness 0 at once and sends no ABORT later");
        assertEquals(10 - 6, clicksOverIdleTicks());
    }

    @Test
    void slowBlockDigsUntilAbortOrFinish() {
        start(false);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, STONE);
        tick();
        assertTrue(ctx.digs().digging());
        assertEquals(0, clicksOverIdleTicks(), "holding the button on stone swings every tick");
        dig(ConnectionEvents.DIG_ABORT, STONE);
        tick();
        assertFalse(ctx.digs().digging());
        assertEquals(10 - 6, clicksOverIdleTicks());
    }

    /** The look from the feet at (0.5, 64, 0.5) onto the middle of the block at 1, 63, 1, and one past it. */
    private static final float ON_BLOCK_YAW = -45F;
    private static final float ON_BLOCK_PITCH = 56F;

    private void lookTick(float yaw, float pitch) {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, pitch, true);
    }

    @Test
    void resumedDigSwingsAreNoClicks() {
        start(false);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, STONE);
        lookTick(ON_BLOCK_YAW, ON_BLOCK_PITCH);
        dig(ConnectionEvents.DIG_ABORT, STONE);
        for (int i = 0; i < 10; i++) {
            lookTick(90F, -40F);
        }
        clicks.clear();
        // Back on the block, the button still held: it swings every tick with no START.
        for (int i = 0; i < 40; i++) {
            ctx.clientSwing(t++);
            lookTick(ON_BLOCK_YAW, ON_BLOCK_PITCH);
        }
        assertEquals(0, clicks.stream().mapToInt(Integer::intValue).sum(), clicks.toString());
        // Looking elsewhere a swing is a click (from the second tick on: the pick may use the last packet's look); back
        // on the block the held button swings on.
        lookTick(90F, -40F);
        clicks.clear();
        ctx.clientSwing(t++);
        lookTick(90F, -40F);
        ctx.clientSwing(t++);
        lookTick(ON_BLOCK_YAW, ON_BLOCK_PITCH);
        ctx.clientSwing(t++);
        lookTick(ON_BLOCK_YAW, ON_BLOCK_PITCH);
        assertEquals(java.util.Arrays.asList(1, 0, 0), clicks);
        // Its FINISH ends it.
        dig(ConnectionEvents.DIG_FINISH, STONE);
        tick();
        for (int i = 0; i < 6; i++) {
            lookTick(ON_BLOCK_YAW, ON_BLOCK_PITCH);
        }
        clicks.clear();
        ctx.clientSwing(t++);
        lookTick(ON_BLOCK_YAW, ON_BLOCK_PITCH);
        assertEquals(java.util.Arrays.asList(1), clicks);
    }

    @Test
    void instantBreakWhileHittingKeepsTheHit() {
        start(false);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, STONE);
        tick();
        // The crosshair passes over grass: clickBlock sends ABORT for the stone, START for the grass, and stays
        // isHittingBlock on the stone; back on it, onPlayerDamageBlock goes on without a packet.
        dig(ConnectionEvents.DIG_ABORT, STONE);
        dig(ConnectionEvents.DIG_START, TALL_GRASS);
        tick();
        assertTrue(ctx.digs().digging());
        assertEquals(0, clicksOverIdleTicks());
        dig(ConnectionEvents.DIG_FINISH, STONE);
        tick();
        assertFalse(ctx.digs().digging());
    }

    @Test
    void creativeStartsSendNoAbort() {
        start(false);
        ctx.serverGameMode(t++, GameModeTracker.CREATIVE);
        ctx.serverTransaction(t++, 0, (short) -1, false);
        ctx.clientTransaction(t++, 0, (short) -1, true);
        tick();
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, STONE);
        tick();
        assertFalse(ctx.digs().digging());
        assertEquals(10 - 6, clicksOverIdleTicks());
    }

    @Test
    void legacyClientDigsTheBlockViaRewindShowsIt() {
        // Slime (hardness 0 in 1.8) is lime stained glass (0.3) on a 1.7 client: not broken at once.
        start(true);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, SLIME);
        tick();
        assertTrue(ctx.digs().digging());
    }

    /** The left clicks of a tick with these packets: S swing, s START, a ABORT, f FINISH, r release, d drop, h attack. */
    private int leftClicks(String packets) {
        for (char c : packets.toCharArray()) {
            switch (c) {
                case 'S':
                    ctx.clientSwing(t++);
                    break;
                case 's':
                    dig(ConnectionEvents.DIG_START, STONE);
                    break;
                case 'a':
                    dig(ConnectionEvents.DIG_ABORT, STONE);
                    break;
                case 'f':
                    dig(ConnectionEvents.DIG_FINISH, STONE);
                    break;
                case 'r':
                    ctx.clientDigging(t++, ConnectionEvents.DIG_RELEASE_USE_ITEM);
                    break;
                case 'd':
                    ctx.clientDigging(t++, 4);
                    break;
                default:
                    ctx.clientAttack(t++, 7);
            }
        }
        lookTick(90F, -40F); // not at the block: ResumedDig has its own tests
        return left;
    }

    private int left;

    /** {@link #leftClicks} of one tick after the other. */
    private List<Integer> leftClicksOf(String... ticks) {
        List<Integer> all = new ArrayList<>();
        for (String packets : ticks) {
            all.add(leftClicks(packets));
        }
        return all;
    }

    private void startLeft(int protocol) {
        ctx.clientVersion(0, protocol);
        ctx.addTickListener((p, nanos) -> {
            left = p.clicks().leftClicksThisTick();
            clicks.add(p.clicks().clicksThisTick());
        });
        ctx.serverJoinGame(0, 1);
        tick();
    }

    @Test
    void leftClicksOnABlockCountAndTheHeldButtonDoesNot() {
        startLeft(47);
        // clickMouse: C0A, then clickBlock's START; sendClickBlockToController: C0A while the button is held on it.
        assertEquals(java.util.Arrays.asList(1, 1, 0), leftClicksOf("Ssa", "Ss", "a"), "clicks let go at once");
        assertEquals(java.util.Arrays.asList(1, 0, 0, 0, 0), leftClicksOf("SsS", "S", "S", "S", "a"), "click and hold");
        assertEquals(java.util.Arrays.asList(1, 0, 1, 2, 0), leftClicksOf("SsS", "S", "SS", "SSS", "a"),
                "clicks on the block being hit send no START");
        assertEquals(java.util.Arrays.asList(1, 1, 0), leftClicksOf("SsS", "SasS", "a"), "a click on the next block");
        assertEquals(java.util.Arrays.asList(2), leftClicksOf("SSsa"), "two clicks in a tick");
    }

    @Test
    void theHeldButtonAfterABreakIsNoClick() {
        startLeft(47);
        // The FINISH's tick swings, then blockHitDelay swings 5 ticks without a dig packet, then the next block's START.
        assertEquals(java.util.Arrays.asList(1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                leftClicksOf("SsS", "S", "fS", "S", "S", "S", "S", "S", "sS", "S", "a"));
        // Let go after the break: the delay stands until the button is held on a block again, so five swings may be its.
        assertEquals(java.util.Arrays.asList(1, 0, 0, 0, 0, 0, 0, 0, 1, 1),
                leftClicksOf("SsS", "fS", "", "S", "S", "S", "S", "S", "S", "S"));
    }

    @Test
    void theHeldButtonInCreativeIsNoClick() {
        startLeft(47);
        ctx.serverGameMode(t++, GameModeTracker.CREATIVE);
        ctx.serverTransaction(t++, 0, (short) -1, false);
        ctx.clientTransaction(t++, 0, (short) -1, true);
        tick();
        assertEquals(java.util.Arrays.asList(1, 0, 0, 0, 0, 0, 0, 0), leftClicksOf("SsS", "S", "S", "S", "S", "S", "sS", "S"));
    }

    @Test
    void clicksRightAfterADigOrAReleaseCount() {
        startLeft(47);
        clicks.clear();
        assertEquals(java.util.Arrays.asList(1, 1, 1, 2), leftClicksOf("Ssa", "S", "S", "SS"));
        assertEquals(java.util.Arrays.asList(1, 1, 1), leftClicksOf("rS", "S", "S"), "a release ends the item use only");
        // clicksThisTick() leaves out the six ticks after any C07.
        assertEquals(java.util.Arrays.asList(1, 0, 0, 0, 0, 0, 0), clicks);
    }

    @Test
    void anAttackEndsTheDigThoughNoAbortCame() {
        startLeft(47);
        // An attack's tick has its mouse-over on the entity: no held swing, and vanilla sends the ABORT.
        assertEquals(java.util.Arrays.asList(1, 1, 1, 1, 2), leftClicksOf("SsS", "Sh", "S", "S", "ShSh"));
        assertEquals(java.util.Arrays.asList(1, 0, 1), leftClicksOf("SsS", "S", "Sha"));
    }

    @Test
    void dropsSwingFrom115On() {
        startLeft(Protocols.V1_16);
        assertEquals(java.util.Arrays.asList(0, 1), leftClicksOf("dS", "S"));
    }

    @Test
    void dropsDoNotSwingOn189() {
        startLeft(47);
        assertEquals(java.util.Arrays.asList(1, 1), leftClicksOf("dS", "S"), "the swing is a click of its own");
    }

    @Test
    void joinMakesANewController() {
        start(false);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, STONE);
        tick();
        ctx.serverJoinGame(t++, 1);
        assertFalse(ctx.digs().digging());
    }

    @Test
    void respawnKeepsTheController() {
        start(false);
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START, STONE);
        tick();
        ctx.serverRespawn(t++);
        assertTrue(ctx.digs().digging(), "resetBlockRemoving sends the ABORT after the respawn");
    }
}
