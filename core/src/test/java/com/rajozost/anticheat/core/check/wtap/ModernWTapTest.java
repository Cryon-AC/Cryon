package com.rajozost.anticheat.core.check.wtap;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WTapA, B, D and E on simulated 1.9+ clients through ViaVersion: the sprint of the release's {@code LocalPlayer.aiStep}
 * (sprint key, double tap with its place and timer, crouching), the attack charge, the server's echoes of the sprint
 * flag, and the ticks a standing client does not send.
 */
class ModernWTapTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 42;
    private static final int SELF = 1;
    private static final int[] RELEASES = {Protocols.V1_9, 340, Protocols.V1_13, 754, Protocols.V1_18_2,
        Protocols.V1_21, 769, Protocols.V1_21_5, Protocols.V1_21_11};
    private static final CheckType[] CHECKS = {CheckType.WTAP_A, CheckType.WTAP_B, CheckType.WTAP_D, CheckType.WTAP_E};

    private enum Hand {
        /** Holds the sprint key; lets W go 0-6 ticks after some hits for 1-4 ticks. */
        KEY,
        /** No sprint key: every charged hit stops the sprint, a double tap starts it again (also in the air, 1.21.5+). */
        DOUBLE_TAP,
        /** Holds the sprint key and W and crouches through most hits (1.14+: the hit stops the sprint until it stands). */
        CROUCHED,
        /** No sprint key and never taps again: only the server's echoes change the sprint. */
        FORWARD_ONLY,
        /** A module: lets W go in the tick of every hit, for one tick. */
        MODULE,
        /** A module: lets W go in the tick of every hit, for 1-3 ticks. */
        MODULE_RANDOM,
        /** A module: lets W go two ticks after every hit. */
        MODULE_DELAY,
        /** NoStop: START_SPRINTING again after every hit. */
        NO_STOP
    }

    private static final class Fight {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
        final WTapChecks checks = new WTapChecks(CheckConfig::defaults, v -> { });
        int hits;
        int idle;
    }

    /**
     * @param hitEvery ticks between two hits (the charge at speed 4 needs 5)
     * @param pingMs   round trip; each way gets up to {@code jitterMs} more, order kept
     */
    private static Fight fight(int protocol, boolean tickEnd, float viaSpeed, Hand hand, int hitEvery, int pingMs,
                               int jitterMs, int ticks, long seed) {
        Fight f = new Fight();
        PlayerContext ctx = f.ctx;
        Random r = new Random(seed * 31L + protocol + hand.ordinal());
        ctx.clientVersion(0L, protocol);
        if (tickEnd) {
            ctx.clientTickEnd(0L);
        }
        if (viaSpeed > 0.0F) {
            ctx.serverViaAttackSpeed(0L, viaSpeed);
        }
        ctx.serverSelfFlags(0L, -1);
        ctx.addListeners(f.checks);
        ctx.serverJoinGame(0L, SELF);
        ctx.serverSpawnPlayer(0L, TARGET, 80, 64 * 32, 16);
        for (int slot = 0; slot < 9; slot++) {
            ctx.serverSlotItem(0L, 0, 36 + slot, 267 << 16);
        }
        ctx.serverWindowItems(0L, 0);
        ctx.serverMovementSpeed(0L, 0.1D, new long[0], new long[0], new double[0], new int[0]);
        List<long[]> down = new ArrayList<>();
        List<long[]> up = new ArrayList<>();
        long lastDown = 0L;
        long lastUp = 0L;
        short id = -1;
        // Server.
        boolean serverSprint = false;
        int serverFlags = 0;
        int echoed = 0;
        // Client.
        boolean w = true;
        boolean sprint = false;
        boolean sentSprint = false;
        boolean sneak = false;
        boolean crouched = false;
        boolean sentSneak = false;
        boolean ground = true;
        boolean sentGround = true;
        int air = 0;
        int trigger = 0;
        int ticker = 100;
        boolean charged = false;
        double speed = 0.0D;
        double x = 0.5D;
        double y = 64.0D;
        double sentX = 0.5D;
        double sentY = 64.0D;
        int reminder = 0;
        int release = -1;
        int hold = 0;
        int tapPhase = 0;
        int uncrouch = 0;
        int stand = 0;
        boolean forceStart = false;
        boolean skips = Protocols.skipsTicks(protocol, tickEnd);
        double threshold = Protocols.movementThreshold(protocol);
        for (int i = 1; i <= ticks; i++) {
            long t = i * 50L * MS;
            // The server's tick, half a tick before the client's: it handles what arrived, then echoes a changed flag.
            long st = t - 25L * MS;
            while (!up.isEmpty() && up.get(0)[0] <= st) {
                long[] e = up.remove(0);
                switch ((int) e[1]) {
                    case 0:
                        ctx.clientTransaction(e[0], 0, (short) e[2], true);
                        break;
                    case 1:
                        ctx.clientEntityAction(e[0], (int) e[2]);
                        if (e[2] == ConnectionEvents.ACTION_START_SPRINTING) {
                            serverSprint = true;
                        } else if (e[2] == ConnectionEvents.ACTION_STOP_SPRINTING) {
                            serverSprint = false;
                        }
                        break;
                    case 2:
                        ctx.clientAttack(e[0], TARGET);
                        ctx.clientSwing(e[0]);
                        serverSprint = false;
                        break;
                    default:
                        ctx.clientFlying(e[0], (e[2] & 1) != 0, e[3] / 1e6, e[4] / 1e6, 0.5D, false, 0F, 0F,
                                (e[2] & 2) != 0);
                        break;
                }
            }
            serverFlags = serverSprint ? 8 : 0;
            ctx.serverTransaction(st, 0, id, false);
            lastDown = Math.max(lastDown, st + pingMs * MS / 2 + r.nextInt(jitterMs + 1) * MS);
            down.add(new long[]{lastDown, 0, id--});
            if (serverFlags != echoed) {
                echoed = serverFlags;
                ctx.serverSelfFlags(st + 1, serverFlags);
                down.add(new long[]{lastDown, 1, serverFlags});
                ctx.serverTransaction(st + 2, 0, id, false);
                down.add(new long[]{lastDown, 0, id--});
            }
            // The client's frame: server packets, then the tick.
            lastUp = Math.max(lastUp, t + pingMs * MS / 2 + r.nextInt(jitterMs + 1) * MS);
            while (!down.isEmpty() && down.get(0)[0] <= t) {
                long[] e = down.remove(0);
                if (e[1] == 0) {
                    up.add(new long[]{lastUp, 0, e[2], 0, 0});
                } else {
                    sprint = e[2] != 0;
                }
            }
            // Hands.
            if (stand > 0) {
                stand--;
            } else if (r.nextInt(400) == 0 && release < 0 && hand != Hand.MODULE && hand != Hand.MODULE_RANDOM) {
                stand = 20 + r.nextInt(40);
            }
            boolean hit = stand == 0 && i % hitEvery == 0 && i > 60;
            if (hand == Hand.CROUCHED && stand == 0) {
                if ((i + 2) % hitEvery == 0 && r.nextInt(10) != 0) {
                    sneak = true;
                    uncrouch = 3 + r.nextInt(3);
                } else if (sneak && --uncrouch <= 0) {
                    sneak = false;
                }
            }
            if (hit) {
                f.hits++;
                tapPhase = r.nextInt(4);
                up.add(new long[]{lastUp, 2, 0, 0, 0});
                charged = ticker + 0.5D > 0.9D * Math.max(1.0D, 20.0D / (viaSpeed > 0.0F ? viaSpeed : 4.0D));
                ticker = 0;
                if (sprint && charged) {
                    sprint = false;
                    speed *= 0.6D;
                }
                switch (hand) {
                    case KEY:
                        if (r.nextInt(3) != 0) {
                            release = r.nextInt(7);
                            hold = 1 + r.nextInt(4);
                        }
                        break;
                    case MODULE:
                        release = 0;
                        hold = 1;
                        break;
                    case MODULE_RANDOM:
                        release = 0;
                        hold = 1 + r.nextInt(3);
                        break;
                    case MODULE_DELAY:
                        release = 2;
                        hold = 1;
                        break;
                    case NO_STOP:
                        forceStart = sentSprint;
                        break;
                    default:
                        break;
                }
            }
            boolean hadImpulse = w;
            if (stand > 0) {
                w = false;
            } else if (release >= 0) {
                w = release > 0;
                if (release == 0 && hold-- <= 0) {
                    w = true;
                    release = -1;
                } else if (release > 0) {
                    release--;
                }
            } else if (hand == Hand.DOUBLE_TAP && !sprint && ticker >= tapPhase) {
                // Up, down, up, down: the second press within the timer.
                int k = ticker - tapPhase;
                w = k == 1 || k >= 3;
            } else {
                w = true;
            }
            // aiStep: the sprint.
            boolean pose = Protocols.sneakSlowsByPose(protocol);
            boolean slow = pose ? crouched : sneak;
            if (trigger > 0) {
                trigger--;
            }
            if (crouched) {
                trigger = 0;
            }
            boolean key = hand != Hand.DOUBLE_TAP && hand != Hand.FORWARD_ONLY;
            boolean canStart = !sprint && w && !slow;
            if (canStart && !hadImpulse && !crouched && (ground || !Protocols.doubleTapNeedsGround(protocol))) {
                if (trigger > 0) {
                    sprint = true;
                } else {
                    trigger = Protocols.doubleTapTicks(protocol);
                }
            }
            if (canStart && key) {
                sprint = true;
            }
            if (sprint && (!w || !pose && slow)) {
                sprint = false;
            }
            crouched = sneak;
            // The move: a hop now and then.
            if (air > 0) {
                air--;
                ground = air == 0;
                y = ground ? 64.0D : 64.0D + 0.13D * Math.min(air, 11 - air);
            } else if (stand == 0 && r.nextInt(25) == 0) {
                air = 11;
                ground = false;
                y = 64.42D;
            }
            speed = speed * 0.546D + (w ? slow ? 0.03D : sprint ? 0.127D : 0.098D : 0.0D);
            x += Math.abs(speed) < 0.003D ? 0.0D : speed;
            ticker++;
            // sendPosition.
            if (forceStart) {
                forceStart = false;
                up.add(new long[]{lastUp, 1, ConnectionEvents.ACTION_START_SPRINTING, 0, 0});
            }
            if (sprint != sentSprint) {
                sentSprint = sprint;
                up.add(new long[]{lastUp, 1, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                        : ConnectionEvents.ACTION_STOP_SPRINTING, 0, 0});
            }
            if (sneak != sentSneak) {
                sentSneak = sneak;
                up.add(new long[]{lastUp, 1, sneak ? ConnectionEvents.ACTION_START_SNEAKING
                        : ConnectionEvents.ACTION_STOP_SNEAKING, 0, 0});
            }
            reminder++;
            double dx = x - sentX;
            double dy = y - sentY;
            boolean pos = dx * dx + dy * dy > threshold * threshold || reminder >= 20;
            if (!pos && ground == sentGround && skips) {
                f.idle++;
                continue;
            }
            if (pos) {
                sentX = x;
                sentY = y;
                reminder = 0;
            }
            sentGround = ground;
            up.add(new long[]{lastUp, 3, (pos ? 1 : 0) | (ground ? 2 : 0), Math.round(x * 1e6), Math.round(y * 1e6)});
        }
        return f;
    }

    private static String where(int protocol, boolean tickEnd, Hand hand, float speed, int ping) {
        return Protocols.name(protocol) + (tickEnd ? " tick end " : " ") + hand + " speed " + speed + " ping " + ping;
    }

    @Test
    void handsOfEveryReleasePass() {
        long judged = 0;
        long excused = 0;
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[]{false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                for (Hand hand : new Hand[]{Hand.KEY, Hand.DOUBLE_TAP, Hand.CROUCHED, Hand.FORWARD_ONLY}) {
                    for (float speed : new float[]{20.0F, 0.0F}) {
                        for (int ping : new int[]{20, 90, 210}) {
                            // Hits closer than the charge at speed 4 needs, too: those do not stop the sprint.
                            Fight f = fight(protocol, tickEnd, speed, hand, speed > 0.0F ? 11 : 4 + ping % 9, ping,
                                    ping / 4, 6000, ping);
                            for (CheckType type : CHECKS) {
                                assertEquals(0, f.checks.failures(type), type.id() + " on "
                                        + where(protocol, tickEnd, hand, speed, ping));
                            }
                            judged += f.checks.judged();
                            excused += f.checks.gapExcused();
                        }
                    }
                }
            }
        }
        System.out.printf("1.9+ WTap legit: %d resets judged by WTapA, %d excused%n", judged, excused);
        assertTrue(judged > 5000);
    }

    @Test
    void modulesFailOnEveryRelease() {
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[]{false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                for (int ping : new int[]{20, 90, 210}) {
                    for (float speed : new float[]{20.0F, 0.0F}) {
                        String where = where(protocol, tickEnd, Hand.MODULE, speed, ping);
                        Fight one = fight(protocol, tickEnd, speed, Hand.MODULE, 11, ping, ping / 4, 3000, ping);
                        assertTrue(one.checks.violations(CheckType.WTAP_A) > 0, "WTapA " + where);
                        Fight random = fight(protocol, tickEnd, speed, Hand.MODULE_RANDOM, 11, ping, ping / 4, 3000,
                                ping);
                        assertTrue(random.checks.violations(CheckType.WTAP_D) > 0, "WTapD " + where + " "
                                + random.checks.bestLocked() + " of " + random.checks.lockJudged());
                        Fight delay = fight(protocol, tickEnd, speed, Hand.MODULE_DELAY, 11, ping, ping / 4, 6000,
                                ping);
                        assertTrue(delay.checks.violations(CheckType.WTAP_E) > 0, "WTapE " + where + " "
                                + delay.checks.bestDelayRun() + " of " + delay.checks.lockJudged());
                        Fight noStop = fight(protocol, tickEnd, speed, Hand.NO_STOP, 11, ping, ping / 4, 3000, ping);
                        assertTrue(noStop.checks.violations(CheckType.WTAP_B) > 0, "WTapB " + where);
                    }
                }
            }
        }
    }
}
