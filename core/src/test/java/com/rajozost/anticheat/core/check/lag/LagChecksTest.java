package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.util.Stamps;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LagChecks against a small wire model: the server writes a transaction every 25 ms, the client ticks every 50 ms and
 * answers each transaction when it processes it, before the ticks of that moment. Windows can hold the client's inbound
 * packets (Backtrack), its outbound packets (FakeLag, or TCP after a lost packet), the whole game (a frame hitch,
 * legitimate), only the game's packets while keep-alive answers pass (Vape Blink), or only its ticks (a Blink that
 * lets transactions through). The server can also write a keep-alive every few ticks (BlinkB's probes); the client
 * answers those on its network thread, so a hitch does not delay them.
 */
class LagChecksTest {

    private static final long MS = 1_000_000L;
    /** The server writes a keep-alive of its own this often. */
    private static final long OWN_KEEP_ALIVE_MS = 250L;

    private static final class Wire {
        final long upMs;
        final long downMs;
        final List<long[]> inboundHolds = new ArrayList<>();
        /** Every packet that reaches the client in {from, to} is handled {delay} later, one by one. */
        final List<long[]> inboundDelays = new ArrayList<>();
        final List<long[]> outboundHolds = new ArrayList<>();
        final List<long[]> hitches = new ArrayList<>();
        /**
         * {from, answers, ticks}: a frozen frame that answers what waited at {answers} and writes its ticks at {ticks};
         * what arrives in between is answered in the next frame, 2 ms after them.
         */
        final List<long[]> slowFrames = new ArrayList<>();
        /**
         * {from, begins, ends, work}: a frozen frame that answers at {begins} what had come by {work}, and at {ends} what
         * came later, in time with its ticks: it worked in between.
         */
        final List<long[]> busyFrames = new ArrayList<>();
        /** When the server writes a chunk. */
        final List<Long> chunks = new ArrayList<>();
        final List<long[]> blinks = new ArrayList<>();
        final List<long[]> tickBlinks = new ArrayList<>();
        final List<long[]> noTicks = new ArrayList<>();
        /** The server stands still: it writes nothing, and what arrives meanwhile is read when it resumes. */
        final List<long[]> serverPauses = new ArrayList<>();
        final List<Long> attacks = new ArrayList<>();
        long keepAliveMs;
        /** BlinkF's failures that reached the sink. */
        int reportedBlinkF;
        /** The real client order: a frame answers what it received before it runs its ticks. */
        boolean answersFirst;
        int protocol = Protocols.V1_8;
        PlayerContext ctx;

        Wire(long upMs, long downMs) {
            this.upMs = upMs;
            this.downMs = downMs;
        }

        /** Holds every few seconds, each with an attack just before it. */
        Wire holds(List<long[]> into, long fromMs, long everyMs, long lengthMs, int count, boolean attack) {
            for (int i = 0; i < count; i++) {
                long a = fromMs + i * everyMs;
                into.add(new long[]{a, a + lengthMs});
                if (attack) {
                    attacks.add(a - 100);
                }
            }
            return this;
        }

        /** Holds every {@code everyMs} whose lengths cycle through {@code lengthsMs}, without attacks. */
        Wire varying(List<long[]> into, long fromMs, long everyMs, long[] lengthsMs, int count) {
            for (int i = 0; i < count; i++) {
                long a = fromMs + i * everyMs;
                into.add(new long[]{a, a + lengthsMs[i % lengthsMs.length]});
            }
            return this;
        }

        static long release(List<long[]> windows, long t) {
            for (long[] w : windows) {
                if (t >= w[0] && t < w[1]) {
                    return w[1];
                }
            }
            return t;
        }

        /** When the game handles a packet that reached the client at {@code t}. */
        long handled(long t) {
            long at = release(inboundHolds, t);
            for (long[] d : inboundDelays) {
                // In order: what comes after a delayed packet waits for it.
                at = Math.max(at, t >= d[0] && t < d[1] ? t + d[2] : t >= d[1] && t < d[1] + d[2] ? d[1] + d[2] : 0);
            }
            return at;
        }

        /** When the game answers a transaction it could handle at {@code t}. */
        long answered(long t) {
            for (long[] f : slowFrames) {
                if (t >= f[0] && t <= f[2]) {
                    return t < f[1] ? f[1] : f[2] + 2;
                }
            }
            for (long[] f : busyFrames) {
                if (t >= f[0] && t <= f[2]) {
                    return t <= f[3] ? f[1] : f[2];
                }
            }
            return release(hitches, t);
        }

        /** When a packet the game wrote at {@code client} leaves the client. */
        long up(long client) {
            return release(outboundHolds, release(blinks, client));
        }

        LagChecks run(long durationMs) {
            return run(durationMs, null);
        }

        /** Runs the wire; {@code atAttack} (if not null) sees the checks as each attack arrives. */
        LagChecks run(long durationMs, java.util.function.ObjLongConsumer<LagChecks> atAttack) {
            // {arrival ms, client order, kind (0 flying, 1 answer, 2 attack, 3 server transaction, 4 server keep-alive,
            // 5 keep-alive answer, 6 chunk), id}
            List<long[]> events = new ArrayList<>();
            long order = 0;
            for (long t = 25; t < durationMs; t += 50) {
                if (release(noTicks, t) != t) {
                    continue;
                }
                long client = release(hitches, t);
                events.add(new long[]{up(release(tickBlinks, client)) + upMs, client * 4 + 2, 0, 0});
            }
            for (long t : attacks) {
                long client = release(hitches, t);
                events.add(new long[]{up(release(tickBlinks, client)) + upMs, client * 4 + 1, 2, 0});
            }
            short id = -1;
            for (long s = 0; s < durationMs; s += 25) {
                if (release(serverPauses, s) != s) {
                    continue;
                }
                events.add(new long[]{s, order++, 3, id});
                long processed = answered(handled(s + downMs));
                events.add(new long[]{up(processed) + upMs, processed * 4 + (answersFirst ? 0 : 3), 1, id});
                id = (short) (id == Short.MIN_VALUE ? -1 : id - 1);
            }
            for (long s : chunks) {
                events.add(new long[]{s, order++, 6, 0});
            }
            for (long s = keepAliveMs; keepAliveMs > 0 && s < durationMs; s += keepAliveMs) {
                if (release(serverPauses, s) != s) {
                    continue;
                }
                events.add(new long[]{s, order++, 4, s});
                long answered = release(inboundHolds, s + downMs);
                events.add(new long[]{release(outboundHolds, answered) + upMs, answered * 4, 5, s});
            }
            for (long[] e : events) {
                e[0] = release(serverPauses, e[0]);
            }
            events.sort(Comparator.<long[]>comparingLong(e -> e[0])
                    .thenComparingLong(e -> e[2] == 3 || e[2] == 4 || e[2] == 6 ? -1 : e[1]));

            ctx = new PlayerContext(UUID.randomUUID(), "sim");
            if (protocol != Protocols.V1_8) {
                ctx.clientVersion(0L, protocol);
            }
            LagChecks checks = new LagChecks(CheckConfig::defaults, v -> {
                if (v.check == CheckType.BLINK_F) {
                    reportedBlinkF++;
                }
            });
            ctx.addListeners(checks);
            // The player fights another player the client was sent (an attack on an unknown id is not a fight).
            ctx.serverSpawnPlayer(0L, 7, 0, 64 * 32, 64);
            for (long[] e : events) {
                long nanos = e[0] * MS;
                switch ((int) e[2]) {
                    case 0:
                        ctx.clientFlying(nanos, true, 0, 64, 0, true, 0, 0, true);
                        break;
                    case 1:
                        ctx.clientTransaction(nanos, 0, (short) e[3], true);
                        break;
                    case 2:
                        if (atAttack != null) {
                            atAttack.accept(checks, nanos);
                        }
                        ctx.clientSwing(nanos);
                        ctx.clientAttack(nanos, 7);
                        break;
                    case 6:
                        ctx.traceChunk(nanos, ConnectionEvents.CHUNK_LOAD, 0, 0);
                        break;
                    case 4:
                        ctx.serverKeepAlive(nanos, e[3]);
                        break;
                    case 5:
                        ctx.clientKeepAlive(nanos, e[3]);
                        break;
                    default:
                        ctx.serverTransaction(nanos, 0, (short) e[3], false);
                        break;
                }
            }
            return checks;
        }
    }

    @Test
    void inboundHoldsWhileFightingFailBacktrack() {
        Wire w = new Wire(8, 8);
        w.keepAliveMs = OWN_KEEP_ALIVE_MS;
        w.holds(w.inboundHolds, 15_000, 3_000, 150, 6, true);
        LagChecks checks = w.run(40_000);
        assertEquals(6, checks.combatHolds(CheckType.BACKTRACK_A));
        assertEquals(4, checks.failures(CheckType.BACKTRACK_A));
        assertTrue(checks.violations(CheckType.BACKTRACK_A) > 0);
        assertEquals(0, checks.failures(CheckType.FAKELAG_A));
    }

    @Test
    void outboundHoldsWhileFightingFailFakeLag() {
        Wire w = new Wire(8, 8);
        w.holds(w.outboundHolds, 15_000, 3_000, 300, 6, true);
        LagChecks checks = w.run(40_000);
        assertEquals(4, checks.failures(CheckType.FAKELAG_A));
        assertEquals(0, checks.failures(CheckType.BACKTRACK_A));
    }

    /** A game that freezes only in fights answers all that waited in one frame, before that frame's ticks (#456). */
    @Test
    void frameHitchesWhileFightingAreNoFakeLag() {
        for (boolean answersFirst : new boolean[]{true, false}) {
            Wire hitching = new Wire(8, 8);
            hitching.answersFirst = answersFirst;
            hitching.holds(hitching.hitches, 15_000, 3_000, 300, 6, true);
            LagChecks checks = hitching.run(40_000);
            assertEquals(6, checks.combatHolds(CheckType.FAKELAG_A));
            assertEquals(0, checks.failures(CheckType.FAKELAG_A));

            Wire holding = new Wire(8, 8);
            holding.answersFirst = answersFirst;
            holding.holds(holding.outboundHolds, 15_000, 3_000, 200, 6, true);
            assertEquals(4, holding.run(40_000).failures(CheckType.FAKELAG_A));
        }
    }

    /** Its holds in calm play make its own answers late there, and that must not excuse the ones in the fight. */
    @Test
    void aFakeLagThatAlsoHoldsInCalmPlayFails() {
        Wire w = new Wire(8, 8);
        w.holds(w.outboundHolds, 1_000, 8_000, 220, 5, false);
        w.holds(w.outboundHolds, 41_000, 1_000, 220, 12, true);
        assertTrue(w.run(55_000).violations(CheckType.FAKELAG_A) > 0);
    }

    /**
     * A line that stalled every two seconds, was quiet for a minute and stalls again in a fight: an honest bot behind a
     * VPN. What it did before still counts when its answers are no longer late.
     */
    @Test
    void stallsOfAMinuteAgoStillShowABadLine() {
        Wire line = new Wire(8, 8);
        line.holds(line.outboundHolds, 1_000, 2_000, 250, 20, false);
        line.holds(line.outboundHolds, 101_000, 2_000, 250, 5, true);
        LagChecks checks = line.run(112_000);
        assertEquals(5, checks.combatHolds(CheckType.FAKELAG_A));
        assertEquals(0, checks.failures(CheckType.FAKELAG_A));

        Wire cheat = new Wire(8, 8);
        cheat.holds(cheat.outboundHolds, 101_000, 2_000, 250, 5, true);
        assertTrue(cheat.run(112_000).failures(CheckType.FAKELAG_A) > 0);
    }

    /** Slinky's Blink "In": four holds of 1.9 s are most of ten seconds, and as good as two failures. */
    @Test
    void aWindowHeldMostOfTheTimeIsConfirmedBacktrackBAtOnce() {
        Wire w = new Wire(8, 8);
        w.keepAliveMs = OWN_KEEP_ALIVE_MS;
        w.holds(w.inboundHolds, 40_000, 2_400, 1_900, 4, true);
        LagChecks checks = w.run(52_000);
        assertTrue(checks.violations(CheckType.BACKTRACK_B) > 0);
    }

    @Test
    void unevenHoldsBeforeAnyTimeOutOfCombatAreNotJudged() {
        Wire w = new Wire(8, 8);
        w.varying(w.inboundHolds, 1_000, 1_500, new long[]{150, 230, 120, 310, 180, 140}, 6);
        LagChecks checks = w.run(10_000);
        assertEquals(0, checks.failures(CheckType.BACKTRACK_A));
    }

    @Test
    void steadyHoldsAreJudgedWithoutTimeOutOfCombat() {
        // A player who fights from the first second with a fixed Backtrack delay: 6 holds of the same length are
        // enough, with the prior standing in for the calm rate (Vape Backtrack 0-100 fought from its first second).
        Wire w = new Wire(8, 8);
        w.holds(w.inboundHolds, 1_000, 1_500, 150, 6, true);
        LagChecks checks = w.run(10_000);
        assertEquals(6, checks.combatHolds(CheckType.BACKTRACK_A));
        assertEquals(1, checks.failures(CheckType.BACKTRACK_A));
    }

    @Test
    void holdsOfOneRoundTripAreNotSteady() {
        // A lost packet comes again a round trip and up to a tick later, and all behind it with it: on a 60 ms line that
        // loses packets every hold lasts the same 110 ms (a legit player with 7 losses in 20 s of fighting failed).
        Wire lossy = new Wire(30, 30);
        lossy.holds(lossy.inboundHolds, 1_000, 1_500, 110, 6, true);
        LagChecks legit = lossy.run(10_000);
        assertEquals(6, legit.combatHolds(CheckType.BACKTRACK_A));
        assertEquals(0, legit.failures(CheckType.BACKTRACK_A));
        // On a 16 ms line a lost packet never takes that long,
        Wire fast = new Wire(8, 8);
        fast.holds(fast.inboundHolds, 1_000, 1_500, 110, 6, true);
        assertEquals(1, fast.run(10_000).failures(CheckType.BACKTRACK_A));
        // and it never lets the packets behind it come one by one.
        Wire delay = new Wire(30, 30);
        for (long from = 1_000; from < 10_000; from += 1_500) {
            delay.attacks.add(from - 100);
            delay.inboundDelays.add(new long[]{from, from + 200, 110});
        }
        assertEquals(1, delay.run(10_000).failures(CheckType.BACKTRACK_A));
    }

    @Test
    void holdsOfOneRoundTripAreJudgedByTheirRate() {
        // The same 110 ms on the 60 ms line, but only while fighting: the calm time before it shows a line without them.
        Wire w = new Wire(30, 30);
        w.holds(w.inboundHolds, 15_000, 1_500, 110, 8, true);
        assertTrue(w.run(30_000).failures(CheckType.BACKTRACK_A) > 0);
    }

    @Test
    void aBadConnectionHoldsInAndOutOfCombatAlike() {
        // Spikes every 1.3 s whether fighting or not (a legit player on bad wifi, as in the owner's delta002 trace), with
        // fights of 5 s (an attack every 250 ms) and 5 s pauses. Real spikes vary in length.
        Wire w = new Wire(8, 8);
        w.varying(w.inboundHolds, 1_000, 1_300, new long[]{150, 230, 120, 310, 180, 140, 260}, 45);
        for (long fight = 2_000; fight < 60_000; fight += 10_000) {
            for (long t = fight; t < fight + 5_000; t += 250) {
                w.attacks.add(t);
            }
        }
        LagChecks checks = w.run(62_000);
        assertTrue(checks.combatHolds(CheckType.BACKTRACK_A) >= 15);
        assertEquals(0, checks.failures(CheckType.BACKTRACK_A));
        assertEquals(0, checks.failures(CheckType.BACKTRACK_C));
        // BacktrackB fails this model: ~1.3 s of 150 ms+ spikes per 10 s, denser than the real delta002 trace (1036 ms).
    }

    /**
     * A Backtrack that holds the server's packets for a short delay right after a hit and lets them go when it hits
     * again (india, 2026-11-09: Delay 100, range 2.01-3.25). Holds of 45 ms every 2 s, from a hit on a tick to
     * the next hit two ticks later.
     */
    private static Wire hitTriggered(long holdEndAfterHitMs) {
        Wire w = new Wire(8, 8);
        for (long hit = 2_025; hit < 30_000; hit += 2_000) {
            w.attacks.add(hit);
            w.attacks.add(hit + 100);
            w.inboundHolds.add(new long[]{hit + 5, hit + 5 + holdEndAfterHitMs});
        }
        return w;
    }

    @Test
    void holdsFromOneHitToTheNextFailBacktrackC() {
        LagChecks checks = hitTriggered(95).run(30_000);
        // One of the 14 comes before enough of the player's clicks are known.
        assertEquals(13, checks.combatHolds(CheckType.BACKTRACK_C));
        assertEquals(10, checks.failures(CheckType.BACKTRACK_C));
        assertTrue(checks.violations(CheckType.BACKTRACK_C) > 0);
        assertEquals(0, checks.failures(CheckType.BACKTRACK_B));
    }

    @Test
    void holdsAfterAHitThatDoNotEndOnTheNextAreNotBacktrackC() {
        // Same holds, released 2 ticks before the next hit: the release is not tied to the player's own attack.
        assertEquals(0, hitTriggered(70).run(30_000).failures(CheckType.BACKTRACK_C));
    }

    @Test
    void inboundHoldsMuchOfTheTimeWhileFightingFailBacktrackB() {
        // Slinky Blink In, 0.5 s: incoming packets held ~450 ms about once a second, a hit every 8 s, after 25 s of
        // walking alone on a clean line (BacktrackB needs 20 s out of combat to know the connection).
        Wire w = new Wire(8, 8);
        w.holds(w.inboundHolds, 27_000, 1_000, 450, 20, false);
        for (long hit = 26_700; hit < 50_000; hit += 8_000) {
            w.attacks.add(hit);
        }
        LagChecks checks = w.run(50_000);
        assertTrue(checks.violations(CheckType.BACKTRACK_B) > 0);
        assertEquals(0, checks.failures(CheckType.BACKTRACK_A));
        assertEquals(0, checks.failures(CheckType.FAKELAG_A));
    }

    @Test
    void inboundHoldsOutOfCombatAreNotBacktrackB() {
        // Charli 2026-11-17: ~300 ms held about once a second while walking alone (bad wifi), no hits, no knockback.
        Wire w = new Wire(8, 8);
        w.holds(w.inboundHolds, 2_000, 1_000, 450, 20, false);
        assertEquals(0, w.run(25_000).failures(CheckType.BACKTRACK_B));
    }

    @Test
    void twoLongDownlinkStallsAreNotBacktrackB() {
        // Two lost segments recovered after 700 ms each within 10 s: long, but only twice.
        Wire w = new Wire(8, 8);
        w.holds(w.inboundHolds, 2_000, 4_000, 700, 2, false);
        assertEquals(0, w.run(15_000).failures(CheckType.BACKTRACK_B));
    }

    @Test
    void outboundHoldsAndHitchesAreNotBacktrackB() {
        Wire up = new Wire(8, 8);
        up.holds(up.outboundHolds, 2_000, 1_000, 450, 20, false);
        assertEquals(0, up.run(25_000).failures(CheckType.BACKTRACK_B));
        Wire hitch = new Wire(8, 8);
        hitch.holds(hitch.hitches, 2_000, 1_000, 450, 20, false);
        assertEquals(0, hitch.run(25_000).failures(CheckType.BACKTRACK_B));
    }

    @Test
    void steadyHoldsAreJudgedAgainstALowerRatio() {
        // Backtrack with a fixed delay that also holds out of combat (target in range, no attack): every hold is
        // 150 ms, every 1.3 s, with the same fights and pauses as above. Twice the calm rate is enough.
        Wire w = new Wire(8, 8);
        w.holds(w.inboundHolds, 1_000, 1_300, 150, 45, false);
        for (long fight = 2_000; fight < 60_000; fight += 10_000) {
            for (long t = fight; t < fight + 5_000; t += 250) {
                w.attacks.add(t);
            }
            // The cheat holds twice as often while fighting.
            w.holds(w.inboundHolds, fight + 650, 1_300, 150, 3, false);
        }
        LagChecks checks = w.run(62_000);
        assertTrue(checks.failures(CheckType.BACKTRACK_A) > 0);
    }

    @Test
    void longOutboundHoldsAreBlink() {
        // Vape Blink: the client keeps receiving and ticking, only its own packets wait for 3 s, three times.
        Wire w = new Wire(8, 8);
        w.holds(w.outboundHolds, 5_000, 8_000, 3_000, 3, false);
        LagChecks checks = w.run(30_000);
        // 2 s or more: BlinkE (alerts, setback).
        assertEquals(3, checks.failures(CheckType.BLINK_E));
        assertTrue(checks.violations(CheckType.BLINK_E) > 0);
    }

    // ---- BlinkE ----------------------------------------------------------------------------------------------------

    @Test
    void oneLongBlinkThatHoldsKeepAlivesTooFailsBlinkE() {
        // Running from spawn to a safezone: every own packet (keep-alive answers too, so no proof for BlinkB) waits
        // once, for a few seconds, while the client keeps receiving and handling the server's packets.
        for (long ping : new long[]{8, 60, 150}) {
            for (long length : new long[]{2_100, 4_000, 9_000}) {
                Wire w = probed(ping, ping);
                w.holds(w.outboundHolds, 5_000, 1, length, 1, false);
                LagChecks checks = w.run(20_000);
                assertEquals(1, checks.failures(CheckType.BLINK_E), "ping " + ping + " blink " + length + " ms");
                assertEquals(0, checks.failures(CheckType.BLINK_B));
            }
        }
    }

    @Test
    void anUplinkOutageThatStopsTheDownlinkIsNotBlinkE() {
        // A real outage: the server gets no ACKs, its retransmission timer collapses the window and the downlink stops
        // a few hundred ms in, so the transactions of the rest of the outage reach the client late.
        for (long ping : new long[]{8, 60, 150}) {
            for (long length : new long[]{2_100, 4_000, 9_000}) {
                Wire w = probed(ping, ping);
                w.holds(w.outboundHolds, 5_000, 1, length, 1, false);
                w.holds(w.inboundHolds, 5_000 + 300 + ping, 1, length - 300 - ping, 1, false);
                LagChecks checks = w.run(20_000);
                assertEquals(0, checks.failures(CheckType.BLINK_E), "ping " + ping + " outage " + length + " ms");
            }
        }
    }

    // ---- BlinkF ----------------------------------------------------------------------------------------------------

    @Test
    void blinksOfChangingLengthBothWaysFailBlinkF() {
        // Slinky Both with a changing duration (the owner, 2026-11-18): the server's packets wait too, so the answers come
        // late (no BlinkB/E). At any ping: the minimum grows with the floor.
        for (long ping : new long[]{4, 35, 50, 90, 150}) {
            Wire w = probed(ping, ping);
            long[] lengths = {1_510, 1_850, 1_500, 2_090, 1_560, 3_620, 3_940};
            w.varying(w.outboundHolds, 2_000, 6_000, lengths, lengths.length);
            w.varying(w.inboundHolds, 2_000, 6_000, lengths, lengths.length);
            LagChecks checks = w.run(46_000);
            assertEquals(lengths.length - 1, checks.failures(CheckType.BLINK_F), "ping " + ping);
        }
    }

    @Test
    void outgoingBlinksUnderASecondFailBlinkF() {
        Wire w = probed(8, 8);
        w.varying(w.outboundHolds, 2_000, 3_000, new long[]{730, 760, 960, 1_160, 1_700}, 5);
        assertEquals(4, w.run(20_000).failures(CheckType.BLINK_F));
    }

    @Test
    void aFirstPairOfShortStallsWaitsForMore() {
        // Two uplink outages of 0.7-0.8 s within 30 s are one bad moment of a line (packet fuzzer, seed 9005404 of
        // `worlds`): the failure counts, but nothing is reported.
        Wire pair = probed(8, 8);
        pair.varying(pair.outboundHolds, 2_000, 10_000, new long[]{730, 790}, 2);
        assertEquals(1, pair.run(60_000).failures(CheckType.BLINK_F));
        assertEquals(0, pair.reportedBlinkF);
        // A third one within 30 s of them: both failures are reported.
        Wire series = probed(8, 8);
        series.varying(series.outboundHolds, 2_000, 10_000, new long[]{730, 790, 760}, 3);
        assertEquals(2, series.run(60_000).failures(CheckType.BLINK_F));
        assertEquals(2, series.reportedBlinkF);
        // Two pairs a minute apart stay two pairs.
        Wire apart = probed(8, 8);
        apart.varying(apart.outboundHolds, 2_000, 10_000, new long[]{730, 790}, 2);
        apart.varying(apart.outboundHolds, 72_000, 10_000, new long[]{750, 720}, 2);
        assertEquals(2, apart.run(120_000).failures(CheckType.BLINK_F));
        assertEquals(0, apart.reportedBlinkF);
        // Longer than a segment lost three times: reported at once.
        Wire longer = probed(8, 8);
        longer.varying(longer.outboundHolds, 2_000, 10_000, new long[]{1_300, 1_450}, 2);
        longer.varying(longer.inboundHolds, 2_000, 10_000, new long[]{1_300, 1_450}, 2);
        assertEquals(1, longer.run(60_000).failures(CheckType.BLINK_F));
        assertEquals(1, longer.reportedBlinkF);
    }

    @Test
    void lostUplinkSegmentsAndSingleOutagesAreNotBlinkF() {
        // Two losses of one segment (fast retransmit + a 300 ms timeout) stall well under 700 ms, every second.
        Wire w = probed(8, 8);
        w.varying(w.outboundHolds, 2_000, 1_000, new long[]{450, 600, 300, 640}, 25);
        assertEquals(0, w.run(30_000).failures(CheckType.BLINK_F));
        // One long outage both ways, then another more than 30 s later.
        Wire o = probed(8, 8);
        o.holds(o.outboundHolds, 2_000, 32_000, 2_500, 2, false);
        o.holds(o.inboundHolds, 2_000, 32_000, 2_500, 2, false);
        assertEquals(0, o.run(40_000).failures(CheckType.BLINK_F));
    }

    @Test
    void lostUplinkSegmentsOnASlowLineAreNotBlinkF() {
        // As the legit traces at 160-315 ms floors: a segment lost once stalls ~the floor + 250 ms, lost again ~2 x the
        // floor + 500 ms (850 ms at 163 ms), two of those within 30 s; a third loss (~4 x the floor + 1.1 s) comes
        // once a minute between dozens of short stalls. The downlink keeps flowing, so the answers are on time.
        for (long ping : new long[]{45, 82, 150}) {
            long floor = 2 * ping;
            long[] lengths = new long[40];
            for (int i = 0; i < lengths.length; i++) {
                lengths[i] = floor + 210 + 37 * (i % 5);
            }
            lengths[3] = 2 * floor + 500;
            lengths[9] = 2 * floor + 530;
            lengths[24] = 2 * floor + 510;
            lengths[17] = 4 * floor + 1_100;
            lengths[29] = 4 * floor + 1_100;
            Wire w = probed(ping, ping);
            w.varying(w.outboundHolds, 2_000, 4 * floor + 1_700, lengths, lengths.length);
            assertEquals(0, w.run(2_000 + 40 * (4 * floor + 1_700)).failures(CheckType.BLINK_F), "ping " + ping);
        }
    }

    @Test
    void heavyLossOnASlowLineIsNotBlinkF() {
        // 10 % loss (simulated lines at 150-400 ms): one stall in four is of a segment lost three times.
        Wire w = probed(82, 82);
        w.varying(w.outboundHolds, 2_000, 1_500, new long[]{400, 420, 1_010, 390}, 60);
        assertEquals(0, w.run(93_000).failures(CheckType.BLINK_F));
    }

    @Test
    void aSingleLossAfterAnotherOnASlowLineIsNotBlinkF() {
        // Two retransmission timeouts of a segment lost twice, back to back (legit-player-lag75-drop3: 850 and 833 ms).
        Wire w = probed(82, 82);
        w.varying(w.outboundHolds, 2_000, 4_000, new long[]{850, 833}, 2);
        assertEquals(0, w.run(12_000).failures(CheckType.BLINK_F));
    }

    @Test
    void blinksOverHalfASecondWithoutShortStallsFailBlinkF() {
        // A Blink of changing length under BlinkF's minimum: every hold is longer than one lost packet makes a stall,
        // none is shorter, and the server's packets were handled on time in each. The 4th in a minute fails.
        long[] low = {560, 610, 530, 660, 590, 540};
        long[] slow = {670, 730, 690, 810, 760, 680};
        for (long ping : new long[]{8, 75}) {
            Wire w = probed(ping, ping);
            w.varying(w.outboundHolds, 2_000, 7_000, ping == 8 ? low : slow, 6);
            assertEquals(3, w.run(45_000).failures(CheckType.BLINK_F), "ping " + ping);
            // The same outages both ways: the line was down, no answer is on time.
            Wire down = probed(ping, ping);
            down.varying(down.outboundHolds, 2_000, 7_000, ping == 8 ? low : slow, 6);
            down.varying(down.inboundHolds, 2_000, 7_000, ping == 8 ? low : slow, 6);
            assertEquals(0, down.run(45_000).failures(CheckType.BLINK_F), "outage, ping " + ping);
        }
    }

    @Test
    void longStallsBetweenManyShortOnesAreNotBlinkF() {
        // Heavy loss: one stall in three is of a segment lost twice, all with the downlink flowing.
        Wire w = probed(8, 8);
        w.varying(w.outboundHolds, 2_000, 1_500, new long[]{260, 310, 590, 240, 330, 620}, 36);
        assertEquals(0, w.run(58_000).failures(CheckType.BLINK_F));
    }

    @Test
    void serverPausesAreNotBlinkF() {
        // The owner on mc-test 2026-11-28 (Oracle micro VM, 1 GB with swap, legit): 807 ms without ticks, then 17 at once,
        // 0.8 s after another such stall, with only 4 transactions written meanwhile (one server tick in 0.8 s). The
        // server stood still and read the ticks that waited in its socket all at once.
        for (long ping : new long[]{8, 35}) {
            Wire w = probed(ping, ping);
            w.varying(w.serverPauses, 2_000, 1_700, new long[]{800, 700, 950, 1_300}, 12);
            LagChecks checks = w.run(25_000);
            for (CheckType type : new CheckType[]{CheckType.BLINK_B, CheckType.BLINK_D, CheckType.BLINK_E, CheckType.BLINK_F}) {
                assertEquals(0, checks.failures(type), type + " ping " + ping);
            }
        }
    }

    @Test
    void blinksDuringServerPausesStillFailBlinkF() {
        // Only the server's own standstill is taken off: a 1.5-2 s blink that overlaps a 300 ms pause is still 1.2 s+.
        Wire w = probed(8, 8);
        long[] lengths = {1_510, 1_850, 1_500, 2_090, 1_560};
        w.varying(w.outboundHolds, 2_000, 6_000, lengths, lengths.length);
        w.varying(w.inboundHolds, 2_000, 6_000, lengths, lengths.length);
        w.varying(w.serverPauses, 2_400, 6_000, new long[]{300}, lengths.length);
        assertEquals(lengths.length - 1, w.run(34_000).failures(CheckType.BLINK_F));
    }

    // ---- BlinkG ----------------------------------------------------------------------------------------------------

    /** Where the server's packets wait. */
    private enum Held {
        /** On the way: they have not reached the client's machine, which acknowledges nothing. */
        NETWORK,
        /** The same, and the client's own packets wait as well. */
        BOTH_WAYS,
        /** In the client, after its machine acknowledged them (Blink In). */
        CLIENT,
        /** The same, and the client keeps its own packets back as well (Blink in both directions). */
        CLIENT_BOTH_WAYS,
        /** In a game that is frozen and does not tick either. */
        FROZEN
    }

    /** What the server can tell of the client's machine ({@link ConnectionEvents#socketSample}). */
    private enum Kernel {
        /** Only that it has acknowledged everything, which the server's writes every tick allow on a short line. */
        EMPTY,
        /** Which transactions it has acknowledged, and the kernel's round trip. */
        BYTES,
        /** The same from a relay 10 ms (round trip) away, which acknowledges for the client. */
        RELAY,
        /** From one 40 ms away: something is always on its way there. */
        FAR_RELAY
    }

    private CheckConfig config = CheckConfig.defaults();
    /** The server writes chunks in every tick from the first ms to the second. */
    private long[] chunks = {0, 0};

    /**
     * Ticks and transactions every 50 ms at {@code ping} ms each way; what reaches the client in [{@code from},
     * {@code to}) waits until {@code to}.
     */
    private LagChecks inbound(long ping, long from, long to, Held held, Kernel kernel) {
        return inbound(ping, new long[][]{{from, to}}, held, kernel, new ArrayList<>());
    }

    /** The same with several holds; {@code refused} takes the ticks (ms) in which a hit would be refused. */
    private LagChecks inbound(long ping, long[][] holds, Held held, Kernel kernel, List<Long> refused) {
        List<long[]> events = new ArrayList<>();
        List<Long> came = new ArrayList<>();
        for (long t = 0; t < 20_000; t += 50) {
            boolean ticks = true;
            long ticked = t + 25;
            long handled = t + ping;
            for (long[] hold : holds) {
                ticks &= held != Held.FROZEN || t < hold[0] || t >= hold[1];
                ticked = (held == Held.BOTH_WAYS || held == Held.CLIENT_BOTH_WAYS) && ticked >= hold[0] && ticked < hold[1] ? hold[1] : ticked;
                handled = t + ping >= hold[0] && t + ping < hold[1] ? hold[1] : handled;
            }
            if (ticks) {
                events.add(new long[]{ticked + ping, 0, 0, t + 25});
            }
            came.add(held == Held.NETWORK || held == Held.BOTH_WAYS ? handled : t + ping);
            events.add(new long[]{handled + ping, 2, -came.size(), handled});
        }
        return play(events, came, ping, kernel, refused);
    }

    /**
     * {@code events}: {ms, kind (0 tick, 2 answer), id, ms the client wrote it}, as the server reads them; of those read
     * in one ms, first what was written first. A transaction every 50 ms, which {@code came} to the client's machine at
     * these times. The kernel is asked every 100 ms, just after a line of 4 ms has brought a tick's acknowledgement.
     */
    private LagChecks play(List<long[]> events, List<Long> came, long ping, Kernel kernel, List<Long> refused) {
        for (int n = 0; n < came.size(); n++) {
            events.add(new long[]{n * 50L, 1, -1 - n, 0});
        }
        for (long t = 10; t < came.size() * 50L; t += 100) {
            long asked = t;
            events.add(new long[]{t, 3, kernel == Kernel.RELAY ? (t - 10) / 50 + 1
                    : kernel == Kernel.FAR_RELAY ? (t + 10) / 50
                    : came.stream().filter(c -> c + ping <= asked).count(), asked});
        }
        events.sort(Comparator.<long[]>comparingLong(e -> e[0]).thenComparingLong(e -> e[3]));
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        LagChecks checks = new LagChecks(() -> config, v -> { });
        ctx.addListeners(checks);
        for (long[] e : events) {
            long nanos = e[0] * MS;
            if (e[1] == 0) {
                if (checks.heldInbound(ctx, nanos)) {
                    refused.add(e[0]);
                }
                ctx.clientFlying(nanos, true, 0, 64, 0, true, 0, 0, true);
            } else if (e[1] == 1) {
                ctx.serverTransaction(nanos, 0, (short) e[2], false);
                if (e[0] >= chunks[0] && e[0] < chunks[1]) {
                    ctx.traceChunk(nanos, ConnectionEvents.CHUNK_LOAD, 0, 0);
                }
            } else if (e[1] == 2) {
                ctx.clientTransaction(nanos, 0, (short) e[2], true);
            } else {
                boolean everything = e[2] == ctx.latency().sentSequence();
                if (kernel != Kernel.EMPTY || everything) {
                    long written = e[2] == 0 ? Stamps.NEVER : (e[2] - 1) * 50 * MS;
                    long roundTrip = kernel == Kernel.RELAY ? 10 : kernel == Kernel.FAR_RELAY ? 40 : 2 * ping;
                    ctx.socketSample(nanos, nanos, ConnectionEvents.PEER_PLAYER, written, Long.MAX_VALUE,
                            kernel == Kernel.EMPTY ? -1 : (int) roundTrip * 1_000, everything ? 0 : 60);
                }
            }
        }
        return checks;
    }

    @Test
    void serverPacketsHeldAfterTheClientAcknowledgedThemFailBlinkG() {
        for (long length : new long[]{900, 2_000, 9_000}) {
            for (long ping : new long[]{4, 30, 60, 125}) {
                assertEquals(1, inbound(ping, 5_000, 5_000 + length, Held.CLIENT, Kernel.BYTES)
                        .failures(CheckType.BLINK_G), "ping " + ping + " hold " + length);
            }
            assertEquals(1, inbound(4, 5_000, 5_000 + length, Held.CLIENT, Kernel.EMPTY).failures(CheckType.BLINK_G),
                    "empty send queue, hold " + length);
        }
    }

    /** Blink In in one fight, 1.5 s every 4 s: a failure each, confirmed by the second. */
    @Test
    void repeatedInboundHoldsAreConfirmedBlinkG() {
        long[][] holds = {{6_000, 7_500}, {10_000, 11_500}, {14_000, 15_500}, {18_000, 19_500}};
        for (long ping : new long[]{4, 30, 60, 125}) {
            LagChecks checks = inbound(ping, holds, Held.CLIENT, Kernel.BYTES, new ArrayList<>());
            assertEquals(holds.length, checks.failures(CheckType.BLINK_G), "ping " + ping);
            assertEquals(holds.length - 1, checks.violations(CheckType.BLINK_G), "ping " + ping + ", confirmed");
        }
    }

    /** A Blink in both directions: its ticks all come at once, before its first answer, more of them than a frame runs. */
    @Test
    void ticksHeldWithTheServersPacketsFailBlinkG() {
        for (long length : new long[]{800, 2_000, 3_000}) {
            for (long ping : new long[]{4, 30, 60, 125}) {
                assertEquals(1, inbound(ping, 5_000, 5_000 + length, Held.CLIENT_BOTH_WAYS, Kernel.BYTES)
                        .failures(CheckType.BLINK_G), "ping " + ping + " hold " + length);
            }
        }
        // A frame's ten ticks, and the one before it.
        assertEquals(0, inbound(4, 5_000, 5_550, Held.CLIENT_BOTH_WAYS, Kernel.BYTES).failures(CheckType.BLINK_G));
    }

    /** Each tick of chunks may keep the client's network thread busy for a tick: a new row does not hide a Blink. */
    @Test
    void chunksBeforeAHoldCountATickEach() {
        chunks = new long[]{4_600, 4_800};
        assertEquals(1, inbound(4, 5_000, 6_200, Held.CLIENT_BOTH_WAYS, Kernel.BYTES).failures(CheckType.BLINK_G), "a row");
        assertEquals(0, inbound(4, 5_000, 5_750, Held.CLIENT_BOTH_WAYS, Kernel.BYTES).failures(CheckType.BLINK_G), "a row");
        chunks = new long[]{2_800, 5_000};
        assertEquals(0, inbound(4, 5_000, 6_200, Held.CLIENT_BOTH_WAYS, Kernel.BYTES).failures(CheckType.BLINK_G), "a world");
        chunks = new long[]{1_000, 3_200};
        assertEquals(1, inbound(4, 5_000, 6_200, Held.CLIENT_BOTH_WAYS, Kernel.BYTES).failures(CheckType.BLINK_G), "long ago");
    }

    /** A 1.9+ player who stands still sends nothing for up to a second: that time does not count, the rest does. */
    @Test
    void aHoldInWhichThePlayerStandsStillFailsBlinkG() {
        List<long[]> events = new ArrayList<>();
        List<Long> came = new ArrayList<>();
        for (long t = 0; t < 20_000; t += 50) {
            came.add(t + 4);
            // From 5, 10 and 15 s on: 1.7 s, the first second of it without a tick.
            long start = Math.max(5_000, t / 5_000 * 5_000);
            events.add(new long[]{(t + 4 >= start && t + 4 < start + 1_700 ? start + 1_700 : t + 4) + 4, 2, -came.size(), t + 4});
            if (t < start || t >= start + 1_000) {
                events.add(new long[]{t + 25 + 4, 0, 0, t + 25});
            }
        }
        assertEquals(3, play(events, came, 4, Kernel.BYTES, new ArrayList<>()).failures(CheckType.BLINK_G));
    }

    /**
     * A second without a tick, long before the hold: what the answers since then allow the ticks to be late is what they
     * were late themselves, not a round trip.
     */
    @Test
    void aPauseBeforeTheHoldDoesNotHideItBlinkG() {
        List<long[]> events = new ArrayList<>();
        List<Long> came = new ArrayList<>();
        for (long t = 0; t < 20_000; t += 50) {
            came.add(t + 125);
            events.add(new long[]{(t + 125 >= 5_000 && t + 125 < 5_800 ? 5_800 : t + 125) + 125, 2, -came.size(), t + 125});
            if (t < 2_000 || t >= 3_000) {
                events.add(new long[]{t + 25 + 125, 0, 0, t + 25});
            }
        }
        assertEquals(1, play(events, came, 125, Kernel.BYTES, new ArrayList<>()).failures(CheckType.BLINK_G));
    }

    @Test
    void anOwnersMarginAllowsLongerHoldsBlinkG() {
        config = config.with(CheckType.BLINK_G, new CheckSettings(true, true, 2.5D, 0.002D, 1_000.0D));
        assertEquals(0, inbound(4, 5_000, 6_400, Held.CLIENT, Kernel.BYTES).failures(CheckType.BLINK_G));
        assertEquals(1, inbound(4, 5_000, 6_700, Held.CLIENT, Kernel.BYTES).failures(CheckType.BLINK_G));
    }

    /** The hits BlinkG refuses: from its proof (over 500 ms of ticks after it) until the client answers again. */
    @Test
    void hitsAreRefusedFromTheProofToTheReleaseBlinkG() {
        long[][] hold = {{5_000, 8_000}};
        for (long ping : new long[]{4, 60}) {
            List<Long> refused = new ArrayList<>();
            assertEquals(1, inbound(ping, hold, Held.CLIENT, Kernel.BYTES, refused).failures(CheckType.BLINK_G));
            assertTrue(refused.size() > 40, "refused in " + refused.size() + " ticks");
            assertTrue(refused.get(0) >= 5_500 && refused.get(0) <= 5_800 + 2 * ping,
                    "first refused at " + refused.get(0));
            assertTrue(refused.get(refused.size() - 1) <= 8_000 + ping,
                    "last refused at " + refused.get(refused.size() - 1));
            refused.clear();
            assertEquals(0, inbound(ping, hold, Held.NETWORK, Kernel.BYTES, refused).failures(CheckType.BLINK_G));
            assertTrue(refused.isEmpty(), "a network that lags refuses nothing: " + refused);
        }
    }

    @Test
    void downlinkLagFreezesAndShortHoldsAreNotBlinkG() {
        for (Kernel kernel : new Kernel[]{Kernel.EMPTY, Kernel.BYTES}) {
            assertEquals(0, inbound(4, 5_000, 8_000, Held.NETWORK, kernel).failures(CheckType.BLINK_G));
            assertEquals(0, inbound(4, 5_000, 8_000, Held.BOTH_WAYS, kernel).failures(CheckType.BLINK_G));
            assertEquals(0, inbound(4, 5_000, 8_000, Held.FROZEN, kernel).failures(CheckType.BLINK_G));
            // Under 500 ms beyond the floor.
            assertEquals(0, inbound(4, 5_000, 5_450, Held.CLIENT, kernel).failures(CheckType.BLINK_G));
        }
        assertEquals(0, inbound(60, 5_000, 8_000, Held.NETWORK, Kernel.BYTES).failures(CheckType.BLINK_G));
        // A floor above 400 ms: the client's own queue may never empty.
        assertEquals(0, inbound(210, 5_000, 8_000, Held.CLIENT, Kernel.BYTES).failures(CheckType.BLINK_G));
    }

    /**
     * The network behind a relay holds the server's packets, which the relay has acknowledged: far nearer than the game,
     * or 4 ms nearer, with the client's own packets waiting too (its ticks all come at once, before its first answer).
     */
    @Test
    void aRelayThatAcknowledgesForTheClientProvesNothingBlinkG() {
        assertEquals(0, inbound(60, 5_000, 8_000, Held.NETWORK, Kernel.RELAY).failures(CheckType.BLINK_G));
        assertEquals(0, inbound(125, 5_000, 8_000, Held.NETWORK, Kernel.RELAY).failures(CheckType.BLINK_G));
        assertEquals(0, inbound(7, 5_000, 8_000, Held.BOTH_WAYS, Kernel.RELAY).failures(CheckType.BLINK_G));
        assertEquals(0, inbound(35, 5_000, 8_000, Held.NETWORK, Kernel.FAR_RELAY).failures(CheckType.BLINK_G));
    }

    /**
     * A slow PC: every tick takes 50 or 90 ms, so a frame runs ten of them (the timer drops the rest) and lasts 500 or
     * 900 ms. What comes meanwhile waits for the next frame. The client's uplink always has {@code queue} ms of an upload
     * in it, which the acknowledgements pass.
     */
    @Test
    void theSlowTicksOfOneFrameAreNotBlinkG() {
        for (Kernel kernel : new Kernel[]{Kernel.EMPTY, Kernel.BYTES}) {
            for (int tick : new int[]{50, 90}) {
                for (int queue : new int[]{0, 70}) {
                    List<long[]> events = new ArrayList<>();
                    List<Long> came = new ArrayList<>();
                    for (long t = 4; t < 20_000; t += 50) {
                        came.add(t);
                        long handled = t < 3_000 ? t : 3_000 + (t - 3_000 + 10 * tick - 1) / (10 * tick) * 10 * tick;
                        events.add(new long[]{handled + queue + 4, 2, -came.size(), handled});
                    }
                    for (long t = 0; t < 20_000; t += t < 3_000 ? 50 : tick) {
                        events.add(new long[]{t + queue + 4, 0, 0, t + 1});
                    }
                    assertEquals(0, play(events, came, 4, kernel, new ArrayList<>()).failures(CheckType.BLINK_G),
                            kernel + ", ticks of " + tick + " ms, " + queue + " ms in the uplink");
                }
            }
        }
    }

    /**
     * The client's upload fills its line: ticks and answers wait 1.2 s in the queue, the bare acknowledgements do not
     * (many routers send them first). What the network held on the way down is acknowledged as soon as it comes, and the
     * ticks read until the answers get through are older.
     */
    @Test
    void ticksThatWaitInTheUplinkAreNotBlinkG() {
        for (Kernel kernel : new Kernel[]{Kernel.EMPTY, Kernel.BYTES}) {
            for (long filling : new long[]{1, 500, 1_500}) {
                List<long[]> events = new ArrayList<>();
                List<Long> came = new ArrayList<>();
                for (long t = 0; t < 20_000; t += 50) {
                    came.add(t + 4 >= 8_000 && t + 4 < 9_000 ? 9_000 : t + 4);
                    long arrived = came.get(came.size() - 1);
                    events.add(new long[]{uplink(arrived, filling), 2, -came.size(), arrived});
                    events.add(new long[]{uplink(t + 25, filling), 0, 0, t + 25});
                }
                assertEquals(0, play(events, came, 4, kernel, new ArrayList<>()).failures(CheckType.BLINK_G),
                        kernel + ", filled in " + filling + " ms");
            }
        }
    }

    /** When a packet sent at {@code t} arrives: the queue fills from 6 s on and is empty again at 12 s. */
    private static long uplink(long t, long filling) {
        long waits = t < 6_000 || t >= 12_000 ? 0 : Math.min(1_200, (t - 6_000) * 1_200 / filling);
        return Math.max(t + 4 + waits, t >= 12_000 && t < 13_200 ? 13_204 : 0);
    }

    @Test
    void uplinkStallsUnderTwoSecondsAreNotBlinkE() {
        // A segment lost again and again (fast retransmit, then 300 + 600 ms timeouts) while the rest flows.
        Wire w = probed(8, 8);
        w.varying(w.outboundHolds, 2_000, 3_000, new long[]{900, 1_200, 1_500, 1_950}, 8);
        assertEquals(0, w.run(30_000).failures(CheckType.BLINK_E));
    }

    @Test
    void aFrozenClientIsNotBlink() {
        Wire w = new Wire(8, 8);
        w.holds(w.hitches, 5_000, 8_000, 3_000, 3, false);
        LagChecks checks = w.run(30_000);
        assertEquals(0, checks.failures(CheckType.BLINK_E));
    }

    @Test
    void anOutageBothWaysIsNotBlink() {
        Wire w = new Wire(8, 8);
        w.holds(w.outboundHolds, 5_000, 8_000, 3_000, 3, false);
        w.holds(w.inboundHolds, 5_000, 8_000, 3_000, 3, false);
        LagChecks checks = w.run(30_000);
        assertEquals(0, checks.failures(CheckType.BLINK_E));
    }

    @Test
    void shortOutboundHoldsAreNotBlink() {
        // TCP retransmissions after a lost packet hold the uplink for a few hundred milliseconds.
        Wire w = new Wire(8, 8);
        w.holds(w.outboundHolds, 2_000, 1_500, 600, 15, false);
        LagChecks checks = w.run(30_000);
        assertEquals(0, checks.failures(CheckType.BLINK_E));
    }

    @Test
    void frameHitchesAreNotHolds() {
        Wire w = new Wire(8, 8);
        w.holds(w.hitches, 5_000, 1_000, 150, 20, true);
        LagChecks checks = w.run(30_000);
        assertEquals(0, checks.combatHolds(CheckType.BACKTRACK_A));
        assertEquals(0, checks.failures(CheckType.FAKELAG_A));
    }

    @Test
    void holdsWithoutFightingAreIgnored() {
        Wire w = new Wire(8, 8);
        w.holds(w.inboundHolds, 5_000, 1_000, 150, 20, false);
        w.holds(w.outboundHolds, 5_500, 1_000, 300, 20, false);
        LagChecks checks = w.run(30_000);
        assertEquals(0, checks.combatHolds(CheckType.BACKTRACK_A));
        assertEquals(0, checks.combatHolds(CheckType.FAKELAG_A));
    }

    @Test
    void slowConnectionsAreNotJudged() {
        Wire w = new Wire(60, 60);
        w.holds(w.inboundHolds, 5_000, 1_000, 150, 20, true);
        LagChecks checks = w.run(30_000);
        assertEquals(0, checks.combatHolds(CheckType.BACKTRACK_A));
    }

    @Test
    void constantLatencyIsNotAHold() {
        Wire w = new Wire(300, 8);
        w.holds(w.inboundHolds, 5_000, 1_000, 0, 20, true);
        LagChecks checks = w.run(30_000);
        assertEquals(0, checks.combatHolds(CheckType.BACKTRACK_A));
        assertEquals(0, checks.combatHolds(CheckType.FAKELAG_A));
    }

    // ---- BlinkB ----------------------------------------------------------------------------------------------------

    private static Wire probed(long upMs, long downMs) {
        Wire w = new Wire(upMs, downMs);
        w.keepAliveMs = 100;
        w.answersFirst = true;
        return w;
    }

    @Test
    void shortBlinksWhileKeepAlivesPassFailBlinkB() {
        // Vape Blink: game packets wait 300 ms, keep-alive answers come through. The probes prove the silence ~200 ms
        // into it, and the transactions are handled between the held ticks on time.
        for (long ping : new long[]{8, 60}) {
            Wire w = probed(ping, ping);
            w.holds(w.blinks, 5_000, 4_000, 300, 5, false);
            LagChecks checks = w.run(30_000);
            assertEquals(5, checks.failures(CheckType.BLINK_B), "ping " + ping);
            assertTrue(checks.violations(CheckType.BLINK_B) > 0);
        }
    }

    @Test
    void blinksProvenForASecondFailBlinkB() {
        for (long ping : new long[]{8, 60}) {
            Wire w = probed(ping, ping);
            w.holds(w.blinks, 5_000, 4_000, 1_300, 5, false);
            LagChecks checks = w.run(30_000);
            assertEquals(5, checks.failures(CheckType.BLINK_B), "ping " + ping);
            assertTrue(checks.violations(CheckType.BLINK_B) > 0);
        }
    }

    @Test
    void longBlinksAreBlinkB() {
        Wire w = probed(60, 60);
        w.holds(w.blinks, 5_000, 8_000, 3_000, 3, false);
        LagChecks checks = w.run(30_000);
        assertEquals(3, checks.failures(CheckType.BLINK_B));
    }

    @Test
    void answersThatPassAHitchAreNotBlinkB() {
        // Only the ticks wait while transactions are still answered: a Blink that passes transactions looks the same as
        // a client that answers transactions off the game thread (not vanilla) and hitches while loading chunks.
        Wire w = probed(8, 8);
        w.holds(w.tickBlinks, 5_000, 4_000, 400, 5, false);
        assertEquals(0, w.run(30_000).failures(CheckType.BLINK_B));
    }

    /** A frame of a 1.17.1 client that works for {@code work} ms, five times: how often it fails, with a chunk or not. */
    private static long busyFrames(long work, boolean chunk) {
        Wire w = probed(8, 8);
        w.protocol = Protocols.V1_17_1;
        for (long t = 12_000; t < 32_000; t += 4_000) { // any packet may be long work before (LatencyTracker.warmUpSequence)
            w.busyFrames.add(new long[]{t, t + 330, t + 330 + work, t + 298});
            w.tickBlinks.add(new long[]{t, t + 331 + work});
            if (chunk) {
                w.chunks.add(t + 290);
            }
        }
        return w.run(36_000).failures(CheckType.BLINK_B);
    }

    @Test
    void aFrameThatWorksOnAChunkIsNotBlinkB() {
        // A 1.14+ client answers what comes while it works on a frame, too: two answers a round trip apart are no proof
        // of two frames, if there was something to work on.
        assertEquals(0, busyFrames(100, true));
        assertTrue(busyFrames(100, false) >= 4);
    }

    @Test
    void aFrameThatWorksOnWhatPiledUpInAFreezeIsNotBlinkB() {
        // The real 26.4.1 game on the server's own machine: a frame answered 17 transactions in 4 ms, and the server had
        // the first answers and wrote the last transaction in between.
        for (long work = 20; work < 50; work += 5) {
            assertEquals(0, busyFrames(work, false), "work " + work);
        }
    }

    @Test
    void hitchesAreNotBlinkB() {
        // Keep-alives pass a frozen game, but it answers the transactions before its catch-up ticks.
        for (long ping : new long[]{8, 60, 150}) {
            Wire w = probed(ping, ping);
            w.holds(w.hitches, 2_000, 1_500, 300, 15, false);
            w.holds(w.hitches, 2_700, 1_500, 520, 15, false);
            assertEquals(0, w.run(30_000).failures(CheckType.BLINK_B), "ping " + ping);
        }
    }

    @Test
    void aFrozenFrameThatAnswersBeforeItsTicksIsNotBlinkB() {
        // Tabbing out froze a game for 246 ms. Its frame answered 9 transactions and then wrote its ticks; the next
        // three came in between with a keep-alive, so the next frame answered them within the burst, on time.
        for (long ping : new long[]{8, 60, 150}) {
            for (long length : new long[]{200, 250, 300, 400, 500}) {
                for (long between : new long[]{5, 15, 30, 60}) {
                    Wire w = probed(ping, ping);
                    for (int i = 0; i < 30; i++) {
                        long a = 2_000 + i * 907L;
                        w.hitches.add(new long[]{a, a + length});
                        w.slowFrames.add(new long[]{a, a + length - between, a + length});
                    }
                    assertEquals(0, w.run(30_000).failures(CheckType.BLINK_B),
                            "ping " + ping + " freeze " + length + " between " + between);
                }
            }
        }
    }

    @Test
    void aHitchFollowedByLostPacketsIsNotBlinkB() {
        // The keep-alive answered during the hitch arrives; then TCP holds everything after a lost packet.
        for (long ping : new long[]{8, 60, 150}) {
            Wire w = probed(ping, ping);
            w.holds(w.hitches, 2_000, 1_500, 200, 15, false);
            w.holds(w.outboundHolds, 2_200, 1_500, 400, 15, false);
            assertEquals(0, w.run(30_000).failures(CheckType.BLINK_B), "ping " + ping);
        }
    }

    @Test
    void lostPacketsAndOutagesAreNotBlinkB() {
        // TCP keeps order: a keep-alive answer cannot overtake the ticks held before it.
        Wire up = probed(8, 8);
        up.holds(up.outboundHolds, 2_000, 1_500, 600, 15, false);
        assertEquals(0, up.run(30_000).failures(CheckType.BLINK_B));
        Wire both = probed(80, 80);
        both.holds(both.outboundHolds, 2_000, 1_500, 600, 15, false);
        both.holds(both.inboundHolds, 2_000, 1_500, 600, 15, false);
        assertEquals(0, both.run(30_000).failures(CheckType.BLINK_B));
    }

    @Test
    void provenLongMovementQueueCannotBeACatchupFrame() {
        // Transaction replies go through during the hold; no proof depends on delayed answers in the release.
        for (long ping : new long[]{10, 100, 150}) {
            Wire w = probed(ping, ping);
            w.varying(w.tickBlinks, 5_000, 6_000, new long[]{2_400, 2_900, 2_200}, 6);
            assertTrue(w.run(45_000).violations(CheckType.BLINK_B) > 0, "ping " + ping);
        }
    }

    @Test
    void provenSilenceWithOnlyVanillaCatchupTicksIsNotBlinkB() {
        for (long ping : new long[]{10, 100, 150}) {
            Wire w = frozen(ping, true, 5_000, 6_000, new long[]{2_400, 2_900, 2_200}, 6);
            assertEquals(0, w.run(45_000).failures(CheckType.BLINK_B), "ping " + ping);
        }
    }

    @Test
    void provenHitchThenLongTcpStallKeepsEnoughTimeForTheBurst() {
        // Unlike a client queue, the TCP stall that follows the hitch can accumulate normally generated ticks.
        for (long ping : new long[]{10, 100, 150}) {
            Wire w = frozen(ping, true, 5_000, 6_000, new long[]{800}, 6);
            w.holds(w.outboundHolds, 5_800, 6_000, 2_400, 6, false);
            assertEquals(0, w.run(45_000).failures(CheckType.BLINK_B), "ping " + ping);
        }
    }

    @Test
    void ticksThatNeverComeAreNotBlinkB() {
        // Dead, or standing in a chunk the client has not loaded: no ticks, answers go on, no burst afterwards.
        Wire w = probed(8, 8);
        w.holds(w.noTicks, 2_000, 3_000, 1_200, 9, false);
        assertEquals(0, w.run(30_000).failures(CheckType.BLINK_B));
    }

    @Test
    void attacksHeldBackDuringAProvenBlinkAreHeldHits() {
        Wire w = probed(8, 8);
        w.holds(w.blinks, 5_000, 4_000, 600, 3, false);
        long[] held = new long[2];
        w.attacks.add(3_000L);
        for (int i = 0; i < 3; i++) {
            w.attacks.add(5_000L + i * 4_000 + 400);
        }
        w.run(20_000, (checks, nanos) -> held[checks.heldHit(w.ctx, nanos) ? 0 : 1]++);
        assertEquals(3, held[0]);
        assertEquals(1, held[1]);
    }

    /** It answers what waited and attacks in one frame; its network thread answered keep-alives all along. */
    @Test
    void theFirstAttacksAfterAFreezeAreNoHeldHits() {
        for (int protocol : new int[]{Protocols.V1_8, Protocols.V1_12}) {
            for (long ping : new long[]{8, 60, 150}) {
                Wire w = frozen(ping, true, 5_000, 4_000, new long[]{300, 700, 2_400}, 6);
                w.protocol = protocol;
                for (long[] hitch : w.hitches) {
                    w.attacks.add(hitch[0] + 200);
                    w.attacks.add(hitch[1] + 60);
                }
                int[] held = new int[1];
                w.run(35_000, (checks, nanos) -> held[0] += checks.heldHit(w.ctx, nanos) ? 1 : 0);
                assertEquals(0, held[0], "protocol " + protocol + ", " + ping + " ms");
            }
        }
    }

    /** A 1.9-1.21.1 player who stands still writes no tick for up to a second, and a swing then is no held one. */
    @Test
    void attacksAfterStandingStillAreNoHeldHits() {
        for (int protocol : new int[]{Protocols.V1_12, Protocols.V1_21}) {
            Wire w = probed(8, 8);
            w.protocol = protocol;
            w.holds(w.noTicks, 5_000, 4_000, 990, 3, false);
            for (int i = 0; i < 3; i++) {
                w.attacks.add(5_000L + i * 4_000 + 400);
                w.attacks.add(5_000L + i * 4_000 + 1_030);
            }
            int[] held = new int[1];
            w.run(20_000, (checks, nanos) -> held[0] += checks.heldHit(w.ctx, nanos) ? 1 : 0);
            assertEquals(0, held[0], "protocol " + protocol);
        }
        Wire blink = probed(8, 8);
        blink.protocol = Protocols.V1_12;
        blink.holds(blink.blinks, 5_000, 4_000, 1_500, 3, false);
        for (int i = 0; i < 3; i++) {
            blink.attacks.add(5_000L + i * 4_000 + 400);
        }
        int[] held = new int[1];
        blink.run(20_000, (checks, nanos) -> held[0] += checks.heldHit(blink.ctx, nanos) ? 1 : 0);
        assertEquals(3, held[0]);
    }

    @Test
    void blinksOfAFixedLengthFailBlinkF() {
        // Slinky Blink, Direction Both, 2.95 s: everything held both ways, so there is no proof and no on-time answer.
        Wire w = new Wire(20, 20);
        w.holds(w.blinks, 2_000, 4_000, 2_950, 6, false);
        w.holds(w.inboundHolds, 2_000, 4_000, 2_950, 6, false);
        LagChecks checks = w.run(30_000);
        assertEquals(5, checks.failures(CheckType.BLINK_F));
        assertTrue(checks.violations(CheckType.BLINK_F) > 0);
        assertEquals(0, checks.failures(CheckType.BLINK_B));
    }

    @Test
    void stallsWithoutTheirTicksAreNotBlinkF() {
        // A frozen or dead client does not bring the ticks of the stall afterwards.
        Wire w = new Wire(20, 20);
        w.holds(w.noTicks, 2_000, 3_000, 1_500, 9, false);
        assertEquals(0, w.run(30_000).failures(CheckType.BLINK_F));
    }

    @Test
    void shortBlinksOfAFixedLengthFailBlinkD() {
        // Slinky Blink, Direction Out, 0.5 s, restarting about every second: no keep-alive passes, so only the length.
        Wire out = new Wire(8, 8);
        out.holds(out.blinks, 2_000, 1_000, 500, 12, false);
        LagChecks checks = out.run(16_000);
        assertEquals(7, checks.failures(CheckType.BLINK_D));
        assertTrue(checks.violations(CheckType.BLINK_D) > 0);
        // Direction Both, 0.25 s: the server's packets wait too.
        Wire both = new Wire(8, 8);
        both.holds(both.blinks, 2_000, 700, 250, 12, false);
        both.holds(both.inboundHolds, 2_000, 700, 250, 12, false);
        assertEquals(7, both.run(12_000).failures(CheckType.BLINK_D));
    }

    @Test
    void lostUplinkPacketsAtLowPingAreNotBlinkD() {
        // A lossy low-ping uplink (fastbreak-legit-jump, 4 ms floor): stalls of 250-330 ms back to back, each as long
        // as its retransmission took.
        long[] lengths = {247, 259, 262, 284, 296, 301, 287, 325, 297, 323, 270, 312};
        Wire w = new Wire(4, 4);
        w.varying(w.outboundHolds, 2_000, 600, lengths, 12);
        assertEquals(0, w.run(12_000).failures(CheckType.BLINK_D));
    }

    @Test
    void lostUplinkPacketsBehindARoundTripAreNotBlinkD() {
        // 60 ms: a lost packet comes again after three later ones and a round trip, 210-260 ms after the last tick,
        // as often as the line loses one. A Blink longer than that is judged as near the server.
        Wire lossy = new Wire(30, 30);
        lossy.holds(lossy.outboundHolds, 2_000, 800, 230, 20, false);
        assertEquals(0, lossy.run(20_000).failures(CheckType.BLINK_D));
        Wire blink = new Wire(30, 30);
        blink.holds(blink.blinks, 2_000, 1_000, 400, 12, false);
        assertEquals(7, blink.run(16_000).failures(CheckType.BLINK_D));
    }

    @Test
    void repeatedTimeoutsOnASlowConnectionAreNotBlinkD() {
        // Clumsy lag 150 ms with drops: retransmission timeouts of ~400 ms repeat to a few ms, but the floor is high.
        Wire w = new Wire(90, 90);
        w.holds(w.outboundHolds, 2_000, 1_000, 400, 15, false);
        assertEquals(0, w.run(20_000).failures(CheckType.BLINK_D));
    }

    @Test
    void shortStallsOfOneLengthWithPlayBetweenAreNotBlinkD() {
        // Under 500 ms a lost uplink segment can stall as long: only a back-to-back chain counts.
        Wire w = new Wire(8, 8);
        w.holds(w.outboundHolds, 2_000, 4_000, 400, 8, false);
        assertEquals(0, w.run(36_000).failures(CheckType.BLINK_D));
    }

    @Test
    void spacedHoldsOfHalfASecondOrMoreFailBlinkD() {
        // Blink 0.6 s every 4 s (replay simulator, sim-blink-600): 3.4 s of play between holds breaks the chain.
        Wire w = new Wire(8, 8);
        w.holds(w.outboundHolds, 2_000, 4_000, 600, 12, false);
        assertEquals(7, w.run(52_000).failures(CheckType.BLINK_D));
    }

    @Test
    void longEqualHoldsOnASlowLineFailBlinkD() {
        // Both ways, so no answer is on time (no BlinkF run), under BlinkF's minimum at this floor (1000 ms), always the
        // same length: longer than one lost packet makes a stall, and doubled timeouts do not repeat to 8 ms.
        Wire w = new Wire(90, 90);
        w.holds(w.outboundHolds, 2_000, 4_000, 700, 12, false);
        w.holds(w.inboundHolds, 2_000, 4_000, 700, 12, false);
        LagChecks checks = w.run(52_000);
        assertEquals(7, checks.failures(CheckType.BLINK_D));
        assertEquals(0, checks.failures(CheckType.BLINK_F));
    }

    @Test
    void repeatedDoubleLossesOnASlowLineAreNotBlinkD() {
        // 10 % loss on a steady 180 ms round trip: a segment lost twice stalls for the same 700 ms every time, between as
        // many stalls of one loss.
        Wire w = new Wire(90, 90);
        w.varying(w.outboundHolds, 2_000, 1_500, new long[]{430, 700, 470, 700, 450, 410, 700}, 60);
        assertEquals(0, w.run(93_000).failures(CheckType.BLINK_D));
    }

    @Test
    void spacedLongStallsOfVaryingLengthAreNotBlinkD() {
        // Doubled retransmission timeouts at a low floor: long stalls, but their length follows the losses.
        long[] lengths = {520, 610, 580, 700, 545, 655, 590, 630, 560, 680, 600, 640};
        Wire w = new Wire(8, 8);
        w.varying(w.outboundHolds, 2_000, 4_000, lengths, 12);
        assertEquals(0, w.run(52_000).failures(CheckType.BLINK_D));
    }

    // ---- FakeLagC --------------------------------------------------------------------------------------------------

    @Test
    void holdsThatLetKeepAlivesThroughFailFakeLagC() {
        // Vape FakeLag/Blink: game packets wait, keep-alive answers pass. The server's keep-alive every 2 s overtakes
        // the transaction written just before it, and the 20 ticks held since 1 s before arrive before its answer.
        for (long ping : new long[]{8, 60, 150}) {
            Wire w = new Wire(ping, ping);
            w.keepAliveMs = 2_000;
            w.answersFirst = true;
            w.holds(w.blinks, 1_000, 2_000, 1_600, 10, false);
            LagChecks checks = w.run(22_000);
            assertEquals(10, checks.failures(CheckType.FAKELAG_C), "ping " + ping);
            assertTrue(checks.violations(CheckType.FAKELAG_C) > 0);
        }
    }

    @Test
    void lostPacketsHitchesAndInboundHoldsAreNotFakeLagC() {
        // TCP keeps order (a keep-alive answer cannot overtake what was written before it); a frozen game answers the
        // transaction before its catch-up ticks; an inbound hold delays the keep-alive as much as the transaction.
        for (long ping : new long[]{8, 60, 150}) {
            for (boolean answersFirst : new boolean[]{true, false}) {
                Wire up = new Wire(ping, ping);
                up.keepAliveMs = 100;
                up.answersFirst = answersFirst;
                up.holds(up.outboundHolds, 2_000, 1_500, 600, 15, false);
                up.holds(up.inboundHolds, 2_700, 1_500, 300, 15, false);
                assertEquals(0, up.run(30_000).failures(CheckType.FAKELAG_C), "ping " + ping);
                Wire hitch = new Wire(ping, ping);
                hitch.keepAliveMs = 100;
                hitch.answersFirst = answersFirst;
                hitch.holds(hitch.hitches, 2_000, 1_500, 480, 15, false);
                assertEquals(0, hitch.run(30_000).failures(CheckType.FAKELAG_C), "ping " + ping);
            }
        }
    }

    /**
     * A vanilla 1.8.9 game that freezes (window dragged on Windows, tabbed out to something heavy, a GC pause) or is
     * minimized for a while: its network thread still answers keep-alives, the transactions wait for the next frame and
     * are answered before that frame's ticks, and the frame catches up at most 10 ticks (the rest are skipped).
     */
    private static Wire frozen(long ping, boolean answersFirst, long fromMs, long everyMs, long[] lengthsMs, int count) {
        Wire w = new Wire(ping, ping);
        w.keepAliveMs = 100;
        w.answersFirst = answersFirst;
        for (int i = 0; i < count; i++) {
            long a = fromMs + i * everyMs;
            long end = a + lengthsMs[i % lengthsMs.length];
            w.hitches.add(new long[]{a, end});
            long lastTick = end - 1 - Math.floorMod(end - 1 - 25, 50); // ticks are written at 25 + 50k ms
            long tenthLast = lastTick - 9 * 50;
            if (tenthLast > a) {
                w.noTicks.add(new long[]{a, tenthLast}); // only the last 10 ticks are caught up
            }
        }
        return w;
    }

    @Test
    void tabbingOutOrFreezingIsNotBlink() {
        CheckType[] blinks = {CheckType.BLINK_B, CheckType.BLINK_D,
            CheckType.BLINK_E, CheckType.BLINK_F, CheckType.FAKELAG_C};
        long[][] cases = {
            {300}, {520}, {800}, {1_500}, {3_000}, {8_000}, {20_000},
            {240, 310, 420, 275, 505, 360, 290, 450}, // short hitches back to back (chunk loading, bad PC)
        };
        for (long ping : new long[]{8, 60, 150}) {
            for (boolean answersFirst : new boolean[]{true, false}) {
                for (long[] lengths : cases) {
                    // Each length 8 times in a row with little play between (the worst case for BlinkD).
                    long every = Math.max(lengths[0], 505) + 900;
                    Wire w = frozen(ping, answersFirst, 2_000, every, lengths, 8);
                    LagChecks checks = w.run(2_000 + 8 * every + 3_000);
                    for (CheckType t : blinks) {
                        if (t == CheckType.FAKELAG_C && !answersFirst) {
                            // FakeLagC relies on the vanilla order (a frame answers before its ticks).
                            continue;
                        }
                        assertEquals(0, checks.failures(t), t.id() + " ping " + ping + " freeze " + lengths[0]
                                + " ms" + (lengths.length > 1 ? " (varied)" : ""));
                    }
                }
            }
        }
    }

    @Test
    void aLowFrameRateWhileUnfocusedIsNotBlink() {
        // A client capped to a few frames per second while tabbed out (Lunar/OptiFine "unfocused FPS"): every frame
        // answers what it received, then catches up its ticks, at a steady interval.
        for (long ping : new long[]{8, 60}) {
            for (long frameMs : new long[]{210, 250, 333, 500, 900}) {
                Wire w = frozen(ping, true, 2_000, frameMs, new long[]{frameMs}, (int) (20_000 / frameMs));
                LagChecks checks = w.run(25_000);
                for (CheckType t : new CheckType[]{CheckType.BLINK_B, CheckType.BLINK_D, CheckType.BLINK_E, CheckType.BLINK_F, CheckType.FAKELAG_C}) {
                    assertEquals(0, checks.failures(t), t.id() + " ping " + ping + " frame " + frameMs + " ms");
                }
            }
        }
    }
}

