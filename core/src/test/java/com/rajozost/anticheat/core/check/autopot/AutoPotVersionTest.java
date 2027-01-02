package com.rajozost.anticheat.core.check.autopot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.tracking.SkippedTicks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.UseRotations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AutoPotB and C for clients that skip idle ticks (1.9-1.21.1): spans that may hold several ticks. AutoPotB for 1.17+
 * clients, whose uses carry their own rotation.
 */
class AutoPotVersionTest {

    private static final long MS = 1_000_000L;
    private static final int USE_ITEM_FACE = 255;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final AutoPotChecks checks = new AutoPotChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;
    private float yaw;
    private float pitch = 10F;
    private short txId;
    private float health = 20.0F;

    private void join(int protocol) {
        ctx.addListeners(checks);
        ctx.clientVersion(0, protocol);
        ctx.serverJoinGame(0, 1);
        ctx.serverHealth(0, 20.0F, 20);
        ctx.serverGameMode(0, 0);
        ctx.serverTransaction(0, 0, --txId, false);
        ctx.clientTransaction(0, 0, txId, true);
        regular();
    }

    /** A second of turning ticks a tick apart: the spans after it are proven one tick. */
    private void regular() {
        for (int i = 0; i < SkippedTicks.WINDOW + 1; i++) {
            yaw += 1F;
            tick();
        }
    }

    private void tick() {
        answer();
        move();
    }

    /** The server writes a transaction every tick (Pinger), the client answers it before its own tick. */
    private void answer() {
        ctx.serverTransaction(t, 0, --txId, false);
        ctx.clientTransaction(t, 0, txId, true);
    }

    private void move() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, yaw, pitch, true);
        t += 50 * MS;
    }

    private void use() {
        ctx.clientBlockPlace(t, USE_ITEM_FACE);
    }

    private long failures(CheckType type) {
        return raised.stream().filter(v -> v.check == type).count();
    }

    @Test
    void flickBackOverALongerSpanIsNotJudgedB() {
        join(340);
        float before = yaw;
        pitch = 80F;
        tick(); // flicked down
        use();
        // Held for a tick without a packet, then back.
        t += 50 * MS;
        pitch = 10F;
        yaw = before;
        tick();
        assertEquals(0, failures(CheckType.AUTOPOT_B));
        regular();
        before = yaw;
        pitch = 80F;
        tick();
        answer();
        use();
        pitch = 10F;
        yaw = before;
        move();
        assertEquals(1, failures(CheckType.AUTOPOT_B));
    }

    private void hit() {
        ctx.serverTransaction(t, 0, --txId, false);
        health -= 1.0F;
        ctx.serverHealth(t, health, 20);
        ctx.serverTransaction(t, 0, (short) (txId - 1), false);
        ctx.clientTransaction(t, 0, txId, true);
        txId--;
        ctx.clientTransaction(t, 0, txId, true);
    }

    private void heal() {
        ctx.traceUsedItem(t, 373, 16421);
        ctx.traceItemUse(t, ConnectionEvents.USE_NONE);
        use();
    }

    @Test
    void healAfterSkippedTicksIsNoReflexC() {
        join(340);
        hit();
        tick();
        // 200 ms without a flying packet, then the heal: up to five ticks after the drop, not two.
        t += 150 * MS;
        yaw += 1F;
        tick();
        heal();
        assertEquals(1, checks.heals());
        assertEquals(0, checks.reflexHeals());
    }

    @Test
    void oneEightCountsItsPacketsC() {
        join(47);
        hit();
        tick();
        t += 150 * MS;
        yaw += 1F;
        tick();
        heal();
        assertEquals(1, checks.reflexHeals());
    }

    /**
     * A 1.17+ client that stands, walks and turns at random and uses items, sent as {@code LocalPlayer.sendPosition}
     * sends it (threshold, changed rotation only, a position every 20 ticks) and through {@link UseRotations} as the
     * platform hands it on.
     *
     * @param translated 1.21+: ViaVersion's {@code fix-1_21-placement-rotation}, or a 1.21+ server, which gets the
     *                   use's rotation in the use itself
     * @param silent     degrees the use's rotation is away from the camera
     */
    private long[] usesOwnRotation(int protocol, boolean tickEnd, boolean translated, float silent, int ticks,
            long seed) {
        join(protocol);
        if (tickEnd) {
            ctx.clientTickEnd(t);
        }
        Random random = new Random(seed);
        UseRotations uses = new UseRotations();
        boolean own = Protocols.useSendsPosition(protocol);
        boolean named = Protocols.useNamesRotation(protocol, ctx.serverProtocol());
        double x = 0.5D;
        double sentX = x;
        float sentYaw = yaw;
        float sentPitch = pitch;
        int reminder = 0;
        boolean walking = false;
        boolean turning = false;
        long used = 0;
        for (int i = 0; i < ticks; i++) {
            if (random.nextInt(30) == 0) {
                walking = !walking;
            }
            if (random.nextInt(10) == 0) {
                turning = !turning;
            }
            if (turning) {
                yaw += (float) random.nextGaussian() * 8F;
                pitch = Math.max(-90F, Math.min(90F, pitch + (float) random.nextGaussian() * 3F));
            }
            if (random.nextInt(5) == 0) {
                used++;
                if (named) {
                    ctx.clientUseRotation(t, sentX, 64, 0.5, yaw + silent, pitch, true);
                } else if (own || translated) {
                    double useX = own ? x : sentX;
                    if (!uses.offer(ctx, 0, t, useX, 64, 0.5, yaw + silent, pitch, true, ctx)) {
                        ctx.clientFlying(t, true, useX, 64, 0.5, true, yaw + silent, pitch, true);
                    }
                }
                uses.take(ctx);
                use();
                if (!tickEnd && !named && random.nextInt(20) == 0) {
                    // ViaVersion's idle filler, from a task of its own.
                    ctx.clientFlying(t, false, 0, 0, 0, false, 0, 0, true);
                }
            }
            x += walking ? 0.2D : random.nextInt(4) == 0 ? 1.0E-4D : 0.0D;
            boolean moved = Math.abs(x - sentX) > Protocols.movementThreshold(protocol) || ++reminder >= 20;
            boolean turned = yaw != sentYaw || pitch != sentPitch;
            if (!moved || !turned
                    || !uses.offer(ctx, 0, t, x, 64, 0.5, yaw, pitch, true, ctx)) {
                uses.flush(ctx.self(), ctx);
                if (moved || turned || tickEnd) {
                    ctx.clientFlying(t, moved, x, 64, 0.5, turned, yaw, pitch, true);
                }
            }
            if (moved) {
                sentX = x;
                reminder = 0;
            }
            sentYaw = yaw;
            sentPitch = pitch;
            if (tickEnd) {
                ctx.clientTickDone(t);
            }
            t += 50 * MS;
        }
        return new long[] {checks.failures(CheckType.AUTOPOT_B), checks.usesJudged(), used};
    }

    @ParameterizedTest
    @CsvSource({"756,false,true", "765,false,true", "767,false,true", "769,true,true", "774,true,true",
            "767,false,false", "769,true,false"})
    void aUseWithTheCamerasRotationPassesB(int protocol, boolean tickEnd, boolean translated) {
        long[] result = usesOwnRotation(protocol, tickEnd, translated, 0F, 40_000, 7L * protocol);
        assertEquals(0, result[0]);
        if (translated) {
            assertTrue(result[1] > result[2] / 4, result[1] + " of " + result[2] + " uses judged");
        }
    }

    @ParameterizedTest
    @CsvSource({"756,false", "765,false", "767,false", "769,true", "774,true"})
    void aUseWithARotationOfItsOwnFailsB(int protocol, boolean tickEnd) {
        long[] result = usesOwnRotation(protocol, tickEnd, true, 3F, 4_000, protocol);
        assertTrue(result[0] > result[2] / 2, result[0] + " of " + result[2] + " uses failed");
        assertTrue(failures(CheckType.AUTOPOT_B) > 0);
    }

    @ParameterizedTest
    @CsvSource({"767,false", "769,true", "774,true"})
    void aModernServerReadsTheRotationInTheUseB(int protocol, boolean tickEnd) {
        ctx.serverVersion(0, 774);
        long[] legit = usesOwnRotation(protocol, tickEnd, true, 0F, 40_000, 7L * protocol);
        assertEquals(0, legit[0]);
        assertTrue(legit[1] > legit[2] / 4, legit[1] + " of " + legit[2] + " uses judged");
    }

    @ParameterizedTest
    @CsvSource({"767,false", "769,true", "774,true"})
    void aRotationOnlyTheUseHasFailsOnAModernServerB(int protocol, boolean tickEnd) {
        ctx.serverVersion(0, 774);
        long[] silent = usesOwnRotation(protocol, tickEnd, true, 3F, 4_000, protocol);
        assertTrue(silent[0] > silent[2] / 2, silent[0] + " of " + silent[2] + " uses failed");
    }

    /** The tick before showed the throw's rotation; the use has it too, but its own tick already looks elsewhere. */
    @ParameterizedTest
    @ValueSource(ints = {774, 766, 47})
    void aUseWithTheRotationOfTheTickBeforeFailsB(int server) {
        ctx.serverVersion(0, server);
        join(774);
        ctx.clientTickDone(t);
        for (int i = 0; i < 10; i++) {
            pitch = 40F;
            tick();
            ctx.clientTickDone(t);
            pitch = 80F;
            tick();
            ctx.clientTickDone(t);
            ctx.clientUseRotation(t, 0.5, 64, 0.5, yaw, 80F, true);
            use();
            pitch = 10F;
            tick();
            ctx.clientTickDone(t);
        }
        // ViaVersion has to show first that it writes the rotation of every use.
        assertEquals(server == 774 ? 10 : 11 - AutoPotChecks.ROTATED_USES, checks.failures(CheckType.AUTOPOT_B));
    }

    /** Both hands use in one tick: vanilla gives both the tick's one rotation. */
    @Test
    void twoRotationsInOneTickFailB() {
        ctx.serverVersion(0, 774);
        join(774);
        ctx.clientTickEnd(t);
        yaw += 5F;
        ctx.clientUseRotation(t, 0.5, 64, 0.5, yaw, pitch, true);
        ctx.clientUseRotation(t, 0.5, 64, 0.5, yaw, pitch, true);
        tick();
        assertEquals(0, checks.failures(CheckType.AUTOPOT_B));
        yaw += 5F;
        ctx.clientUseRotation(t, 0.5, 64, 0.5, yaw, 70F, true);
        ctx.clientUseRotation(t, 0.5, 64, 0.5, yaw, pitch, true);
        tick();
        assertEquals(1, checks.failures(CheckType.AUTOPOT_B));
    }

    @Test
    void aServerRotationAfterTheUseIsNotJudgedB() {
        join(765);
        for (int i = 0; i < 10; i++) {
            yaw += 5F;
            ctx.clientUseRotation(t, 0.5, 64, 0.5, yaw, pitch, true);
            use();
            // The teleport's rotation replaces the camera's: written before the use, applied with this answer.
            ctx.serverPlayerPosLook(t, 0.5, 64, 0.5, 90F, 0F, 0);
            ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 90F, 0F, false);
            yaw = 90F;
            pitch = 0F;
            tick();
        }
        assertEquals(0, checks.failures(CheckType.AUTOPOT_B));
    }

    /**
     * Its first looks came before Cryon listened (Paper 1.21.1 calls the join late), and the teleport turned it to the
     * one it had: it sends none after that, and its uses have it.
     */
    @Test
    void aLookSentBeforeItsJoinIsNotJudgedB() {
        ctx.serverVersion(0, 767);
        ctx.addListeners(checks);
        ctx.clientVersion(0, 774);
        ctx.serverJoinGame(0, 1);
        ctx.serverGameMode(0, 0);
        ctx.clientTickEnd(t);
        still(5);
        ctx.serverTeleport(t, 3, 0.5, 64, 0.5, 0, 0, 0, 0F, 25F, 0);
        ctx.clientTeleportConfirm(t, 3);
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 25F, false);
        still(5);
        for (int i = 0; i < 5; i++) {
            ctx.clientUseRotation(t, 0.5, 64, 0.5, 0F, 25F, true);
            use();
            still(5);
        }
        assertEquals(0, checks.failures(CheckType.AUTOPOT_B));
        ctx.clientUseRotation(t, 0.5, 64, 0.5, 0F, 80F, true);
        use();
        still(1);
        assertEquals(1, checks.failures(CheckType.AUTOPOT_B));
    }

    /** Ticks that send neither a position nor a look. */
    private void still(int ticks) {
        for (int i = 0; i < ticks; i++) {
            ctx.serverTransaction(t, 0, --txId, false);
            ctx.clientTransaction(t, 0, txId, true);
            ctx.clientFlying(t, false, 0, 0, 0, false, 0F, 0F, true);
            ctx.clientTickDone(t);
            t += 50 * MS;
        }
    }
}
