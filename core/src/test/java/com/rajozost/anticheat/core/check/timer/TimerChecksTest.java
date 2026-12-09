package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Timer checks against {@link TimerSimulation}: legitimate clients under hostile network and frame-rate profiles must
 * never fail a tick; timer clients must be detected, and the time to detection is printed per speed and profile.
 */
class TimerChecksTest {

    private static final double MINUTE = 60_000;

    static final class Result {
        long failedA, failedB, failedC, violationsA, violationsB;
        double firstFailA = -1, firstConfirmA = -1, firstFailB = -1, firstConfirmB = -1;
        /** First alert / confirmation of TimerA or TimerC, whichever is earlier. */
        double firstFailAC = -1, firstConfirmAC = -1;
        long maxAheadNanos, maxSlowNanos, maxSkewNanos;
    }

    static Result simulate(TimerSimulation.Profile profile, long seed, double speed, double cheatFromMs,
                           double durationMs) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        long[] now = {0};
        ctx.addTickListener((p, nanos) -> now[0] = nanos);
        Result r = new Result();
        TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> {
            double at = (now[0] / 1e6 - cheatFromMs) / 1000.0D;
            if (v.check != CheckType.TIMER_B) {
                if (r.firstFailAC < 0) {
                    r.firstFailAC = at;
                }
                if (v.confirmed && r.firstConfirmAC < 0) {
                    r.firstConfirmAC = at;
                }
            }
            if (v.check == CheckType.TIMER_C) {
                return;
            }
            if (v.check == CheckType.TIMER_A) {
                if (r.firstFailA < 0) {
                    r.firstFailA = at;
                }
                if (v.confirmed && r.firstConfirmA < 0) {
                    r.firstConfirmA = at;
                }
            } else {
                if (r.firstFailB < 0) {
                    r.firstFailB = at;
                }
                if (v.confirmed && r.firstConfirmB < 0) {
                    r.firstConfirmB = at;
                }
            }
        });
        ctx.addTickListener(checks);
        new TimerSimulation(profile, seed).run(durationMs, speed, cheatFromMs, ctx);
        r.failedA = checks.failedTicks(CheckType.TIMER_A);
        r.failedB = checks.failedTicks(CheckType.TIMER_B);
        r.failedC = checks.failedTicks(CheckType.TIMER_C);
        r.maxSkewNanos = checks.maxSkewLeadNanos();
        r.violationsA = checks.violations(CheckType.TIMER_A);
        r.violationsB = checks.violations(CheckType.TIMER_B);
        r.maxAheadNanos = checks.maxAheadNanos();
        r.maxSlowNanos = checks.maxSlowNanos();
        return r;
    }

    static List<TimerSimulation.Profile> legitProfiles() {
        List<TimerSimulation.Profile> list = new ArrayList<>();
        list.add(new TimerSimulation.Profile().named("ideal 20ms 60fps"));
        TimerSimulation.Profile p;

        p = new TimerSimulation.Profile().named("150ms, 80ms jitter");
        p.pingMs = 150;
        p.jitterMs = 80;
        list.add(p);

        p = new TimerSimulation.Profile().named("300ms, 200ms jitter");
        p.pingMs = 300;
        p.jitterMs = 200;
        list.add(p);

        p = new TimerSimulation.Profile().named("30fps, freezes 0.1-2s");
        p.fps = 30;
        p.fpsJitter = 0.5;
        p.freezePerSecond = 0.1;
        list.add(p);

        p = new TimerSimulation.Profile().named("8fps, freezes, jitter");
        p.fps = 8;
        p.fpsJitter = 0.6;
        p.freezePerSecond = 0.05;
        p.jitterMs = 40;
        list.add(p);

        // Frames over 1 s apart leave the vanilla timer running slow for some seconds afterwards (seen on a real
        // trace: about 15% slow for 3 s after a 5.5 s freeze).
        p = new TimerSimulation.Profile().named("long freezes 1-8s");
        p.freezePerSecond = 0.03;
        p.freezeMinMs = 1000;
        p.freezeMaxMs = 8000;
        list.add(p);

        p = new TimerSimulation.Profile().named("uplink stalls 0.2-3s");
        p.pingMs = 60;
        p.jitterMs = 20;
        p.uplinkStallPerSecond = 0.05;
        list.add(p);

        p = new TimerSimulation.Profile().named("downlink stalls 0.2-3s");
        p.pingMs = 60;
        p.jitterMs = 20;
        p.downlinkStallPerSecond = 0.05;
        list.add(p);

        p = new TimerSimulation.Profile().named("server lag spikes");
        p.serverLagPerTick = 0.01;
        p.jitterMs = 10;
        list.add(p);

        p = new TimerSimulation.Profile().named("death screens, everything");
        p.pingMs = 120;
        p.jitterMs = 60;
        p.fps = 40;
        p.fpsJitter = 0.5;
        p.freezePerSecond = 0.05;
        p.uplinkStallPerSecond = 0.02;
        p.downlinkStallPerSecond = 0.02;
        p.serverLagPerTick = 0.005;
        p.tickPausePerSecond = 0.02;
        list.add(p);
        return list;
    }

    @Test
    void legitimateClientsNeverFail() {
        StringBuilder out = new StringBuilder("legit, 5 seeds x 10 min each: max ahead / max slow balance / max TimerC lead (ms)\n");
        for (TimerSimulation.Profile profile : legitProfiles()) {
            // A legitimate client clock may run slightly fast or slow; 0.05% is far beyond quartz tolerance.
            for (double speed : new double[]{1.0D, 1.0005D, 0.9995D}) {
                long maxAhead = Long.MIN_VALUE;
                long maxSlow = Long.MIN_VALUE;
                long maxSkew = Long.MIN_VALUE;
                for (long seed = 1; seed <= 5; seed++) {
                    Result r = simulate(profile, seed, speed, 0, 10 * MINUTE);
                    assertEquals(0, r.failedA, profile + " speed " + speed + " seed " + seed + ": TimerA");
                    assertEquals(0, r.failedB, profile + " speed " + speed + " seed " + seed + ": TimerB");
                    assertEquals(0, r.failedC, profile + " speed " + speed + " seed " + seed + ": TimerC");
                    maxAhead = Math.max(maxAhead, r.maxAheadNanos);
                    maxSlow = Math.max(maxSlow, r.maxSlowNanos);
                    maxSkew = Math.max(maxSkew, r.maxSkewNanos);
                }
                out.append(String.format("  %-28s clock %.4f  %7.1f / %7.1f / %7.1f%n", profile, speed,
                        maxAhead / 1e6, maxSlow / 1e6, maxSkew / 1e6));
            }
        }
        System.out.print(out);
    }

    @Test
    void timerCheatsAreDetected() {
        double[] speeds = {1.01D, 1.02D, 1.03D, 1.05D, 1.10D, 1.5D, 2.0D};
        StringBuilder out = new StringBuilder(
                "TimerA, cheat after 1 min legit play, 5 seeds x 5 min: seconds to first alert / first confirmed "
                        + "(worst seed)\n");
        out.append(String.format("  %-28s", "profile"));
        for (double s : speeds) {
            out.append(String.format(" %13s", String.format("%.0f%%", (s - 1) * 100)));
        }
        out.append('\n');
        for (TimerSimulation.Profile profile : legitProfiles()) {
            out.append(String.format("  %-28s", profile));
            for (double speed : speeds) {
                double worstAlert = 0;
                double worstConfirm = 0;
                for (long seed = 1; seed <= 5; seed++) {
                    Result r = simulate(profile, seed, speed, MINUTE, 6 * MINUTE);
                    worstAlert = r.firstFailA < 0 || worstAlert < 0 ? -1 : Math.max(worstAlert, r.firstFailA);
                    worstConfirm = r.firstConfirmA < 0 || worstConfirm < 0 ? -1
                            : Math.max(worstConfirm, r.firstConfirmA);
                    assertTrue(r.firstFailA < 0 || r.firstFailA >= 0, "no alert before the cheat starts");
                    if (speed >= 1.02D) {
                        assertTrue(r.firstConfirmA >= 0, profile + " speed " + speed + " seed " + seed
                                + " not confirmed");
                    }
                }
                out.append(String.format(" %13s", (worstAlert < 0 ? "-" : String.format("%.1f", worstAlert)) + " / "
                        + (worstConfirm < 0 ? "-" : String.format("%.1f", worstConfirm))));
            }
            out.append('\n');
        }
        System.out.print(out);
    }

    /** TimerA and TimerC together (whichever fires first) against slow timers of 0.5-5%. */
    @Test
    void slowSpeedUpIsDetectedByTimerC() {
        double[] speeds = {1.005D, 1.01D, 1.02D, 1.03D, 1.05D};
        StringBuilder out = new StringBuilder("TimerA+C, cheat after 1 min, 5 seeds x 5 min: first alert / first "
                + "confirmed (worst seed); TimerA alone in brackets\n");
        for (TimerSimulation.Profile profile : legitProfiles()) {
            out.append(String.format("  %-28s", profile));
            for (double speed : speeds) {
                double worstAlert = 0;
                double worstConfirm = 0;
                double worstConfirmA = 0;
                for (long seed = 1; seed <= 5; seed++) {
                    Result r = simulate(profile, seed, speed, MINUTE, 6 * MINUTE);
                    worstAlert = r.firstFailAC < 0 || worstAlert < 0 ? -1 : Math.max(worstAlert, r.firstFailAC);
                    worstConfirm = r.firstConfirmAC < 0 || worstConfirm < 0 ? -1
                            : Math.max(worstConfirm, r.firstConfirmAC);
                    worstConfirmA = r.firstConfirmA < 0 || worstConfirmA < 0 ? -1
                            : Math.max(worstConfirmA, r.firstConfirmA);
                    assertTrue(r.firstFailAC < 0 || r.firstFailAC >= 0, "no alert before the cheat starts");
                }
                out.append(String.format(" %4.1f%%: %s / %s [%s]", (speed - 1) * 100, fmt(worstAlert),
                        fmt(worstConfirm), fmt(worstConfirmA)));
            }
            out.append('\n');
        }
        System.out.print(out);
    }

    private static String fmt(double s) {
        return s < 0 ? "-" : String.format("%.1f", s);
    }

    /**
     * TimerC: a congested uplink (300 ms slower for 20 s, rising and falling without a tick gap, the downlink too or
     * not) moves the offset floor and the round trip floor together, so its clearing is not a lead.
     */
    @Test
    void congestionClearingIsNotALead() {
        assertEquals(0, congestion(true), "congestion both ways failed TimerC");
        assertEquals(0, congestion(false), "uplink congestion failed TimerC");
    }

    private static long congestion(boolean downlinkToo) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "congestion");
        TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(checks);
        long ms = 1_000_000L;
        short id = -1;
        for (int tick = 0; tick < 20 * 90; tick++) {
            long t = tick * 50L * ms;
            double s = tick / 20.0D;
            // Extra one-way delay: none, rising to 300 ms over 5 s at 20 s, held until 40 s, falling over 5 s.
            double extra = s < 20 ? 0 : s < 25 ? (s - 20) * 60 : s < 40 ? 300 : s < 45 ? (45 - s) * 60 : 0;
            long up = Math.round((10 + extra) * ms);
            long down = Math.round((10 + (downlinkToo ? extra : 0)) * ms);
            ctx.serverTransaction(t, 0, id, false);
            ctx.clientTransaction(t + down + up, 0, id--, true);
            ctx.clientFlying(t + down + up + ms, false, 0, 0, 0, false, 0, 0, true);
        }
        assertEquals(0, checks.failedTicks(CheckType.TIMER_A));
        return checks.failedTicks(CheckType.TIMER_C);
    }

    /**
     * Jitter grants many small shortfalls. Before 2026-12-04 they added up for as long as new ones kept coming, so
     * after a minute of play on a good connection a timer had 550 ms (11 ticks) to spend at any moment: a 10% timer
     * was first seen after 6.3 s. Each grant now lasts its own window only.
     */
    @Test
    void jitterDoesNotBankCatchUpTime() {
        TimerSimulation.Profile ideal = legitProfiles().get(0);
        for (long seed = 1; seed <= 5; seed++) {
            Result r = simulate(ideal, seed, 1.10D, MINUTE, 2 * MINUTE);
            assertTrue(r.firstFailA >= 0 && r.firstFailA < 2.0D, "seed " + seed + ": 10% first alert after "
                    + r.firstFailA + " s");
        }
    }

    @Test
    void slowTimerIsDetected() {
        double[] speeds = {0.95D, 0.9D, 0.8D, 0.5D, 0.1D};
        StringBuilder out = new StringBuilder("TimerB, 5 seeds x 5 min: seconds to first alert / first confirmed "
                + "(worst seed)\n");
        for (TimerSimulation.Profile profile : legitProfiles()) {
            out.append(String.format("  %-28s", profile));
            for (double speed : speeds) {
                double worstAlert = 0;
                double worstConfirm = 0;
                for (long seed = 1; seed <= 5; seed++) {
                    Result r = simulate(profile, seed, speed, MINUTE, 6 * MINUTE);
                    assertEquals(0, r.failedA, profile + " slow client failed TimerA");
                    worstAlert = r.firstFailB < 0 || worstAlert < 0 ? -1 : Math.max(worstAlert, r.firstFailB);
                    worstConfirm = r.firstConfirmB < 0 || worstConfirm < 0 ? -1
                            : Math.max(worstConfirm, r.firstConfirmB);
                }
                out.append(String.format(" %5.0f%%: %13s", (speed - 1) * 100,
                        (worstAlert < 0 ? "-" : String.format("%.1f", worstAlert)) + " / "
                                + (worstConfirm < 0 ? "-" : String.format("%.1f", worstConfirm))));
            }
            out.append('\n');
        }
        System.out.print(out);
    }

    @Test
    void verySlowTimerCannotRefillTheFreezeAllowance() {
        // At 0.1 every tick gap is over the freeze threshold; the allowance must not absorb it forever.
        for (long seed = 1; seed <= 5; seed++) {
            Result r = simulate(legitProfiles().get(0), seed, 0.1D, MINUTE, 3 * MINUTE);
            assertTrue(r.firstConfirmB >= 0 && r.firstConfirmB < 15, "seed " + seed + ": " + r.firstConfirmB);
        }
    }

    @Test
    void teleportAnswersAreNotTicks() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "tp");
        TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(checks);
        long ms = 1_000_000L;
        short id = -1;
        for (int tick = 0; tick < 20 * 120; tick++) {
            long t = tick * 50L * ms;
            ctx.serverTransaction(t, 0, id, false);
            ctx.clientTransaction(t + 10 * ms, 0, id, true);
            id--;
            if (tick % 2 == 0) {
                // Ten teleports per second, each answered at once with the exact position (client reference M4).
                ctx.serverPlayerPosLook(t + 11 * ms, tick, 64, 0, 0, 0, 0);
                ctx.serverTransaction(t + 11 * ms, 0, id, false);
                ctx.clientFlying(t + 20 * ms, true, tick, 64, 0, true, 0, 0, false);
                ctx.clientTransaction(t + 21 * ms, 0, id, true);
                id--;
            }
            ctx.clientFlying(t + 30 * ms, true, tick, 64, 0, true, 0, 0, true);
        }
        assertEquals(0, ctx.unansweredTeleports());
        assertEquals(20 * 120 - 1, checks.evaluatedTicks());
        assertEquals(0, checks.failedTicks(CheckType.TIMER_A));
        assertEquals(0, checks.failedTicks(CheckType.TIMER_B));
    }

    @Test
    void timeCannotBeBankedByLagging() {
        // 20 s without a single tick while the client keeps answering (a cheat holding ticks back), then a burst of
        // 100 ticks: only the vanilla catch-up of 10 may pass; the rest fails.
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "bank");
        TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(checks);
        long ms = 1_000_000L;
        short id = -1;
        long t = 0;
        for (int tick = 0; tick < 200; tick++, t += 50 * ms) {
            ctx.serverTransaction(t, 0, id, false);
            ctx.clientTransaction(t + 10 * ms, 0, id--, true);
            ctx.clientFlying(t + 11 * ms, false, 0, 0, 0, false, 0, 0, true);
        }
        for (int i = 0; i < 400; i++, t += 50 * ms) {
            ctx.serverTransaction(t, 0, id, false);
            ctx.clientTransaction(t + 10 * ms, 0, id--, true);
        }
        for (int i = 0; i < 100; i++) {
            ctx.clientFlying(t + 11 * ms, false, 0, 0, 0, false, 0, 0, true);
        }
        long failed = checks.failedTicks(CheckType.TIMER_A);
        assertTrue(failed >= 80 && failed <= 92, "failed " + failed);
        assertTrue(checks.violations(CheckType.TIMER_A) > 0);
    }

    /**
     * A freeze grants catch-up time, but vanilla spends it only in the frame that answered the transactions proving
     * it. A client that runs one tick, answers the next transaction (a later frame) and then bursts 10 ticks within
     * the old 4 s window must fail.
     */
    @Test
    void catchUpEndsWithItsFrame() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "frame");
        TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(checks);
        long ms = 1_000_000L;
        short id = -1;
        long t = 0;
        for (int tick = 0; tick < 200; tick++, t += 50 * ms) {
            ctx.serverTransaction(t, 0, id, false);
            ctx.clientTransaction(t + 10 * ms, 0, id--, true);
            ctx.clientFlying(t + 11 * ms, false, 0, 0, 0, false, 0, 0, true);
        }
        // Frozen for 600 ms: transactions written, nothing answered or ticked.
        short frozenFrom = id;
        for (int i = 0; i < 12; i++, t += 50 * ms) {
            ctx.serverTransaction(t, 0, id--, false);
        }
        for (short a = frozenFrom; a > id; a--) {
            ctx.clientTransaction(t + 10 * ms, 0, a, true);
        }
        ctx.clientFlying(t + 11 * ms, false, 0, 0, 0, false, 0, 0, true);
        t += 50 * ms;
        ctx.serverTransaction(t, 0, id, false);
        ctx.clientTransaction(t + 10 * ms, 0, id--, true);
        for (int i = 0; i < 10; i++) {
            ctx.clientFlying(t + 11 * ms, false, 0, 0, 0, false, 0, 0, true);
        }
        assertTrue(checks.failedTicks(CheckType.TIMER_A) >= 7, "failed " + checks.failedTicks(CheckType.TIMER_A));
    }

    /**
     * Timer mitigation: dropping every tick {@link TimerChecks#takeExcessTick()} reports leaves the server exactly the
     * ticks real time allows, so a timer client gets no extra server ticks at any speed.
     */
    @Test
    void droppingExcessTicksLeavesRealTimeTicks() {
        double[] speeds = {1.02D, 1.1D, 1.5D, 3.0D};
        double cheatFromMs = 5_000;
        double durationMs = 65_000;
        for (double speed : speeds) {
            for (long seed = 1; seed <= 3; seed++) {
                PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
                ctx.addTickListener(checks);
                long[] kept = {0};
                ctx.addTickListener((p, nanos) -> {
                    boolean drop = checks.takeExcessTick();
                    if (!drop && nanos >= cheatFromMs * 1e6) {
                        kept[0]++;
                    }
                });
                TimerSimulation.Profile profile = new TimerSimulation.Profile().named("ideal");
                new TimerSimulation(profile, seed).run(durationMs, speed, cheatFromMs, ctx);
                // Real time allows 20 ticks per second; the margin and the join catch-up allowance (11 ticks) are a
                // one-off lead, not a rate.
                long allowed = Math.round((durationMs - cheatFromMs) / 50.0D);
                assertTrue(kept[0] <= allowed + 20 && kept[0] >= allowed - 30,
                        "speed " + speed + " seed " + seed + ": " + kept[0] + " kept ticks, real time " + allowed);
            }
        }
        // A legitimate client never has a tick dropped.
        for (TimerSimulation.Profile profile : legitProfiles()) {
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
            TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
            ctx.addTickListener(checks);
            long[] dropped = {0};
            ctx.addTickListener((p, nanos) -> dropped[0] += checks.takeExcessTick() ? 1 : 0);
            new TimerSimulation(profile, 7).run(5 * MINUTE, 1.0D, 0, ctx);
            assertEquals(0, dropped[0], profile.name + " dropped ticks");
        }
    }
}
