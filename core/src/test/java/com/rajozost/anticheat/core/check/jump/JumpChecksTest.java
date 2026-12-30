package com.rajozost.anticheat.core.check.jump;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.LowPrecisionVelocity;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JumpA's 1.21.2+ branch, and JumpB, against a client that runs 1.21.11's jump rules ({@code LivingEntity.aiStep}: the delay counts
 * down first, a ground jump needs the key and a delay of 0 and sets 10, a tick without the key clears it) under a
 * ceiling, where a held key lands long before the delay ends.
 */
class JumpChecksTest {

    private static final long TICK = 50_000_000L;
    private static final double GROUND = 64.0D;
    private static final int SELF = 1;

    private final List<Violation> flags = new ArrayList<>();
    private PlayerContext ctx;
    private JumpChecks jump;
    private long t;
    private short tx = -1;
    private int sentKeys;
    private boolean keysRead;

    // The simulated client.
    private double y = GROUND;
    private double vy;
    private boolean ground = true;
    private int delay;
    private float power = 0.42F;
    /** A module that calls {@code jumpFromGround} itself wherever the client stands: no key, no delay. */
    private boolean callsJump;

    private void start(int protocol, boolean tickEnd, boolean keysRead) {
        ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.clientVersion(0L, protocol);
        if (tickEnd) {
            ctx.clientTickEnd(0L);
        }
        this.keysRead = keysRead;
        sentKeys = 0;
        if (keysRead) {
            ctx.clientInput(0L, InputKeys.STATE);
        }
        jump = new JumpChecks(CheckConfig::defaults, flags::add);
        ctx.addListeners(jump);
        ctx.serverJoinGame(1L, SELF);
    }

    private void start() {
        start(774, true, true);
    }

    /**
     * One tick: {@code jumping} is the tick's jump key, {@code noDelay} skips the delay (the cheat), {@code ceiling} is
     * the gap above the head. With {@code use}, a still tick's only flying packet is ViaVersion's use rotation.
     */
    private void tick(boolean jumping, boolean noDelay, double ceiling, boolean use) {
        t++;
        long now = t * TICK;
        ctx.serverTransaction(now - TICK / 2, 0, tx, false);
        ctx.clientTransaction(now - TICK / 2 + 1_000_000L, 0, tx, true);
        tx--;
        // aiStep
        if (delay > 0) {
            delay--;
        }
        if (jumping) {
            if (ground && (delay == 0 || noDelay)) {
                vy = Math.max((double) power, vy);
                delay = 10;
            }
        } else {
            delay = 0;
            if (callsJump && ground) {
                vy = Math.max((double) power, vy);
            }
        }
        double before = y;
        y += vy;
        if (y > GROUND + ceiling) {
            y = GROUND + ceiling;
            vy = 0.0D;
        }
        if (y <= GROUND) {
            y = GROUND;
            vy = 0.0D;
            ground = true;
        } else {
            ground = false;
        }
        vy = (vy - 0.08D) * 0.98D;
        // LocalPlayer.tick: the keys if they changed, then the movement packet.
        int keys = jumping ? InputKeys.JUMP : 0;
        if (keysRead && keys != sentKeys) {
            ctx.clientInput(now - 1_000_000L, keys);
            sentKeys = keys;
        }
        if (use && y == before && ground) {
            ctx.clientUseRotation(now, 0.5D, y, 0.5D, 0F, 0F, true);
        } else {
            ctx.clientFlying(now, true, 0.5D, y, 0.5D, true, 0F, 0F, ground);
        }
    }

    private void hold(int ticks, boolean noDelay, double ceiling) {
        for (int i = 0; i < ticks; i++) {
            tick(true, noDelay, ceiling, false);
        }
    }

    private long confirmed() {
        return confirmed(CheckType.JUMP_A);
    }

    private long confirmed(CheckType check) {
        return flags.stream().filter(v -> v.check == check && v.confirmed).count();
    }

    /** Presses the jump key once and waits until the client stands again. */
    private void jumpByKey() {
        tick(true, false, 100.0D, false);
        for (int i = 0; i < 14; i++) {
            tick(false, false, 100.0D, false);
        }
    }

    @Test
    void heldKeyUnderACeilingWaitsTheDelay() {
        start();
        hold(600, false, 0.7D);
        assertTrue(jump.jumps() >= 55, "jumps " + jump.jumps());
        assertEquals(0L, jump.earlyJumps());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    @Test
    void noJumpDelayIsFlagged() {
        start();
        hold(600, true, 0.7D);
        assertTrue(jump.earlyJumps() >= 80, "early " + jump.earlyJumps());
        assertTrue(confirmed() > 0L, flags.toString());
        assertTrue(flags.get(0).detail.contains("6 ticks after the last jump"), flags.get(0).detail);
    }

    @Test
    void openFieldJumpsNeverComeEarly() {
        start();
        hold(600, false, 100.0D);
        hold(600, true, 100.0D);
        assertTrue(jump.jumps() >= 90, "jumps " + jump.jumps());
        assertEquals(0L, jump.earlyJumps());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    /** Space let go for a tick clears the delay: the jump right after is vanilla. */
    @Test
    void releasingTheKeyAllowsTheNextJump() {
        start();
        for (int i = 0; i < 600; i++) {
            boolean waiting = ground && delay > 1;
            tick(!waiting, false, 0.7D, false);
        }
        assertTrue(jump.jumps() >= 70, "jumps " + jump.jumps());
        assertEquals(0L, jump.earlyJumps());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    /** A release in a tick whose only flying packet was a use rotation is seen too. */
    @Test
    void releaseInAUseTickIsSeen() {
        start();
        for (int i = 0; i < 600; i++) {
            boolean waiting = ground && delay > 1;
            tick(!waiting, false, 0.7D, waiting);
        }
        assertTrue(jump.jumps() >= 70, "jumps " + jump.jumps());
        assertEquals(0L, jump.earlyJumps());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    /**
     * Still ticks whose only flying packet is a use rotation (right clicks in consecutive ticks while waiting) are
     * ticks of the delay, each of them.
     */
    @Test
    void useTicksCountTowardsTheDelay() {
        start();
        for (int i = 0; i < 600; i++) {
            tick(true, false, 0.7D, true);
        }
        assertTrue(jump.jumps() >= 55, "jumps " + jump.jumps());
        assertEquals(0L, jump.earlyJumps());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    /** A ceiling that cuts the jump tick's rise hides the jump; a hidden jump is never judged. */
    @Test
    void aCutRiseIsNotCounted() {
        start();
        hold(600, true, 0.3D);
        assertEquals(0L, jump.jumps());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    @Test
    void jumpBoostRaisesThePower() {
        start();
        hold(20, false, 1.0D);
        long before = jump.jumps();
        // Jump boost II (amplifier 1): 0.42F + 0.2F. The old power until the client answers a transaction after it.
        ctx.serverEntityEffect(t * TICK + 1L, SELF, JumpChecks.JUMP_BOOST, 1);
        hold(1, false, 1.0D);
        power = (float) JumpChecks.power(2);
        hold(600, true, 1.0D);
        assertTrue(jump.jumps() >= before + 70, "jumps " + jump.jumps());
        assertTrue(confirmed() > 0L, flags.toString());
        assertEquals(0.62F, (float) JumpChecks.power(2));
        assertEquals((double) 0.42F, JumpChecks.power(0));
    }

    /** On a modern server the client's packets come as they are. */
    @Test
    void aModernServerJudgesTheSameJumps() {
        start();
        ctx.serverVersion(1L, 774);
        hold(600, false, 0.7D);
        assertTrue(jump.jumps() >= 55, "jumps " + jump.jumps());
        assertTrue(flags.isEmpty(), flags.toString());
        hold(600, true, 0.7D);
        assertTrue(confirmed() > 0L, flags.toString());
        callsJump = true;
        for (int i = 0; i < 40; i++) {
            tick(false, false, 100.0D, false);
        }
        assertTrue(confirmed(CheckType.JUMP_B) > 0L, flags.toString());
    }

    @Test
    void nothingIsJudgedWithoutKeysOrTickEnd() {
        start(774, true, false);
        hold(600, true, 0.7D);
        assertEquals(0L, jump.jumps());
        flags.clear();
        start(774, false, true);
        hold(600, true, 0.7D);
        assertEquals(0L, jump.jumps());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    @Test
    void aTeleportStartsOver() {
        start();
        int landings = 0;
        for (int i = 0; i < 600; i++) {
            if (ground && delay == 5 && landings++ % 2 == 0) {
                // A teleport to where the client stands: the run starts over, the early jump after it is not judged.
                long now = t * TICK + 10_000_000L;
                ctx.serverPlayerPosLook(now, 0.5D, y, 0.5D, 0F, 0F, 0);
                ctx.clientFlying(now + 1_000_000L, true, 0.5D, y, 0.5D, true, 0F, 0F, true);
            }
            tick(true, true, 0.7D, false);
        }
        assertTrue(jump.jumps() >= 45, "jumps " + jump.jumps());
        assertEquals(0L, jump.earlyJumps());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    /** The second jump without the key is confirmed; the jumps by hand between them do not pay the first one back. */
    @Test
    void jumpsWithoutTheKeyAreFlagged() {
        start();
        jumpByKey();
        for (int i = 0; i < 2; i++) {
            callsJump = true;
            tick(false, false, 100.0D, false);
            callsJump = false;
            for (int k = 0; k < 14; k++) {
                tick(false, false, 100.0D, false);
            }
            jumpByKey();
            jumpByKey();
        }
        assertEquals(2L, jump.keylessJumps());
        assertEquals(1L, confirmed(CheckType.JUMP_B), flags.toString());
        assertTrue(flags.get(0).detail.contains("without the jump key (keys: none)"), flags.get(0).detail);
    }

    /** Also in the tick of a knockback, where the jump takes the place of its lift. */
    @Test
    void aJumpResetWithoutTheKeyIsFlagged() {
        start();
        jumpByKey();
        for (int i = 0; i < 3; i++) {
            vy = 0.36D;
            callsJump = true;
            tick(false, false, 100.0D, false);
            callsJump = false;
            for (int k = 0; k < 14; k++) {
                tick(false, false, 100.0D, false);
            }
        }
        assertEquals(3L, jump.keylessJumps());
        assertTrue(confirmed(CheckType.JUMP_B) > 0L, flags.toString());
    }

    /** Knockbacks lift the player without a key: 0.42 in the packet's steps of 1/8000 is not the jump's float. */
    @Test
    void aKnockbackIsNoJump() {
        start();
        jumpByKey();
        for (double lift : new double[]{0.36D, 0.4D, 0.42D, 0.419875D, 0.435D, LowPrecisionVelocity.component(0.42D, 1.0D)}) {
            vy = lift;
            for (int k = 0; k < 20; k++) {
                tick(false, false, 100.0D, false);
            }
        }
        assertEquals(0L, jump.keylessJumps());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    /** A session that begins with the jump key down (a reload) knows the keys from the first packet on. */
    @Test
    void keysNotSentYetAreNotJudged() {
        start();
        keysRead = false; // held since before the session: the client sends nothing
        hold(100, false, 100.0D);
        assertEquals(0L, jump.keylessJumps());
        keysRead = true;
        sentKeys = InputKeys.JUMP;
        tick(false, false, 100.0D, false);
        for (int k = 0; k < 14; k++) {
            tick(false, false, 100.0D, false);
        }
        callsJump = true;
        tick(false, false, 100.0D, false);
        assertEquals(1L, jump.keylessJumps());
    }

    /** While the client looks through another entity, it keeps the jump key it had (applyInput is not run). */
    @Test
    void anotherCameraIsNotJudged() {
        start();
        jumpByKey();
        ctx.serverCamera(t * TICK + 1L, 99);
        callsJump = true;
        for (int k = 0; k < 40; k++) {
            tick(false, false, 100.0D, false);
        }
        assertEquals(0L, jump.keylessJumps());
        assertTrue(flags.isEmpty(), flags.toString());
    }
}
