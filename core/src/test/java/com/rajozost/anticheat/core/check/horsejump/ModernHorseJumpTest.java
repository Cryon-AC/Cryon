package com.rajozost.anticheat.core.check.horsejump;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** HorseJumpA on a modern server: the keys a 1.21.2+ client sends when they change, and the end of every tick. */
class ModernHorseJumpTest {

    private static final long TICK = 50_000_000L;
    private static final int[] RELEASES = {Protocols.V1_21_2, Protocols.V1_21_11, Protocols.V26_4};
    private static final int DASH_REST = 55;

    /** As {@code LocalPlayer.aiStep} and {@code tick} send it, a round trip away from the server. */
    private static final class Rider {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final HorseJumpChecks checks = new HorseJumpChecks(CheckConfig::defaults, raised::add);
        final Random random;
        /** The power every jump is sent with, or -1. */
        final int module;
        /** Ticks from the server to the client. */
        final int away;
        /** What the server wrote: the tick it arrives, a transaction, or the mount (-1 none, else its kind) under 0. */
        final ArrayDeque<int[]> down = new ArrayDeque<>();
        long now = TICK;
        int id;
        int last;

        int given = -1;
        int mounts = 100;
        int riding = -1;
        int rest;
        boolean jumpKey;
        boolean wasJump;
        int counter;
        float power;
        int sentKeys;

        Rider(int protocol, long seed, int away, int module) {
            this.random = new Random(seed);
            this.away = away;
            this.module = module;
            ctx.serverVersion(0L, protocol);
            ctx.clientVersion(1L, protocol);
            ctx.addListeners(checks);
            ctx.serverJoinGame(0, 1);
            ctx.clientTickEnd(1L);
        }

        void ticks(int n) {
            for (int i = 0; i < n; i++) {
                now += TICK;
                server(i);
                client(i);
            }
        }

        private void write(int tick, int transaction, int kind) {
            last = Math.max(last, tick + random.nextInt(away + 1));
            down.add(new int[] {last, transaction, kind});
        }

        /** It mounts and dismounts now and then, from one mount to another too. */
        private void server(int tick) {
            if (random.nextInt(given >= 0 ? 150 : 12) == 0) {
                given = random.nextInt(3) == 0 ? -1 : random.nextInt(3) == 0 ? ConnectionEvents.VEHICLE_CAMEL
                        : ConnectionEvents.VEHICLE_HORSE;
                mounts++;
                ctx.serverVehicle(now, given < 0 ? -1 : mounts, given < 0 ? ConnectionEvents.VEHICLE_NONE : given, 1.4F,
                        1.6F, 0.2F, 1.0F, 0.7F, 0.08D);
                write(tick, 0, given);
            }
            ctx.serverTransaction(now, 0, (short) -(++id % 30_000 + 1), false);
            write(tick, id, 0);
        }

        private void client(int tick) {
            for (; !down.isEmpty() && down.peek()[0] <= tick; down.remove()) {
                int[] word = down.peek();
                if (word[1] != 0) {
                    ctx.clientTransaction(now, 0, (short) -(word[1] % 30_000 + 1), true);
                } else {
                    riding = word[2];
                    rest = 0;
                }
            }
            wasJump = jumpKey;
            if (random.nextInt(jumpKey ? 12 : 6) == 0) {
                jumpKey = !jumpKey;
            }
            if (riding >= 0 && rest == 0) {
                charge();
            } else {
                power = 0.0F;
            }
            rest = Math.max(0, rest - 1);
            int keys = (random.nextInt(4) == 0 ? InputKeys.FORWARD : 0) | (jumpKey ? InputKeys.JUMP : 0);
            if (keys != sentKeys) {
                sentKeys = keys;
                ctx.clientInput(now, keys);
            }
            ctx.clientFlying(now, false, 0.0D, 0.0D, 0.0D, riding >= 0, random.nextFloat(), 0.0F, false);
            ctx.clientTickDone(now + 1L);
        }

        private void charge() {
            if (counter < 0 && ++counter == 0) {
                power = 0.0F;
            }
            if (wasJump && !jumpKey) {
                counter = -10;
                ctx.clientRidingJump(now, module >= 0 ? module : (int) Math.floor(power * 100.0F));
                rest = riding == ConnectionEvents.VEHICLE_CAMEL ? DASH_REST : 0;
            } else if (!wasJump && jumpKey) {
                counter = 0;
                power = 0.0F;
            } else if (wasJump) {
                counter++;
                power = counter < 10 ? counter * 0.1F : 0.8F + 2.0F / (counter - 9) * 0.1F;
            }
        }
    }

    @Test
    void aRiderNeverFails() {
        for (int release : RELEASES) {
            for (int seed = 0; seed < 12; seed++) {
                Rider r = new Rider(release, seed, seed % 4 * 3, -1);
                r.ticks(40_000);
                assertEquals(0, r.checks.failures(), release + "/" + seed + ": " + r.raised);
                assertTrue(r.checks.judged() > 1_000, release + ": " + r.checks.judged());
            }
        }
    }

    @Test
    void fullPowerFromATapFails() {
        for (int release : RELEASES) {
            Rider r = new Rider(release, 5, 3, 100);
            r.ticks(4_000);
            assertTrue(r.checks.failures() > r.checks.judged() * 0.5D, release + ": " + r.checks.failures() + " of "
                    + r.checks.judged());
            assertTrue(r.checks.violations() > 0, release + "");
        }
    }
}
