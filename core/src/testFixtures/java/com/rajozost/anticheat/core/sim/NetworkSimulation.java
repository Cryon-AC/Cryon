package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.util.Stamps;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.SplittableRandom;

/**
 * Millisecond-stepped simulation of one 1.8.9 client on a real network, for the lag checks: what the server sees of a
 * legit player on a bad connection, and of a lag cheat. Deterministic for a seed.
 *
 * <h2>Client (vanilla 1.8.9)</h2>
 * Game frames at the configured frame rate; at the start of each frame the client handles every packet that arrived
 * (an own transaction is answered there), then runs the ticks that are due (at most 10 per frame, the rest is
 * dropped, as {@code net.minecraft.util.Timer}). Each tick writes its attack (swing, then use entity) and its flying
 * packet. Keep-alives are answered on the network thread as they arrive.
 *
 * <h2>Server</h2>
 * One own transaction per tick, the plugin's keep-alive every 250 ms (FakeLagC) and every 100 ms while no flying
 * packet came for 100 ms (BlinkB's probes), the vanilla keep-alive every 2 s, and knockback ({@code S12}) on the player
 * while fighting.
 *
 * <h2>Links</h2>
 * Each direction is one TCP stream: packets arrive in the order they were written. A packet takes the base delay plus
 * jitter; a lost one is resent after the retransmission timeout (at least 200 ms, doubling while losses repeat), and
 * everything behind it waits (head-of-line blocking). Bursts hold a direction for a while and release it at once (Wi-Fi
 * power save, a busy access point, a moving phone). A cheat adds its own holds on top, see {@link Cheat}.
 *
 * <h2>1.9+ clients ({@link Config#protocol}, through ViaVersion)</h2>
 * Each tick decides its movement packet as {@code LocalPlayer.sendPosition} does: a position when the player moved more
 * than the release's threshold from the last one sent or 20 ticks after it, a rotation when it turned, a status-only
 * packet when only onGround changed, nothing otherwise (1.9-1.21.1 skip idle ticks). With {@link Config#stepping} the
 * player stands still and does not turn for {@link Config#idleShare} of its 1-4 s spans (never while it aims at a
 * moving target) and steps 0.05 blocks to and fro in the rest (also a 1.8 client, for comparisons). ViaVersion's
 * idle task ({@link Config#viaFiller}) fills ticks without a movement packet on the server's side, on its own 50 ms
 * clock; 1.21.2+ with ViaVersion 5.13 ({@link Config#tickEnd}) end every tick with one. The attack comes before its
 * swing. 1.19.4+ defer a keep-alive answer while the game has been frozen in {@code glfwPollEvents} for over 200 ms
 * (a dragged window, {@link Config#freezes}) to the first tick after it ({@code sendWhen}, {@code isFrozenAtPollEvents}).
 */
public final class NetworkSimulation {

    /** One direction of the connection. */
    public static final class Link {
        public double baseMs = 10;
        public double jitterMs = 3;
        public double loss;
        /**
         * A lost packet comes again when TCP sends it again: once the sender hears that three later packets arrived, or
         * one of them and a round trip and a quarter have passed (Linux), else after its timeout. So a loss costs a
         * round trip if more was written behind it in the same tick, and up to a tick more if not. Off: a round trip and
         * 40-160 ms, whatever else is sent.
         */
        public boolean tcp;
        /** With {@link #tcp}: what is written in the same ms is one packet (a proxy that flushes once per tick). */
        public boolean oneSegment;
        /** With {@link #tcp}: only three later packets or the timeout send a lost one again (a sender without RACK). */
        public boolean duplicatesOnly;
        /** Bursts per second, each holding this direction for burstMinMs to burstMaxMs. */
        public double burstsPerSecond;
        public double burstMinMs = 100;
        public double burstMaxMs = 400;
        /** If set, bursts happen only inside these [from, to) ms windows. */
        public long[][] burstWindows;
        /** If above 0, burst lengths are whole multiples (1-3) of this, +-5 ms (Wi-Fi power save: beacon interval). */
        public long burstQuantumMs;
        /** If above 0, up to this much comes on top of baseMs, in straight lines to a new share every driftEveryMs. */
        public double driftMs;
        public long driftEveryMs = 15_000;
        private double driftFrom;
        private double driftTo;
        private long driftStart;

        /**
         * A stream on the same line comes in chunks: every {@code shareEveryMs} one of about {@code shareOnMs} fills the
         * router's queue to this depth (ms) within {@code shareRampMs}, and it empties when the chunk ends.
         */
        public double shareDepthMs;
        public long shareEveryMs = 4_000;
        public double shareOnMs = 1_000;
        public double shareRampMs = 60;
        /** The part of the depth that the stream's own window lets go and fills again every 0.7 s. */
        public double shareSaw;
        /** No stream before this. */
        public long shareFromMs;

        private double share(long t) {
            if (t < shareFromMs) {
                return 0.0D;
            }
            long chunk = t / shareEveryMs;
            double on = shareOnMs * (0.8D + 0.4D * new Random(chunk * 7919L + (long) (shareDepthMs * 31)).nextDouble());
            double since = t - chunk * shareEveryMs;
            double at = Math.min(since, on);
            double level = Math.min(1.0D, at / shareRampMs) * shareDepthMs
                    * (1.0D - shareSaw + shareSaw * (at % 700.0D) / 700.0D);
            return since <= on ? level : Math.max(0.0D, level - (since - on));
        }

        /** What the drift adds at {@code t}, which never goes back. */
        private double drift(long t, Random random) {
            while (t - driftStart >= driftEveryMs) {
                driftStart += driftEveryMs;
                driftFrom = driftTo;
                driftTo = random.nextDouble() * driftMs;
            }
            return driftFrom + (driftTo - driftFrom) * (t - driftStart) / driftEveryMs;
        }
    }

    /** What the client does to its own connection. */
    public enum Cheat {
        NONE,
        /** Holds every incoming packet for {@code cheatMs} while fighting (Backtrack). */
        BACKTRACK,
        /** Holds incoming packets from a hit until the next hit, at most {@code cheatMs} (india's Backtrack). */
        BACKTRACK_ON_HIT,
        /** Holds its own packets while fighting and flushes them every {@code cheatMs} (FakeLag, LagRange). */
        FAKELAG,
        /** Holds its own packets except keep-alive answers for {@code cheatMs}, every few seconds (Blink). */
        BLINK,
        /** Delays every own packet by {@code cheatMs} from the start (constant FakeLag): plain ping, not detectable. */
        CONSTANT_DELAY,
        /**
         * Backtrack that only holds when it pays (LiquidBounce nextgen defaults): after an own attack, with
         * {@code cheatChance} per attack, while the target is 1-3 blocks from the eye (and 500 ms after), incoming
         * packets are held for a delay drawn from [{@code cheatMinMs}, {@code cheatMs}] per hold; a target update that
         * would show the target closer flushes everything. Holds for 1 s after the last attack.
         */
        SMART_BACKTRACK,
        /**
         * FakeLag with a random hold (LiquidBounce nextgen defaults): every own packet while fighting is held until the
         * oldest is [{@code cheatMinMs}, {@code cheatMs}] old, drawn anew per hold; an own attack flushes and pauses
         * holding for {@code recoilMs}. Keep-alive and transaction answers are held too.
         */
        RANDOM_FAKELAG,
        /**
         * LagRange: while the target comes closer and will be in reach within a hold drawn from [{@code cheatMinMs},
         * {@code cheatMs}], every own packet is held; all of them go out in the tick the target is in reach, before its
         * attack, or when the oldest is as old as the hold. No holding for {@code recoilMs} after. With
         * {@code lagRangeFreezes} the game thread sleeps for the hold instead, and vanilla catches up.
         */
        LAG_RANGE,
        /** Holds incoming keep-alives and transactions for {@code cheatMs}, everything else passes (PingSpoof). */
        PINGSPOOF,
        /** Holds only incoming keep-alives for {@code cheatMs} (PingSpoof "PingOnly"). */
        PINGSPOOF_KEEPALIVE,
        /**
         * Holds only incoming transactions for {@code cheatMs}, keep-alives and everything else pass (a ping spoof
         * that delays {@code C0F} only, PingSpoofG). Released from a timer, or with {@code cheatOnTick} only in a
         * frame that runs a tick (a queue the cheat flushes in its tick event).
         */
        TRANSACTION_DELAY,
        /** Drops one transaction answer every {@code cheatMs}, from 10 s on; 0: every one. */
        TRANSACTION_DROP,
        /** Drops every keep-alive answer from 10 s on. */
        KEEPALIVE_DROP,
        /** Timer that alternates {@code pulseSlowTicks} ticks at {@code pulseSlow} with {@code pulseFastTicks} at
         * {@code pulseFast} (Timer Pulse). */
        TIMER_PULSE,
        /**
         * TickBase by timer (LiquidBounce nextgen "Timer"): charges at 0.9x while fighting out of reach up to 3 ticks of
         * balance, then spends them at 5x when the target comes into reach, and attacks.
         */
        TICKBASE_CHARGE,
        /** TickBase "Past" (FDPClient): skips {@code tickShift} ticks when the target comes into reach, then runs them at
         * once and attacks. */
        TICKBASE_PAST,
        /** TickBase "Future" (FDPClient): runs {@code tickShift} extra ticks at once when the target comes into reach and
         * attacks, then skips as many. */
        TICKBASE_FUTURE,
        /** TimerRange (FDPClient "Modern"): every 30-60 ticks in a fight, 2 ticks normal, 3 at 0.45x, 5 at 1.5x. */
        TIMER_RANGE,
        /**
         * Backtrack that holds only the target's own movement packets (OpenMyau/Raven "BackTrack"): transactions,
         * keep-alives and everything else pass at once, so the client's answers show no hold. Within 1 s of an own
         * attack, a target update that would show the target farther than it is shown is held (the first held one at
         * most {@code cheatMs}); one that would show it closer flushes the held ones.
         */
        SELECTIVE_BACKTRACK,
        /**
         * Backtrack that starts every hold with a target update and lets everything through {@code cheatMs} after it:
         * the update and the transaction behind it are held together, so the answers fit the view, while the
         * transactions written before an update keep the connection's own round trip (below 100 ms at least every
         * other tick's). Within 1 s of an own attack.
         */
        SPLIT_BACKTRACK,
        /**
         * Backtrack that lets everything through once every {@code pulseEveryMs} while fighting, so the fastest answer
         * of every second is the connection's own.
         */
        PULSE_BACKTRACK,
        /**
         * Backtrack that catches up right before its own hits: every incoming packet is held at most {@code cheatMs}
         * while fighting, and all of them are handled (and answered) in the tick of an attack just before it is sent.
         * The hit is still aimed at the old view, which only moves on at the end of the tick, while no answer is
         * outstanding any more.
         */
        FLUSH_ON_HIT,
        /**
         * AutoBlock: the player hits and puts the sword up in the same tick, lets it down after {@code upTicksMin}-
         * {@code upTicksMax} ticks and hits again {@code downTicks} ticks later. From {@code cheatChance} of the
         * releases on, every own packet waits until the sword is up again, {@code cheatMs} at most: the server sees a
         * block that hardly ever ends.
         */
        AUTOBLOCK
    }

    /** How the client decides to attack while fighting and in reach. */
    public enum Clicker {
        /** {@code attackChance} per tick; the clicks of the ticks a frame catches up are all in its first. */
        CHANCE,
        /**
         * LiquidBounce nextgen clicker ("Human"): log-normal press intervals (sigma 0.45) around a CPS drawn per combo
         * from [{@code cpsMin}, {@code cpsMax}], at most 2 per tick.
         */
        LOGNORMAL,
        /** A fixed delay of {@code 1000 / cpsMin} ms with uniform jitter of {@code clickJitterMs} either way. */
        FIXED,
        /** Uniform random delays between {@code 1000 / cpsMax} and {@code 1000 / cpsMin} ms (bounded randomisation). */
        BOUNDED,
        /**
         * BOUNDED plus, with {@code dropChance}, a drop of {@code dropMinMs}-{@code dropMaxMs} ms added to the delay
         * ("drops").
         */
        DROP,
        /**
         * A clicker built to look human: log-normal delays ({@code clickSigma}) around a CPS drawn per combo from
         * [{@code cpsMin}, {@code cpsMax}] that drifts from click to click, a hesitation of an exponential
         * {@code hesitationMs} on {@code hesitationChance} of the clicks, at most 2 per tick. It runs in the client, so
         * it sees the ticks: a run of single clicks in consecutive ticks ends after a cap drawn per run from
         * {@code runCapMin}-{@code runCapMax} ticks (the click waits one tick), under AutoClickerI's run.
         */
        HUMANIZED,
        /**
         * Recorded hand clicks played back: {@code playbackTicks} (the tick of each recorded click, -1 between
         * recordings) get a random point within their tick and run {@code playbackSpeed} times as fast, looped.
         */
        PLAYBACK,
        /**
         * Butterfly emulation: strokes every {@code 2000 / cpsMin} ms (normal spread {@code clickSigma} of the period),
         * each a press of one finger and, {@code pairMs} later (30 % spread), of the other; at most 3 per tick.
         */
        BUTTERFLY,
        /**
         * Drag-click emulation: drags of {@code dragMs} at {@code dragCps} (25 % spread per click, up to 4 per tick)
         * with gaps of 0.5-1.5 x {@code dragGapMs} between them.
         */
        DRAG,
        /**
         * Burst and pause: BOUNDED delays, switched on for {@code burstOnMs} and off for 0.5-1.5 x {@code burstOffMs}
         * in turn (a clicker held for a combo, released between combos).
         */
        BURST,
        /**
         * A clicker in the client that draws whole tick gaps: 0 (another click in the same tick) with
         * {@code tickP0}, 2 with {@code tickP2}, 3 plus a geometric tail (mean {@code tickTailMean} more) with
         * {@code tickPTail}, otherwise 1; a run of single clicks in consecutive ticks ends after a cap drawn per run from
         * {@code runCapMin}-{@code runCapMax} ticks (0 or 2 instead of 1). The best a program can do against per-window
         * statistics at tick resolution. With {@code tickCap20}/{@code tickCap60} it never clicks more than that in any
         * 20 or 60 ticks (a CPS limiter under AutoClickerA).
         */
        TICKS,
        /**
         * Not a clicker: a legit player's hand fitted to a corpus trace ({@code humanClicks}, {@link HumanClicks}),
         * clicking for the whole fight; fatigue recovers between combos.
         */
        HUMAN
    }

    public static final class Config {
        public long seed = 1;
        public long durationMs = 120_000;
        public Link down = new Link();
        public Link up = new Link();
        public double fps = 60;
        /** The frame rate while fighting (a weak PC with players, particles and hits to draw); 0: {@link #fps}. */
        public double fightFps;
        /** While fighting: this many frames per second take {@link #longFrameMinMs}-{@link #longFrameMaxMs} ms (stutter). */
        public double longFramesPerSecond;
        public long longFrameMinMs = 50;
        public long longFrameMaxMs = 100;
        /** The frame after a tick that hits takes this much longer (its particles and sounds), 0.5-1.5x of it at random. */
        public double hitFrameMs;
        /** The same for the frame that shows the server's answer to the hit (its sound and velocity), a ping later. */
        public double hitAnswerFrameMs;
        /**
         * While fighting: how long the client works on each of a frame's ticks (a weak PC). The frame's answers leave
         * before the first, a tick's flying packet {@link #tickSendShare} into that tick. A hand that block-hits
         * ({@link #blockUpMs}) clicks and lets go at its start: {@code Minecraft.runTick} reads the mouse before the world.
         */
        public double tickCostMs;
        public double tickSendShare = 0.3;
        /** A frame takes its ticks' time and its own (one thread does both), instead of the longer of the two. */
        public boolean drawsAfterTicks;
        /** Transactions the server writes each tick: Cryon also brackets the moves and velocities it must date. */
        public int transactions = 1;
        /**
         * Frames on a fixed schedule ({@code Display.sync}: a frame cap, e.g. an unfocused FPS limit while tabbed out),
         * exactly every frame interval instead of 0.8-1.2x of it at random. At 20, 10 or 40 fps the frames are locked
         * to the server's 50 ms ticks: every transaction waits the same part of a frame.
         */
        public boolean steadyFrames;
        /** Frames differ from the interval by up to this share, unless {@link #steadyFrames}. */
        public double frameJitter = 0.2;
        /** TRANSACTION_DELAY and SMART_BACKTRACK: release held packets only in a frame that runs a tick. */
        public boolean cheatOnTick;
        /** Windows [from, to) ms with this frame interval instead (tabbed out, a slow PC). */
        public long[][] slowFrames = new long[0][];
        public long slowFrameMs = 250;
        /** Those frames are {@link #steadyFrames}, the others not: a client that caps the window in the background. */
        public boolean slowSteady;
        /** Windows [from, to) ms without frames (a freeze: window dragged, GC pause, loading). */
        public long[][] freezes = new long[0][];
        /**
         * {@link #freezes} and {@link #tickFreezes} stop the whole process, its network thread too (a garbage collection, a
         * busy computer): the next frame begins while that thread still reads what came meanwhile, and answers only as much
         * as it has read, often nothing.
         */
        public boolean freezesReader;
        /** Windows [from, to) ms in which a tick that begins stands still until {@code to} (loading, a GC pause). */
        public long[][] tickFreezes = new long[0][];
        /** Fights: [from, to) ms. Outside them the player walks around alone. */
        public long[][] fights = {{20_000, 45_000}, {65_000, 90_000}, {105_000, 115_000}};
        /** Chance per tick of an attack while fighting. */
        public double attackChance = 0.35;
        /**
         * Above 0: {@link #clicker} is a 1.9+ player who waits for the attack cooldown instead: the first tick in reach
         * at least this many ticks (a sword 13, an axe 20-25) and 0 to {@link #cooldownLateTicks} more after its last
         * attack.
         */
        public int cooldownTicks;
        public int cooldownLateTicks = 3;
        /** SMART_BACKTRACK, SELECTIVE_BACKTRACK: holds for this long after the last own attack. */
        public long cheatAfterAttackMs = 1_000;
        /** Knockback taken while fighting, per second. */
        public double knockbackPerSecond = 2;
        /**
         * The client moves by the knockback's vertical part ({@code S12} y 3000, 0.375 blocks per tick) from the first
         * tick after its frame handled it: it rises and falls back to the floor at y 64 with vanilla gravity and drag
         * (x and z stay). Off, it stands still at y 64.
         */
        public boolean knockbackMoves;
        /**
         * Above 0 a proxy that ends the client's TCP connection stands this far (ms one way) in front of the server
         * (TCPShield, HAProxy, BungeeCord): the links are the client's leg up to it, and a packet lost there is sent
         * again by the proxy, or to it, which takes that leg's round trip and not the whole one.
         */
        public double proxyMs;
        /** With {@link #proxyMs}: the server knows that there is a proxy ... */
        public boolean proxyTold = true;
        /** ... and its kernel tells the way to it, once a second (Linux). */
        public boolean proxyKnown = true;
        /** What acknowledgements that wait for a packet to go with add to that way after the first second (ms). */
        public int proxyAckMs = 20;
        public Cheat cheat = Cheat.NONE;
        public long cheatMs = 100;
        /** BACKTRACK: it holds on for this long after a fight. */
        public long cheatAfterMs;
        /** BACKTRACK: above 0 the hold is drawn anew from [cheatMinMs, cheatMs] this often. */
        public long cheatRedrawMs;
        /** BLINK: a blink starts this often (ms). */
        public long blinkEveryMs = 4_000;
        /** BLINK: hold the keep-alive answers too; off, they pass ahead of the held packets. */
        public boolean blinkHoldsKeepAlives;
        /** BLINK: the transaction answers pass too, only the client's own packets are held (LiquidBounce, Rise). */
        public boolean blinkPassesAnswers;
        /** BLINK: the held packets leave this many flying packets per 50 ms after the blink (0: all at once). */
        public int blinkDrain;
        /** BLINK: the server's packets wait for the end of the blink too (a Blink both ways, a lag switch that cuts the line). */
        public boolean blinkHoldsIncoming;
        /** BLINK: only blinks that start in a fight (a lag switch pressed in combat). */
        public boolean blinkInFights;
        /** BLINK: only every third blink lasts its (drawn) length, the two between are this much shorter. */
        public long blinkMixMs;
        /** Added to every event time (nanos), to run the simulation right before a recorded trace. */
        public long offsetNanos;
        /** Leave out the join and spawn packets (the trace that follows has its own). */
        public boolean noSetup;
        /**
         * The target strafes sideways in front of the player (server moves every 2 ticks, as the 1.8 entity tracker
         * sends players), and the client aims at where it shows the target (1.8.9 interpolation, 3 increments) and
         * only attacks while that is within reach. Off: the target stands still and the client looks straight ahead.
         */
        public boolean movingTarget;
        /** PULSE_BACKTRACK: how often, and for how long, everything passes at once. */
        public long pulseEveryMs = 1_000;
        public long pulseOpenMs = 50;
        /** movingTarget: a transaction right after every target update, as the platform writes one. */
        public boolean postTransaction;
        /** movingTarget: distance from the player's feet to the target's feet along z. */
        public double targetDistance = 2.6;
        /** movingTarget: blocks per tick (sprinting 0.28). */
        public double strafeSpeed = 0.28;
        /** movingTarget: the target turns around this far from the centre line. */
        public double strafeHalfWidth = 2.0;
        /** Client game speed (Timer): ticks run every {@code 50 / timerSpeed} ms. 1.0 is vanilla. */
        public double timerSpeed = 1.0D;
        /** Random holds (and the length of each BLINK): the shortest (0: always {@code cheatMs}). */
        public long cheatMinMs;
        /** SMART_BACKTRACK: chance per attack that the next hold happens. */
        public double cheatChance = 1.0D;
        /** RANDOM_FAKELAG: no holding this long after an own attack. */
        public long recoilMs = 250;
        /** LAG_RANGE: the game thread sleeps for the hold (no frames) instead of queueing its packets. */
        public boolean lagRangeFreezes;
        /** LAG_RANGE: attack in the first tick with the target in reach (an aura, a triggerbot), not with the next click. */
        public boolean lagRangeHits;
        /** TIMER_PULSE. */
        public double pulseSlow = 0.5D;
        public int pulseSlowTicks = 20;
        public double pulseFast = 2.0D;
        public int pulseFastTicks = 20;
        /** TICKBASE_PAST / TICKBASE_FUTURE: ticks shifted per use, at most once per {@code tickShiftCooldownMs}. */
        public int tickShift = 4;
        public long tickShiftCooldownMs = 500;
        /** TICKBASE_PAST: the game speed at which the skipped ticks are made up; 0 runs them all in one frame. */
        public double tickShiftCatchUp;
        /** TICKBASE_PAST: ticks skipped on top of {@code tickShift} and never made up (LiquidBounce PauseAfterTick). */
        public int tickShiftLost;
        public Clicker clicker = Clicker.CHANCE;
        public double cpsMin = 11;
        public double cpsMax = 14;
        /** FIXED clicker: jitter either way around the delay, ms. */
        public double clickJitterMs = 10;
        /** DROP clicker: chance of a drop per click, and its bounds (ms). */
        public double dropChance = 0.15D;
        public double dropMinMs = 70;
        public double dropMaxMs = 110;
        /** LOGNORMAL clicker: spread of the log-normal press intervals. */
        public double clickSigma = 0.45D;
        /** HUMANIZED clicker: share of clicks with a hesitation, its mean (exponential), the run cap per run (ticks). */
        public double hesitationChance = 0.05D;
        public double hesitationMs = 100;
        public int runCapMin = 5;
        public int runCapMax = 9;
        /** PLAYBACK clicker: the recorded click ticks (-1 between recordings) and the playback speed. */
        public int[] playbackTicks = new int[0];
        public double playbackSpeed = 1.0D;
        /** BUTTERFLY clicker: ms from one finger's press to the other's. */
        public double pairMs = 25;
        /** DRAG clicker. */
        public double dragCps = 30;
        public double dragMs = 800;
        public double dragGapMs = 600;
        /** BURST clicker. */
        public double burstOnMs = 3000;
        public double burstOffMs = 3000;
        /** TICKS clicker: shares of 0-, 2- and 3+-tick gaps (the rest 1), and the tail's mean beyond 3 ticks. */
        public double tickP0 = 0.05D;
        public double tickP2 = 0.3D;
        public double tickPTail = 0.05D;
        public double tickTailMean = 1.5D;
        /** TICKS clicker: most clicks in any 20 ticks and in any 60 (a CPS limiter under AutoClickerA), 0 for none. */
        public int tickCap20;
        public int tickCap60;
        /** A clicker's share of clicks that land on the ground ({@code C0A}, START, and ABORT: the button is up). */
        public double groundShare;
        /**
         * A clicker that blocks with its sword after this share of its clicks, until the next tick: there vanilla lets
         * go of the item and throws the presses away ({@code runTick}, {@code isUsingItem}).
         */
        public double blockShare;
        /**
         * Above 0: the player blocks between the hits by hand (block-hitting) in place of the {@code clicker}. A left
         * click, the right button down up to 40 ms later and up again after this long, the next click
         * {@link #blockDownMs} after that (both log-normal, spread {@link #blockSigma}). The first tick of a frame
         * reads the frame's mouse events, and a click while the sword is still up is lost ({@code Minecraft.runTick}).
         */
        public double blockUpMs;
        public double blockDownMs = 110;
        public double blockSigma = 0.3D;
        /** AUTOBLOCK: ticks the sword stays up (uniform), and from its release to the next hit. */
        public int upTicksMin = 1;
        public int upTicksMax = 4;
        public int downTicks = 1;
        /** AUTOBLOCK: the ticks with the sword up wait for the next block too, not only those from the release on. */
        public boolean holdsBlock;
        /** HUMAN clicker: the fitted player ({@link HumanClicks#CORPUS}). */
        public HumanClicks.Skill humanClicks = HumanClicks.CORPUS[0];
        /** Server lag: ms per server tick (50: 20 TPS). */
        public double serverTickMs = 50;
        /** Server lag: windows [from, to) ms in which the main thread is stalled (GC, a slow tick): no server writes. */
        public long[][] serverStalls = new long[0][];
        /** Server lag: after a stall the missed ticks run back to back, one per ms (Paper's catch-up). */
        public boolean serverCatchUp;
        /** 1.20.3+: the server's {@code /tick rate} ({@link #tickRate(float)}). */
        private float tickRate = 20.0F;
        /** movingTarget: the client attacks while the shown box is nearer than this (vanilla needs below 3.0). */
        public double attackReach = 2.9D;
        /** The target is a mob of this {@code MobSizes} type (spawned with {@code S0F}); -1: a player. */
        public int mobType = -1;
        /**
         * Above 0: whenever the client has sent no attack for this long, it attacks an entity id the server never
         * spawned (the server ignores it). A cheat's trick to look like it is always fighting, so the lag checks never
         * learn a calm baseline.
         */
        public long fillerAttackMs;
        /**
         * A second player (id 8) stands and moves exactly where the target does, and every other attack goes to it: a
         * fight against two opponents, as far as which id each hit names (the client's view and aim stay the target's).
         */
        public boolean twinTarget;
        /**
         * Blocks around the fight, {@code {x, y, z, state}} each (state {@code id << 4 | data}), written as trace
         * records at the start (the wall checks replay them). The attacker stands at (0, 64, 0), the target at
         * z = {@link #targetDistance}.
         */
        public int[][] blocks = new int[0][];
        /** The client's protocol ({@link Protocols}); 47 is 1.8.x, anything newer comes through ViaVersion. */
        public int protocol = Protocols.V1_8;
        /** The server's protocol: 1.8.8, or a modern server, which needs no ViaVersion for a client of its release. */
        public int server = Protocols.V1_8;
        /** 1.9+: ViaVersion fills ticks without a movement packet from its 50 ms idle task (proxy, or nms ticking off). */
        public boolean viaFiller;
        /** 1.21.2+: ViaVersion 5.13+ turns {@code CLIENT_TICK_END} into a movement packet for every tick. */
        public boolean tickEnd;
        /**
         * The player steps {@link #stepBlocks} to and fro along x every tick (any protocol), except in idle spans; off, it
         * stands at x 0 and a 1.9+ client sends only what turning and knockback make it send.
         */
        public boolean stepping;
        /** How far a step goes: a tick's sprint is 0.28. */
        public double stepBlocks = 0.05D;
        /** Share of the 1-4 s spans in which the player stands still and does not turn (never while it aims). */
        public double idleShare = 0.5D;
        /** 1.9+: the same while fighting; negative: {@link #idleShare}. */
        public double fightIdleShare = -1.0D;
        /**
         * movingTarget: the player also has idle spans in a fight ({@link #fightIdleShare}), with its mouse still: it
         * keeps the look of the tick before, and only clicks while the shown box still holds its crosshair.
         */
        public boolean restsAim;
        /** movingTarget: the view only turns in the first tick after an answer, as on a computer whose ticks fill its frames. */
        public boolean turnsAfterAnswers;
        /** A cheat that holds incoming packets answers keep-alives at once. */
        public boolean passKeepAlives;
        /** The TCP connection as the server's kernel sees it, or null: nothing is known of it (older traces). */
        public SimSocket socket;
        /**
         * A 1.7.10 client: it handles the server's packets at the start of each tick, not of each frame, and its socket
         * keeps what it writes until the server has acknowledged what it wrote before (TCP_NODELAY off).
         */
        public boolean v17;
        /**
         * The ping at login ({@code ConnectionEvents.joinPing}), answered before the client has a world, where a cheat
         * holds nothing yet: the lowest of a few. Held like the other answers with {@link #cheatHoldsLogin}.
         */
        public boolean loginPing = true;
        public boolean cheatHoldsLogin;

        /** {@code /tick rate}: the server's ticks follow it, the client's too, but never above 20 a second. */
        public void tickRate(float rate) {
            tickRate = rate;
            serverTickMs = 1000.0D / rate;
            timerSpeed *= Math.min(1.0D, rate / 20.0D);
        }
    }

    private static final int SELF = 1;
    private static final int TARGET = 7;
    /** {@link Config#twinTarget}. */
    private static final int TWIN = 8;
    /** An entity id the server never spawned ({@link Config#fillerAttackMs}). */
    private static final int FILLER = 4321;
    private static final long MS = 1_000_000L;
    /** {@code StatusPingProbe}'s keep-alives at login. */
    private static final int LOGIN_PINGS = 4;

    /**
     * What a lag cheat actually held (bookkeeping only, no draws): own flying packets for the outgoing cheats, the
     * target's moves for the incoming ones, keep-alives for PingSpoof. Packets held 0 ms are counted, not summed.
     */
    public static final class Holds {
        public long packets;
        public long held;
        public long maxMs;
        public double sumMs;

        void add(long ms) {
            packets++;
            if (ms > 0) {
                held++;
                sumMs += ms;
                maxMs = Math.max(maxMs, ms);
            }
        }

        /** Mean hold of the held packets, ms. */
        public double meanHeldMs() {
            return held == 0 ? 0.0D : sumMs / held;
        }
    }

    private final Holds holds = new Holds();

    private final Config cfg;
    private final Random random;
    private final ConnectionEvents sink;

    private final long[][] downBursts;
    private final long[][] upBursts;
    private long downLast;
    private long upLast;
    private int downLosses;
    private int upLosses;

    // In flight: {arrival ms, kind, id}; kinds below.
    private static final int TX = 0;
    private static final int KEEPALIVE = 1;
    private static final int FLYING = 2;
    private static final int ATTACK = 3;
    private static final int TX_ANSWER = 4;
    private static final int KEEPALIVE_ANSWER = 5;
    private static final int OTHER = 6;
    private static final int MOVE = 7;
    private static final int SWING = 8;
    private static final int FILLER_ATTACK = 9;
    private static final int GROUND_CLICK = 10;
    private static final int BLOCK = 11;
    private static final int RELEASE = 12;
    private static final long LOST = Long.MAX_VALUE;
    private final ArrayDeque<long[]> downQueue = new ArrayDeque<>();
    private final ArrayDeque<long[]> upQueue = new ArrayDeque<>();
    /** Arrived at the client, not yet handled by a frame. */
    private final ArrayDeque<long[]> received = new ArrayDeque<>();
    /** The y of each flying packet written and not yet read by the server, in order (TCP keeps it). */
    private final ArrayDeque<Double> flyingY = new ArrayDeque<>();
    /** What each flying packet written and not yet read carries ({@link #POS}, {@link #LOOK}, {@link #GROUND}, {@link #STEP}). */
    private final ArrayDeque<Integer> flyingShape = new ArrayDeque<>();
    private static final int POS = 1;
    private static final int LOOK = 2;
    private static final int GROUND = 4;
    /** The position is 0.05 blocks along x (1.9+ clients step to and fro while not idle). */
    private static final int STEP = 8;
    /** 1.9+: draws of the idle spans (the older scenarios' draws stay as they were). */
    private final Random viaRandom;
    private long idleUntil = -1;
    private boolean idle;
    private boolean stepped;
    /** 1.9+ {@code LocalPlayer}: the last position, rotation and ground sent, and the ticks since the last position. */
    private boolean sentAny;
    private double sentX;
    private double sentY;
    private float sentYaw;
    private float sentPitch;
    private boolean sentGround;
    private int positionReminder;
    /** ViaVersion's idle task: the next time it may write a packet, and the ground of the last movement it read. */
    private long nextIdle;
    private boolean fillerGround = true;
    /** 1.19.4+: keep-alives whose answers wait for the first tick after a freeze in {@code glfwPollEvents}. */
    private final ArrayDeque<Long> deferredKeepAlives = new ArrayDeque<>();
    private long frozenSince = -1;
    /** knockbackMoves: the client's y (feet) and vertical motion. */
    private double clientY = 64.0D;
    private double clientMotionY;

    /** Draws of the cheats and clickers added for the bypass scenarios (keeps the older scenarios' draws as they were). */
    private final Random cheatRandom;
    /** Incoming packets a cheat holds back, in order: {arrival ms, kind, id}. */
    private final ArrayDeque<long[]> inGate = new ArrayDeque<>();
    /** Outgoing packets a cheat holds back, in order: {written ms, kind, id}. */
    private final ArrayDeque<long[]> outGate = new ArrayDeque<>();
    private long gateDelay;
    private boolean chancePassed;
    /** AUTOBLOCK: the own packets wait for the next block. */
    private boolean hiding;
    private long lastInRange = -1_000_000;
    private long recoilUntil = -1;
    private boolean inReachNow;
    private boolean forceAttack;

    private long lastFlyingAtServer = -1;
    private long lastProbe = -1;
    private long lastAttack = -1_000_000;
    /** The last attack sent, on the target or a filler ({@link Config#fillerAttackMs}). */
    private long lastSent = -1_000_000;
    private long holdUntil = -1;

    // movingTarget: the server's position of the target (fixed point x), and the client's interpolation of it.
    private int serverTargetX;
    private double clientTargetX;
    private double shownX;
    private int increments;
    private float yaw;
    private float pitch;

    public NetworkSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.random = new Random(cfg.seed);
        this.cheatRandom = new Random(cfg.seed * 7919L + 17);
        this.viaRandom = new Random(cfg.seed * 104_729L + 3);
        this.blockRandom = new Random(cfg.seed * 15_485_863L + 5);
        this.sink = ModernServer.of(cfg.server, sink);
        this.downBursts = bursts(cfg.down);
        this.upBursts = bursts(cfg.up);
    }

    public Holds holds() {
        return holds;
    }

    /** The cheat's own hold of a packet of {@code kind}, if the cheat is about that kind. */
    private void held(int kind, long ms) {
        switch (cfg.cheat) {
            case FAKELAG:
            case BLINK:
            case RANDOM_FAKELAG:
            case LAG_RANGE:
            case CONSTANT_DELAY:
            case AUTOBLOCK:
                if (kind == FLYING) {
                    holds.add(ms);
                }
                break;
            case BACKTRACK:
            case BACKTRACK_ON_HIT:
            case SMART_BACKTRACK:
            case SELECTIVE_BACKTRACK:
            case SPLIT_BACKTRACK:
            case PULSE_BACKTRACK:
            case FLUSH_ON_HIT:
                if (kind == MOVE) {
                    holds.add(ms);
                }
                break;
            case PINGSPOOF:
            case PINGSPOOF_KEEPALIVE:
                if (kind == KEEPALIVE) {
                    holds.add(ms);
                }
                break;
            case TRANSACTION_DELAY:
                if (kind == TX) {
                    holds.add(ms);
                }
                break;
            default:
                break;
        }
    }

    private long[][] bursts(Link link) {
        List<long[]> list = new ArrayList<>();
        if (link.burstsPerSecond > 0) {
            double t = 0;
            while (true) {
                t += -Math.log(1 - random.nextDouble()) * 1000.0 / link.burstsPerSecond;
                if (t >= cfg.durationMs) {
                    break;
                }
                long from = (long) t;
                if (link.burstWindows != null && !inside(link.burstWindows, from)) {
                    continue;
                }
                long len = link.burstQuantumMs > 0
                        ? link.burstQuantumMs * (1 + random.nextInt(3)) - 5 + random.nextInt(11)
                        : (long) (link.burstMinMs + random.nextDouble() * (link.burstMaxMs - link.burstMinMs));
                list.add(new long[]{from, from + len});
            }
        }
        return list.toArray(new long[0][]);
    }

    private static boolean inside(long[][] windows, long t) {
        for (long[] w : windows) {
            if (t >= w[0] && t < w[1]) {
                return true;
            }
        }
        return false;
    }

    private static long release(long[][] windows, long t) {
        for (long[] w : windows) {
            if (t >= w[0] && t < w[1]) {
                return w[1];
            }
        }
        return t;
    }

    private boolean fighting(long t) {
        return inside(cfg.fights, t);
    }

    /** {@link Config#twinTarget}: the last attack went to the twin. */
    private boolean twinNext;

    private long delay(Link link, boolean downlink, long t) {
        long d = Math.round(link.baseMs + random.nextDouble() * link.jitterMs);
        if (link.shareDepthMs > 0) {
            d += Math.round(link.share(t));
        }
        if (link.driftMs > 0) {
            d += Math.round(link.drift(t, random));
        }
        if (link.loss > 0 && random.nextDouble() < link.loss) {
            int losses = downlink ? ++downLosses : ++upLosses;
            long rtt = Math.round(cfg.down.baseMs + cfg.up.baseMs);
            if (losses == 1) {
                // Fast retransmit: three later segments (~20-40 packets a second each way) bring three duplicate
                // ACKs, and the sender resends after about one round trip more.
                d += rtt + 40 + random.nextInt(120);
            } else {
                // Lost again: the retransmission timeout (at least 200 ms on Linux, 300 ms on Windows), doubling.
                long rto = Math.max(200L + random.nextInt(100), 2 * rtt + 4 * Math.round(link.jitterMs));
                d += rtt + rto << Math.min(4, losses - 2);
            }
        } else if (downlink) {
            downLosses = 0;
        } else {
            upLosses = 0;
        }
        return d;
    }

    /** {@link Config#loginPing}: draws of its own, so the older scenarios' stay as they were. */
    private long loginPing() {
        Random draws = new Random(cfg.seed * 6_700_417L + 5);
        double least = Double.MAX_VALUE;
        for (int i = 0; i < LOGIN_PINGS; i++) {
            least = Math.min(least, draws.nextDouble() * cfg.down.jitterMs + draws.nextDouble() * cfg.up.jitterMs);
        }
        return Math.round(cfg.down.baseMs + cfg.up.baseMs + least) + 2L * proxyMs();
    }

    /** Server writes at {@code t}: when does it reach the client? */
    private long downArrival(long t) {
        long arrival = release(downBursts, t) + proxyMs() + delay(cfg.down, true, t);
        arrival = Math.max(arrival, downLast);
        downLast = arrival;
        return arrival;
    }

    /** The client writes at {@code t} (after the cheat let it go): when does it reach the server? */
    private long upArrival(long t) {
        long arrival = release(upBursts, t) + delay(cfg.up, false, t) + proxyMs();
        if (cfg.socket != null && !gathered) {
            cfg.socket.clientWrote(t, arrival, upLosses > 0);
        }
        arrival = Math.max(arrival, upLast);
        upLast = arrival;
        return arrival;
    }

    /** {@link Config#socket}: when a packet the client's machine writes at {@code t} leaves its line's queue. */
    private long upOpen(long t) {
        double queue = (cfg.up.shareDepthMs > 0 ? cfg.up.share(t) : 0.0D)
                + (cfg.up.driftMs > 0 ? cfg.up.drift(t, random) : 0.0D);
        return release(upBursts, t) + Math.round(queue);
    }

    private void down(long t, long kind, long id) {
        downQueue.add(new long[]{cfg.down.tcp ? tcpArrival(downQueue, cfg.down, t) : downArrival(t), kind, id, t, 0});
    }

    /** {@link Config#v17}: when the last thing the client wrote is acknowledged, and whether more waits for that. */
    private long outstandingUntil;
    private boolean gathered;

    /** {@link Config#v17}: when the client's socket lets go of a packet written at {@code t}. */
    private long gather(long t) {
        if (gathered && t >= outstandingUntil) {
            gathered = false;
            outstandingUntil += roundTrip(outstandingUntil);
        }
        if (t < outstandingUntil) {
            gathered = true;
            return outstandingUntil;
        }
        outstandingUntil = t + roundTrip(t);
        return t;
    }

    /** Until the server's acknowledgement is here: with the next thing it writes, or 40 ms late. */
    private long roundTrip(long t) {
        return Math.round(cfg.up.baseMs + cfg.down.baseMs + Math.min(40.0D, 50.0D * random.nextDouble()));
    }

    private void up(long written, long kind, long id) {
        long t = cfg.v17 ? gather(written) : written;
        long arrival = cfg.up.tcp ? tcpArrival(upQueue, cfg.up, t) : upArrival(t);
        if (cfg.socket != null && cfg.up.tcp && arrival != LOST) {
            cfg.socket.clientWrote(t, arrival, false);
        }
        upQueue.add(new long[]{arrival, kind, id, t, 0});
    }

    /** {@link Config#socket}: the client's segments that arrive now and find one before them missing. */
    private void waitingSegments(long t) {
        boolean missing = false;
        for (long[] p : upQueue) {
            if (missing && p[0] == t) {
                cfg.socket.clientSegmentWaits();
            }
            missing |= p[0] == LOST || p[0] > t;
        }
    }

    /** When a packet written at {@code t} arrives ({@link Link#tcp}), {@link #LOST} if this copy never does. */
    private long tcpArrival(ArrayDeque<long[]> queue, Link link, long t) {
        long[] before = queue.peekLast();
        if (link.oneSegment && before != null && before[3] == t) {
            return before[0];
        }
        return random.nextDouble() < link.loss ? LOST : tcpDelay(link, link == cfg.down ? t + proxyMs() : t);
    }

    private long proxyMs() {
        return Math.round(cfg.proxyMs);
    }

    /** What {@code KernelRto} makes of the socket to the proxy: up to 10 ms more than the round trip the kernel saw. */
    private void sampleProxy(long t, long nanos) {
        if (cfg.proxyMs > 0 && cfg.proxyTold && t % 1_000 == 0) {
            double seenMs = 2 * cfg.proxyMs + (t < 1_000 ? 0 : cfg.proxyAckMs);
            int upperMs = (int) (seenMs / 10) * 10 + 10;
            sink.socketSample(nanos, nanos, ConnectionEvents.PEER_PROXY, Stamps.NEVER, Long.MAX_VALUE,
                    cfg.proxyKnown ? upperMs * 1_000 : -1, 0);
        }
    }

    /** A packet leaves for {@code link} (the client's leg) at {@code t}. */
    private long tcpDelay(Link link, long t) {
        long arrival = t + Math.round(link.baseMs + random.nextDouble() * link.jitterMs);
        if (link == cfg.down) {
            downLast = Math.max(downLast, arrival);
            return downLast;
        }
        upLast = Math.max(upLast, arrival + proxyMs());
        return upLast;
    }

    /** {@link Link#tcp}: sends the lost packets due at {@code t} again. What is behind a lost packet waits for it. */
    private void resend(ArrayDeque<long[]> queue, Link link, Link back, long t) {
        if (!link.tcp) {
            return;
        }
        // The server's packets leave the proxy that much after they were written; the client's come that much after it.
        long left = link == cfg.down ? proxyMs() : 0;
        long backMs = Math.round(back.baseMs + back.jitterMs / 2);
        long rtt = Math.round(link.baseMs + link.jitterMs / 2) + backMs;
        long ackMs = backMs - (link == cfg.down ? 0 : proxyMs());
        int heard = 0;
        long lastHeard = -1;
        long[] same = null;
        for (Iterator<long[]> it = queue.descendingIterator(); it.hasNext(); ) {
            long[] p = it.next();
            if (p[0] != LOST) {
                if (p[0] + ackMs <= t && !(link.oneSegment && p[3] == lastHeard)) {
                    heard++;
                    lastHeard = p[3];
                }
                continue;
            }
            if (link.oneSegment && same != null && same[3] == p[3]) {
                p[0] = same[0];
                p[4] = same[4];
                continue;
            }
            // Lost again: only the timeout is left (at least 200 ms on Linux).
            long since = t - p[3] - left;
            boolean due = p[4] == 0 ? heard >= 3 || !link.duplicatesOnly && heard >= 1 && 4 * since >= 5 * rtt
                    || since >= Math.max(200L, 2 * rtt)
                    : t - p[4] >= Math.max(200L, 2 * rtt);
            if (due) {
                p[4] = t;
                if (random.nextDouble() >= link.loss) {
                    p[0] = tcpDelay(link, t);
                }
                same = p;
            }
        }
    }

    /** When an outgoing packet written by the game at {@code t} leaves the client, given the cheat. */
    private long cheatOut(long t, int kind) {
        switch (cfg.cheat) {
            case FAKELAG:
                if (fighting(t)) {
                    return (t / cfg.cheatMs + 1) * cfg.cheatMs;
                }
                return t;
            case CONSTANT_DELAY:
                return t + cfg.cheatMs;
            default:
                return t;
        }
    }

    private long outLast;
    private long now;
    /** What the tick that runs now writes later in it: until then the network thread's keep-alives go ahead of it. */
    private final ArrayDeque<long[]> unwritten = new ArrayDeque<>();

    private void send(long t, int kind, long id) {
        if (t > now) {
            unwritten.add(new long[]{t, kind, id});
            return;
        }
        if (cfg.cheat == Cheat.RANDOM_FAKELAG) {
            if (!fighting(t) || t < recoilUntil || kind == ATTACK) {
                flushOut(t);
                if (kind == ATTACK) {
                    recoilUntil = t + cfg.recoilMs;
                }
            } else {
                if (outGate.isEmpty()) {
                    gateDelay = randomHold();
                }
                outGate.add(new long[]{t, kind, id});
                return;
            }
        }
        if (cfg.cheat == Cheat.LAG_RANGE && rangeHoldUntil >= 0 && !cfg.lagRangeFreezes) {
            outGate.add(new long[]{t, kind, id});
            return;
        }
        if (kind == TX_ANSWER && cfg.cheat == Cheat.TRANSACTION_DROP && t >= 10_000 && t - lastDrop >= cfg.cheatMs) {
            lastDrop = t;
            return;
        }
        if (kind == KEEPALIVE_ANSWER && cfg.cheat == Cheat.KEEPALIVE_DROP && t >= 10_000) {
            return;
        }
        if (cfg.cheat == Cheat.BLINK && (blinking(t) || cfg.blinkDrain > 0 && !outGate.isEmpty())
                && (kind != KEEPALIVE_ANSWER || cfg.blinkHoldsKeepAlives)
                && (kind != TX_ANSWER || !cfg.blinkPassesAnswers)) {
            // Held in the cheat's queue until the blink ends; a keep-alive answer it lets through goes on the wire
            // ahead of them.
            outGate.add(new long[]{t, kind, id});
            return;
        }
        if (hiding && (kind != KEEPALIVE_ANSWER || cfg.blinkHoldsKeepAlives)
                && (kind != TX_ANSWER || !cfg.blinkPassesAnswers)) {
            outGate.add(new long[]{t, kind, id});
            return;
        }
        long out = Math.max(outLast, cheatOut(t, kind));
        outLast = out;
        held(kind, out - t);
        up(out, kind, id);
    }

    private boolean blinking(long t) {
        return t % cfg.blinkEveryMs < blinkLength(t / cfg.blinkEveryMs) && t > 5_000
                && (!cfg.blinkInFights || fighting(t - t % cfg.blinkEveryMs));
    }

    /** BLINK: when the blink that holds a packet written at {@code t} ends. */
    private long blinkEnd(long t) {
        return t - t % cfg.blinkEveryMs + blinkLength(t / cfg.blinkEveryMs);
    }

    /** BLINK: how long the {@code k}th blink lasts, the same whenever and in whatever order it is asked for. */
    private long blinkLength(long k) {
        long length = cfg.cheatMinMs <= 0 || cfg.cheatMinMs >= cfg.cheatMs ? cfg.cheatMs
                : new SplittableRandom(cfg.seed * 1_000_003L + k).nextLong(cfg.cheatMinMs, cfg.cheatMs + 1);
        return k % 3 == 0 ? length : Math.max(0L, length - cfg.blinkMixMs);
    }

    private long randomHold() {
        return cfg.cheatMinMs <= 0 ? cfg.cheatMs
                : cfg.cheatMinMs + (long) (cheatRandom.nextDouble() * (cfg.cheatMs - cfg.cheatMinMs + 1));
    }

    /** RANDOM_FAKELAG, AUTOBLOCK: everything held goes on the wire at {@code t}, in order. */
    private void flushOut(long t) {
        while (!outGate.isEmpty()) {
            long[] p = outGate.poll();
            long out = Math.max(outLast, t);
            outLast = out;
            held((int) p[1], out - p[0]);
            up(out, p[1], p[2]);
        }
    }

    /** LAG_RANGE that sleeps: no frames before this. */
    private long frozenUntil = -1;
    private long stoppedInTick = -1;
    /** LAG_RANGE: end of the running hold, -1 without one. */
    private long rangeHoldUntil = -1;
    private double lastShownX;

    /** LAG_RANGE, at the start of a tick: a hold begins, or ends with the target in reach or its time over. */
    private void lagRange(long t, boolean inReach) {
        boolean closer = Math.abs(shownX) < Math.abs(lastShownX);
        lastShownX = shownX;
        if (rangeHoldUntil >= 0) {
            if (inReach || t >= rangeHoldUntil || !fighting(t)) {
                rangeHoldUntil = -1;
                recoilUntil = t + cfg.recoilMs;
                flushOut(t);
            }
        } else if (!inReach && closer && fighting(t) && t >= recoilUntil) {
            long hold = randomHold();
            double ticks = hold / 50.0D;
            // The centre line distance at which the box is in reach, and where the target is after the hold.
            double edge = 0.3D + Math.sqrt(Math.max(0.0D, cfg.attackReach * cfg.attackReach
                    - (cfg.targetDistance - 0.3D) * (cfg.targetDistance - 0.3D)));
            if (Math.abs(shownX) - cfg.strafeSpeed * ticks <= edge) {
                rangeHoldUntil = t + hold;
                if (cfg.lagRangeFreezes) {
                    frozenUntil = t + hold;
                    rangeHoldUntil = -1;
                    recoilUntil = t + hold + cfg.recoilMs;
                    holds.add(hold);
                }
            }
        }
        if (cfg.lagRangeHits && inReach && !wasInReach) {
            forceAttack = true;
        }
        wasInReach = inReach;
    }

    /** BLINK, {@link Config#blinkDrain}: what was held up to and including the next flying packet. */
    private void drainOut(long t) {
        while (!outGate.isEmpty()) {
            long[] p = outGate.poll();
            long out = Math.max(outLast, t);
            outLast = out;
            held((int) p[1], out - p[0]);
            up(out, p[1], p[2]);
            if (p[1] == FLYING) {
                return;
            }
        }
    }

    private double lastDrop = -1.0E9D;

    /** True if a packet that the server wrote in millisecond {@code written} is still on its way at {@code t}. */
    private boolean missing(long written, long t) {
        for (long[] other : downQueue) {
            if (other[3] == written && other[0] > t) {
                return true;
            }
        }
        return false;
    }

    private boolean gatesIncoming() {
        return cfg.cheat == Cheat.SMART_BACKTRACK || cfg.cheat == Cheat.SELECTIVE_BACKTRACK
                || cfg.cheat == Cheat.SPLIT_BACKTRACK || cfg.cheat == Cheat.FLUSH_ON_HIT
                || cfg.cheat == Cheat.PINGSPOOF
                || cfg.cheat == Cheat.PINGSPOOF_KEEPALIVE || cfg.cheat == Cheat.TRANSACTION_DELAY;
    }

    private boolean releasesOnTick() {
        return cfg.cheatOnTick && (cfg.cheat == Cheat.TRANSACTION_DELAY || cfg.cheat == Cheat.SMART_BACKTRACK);
    }

    /** Distance from the eye to the nearest point of the target box shown at {@code x} (horizontal: same height). */
    private double boxDistance(double x) {
        double ex = Math.max(0, Math.abs(x) - 0.3D);
        double ez = cfg.targetDistance - 0.3D;
        return Math.sqrt(ex * ex + ez * ez);
    }

    private boolean smartHolding(long t) {
        if (cfg.movingTarget) {
            double d = boxDistance(shownX);
            if (d >= 1.0D && d <= 3.0D) {
                lastInRange = t;
            }
        }
        return fighting(t) && chancePassed && t - lastAttack < cfg.cheatAfterAttackMs && t - lastInRange <= 500;
    }

    private void deliver(long[] p, long t) {
        held((int) p[1], Math.max(inLast, t) - p[0]);
        p[0] = Math.max(inLast, t);
        inLast = p[0];
        received.add(p);
    }

    private void flushIn(long t) {
        while (!inGate.isEmpty()) {
            deliver(inGate.poll(), t);
        }
    }

    /** A packet reached the client at {@code t} while a cheat that holds incoming packets is on. */
    private void gateIn(long[] p, long t) {
        if (cfg.cheat == Cheat.FLUSH_ON_HIT) {
            if (fighting(t)) {
                p[0] = t;
                inGate.add(p);
            } else {
                flushIn(t);
                deliver(p, t);
            }
            return;
        }
        if (cfg.cheat == Cheat.SPLIT_BACKTRACK) {
            if (inGate.isEmpty() && (p[1] != MOVE || !fighting(t) || t - lastAttack >= 1_000)) {
                deliver(p, t);
            } else {
                p[0] = t;
                inGate.add(p);
            }
            return;
        }
        if (cfg.cheat == Cheat.SELECTIVE_BACKTRACK) {
            if (p[1] != MOVE) {
                deliver(p, t);
                return;
            }
            if (fighting(t) && t - lastAttack < cfg.cheatAfterAttackMs && boxDistance(p[2] / 32.0D) > boxDistance(clientTargetX)) {
                p[0] = t;
                inGate.add(p);
                return;
            }
            flushIn(t);
            deliver(p, t);
            return;
        }
        if (cfg.cheat == Cheat.SMART_BACKTRACK) {
            if (!smartHolding(t)) {
                flushIn(t);
                deliver(p, t);
                return;
            }
            if (p[1] == MOVE && boxDistance(p[2] / 32.0D) < boxDistance(shownX)) {
                flushIn(t);
                deliver(p, t);
                return;
            }
            if (inGate.isEmpty()) {
                gateDelay = randomHold();
            }
            p[0] = t;
            inGate.add(p);
            return;
        }
        boolean held = cfg.cheat == Cheat.TRANSACTION_DELAY ? p[1] == TX
                : p[1] == KEEPALIVE || (p[1] == TX && cfg.cheat == Cheat.PINGSPOOF);
        if (held) {
            p[0] = t;
            inGate.add(p);
        } else {
            deliver(p, t);
        }
    }

    /** Lets held incoming packets through as the cheat's rule allows at {@code t}. */
    private void gateRelease(long t) {
        if (cfg.cheat == Cheat.SELECTIVE_BACKTRACK || cfg.cheat == Cheat.SPLIT_BACKTRACK) {
            if (!inGate.isEmpty() && t - inGate.peek()[0] >= cfg.cheatMs) {
                flushIn(t);
            }
            return;
        }
        if (cfg.cheat == Cheat.SMART_BACKTRACK) {
            if (!inGate.isEmpty() && !smartHolding(t)) {
                flushIn(t);
            }
        }
        while (!inGate.isEmpty() && t - inGate.peek()[0] >= gateDelayIn()) {
            deliver(inGate.poll(), t);
        }
    }

    private long gateDelayIn() {
        return cfg.cheat == Cheat.SMART_BACKTRACK ? gateDelay : cfg.cheatMs;
    }

    /** {@link Cheat#BACKTRACK}'s delay at {@code t}. */
    private long hold(long t) {
        if (cfg.cheatRedrawMs == 0) {
            return cfg.cheatMs;
        }
        double share = new SplittableRandom(cfg.seed * 7_000_003L + t / cfg.cheatRedrawMs).nextDouble();
        return cfg.cheatMinMs + (long) (share * (cfg.cheatMs - cfg.cheatMinMs + 1));
    }

    /** When the client lets an incoming packet that arrived at {@code t} through, given the cheat. */
    private long cheatIn(long t) {
        switch (cfg.cheat) {
            case BACKTRACK:
                return fighting(t) || cfg.cheatAfterMs > 0 && fighting(t - cfg.cheatAfterMs) ? t + hold(t) : t;
            case PULSE_BACKTRACK:
                // Held until the pulse at the latest: the pulse's own packets pass at once.
                return !fighting(t) ? t : Math.min(t + cfg.cheatMs, t % cfg.pulseEveryMs < cfg.pulseOpenMs ? t
                        : t - t % cfg.pulseEveryMs + cfg.pulseEveryMs);
            case BACKTRACK_ON_HIT:
                return t < holdUntil ? holdUntil : t;
            case BLINK:
                return cfg.blinkHoldsIncoming && blinking(t) ? blinkEnd(t) : t;
            default:
                return t;
        }
    }

    private long inLast;
    /** A transaction was answered since the last tick. */
    private boolean answeredNow;

    private double nextServerTick;
    private long serverTicks;
    private long owedTicks;

    /** A server tick runs at {@code t}: every {@code serverTickMs}, none in a stall, missed ones after it if caught up. */
    private boolean serverTickDue(long t) {
        if (inside(cfg.serverStalls, t)) {
            return false;
        }
        if (owedTicks > 0) {
            owedTicks--;
            return true;
        }
        if (t < nextServerTick) {
            return false;
        }
        long missed = (long) ((t - nextServerTick) / cfg.serverTickMs);
        if (cfg.serverCatchUp) {
            owedTicks += missed;
        }
        nextServerTick += (missed + 1) * cfg.serverTickMs;
        return true;
    }

    private void writeTransaction(long t, long nanos, short id) {
        sink.serverTransaction(nanos, 0, id, false);
        if (cfg.socket != null) {
            cfg.socket.transactionSent(t, id);
        }
        down(t, TX, id);
    }

    public void run() {
        if (cfg.socket != null) {
            cfg.socket.begin(cfg);
        }
        if (!cfg.noSetup) {
            if (cfg.v17 || cfg.protocol != Protocols.V1_8) {
                sink.clientVersion(cfg.offsetNanos, cfg.v17 ? Protocols.V1_7_6 : cfg.protocol);
            }
            if (tickEnds()) {
                sink.clientTickEnd(cfg.offsetNanos);
            }
            sink.serverJoinGame(cfg.offsetNanos, SELF);
            if (cfg.tickRate != 20.0F) {
                sink.serverTickRate(cfg.offsetNanos, cfg.tickRate, false);
            }
            if (cfg.loginPing) {
                long held = cfg.cheatHoldsLogin ? cfg.cheatMs : 0L;
                sink.joinPing(cfg.offsetNanos, (loginPing() + held) * MS);
            }
            int targetZ = cfg.movingTarget ? (int) Math.round(cfg.targetDistance * 32.0D) : 64;
            if (cfg.mobType >= 0) {
                sink.serverSpawnMob(cfg.offsetNanos, TARGET, cfg.mobType, 0, 64 * 32, targetZ);
            } else {
                sink.serverSpawnPlayer(cfg.offsetNanos, TARGET, 0, 64 * 32, targetZ);
            }
            if (cfg.twinTarget) {
                sink.serverSpawnPlayer(cfg.offsetNanos, TWIN, 0, 64 * 32, targetZ);
            }
            for (int[] b : cfg.blocks) {
                sink.traceBlock(cfg.offsetNanos, b[0], b[1], b[2], b[3]);
            }
        }
        short txId = -1;
        long keepAliveId = 1;
        double frameAt = 0;
        double tickMs = 50.0D / cfg.timerSpeed;
        double tickBase = 0;
        for (long t = 0; t < cfg.durationMs; t++) {
            long nanos = cfg.offsetNanos + t * MS + 1;
            now = t;
            // Server writes.
            if (serverTickDue(t)) {
                long serverTick = serverTicks++;
                writeTransaction(t, nanos, txId);
                txId = (short) (txId == -30_000 ? -1 : txId - 1);
                if (cfg.movingTarget && serverTick % 2 == 0) {
                    long period = Math.round(4 * cfg.strafeHalfWidth / cfg.strafeSpeed) * 50;
                    double phase = (double) (t % period) / period;
                    double x = (phase < 0.5 ? -1 + 4 * phase : 3 - 4 * phase) * cfg.strafeHalfWidth;
                    int fixed = (int) Math.floor(x * 32.0D);
                    if (fixed != serverTargetX) {
                        sink.serverEntityRelativeMove(nanos, TARGET, fixed - serverTargetX, 0, 0, true);
                        if (cfg.twinTarget) {
                            sink.serverEntityRelativeMove(nanos, TWIN, fixed - serverTargetX, 0, 0, true);
                        }
                        serverTargetX = fixed;
                        down(t, MOVE, fixed);
                        if (cfg.postTransaction) {
                            writeTransaction(t, nanos, txId);
                            txId = (short) (txId == -30_000 ? -1 : txId - 1);
                        }
                    }
                }
                for (int k = 1; k < cfg.transactions; k++) {
                    writeTransaction(t, nanos, txId);
                    txId = (short) (txId == -30_000 ? -1 : txId - 1);
                }
                if (fighting(t) && random.nextDouble() < cfg.knockbackPerSecond / 20.0) {
                    sink.serverEntityVelocity(nanos, SELF, 2000, 3000, 0);
                    down(t, OTHER, 0);
                }
            }
            boolean silent = lastFlyingAtServer >= 0 && t - lastFlyingAtServer >= 100;
            if (!inside(cfg.serverStalls, t) && (t % 250 == 0 || t % 2000 == 0 || (silent && t - lastProbe >= 100))) {
                if (silent) {
                    lastProbe = t;
                }
                sink.serverKeepAlive(nanos, keepAliveId);
                down(t, KEEPALIVE, keepAliveId);
                keepAliveId++;
            }
            // The client's packets reach the server.
            resend(upQueue, cfg.up, cfg.down, t);
            if (cfg.socket != null && cfg.up.tcp) {
                waitingSegments(t);
            }
            while (!upQueue.isEmpty() && upQueue.peek()[0] <= t) {
                long[] p = upQueue.poll();
                switch ((int) p[1]) {
                    case FLYING: {
                        lastFlyingAtServer = t;
                        double y = flyingY.poll();
                        int shape = flyingShape.poll();
                        boolean ground = (shape & GROUND) != 0;
                        sink.clientFlying(nanos, (shape & POS) != 0, (shape & STEP) != 0 ? cfg.stepBlocks : 0, y, 0,
                                (shape & LOOK) != 0, Float.intBitsToFloat((int) (p[2] >> 32)),
                                Float.intBitsToFloat((int) p[2]), ground);
                        // ViaVersion's MovementTracker: every movement packet moves its next idle time on.
                        nextIdle = Math.max(nextIdle + 50, t - 1000);
                        fillerGround = ground;
                        break;
                    }
                    case ATTACK:
                        if (Protocols.swingsAfterAttack(cfg.protocol)) {
                            sink.clientAttack(nanos, cfg.twinTarget && (twinNext = !twinNext) ? TWIN : TARGET);
                            sink.clientSwing(nanos);
                            break;
                        }
                        sink.clientSwing(nanos);
                        sink.clientAttack(nanos, cfg.twinTarget && (twinNext = !twinNext) ? TWIN : TARGET);
                        break;
                    case SWING:
                        sink.clientSwing(nanos);
                        break;
                    case FILLER_ATTACK:
                        if (Protocols.swingsAfterAttack(cfg.protocol)) {
                            sink.clientAttack(nanos, FILLER);
                            sink.clientSwing(nanos);
                            break;
                        }
                        sink.clientSwing(nanos);
                        sink.clientAttack(nanos, FILLER);
                        break;
                    case GROUND_CLICK:
                        sink.clientSwing(nanos);
                        sink.clientDigging(nanos, ConnectionEvents.DIG_START);
                        sink.digTarget(nanos, 0, 63, 1, 1, 0, 0);
                        sink.clientDigging(nanos, ConnectionEvents.DIG_ABORT);
                        break;
                    case BLOCK:
                        sink.traceItemUse(nanos, ConnectionEvents.USE_BLOCK);
                        sink.clientBlockPlace(nanos, 255);
                        break;
                    case RELEASE:
                        sink.clientDigging(nanos, ConnectionEvents.DIG_RELEASE_USE_ITEM);
                        break;
                    case TX_ANSWER:
                        sink.clientTransaction(nanos, 0, (short) p[2], true);
                        if (cfg.socket != null) {
                            cfg.socket.transactionAnswered(t, (short) p[2]);
                        }
                        break;
                    case KEEPALIVE_ANSWER:
                        sink.clientKeepAlive(nanos, p[2]);
                        break;
                    default:
                        break;
                }
            }
            // ViaVersion's idle task (MovementTransmitterTask) on its own 50 ms clock: a status-only packet with the
            // last ground once the next idle time has come; it moves that time on like a movement packet.
            if (cfg.viaFiller && Protocols.skipsTicks(cfg.protocol, tickEnds()) && t % 50 == 25 && t >= nextIdle
                    && lastFlyingAtServer >= 0) {
                nextIdle = Math.max(nextIdle + 50, t - 1000);
                sink.clientFlying(nanos, false, 0, 0, 0, false, 0F, 0F, fillerGround);
            }
            while (!unwritten.isEmpty() && unwritten.peek()[0] <= t) {
                long[] p = unwritten.poll();
                send(t, (int) p[1], p[2]);
            }
            // The server's packets reach the client; keep-alives are answered on the network thread.
            resend(downQueue, cfg.down, cfg.up, t);
            while (!downQueue.isEmpty() && downQueue.peek()[0] <= t) {
                long[] p = downQueue.poll();
                if (cfg.socket != null) {
                    cfg.socket.clientReceived(t, missing(p[3], t) ? p[3] - 1 : p[3], upOpen(t));
                }
                if (cfg.passKeepAlives && p[1] == KEEPALIVE) {
                    send(t, KEEPALIVE_ANSWER, p[2]);
                    continue;
                }
                if (gatesIncoming()) {
                    gateIn(p, t);
                    continue;
                }
                long through = Math.max(inLast, cheatIn(t));
                held((int) p[1], through - t);
                inLast = through;
                p[0] = through;
                received.add(p);
            }
            if (gatesIncoming() && !releasesOnTick()) {
                gateRelease(t);
            }
            if (hiding && !outGate.isEmpty() && t - outGate.peek()[0] >= cfg.cheatMs) {
                show(t);
            }
            if (cfg.cheat == Cheat.RANDOM_FAKELAG && !outGate.isEmpty() && t - outGate.peek()[0] >= gateDelay
                    || cfg.cheat == Cheat.BLINK && !outGate.isEmpty() && t >= blinkEnd(outGate.peek()[0])) {
                if (cfg.blinkDrain == 0) {
                    flushOut(t);
                } else if (t % (50 / cfg.blinkDrain) == 0 && !blinking(t)) {
                    drainOut(t);
                }
            }
            for (java.util.Iterator<long[]> it = received.iterator(); it.hasNext(); ) {
                long[] p = it.next();
                if (p[0] > t) {
                    break;
                }
                if (p[1] == KEEPALIVE) {
                    if (cfg.freezesReader && (frozenSince >= 0 || stoppedInTick >= 0)) {
                        break;
                    }
                    it.remove();
                    if (frozenSince >= 0 && t - frozenSince > 200 && Protocols.defersKeepAliveWhileFrozen(cfg.protocol)) {
                        // ClientCommonPacketListenerImpl.sendWhen: !RenderSystem.isFrozenAtPollEvents().
                        deferredKeepAlives.add(p[2]);
                    } else {
                        send(t, KEEPALIVE_ANSWER, p[2]);
                    }
                }
            }
            sampleProxy(t, nanos);
            if (cfg.socket != null) {
                cfg.socket.step(t, upOpen(t), sink);
            }
            // A frame.
            if (t >= frameAt) {
                boolean froze = inside(cfg.freezes, t);
                if (froze || t < frozenUntil) {
                    frameAt = Math.max(frozenUntil, release(cfg.freezes, t));
                    if (froze) {
                        frozenSince = t;
                    }
                    continue;
                }
                long stoodFrom = frozenSince >= 0 ? frozenSince : stoppedInTick;
                long readBy = stoodFrom >= 0 && cfg.freezesReader
                        ? stoodFrom + blockRandom.nextInt(2) * blockRandom.nextInt((int) (t - stoodFrom) + 1) : t;
                stoppedInTick = -1;
                frozenSince = -1;
                double interval = inside(cfg.slowFrames, t) ? cfg.slowFrameMs
                        : 1000.0 / (cfg.fightFps > 0 && fighting(t) ? cfg.fightFps : cfg.fps);
                if (cfg.longFramesPerSecond > 0 && fighting(t)
                        && random.nextDouble() < cfg.longFramesPerSecond * interval / 1000.0) {
                    interval = cfg.longFrameMinMs + random.nextInt((int) (cfg.longFrameMaxMs - cfg.longFrameMinMs + 1));
                }
                frameAt = cfg.steadyFrames || cfg.slowSteady && inside(cfg.slowFrames, t) ? Math.max(frameAt + interval, t + 1)
                        : t + interval * (1.0 - cfg.frameJitter + 2.0 * cfg.frameJitter * random.nextDouble());
                if (releasesOnTick() && t - tickBase >= tickMs) {
                    gateRelease(t);
                }
                if (!cfg.v17) {
                    handleReceived(t, readBy);
                }
                if (shiftsTicks()) {
                    shiftedFrame(t);
                    continue;
                }
                long due = (long) ((t - tickBase) / tickMs);
                if (due > 10) {
                    tickBase = t - 10 * tickMs;
                    due = 10;
                }
                clickTicks = (int) due;
                double cost = cfg.tickCostMs > 0 && fighting(t) ? cfg.tickCostMs : 0;
                frameHit = false;
                double stood = 0;
                for (long k = 0; k < due; k++) {
                    tickBase += tickMs;
                    long begins = t + Math.round(stood + k * cost);
                    if (inside(cfg.tickFreezes, begins)) {
                        stood += release(cfg.tickFreezes, begins) - begins;
                        stoppedInTick = begins;
                    }
                    readsMouse = k == 0;
                    if (cfg.v17) {
                        handleReceived(t);
                    }
                    tick(t + Math.round(stood + k * cost), t + Math.round(stood + (k + cfg.tickSendShare) * cost));
                }
                readsMouse = true;
                // The next frame waits for this one's ticks.
                frameAt = cfg.drawsAfterTicks ? frameAt + stood + due * cost : Math.max(frameAt, t + stood + due * cost);
                if (frameHit && cfg.hitFrameMs > 0.0D) {
                    frameAt += cfg.hitFrameMs * (0.5D + blockRandom.nextDouble());
                }
                if (cfg.hitAnswerFrameMs > 0.0D) {
                    if (t >= hitAnswerAt) {
                        frameAt += cfg.hitAnswerFrameMs * (0.5D + blockRandom.nextDouble());
                        hitAnswerAt = Double.MAX_VALUE;
                    }
                    if (frameHit) {
                        hitAnswerAt = Math.min(hitAnswerAt,
                                t + cfg.up.baseMs + cfg.down.baseMs + 2 * cfg.proxyMs + 50.0D * blockRandom.nextDouble());
                    }
                }
            }
        }
    }

    /**
     * CHANCE clicker: the due ticks whose clicks the next tick handles. LWJGL reads the mouse once per frame, so a
     * frame's first tick has all of its clicks and the later ones none.
     */
    private int clickTicks;
    private double hitAnswerAt = Double.MAX_VALUE;

    /** The client's main thread handles what it has received by {@code t}: answers go out, updates set the target. */
    private void handleReceived(long t) {
        handleReceived(t, t);
    }

    /** Only what came by {@code readBy}: the network thread has not read more yet. */
    private void handleReceived(long t, long readBy) {
        while (!received.isEmpty() && received.peek()[0] <= readBy) {
            long[] p = received.poll();
            if (p[1] == TX) {
                answeredNow = true;
                send(t, TX_ANSWER, p[2]);
            } else if (p[1] == KEEPALIVE) {
                send(t, KEEPALIVE_ANSWER, p[2]);
            } else if (p[1] == MOVE) {
                clientTargetX = p[2] / 32.0D;
                increments = 3;
            } else if (p[1] == OTHER && cfg.knockbackMoves) {
                // NetHandlerPlayClient.handleEntityVelocity: setVelocity(vel / 8000.0D).
                clientMotionY = 3000 / 8000.0D;
            }
        }
    }

    /**
     * One client tick, written at {@code t}: its attack (if any) and its flying packet. {@code start} is when the client
     * began it, and when a hand that block-hits clicks and lets go.
     */
    private void tick(long start, long t) {
        // Nobody fights at a few frames a second: a tabbed-out player only takes hits.
        boolean inReach = true;
        if (cfg.movingTarget) {
            // Aim at the centre of the target as shown (mouse-over sees the previous tick's update).
            double dx = shownX;
            double dz = cfg.targetDistance;
            double rise = clientY - 64.0D;
            boolean rests = cfg.restsAim && idle && cfg.stepping && fighting(t);
            boolean waits = cfg.turnsAfterAnswers && !answeredNow;
            answeredNow = false;
            if (rests || waits || !readsMouse && !cfg.lagRangeHits) {
                // The crosshair stays where it was: it crosses the box's front face at this x. A mouse turns it once a
                // frame, an aura in every tick.
                double eye = stepped ? cfg.stepBlocks : 0.0D;
                double at = eye - Math.tan(Math.toRadians(yaw)) * (dz - 0.3D);
                inReach = rise <= 0.0D && Math.abs(at - dx) < 0.29D
                        && Math.sqrt((at - eye) * (at - eye) + (dz - 0.3D) * (dz - 0.3D)) / Math.cos(Math.toRadians(pitch)) < cfg.attackReach;
            } else if (rise <= 0.0D) {
                double dy = 0.9D - 1.62D;
                yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
                // Nearest point of the shown box (0.6 wide, 1.8 high) within reach of the eye.
                double ex = Math.max(0, Math.abs(dx) - 0.3D);
                double ez = dz - 0.3D;
                inReach = Math.sqrt(ex * ex + ez * ez) < cfg.attackReach;
            } else {
                // Knocked up (knockbackMoves): aim at the front face just inside the box, at eye height or its top, so
                // the ray enters where it aims.
                double ax = Math.max(dx - 0.25D, Math.min(dx + 0.25D, 0.0D));
                double ay = Math.min(1.75D, 1.62D + rise) - 1.62D - rise;
                double az = dz - 0.3D;
                yaw = (float) Math.toDegrees(Math.atan2(-ax, az));
                pitch = (float) -Math.toDegrees(Math.atan2(ay, Math.sqrt(ax * ax + az * az)));
                inReach = Math.sqrt(ax * ax + ay * ay + az * az) < cfg.attackReach;
            }
        }
        inReachNow = inReach;
        if (cfg.cheat == Cheat.LAG_RANGE) {
            // The cheat goes by the distance, wherever the crosshair is.
            lagRange(t, boxDistance(shownX) < cfg.attackReach);
        }
        int attacks = 0;
        int misses = 0;
        if (cfg.cooldownTicks > 0) {
            if (cooldownLeft > 0) {
                cooldownLeft--;
            }
            if (cooldownLeft == 0 && inReach && fighting(t) && !inside(cfg.slowFrames, t)) {
                attacks = 1;
                cooldownLeft = cfg.cooldownTicks + cheatRandom.nextInt(cfg.cooldownLateTicks + 1);
            }
        } else if (cfg.clicker == Clicker.LOGNORMAL) {
            attacks = presses(t, inReach && fighting(t) && !inside(cfg.slowFrames, t));
        } else if (cfg.clicker != Clicker.CHANCE) {
            // A held clicker clicks for the whole fight: an attack in reach, a missed swing out of it.
            int n = presses(t, fighting(t) && !inside(cfg.slowFrames, t));
            if (inReach) {
                attacks = n;
            } else {
                misses = n;
            }
        } else if (inReach && fighting(t) && !inside(cfg.slowFrames, t)) {
            for (int i = 0; i < clickTicks; i++) {
                attacks += random.nextDouble() < cfg.attackChance ? 1 : 0;
            }
        }
        clickTicks = 0;
        if (forceAttack && inReach && fighting(t)) {
            attacks = Math.max(attacks, 1);
            forceAttack = false;
        }
        boolean raises = false;
        if (cfg.blockUpMs > 0.0D || cfg.cheat == Cheat.AUTOBLOCK) {
            boolean wanted = fighting(t) && !inside(cfg.slowFrames, t);
            int clicked = cfg.blockUpMs > 0.0D ? blocksByHand(start, wanted) : autoBlocks(t, wanted && inReach);
            attacks = inReach ? clicked : 0;
            misses = clicked - attacks;
            raises = blocking && !wasBlocking;
            wasBlocking = blocking;
        } else if (blocking) {
            send(t, RELEASE, 0);
            blocking = false;
            attacks = 0;
            misses = 0;
        }
        for (int i = cfg.groundShare > 0.0D ? attacks + misses : 0; i > 0; i--) {
            if (cheatRandom.nextDouble() < cfg.groundShare) {
                send(t, GROUND_CLICK, 0);
                if (attacks > 0) {
                    attacks--;
                } else {
                    misses--;
                }
            }
        }
        long clicksAt = cfg.blockUpMs > 0.0D ? start : t;
        for (int i = 0; i < misses; i++) {
            send(clicksAt, SWING, 0);
        }
        if (cfg.fillerAttackMs > 0 && attacks == 0 && t - lastSent >= cfg.fillerAttackMs) {
            send(t, FILLER_ATTACK, 0);
            lastSent = t;
        }
        if (attacks > 0 && cfg.cheat == Cheat.FLUSH_ON_HIT) {
            flushIn(t);
            handleReceived(t);
        }
        for (int i = 0; i < attacks; i++) {
            send(clicksAt, ATTACK, 0);
            lastAttack = t;
            lastSent = t;
            if (cfg.cheat == Cheat.BACKTRACK_ON_HIT) {
                holdUntil = t + cfg.cheatMs;
            }
            if (cfg.cheat == Cheat.SMART_BACKTRACK) {
                chancePassed = cheatRandom.nextDouble() < cfg.cheatChance;
            }
        }
        if (cfg.blockShare > 0.0D && attacks + misses > 0 && cheatRandom.nextDouble() < cfg.blockShare) {
            send(t, BLOCK, 0);
            blocking = true;
        }
        if (raises) {
            send(clicksAt, BLOCK, 0);
            show(clicksAt);
        }
        frameHit |= attacks > 0;
        if (cfg.knockbackMoves) {
            // EntityLivingBase: small motion zeroed, the move (clipped by the floor), then gravity and drag.
            double m = Math.abs(clientMotionY) < 0.005D ? 0.0D : clientMotionY;
            double y = clientY + m;
            if (y <= 64.0D) {
                y = 64.0D;
                m = 0.0D;
            }
            clientY = y;
            clientMotionY = (m - 0.08D) * 0.9800000190734863D;
        }
        // ClientCommonPacketListenerImpl.tick (in MultiPlayerGameMode.tick, before the movement packet): deferred
        // keep-alive answers go once the game is no longer frozen.
        while (!deferredKeepAlives.isEmpty()) {
            send(t, KEEPALIVE_ANSWER, deferredKeepAlives.poll());
        }
        int shape = shape(t);
        if (shape >= 0) {
            flyingY.add(clientY);
            flyingShape.add(shape);
            send(t, FLYING, ((long) Float.floatToIntBits(yaw) << 32)
                    | (Float.floatToIntBits(pitch) & 0xFFFFFFFFL));
        }
        if (increments > 0) {
            shownX += (clientTargetX - shownX) / increments;
            increments--;
        }
    }

    /** 1.21.2+ whose ticks ViaVersion 5.13+ ends with a movement packet. */
    private boolean tickEnds() {
        return cfg.tickEnd && Protocols.sendsTickEnd(cfg.protocol);
    }

    /**
     * The movement packet of this tick ({@link #POS}, {@link #LOOK}, {@link #GROUND}, {@link #STEP}), or -1 for none:
     * a 1.8 client sends a position and look every tick; a 1.9+ one as {@code LocalPlayer.sendPosition} does.
     */
    private int shape(long t) {
        boolean ground = clientY <= 64.0D;
        if (cfg.protocol == Protocols.V1_8 && !cfg.stepping) {
            return POS | LOOK | (ground ? GROUND : 0);
        }
        boolean aiming = cfg.movingTarget && fighting(t) && !cfg.restsAim;
        if (!aiming && t >= idleUntil) {
            idle = viaRandom.nextDouble() < (fighting(t) && cfg.fightIdleShare >= 0 ? cfg.fightIdleShare : cfg.idleShare);
            idleUntil = t + 1000 + viaRandom.nextInt(3001);
        }
        if (cfg.stepping && (aiming || !idle)) {
            stepped = !stepped;
        }
        double x = stepped ? cfg.stepBlocks : 0.0D;
        if (cfg.protocol == Protocols.V1_8) {
            return POS | LOOK | (ground ? GROUND : 0) | (stepped ? STEP : 0);
        }
        double dx = x - sentX;
        double dy = clientY - sentY;
        positionReminder++;
        boolean move = !sentAny || dx * dx + dy * dy > Protocols.movementThresholdSquared(cfg.protocol)
                || positionReminder >= 20;
        boolean rot = !sentAny || yaw != sentYaw || pitch != sentPitch;
        boolean groundChanged = ground != sentGround;
        sentAny = true;
        if (move) {
            sentX = x;
            sentY = clientY;
            positionReminder = 0;
        }
        if (rot) {
            sentYaw = yaw;
            sentPitch = pitch;
        }
        sentGround = ground;
        int flags = (ground ? GROUND : 0) | (stepped ? STEP : 0);
        if (move || rot) {
            return (move ? POS : 0) | (rot ? LOOK : 0) | flags;
        }
        // A status-only packet when onGround changed, or ViaVersion's for the tick end.
        return groundChanged || tickEnds() ? flags : -1;
    }

    /** The sword is up since the last tick. */
    private boolean blocking;
    /** {@link Config#cooldownTicks}: ticks until the next attack may come. */
    private int cooldownLeft;

    // Block-hitting: Config.blockUpMs (mouse events, ms) and Cheat.AUTOBLOCK (ticks).
    private final Random blockRandom;
    private boolean wasBlocking;
    /** A tick of this frame hit. */
    private boolean frameHit;
    /** This tick is the first of its frame: it reads the mouse events since the last such tick. */
    private boolean readsMouse = true;
    /** The next mouse event (ms, below 0: none planned): 0 left click, 1 right button down, 2 right button up. */
    private double nextMouse = -1;
    private int mouseEvent;
    private boolean useHeld;
    private int rightClickDelay;
    private long swordTick;
    private long swordAt;

    /** {@link Config#blockUpMs}: {@code Minecraft.runTick}'s clicks and use key for the hand's mouse events. */
    private int blocksByHand(long t, boolean wanted) {
        if (nextMouse < 0 && wanted) {
            nextMouse = t + blockRandom.nextInt(200);
            mouseEvent = 0;
        }
        int left = 0;
        int right = 0;
        while (readsMouse && nextMouse >= 0 && nextMouse <= t) {
            if (mouseEvent == 0) {
                if (!wanted) {
                    nextMouse = -1; // the fight is over
                    break;
                }
                left++;
                nextMouse += 40.0D * blockRandom.nextDouble();
            } else if (mouseEvent == 1) {
                right++;
                useHeld = true;
                nextMouse += handMs(cfg.blockUpMs);
            } else {
                useHeld = false;
                nextMouse += handMs(cfg.blockDownMs);
            }
            mouseEvent = (mouseEvent + 1) % 3;
        }
        if (rightClickDelay > 0) {
            rightClickDelay--;
        }
        if (blocking) {
            if (!useHeld) {
                send(t, RELEASE, 0);
                blocking = false;
            }
            return 0;
        }
        if (right > 0 || useHeld && rightClickDelay == 0) {
            rightClickDelay = 4;
            blocking = true;
        }
        return left;
    }

    private double handMs(double mean) {
        double sigma = cfg.blockSigma;
        return mean * Math.exp(sigma * blockRandom.nextGaussian() - sigma * sigma / 2.0D);
    }

    /** {@link Cheat#AUTOBLOCK}: one tick of the module. */
    private int autoBlocks(long t, boolean wanted) {
        swordTick++;
        if (blocking) {
            if (swordTick >= swordAt) {
                boolean hide = wanted && blockRandom.nextDouble() < cfg.cheatChance;
                if (!hide) {
                    flushOut(t);
                }
                hiding = hide;
                send(t, RELEASE, 0);
                blocking = false;
                swordAt = swordTick + cfg.downTicks;
            }
            return 0;
        }
        if (!wanted || swordTick < swordAt) {
            return 0;
        }
        swordAt = swordTick + cfg.upTicksMin + blockRandom.nextInt(cfg.upTicksMax - cfg.upTicksMin + 1);
        blocking = true;
        return 1;
    }

    /** {@link Cheat#AUTOBLOCK}: what waited goes on the wire. */
    private void show(long t) {
        hiding = cfg.holdsBlock && fighting(t);
        flushOut(t);
    }
    // LOGNORMAL clicker.
    private double nextPress = -1;
    private double comboCps;
    private long idleSince = -1;

    /** Presses this tick consumes (at most 2), planned in ms by a log-normal timing. */
    private int presses(long t, boolean wanted) {
        if (cfg.clicker.ordinal() >= Clicker.HUMANIZED.ordinal()) {
            return plannedPresses(t, wanted);
        }
        if (!wanted) {
            if (idleSince < 0) {
                idleSince = t;
            }
            if (t - idleSince > 250) {
                nextPress = -1;
            }
            return 0;
        }
        idleSince = -1;
        if (nextPress < 0) {
            comboCps = cfg.cpsMin + cheatRandom.nextDouble() * (cfg.cpsMax - cfg.cpsMin);
            nextPress = t;
        }
        int n = 0;
        while (nextPress <= t) {
            if (n < 2) {
                n++;
            }
            if (cfg.clicker == Clicker.FIXED) {
                nextPress += 1000.0D / cfg.cpsMin + (cheatRandom.nextDouble() * 2 - 1) * cfg.clickJitterMs;
            } else if (cfg.clicker == Clicker.BOUNDED || cfg.clicker == Clicker.DROP) {
                nextPress += 1000.0D / cfg.cpsMax + cheatRandom.nextDouble() * (1000.0D / cfg.cpsMin - 1000.0D / cfg.cpsMax);
                if (cfg.clicker == Clicker.DROP && cheatRandom.nextDouble() < cfg.dropChance) {
                    nextPress += cfg.dropMinMs + cheatRandom.nextDouble() * (cfg.dropMaxMs - cfg.dropMinMs);
                }
            } else {
                double sigma = cfg.clickSigma;
                double mu = Math.log(1000.0D / comboCps) - sigma * sigma / 2;
                nextPress += Math.max(10, Math.min(1000, Math.round(Math.exp(mu + sigma * cheatRandom.nextGaussian()))));
            }
        }
        return n;
    }

    // Clickers of the AutoClicker red team (HUMANIZED, PLAYBACK, BUTTERFLY, DRAG, BURST): planned press times, ms.
    private final ArrayDeque<Double> plan = new ArrayDeque<>();
    /** The last planned press (ms), or -1 before a combo. */
    private double planEnd = -1;
    /** HUMANIZED: consecutive ticks with one click, this run's cap, presses held for the next tick. */
    private int singleTicks;
    private int runCap;
    private int deferred;
    /** PLAYBACK: the recorded intervals (ms at speed 1, NaN between recordings) and the next one. */
    private double[] playbackMs;
    private int playbackIndex;
    /** DRAG: end of the current drag; BURST: end of the current on phase. */
    private double phaseEnd;
    /** HUMAN: the fitted hand (own random stream), made at the first combo. */
    private HumanClicks human;

    private int plannedPresses(long t, boolean wanted) {
        if (cfg.clicker == Clicker.TICKS) {
            return tickPresses(t, wanted);
        }
        if (!wanted) {
            if (idleSince < 0) {
                idleSince = t;
            }
            if (t - idleSince > 250) {
                if (human != null && planEnd >= 0) {
                    human.stop(idleSince);
                }
                plan.clear();
                planEnd = -1;
                deferred = 0;
                singleTicks = 0;
            }
            return 0;
        }
        idleSince = -1;
        if (cfg.clicker == Clicker.HUMAN && !readsMouse) {
            return 0; // a hand's clicks are all in the first tick of the frame, also when the ticks take time
        }
        if (planEnd < 0) {
            startCombo(t);
        }
        while (planEnd <= t + 50) {
            planMore();
        }
        int n = 0;
        while (!plan.isEmpty() && plan.peekFirst() <= t) {
            plan.pollFirst();
            n++;
        }
        if (cfg.clicker != Clicker.HUMANIZED) {
            return n;
        }
        n = Math.min(2, n + deferred);
        deferred = 0;
        if (n == 1 && singleTicks >= runCap) {
            // Would make the run one tick longer than this run's cap: the click waits for the next tick.
            deferred = 1;
            n = 0;
        }
        if (n == 1) {
            singleTicks++;
        } else {
            singleTicks = 0;
            runCap = cfg.runCapMin + cheatRandom.nextInt(cfg.runCapMax - cfg.runCapMin + 1);
        }
        return n;
    }

    private void startCombo(long t) {
        planEnd = t;
        plan.addLast((double) t);
        switch (cfg.clicker) {
            case HUMANIZED:
                comboCps = cfg.cpsMin + cheatRandom.nextDouble() * (cfg.cpsMax - cfg.cpsMin);
                runCap = cfg.runCapMin + cheatRandom.nextInt(cfg.runCapMax - cfg.runCapMin + 1);
                singleTicks = 0;
                break;
            case PLAYBACK:
                if (playbackMs == null) {
                    playbackMs = recordedIntervals(cfg.playbackTicks);
                }
                break;
            case BUTTERFLY:
                plan.addLast(t + pairDelay());
                planEnd = plan.peekLast();
                break;
            case DRAG:
                phaseEnd = t + cfg.dragMs;
                break;
            case BURST:
                phaseEnd = t + cfg.burstOnMs;
                break;
            case HUMAN:
                if (human == null) {
                    human = new HumanClicks(cfg.humanClicks, new Random(cfg.seed * 7919L + 29));
                }
                human.start(t);
                break;
            default:
                break;
        }
    }

    /** Plans the next press (two for a butterfly stroke) after {@link #planEnd}. */
    private void planMore() {
        double next;
        switch (cfg.clicker) {
            case HUMANIZED: {
                if (cfg.cpsMax > cfg.cpsMin) {
                    comboCps = Math.max(cfg.cpsMin, Math.min(cfg.cpsMax,
                            comboCps * Math.exp(0.03D * cheatRandom.nextGaussian())));
                }
                double sigma = cfg.clickSigma;
                double base = Math.max(10.0D, 1000.0D / comboCps - cfg.hesitationChance * cfg.hesitationMs);
                double delay = Math.max(10.0D, Math.exp(Math.log(base) - sigma * sigma / 2
                        + sigma * cheatRandom.nextGaussian()));
                if (cheatRandom.nextDouble() < cfg.hesitationChance) {
                    delay += -cfg.hesitationMs * Math.log(1.0D - cheatRandom.nextDouble());
                }
                next = planEnd + Math.min(1000.0D, delay);
                break;
            }
            case PLAYBACK: {
                double ms = Double.NaN;
                for (int k = 0; k < playbackMs.length && Double.isNaN(ms); k++) {
                    ms = playbackMs[playbackIndex];
                    playbackIndex = (playbackIndex + 1) % playbackMs.length;
                }
                next = planEnd + (Double.isNaN(ms) ? 100.0D : ms) / cfg.playbackSpeed;
                break;
            }
            case BUTTERFLY: {
                double period = 2000.0D / cfg.cpsMin;
                double stroke = planEnd - lastPairDelay + Math.max(lastPairDelay + 5.0D,
                        period * (1.0D + cfg.clickSigma * cheatRandom.nextGaussian()));
                plan.addLast(stroke);
                lastPairDelay = pairDelay();
                next = stroke + lastPairDelay;
                break;
            }
            case DRAG:
                next = planEnd + Math.max(5.0D, 1000.0D / cfg.dragCps * (1.0D + 0.25D * cheatRandom.nextGaussian()));
                if (next > phaseEnd) {
                    next = phaseEnd + cfg.dragGapMs * (0.5D + cheatRandom.nextDouble());
                    phaseEnd = next + cfg.dragMs;
                }
                break;
            case BURST:
                next = planEnd + 1000.0D / cfg.cpsMax
                        + cheatRandom.nextDouble() * (1000.0D / cfg.cpsMin - 1000.0D / cfg.cpsMax);
                if (next > phaseEnd) {
                    next = phaseEnd + cfg.burstOffMs * (0.5D + cheatRandom.nextDouble());
                    phaseEnd = next + cfg.burstOnMs;
                }
                break;
            case HUMAN:
                next = planEnd + human.interval();
                break;
            default:
                throw new IllegalStateException(cfg.clicker.name());
        }
        plan.addLast(next);
        planEnd = next;
    }

    /** TICKS: ticks to wait before the next click tick (-1 before a combo) and the gap before this one. */
    private int ticksToClick = -1;
    private int prevGap;
    /** TICKS: clicks of the last 60 ticks (the limiter) and the tick count. */
    private final int[] clickRing = new int[60];
    private long tickIndex;

    private int tickPresses(long t, boolean wanted) {
        if (!wanted) {
            if (idleSince < 0) {
                idleSince = t;
            }
            if (t - idleSince > 250) {
                ticksToClick = -1;
            }
            return 0;
        }
        idleSince = -1;
        if (ticksToClick < 0) {
            ticksToClick = 0;
            singleTicks = 0;
            prevGap = 0;
            runCap = cfg.runCapMin + cheatRandom.nextInt(cfg.runCapMax - cfg.runCapMin + 1);
        }
        tickIndex++;
        clickRing[(int) (tickIndex % clickRing.length)] = 0;
        if (ticksToClick > 0) {
            ticksToClick--;
            return 0;
        }
        int n = 1;
        int g = tickGap();
        while (g == 0 && n < 4) {
            n++;
            g = tickGap();
        }
        g = Math.max(1, g);
        if (cfg.tickCap20 > 0) {
            // The limiter: as many clicks as the caps leave, the rest of the tick's clicks dropped.
            int last20 = 0;
            int last60 = 0;
            for (int k = 1; k < 60; k++) {
                int c = clickRing[(int) ((tickIndex - k + clickRing.length) % clickRing.length)];
                last60 += c;
                if (k < 20) {
                    last20 += c;
                }
            }
            n = Math.min(n, Math.min(cfg.tickCap20 - last20, cfg.tickCap60 - last60));
            if (n <= 0) {
                ticksToClick = 0;
                singleTicks = 0;
                prevGap = 2;
                return 0;
            }
        }
        clickRing[(int) (tickIndex % clickRing.length)] = n;
        singleTicks = n == 1 ? (prevGap == 1 ? singleTicks + 1 : 1) : 0;
        if (g == 1 && n == 1 && singleTicks >= runCap) {
            // One more single click in the next tick would make the run longer than this run's cap.
            g = 2;
        }
        if (n != 1 || g != 1) {
            runCap = cfg.runCapMin + cheatRandom.nextInt(cfg.runCapMax - cfg.runCapMin + 1);
        }
        prevGap = g;
        ticksToClick = g - 1;
        return n;
    }

    private int tickGap() {
        double r = cheatRandom.nextDouble();
        if (r < cfg.tickP0) {
            return 0;
        }
        r -= cfg.tickP0;
        if (r < cfg.tickP2) {
            return 2;
        }
        r -= cfg.tickP2;
        if (r < cfg.tickPTail) {
            return Math.min(20, 3 + (int) (-cfg.tickTailMean * Math.log(1.0D - cheatRandom.nextDouble())));
        }
        return 1;
    }

    /** BUTTERFLY: the other finger's press after the first, and the last one drawn. */
    private double lastPairDelay;

    private double pairDelay() {
        lastPairDelay = Math.max(1.0D, cfg.pairMs * (1.0D + 0.3D * cheatRandom.nextGaussian()));
        return lastPairDelay;
    }

    /**
     * PLAYBACK: intervals between the recorded clicks in ms, each click at a random point of its tick (clicks of one
     * tick in order); NaN between recordings and across pauses of more than 20 ticks.
     */
    private double[] recordedIntervals(int[] ticks) {
        double[] ms = new double[Math.max(1, ticks.length)];
        Arrays.fill(ms, Double.NaN);
        double last = Double.NaN;
        int lastTick = -1;
        double[] within = new double[8];
        for (int i = 0; i < ticks.length; ) {
            int tick = ticks[i];
            int j = i;
            while (j < ticks.length && ticks[j] == tick) {
                j++;
            }
            if (tick < 0) {
                last = Double.NaN;
                lastTick = -1;
                i = j;
                continue;
            }
            int k = Math.min(within.length, j - i);
            for (int c = 0; c < k; c++) {
                within[c] = cheatRandom.nextDouble();
            }
            Arrays.sort(within, 0, k);
            for (int c = 0; c < k; c++) {
                double at = (tick + within[c]) * 50.0D;
                if (!Double.isNaN(last) && tick - lastTick <= 20) {
                    ms[i + c] = at - last;
                }
                last = at;
            }
            lastTick = tick;
            i = j;
        }
        return ms;
    }

    // Timer and TickBase cheats: the vanilla timer at a speed the cheat sets, plus shifted ticks.
    private double partialTicks;
    private long lastFrame = -1;
    private int tickCount;
    private double balanceTicks;
    private boolean spending;
    private boolean wasInReach;
    private long lastShift = -1_000_000;
    private long pauseUntil = -1;
    private int pausedTicks;
    /** Part of a skipped tick made up so far at {@code tickShiftCatchUp}. */
    private double madeUp;
    private int skipTicks;
    private int rangeTicks;
    private int nextRange = -1;

    private boolean shiftsTicks() {
        switch (cfg.cheat) {
            case TIMER_PULSE:
            case TICKBASE_CHARGE:
            case TICKBASE_PAST:
            case TICKBASE_FUTURE:
            case TIMER_RANGE:
                return true;
            default:
                return false;
        }
    }

    /** The game speed the cheat asks for in this frame. */
    private double cheatSpeed(long t) {
        switch (cfg.cheat) {
            case TIMER_PULSE: {
                int cycle = cfg.pulseSlowTicks + cfg.pulseFastTicks;
                return tickCount % cycle < cfg.pulseSlowTicks ? cfg.pulseSlow : cfg.pulseFast;
            }
            case TICKBASE_CHARGE: {
                if (!fighting(t)) {
                    spending = false;
                    return 1.0D;
                }
                if (inReachNow && balanceTicks > 0) {
                    if (!spending) {
                        spending = true;
                        forceAttack = true;
                    }
                    return 5.0D;
                }
                spending = false;
                return !inReachNow && balanceTicks < 3 ? 0.9D : 1.0D;
            }
            case TIMER_RANGE: {
                if (rangeTicks <= 0) {
                    return 1.0D;
                }
                double progress = rangeTicks / 10.0D;
                return progress < 0.5D ? 1.5D : progress < 0.8D ? 0.45D : 1.0D;
            }
            default:
                return 1.0D;
        }
    }

    private void shiftedFrame(long t) {
        if (lastFrame < 0) {
            lastFrame = t;
        }
        double speed = cheatSpeed(t);
        double sinceFrame = (t - lastFrame) / 50.0D;
        partialTicks += sinceFrame * speed;
        if (cfg.cheat == Cheat.TICKBASE_CHARGE) {
            balanceTicks += (t - lastFrame) / 50.0D * (1.0D - speed);
        }
        lastFrame = t;
        int due = (int) partialTicks;
        partialTicks -= due;
        if (due > 10) {
            due = 10;
        }
        boolean entering = fighting(t) && inReachNow && !wasInReach && t - lastShift >= cfg.tickShiftCooldownMs;
        wasInReach = inReachNow;
        if (entering && cfg.cheat == Cheat.TICKBASE_PAST) {
            lastShift = t;
            pauseUntil = t + (cfg.tickShift + cfg.tickShiftLost) * 50L;
        } else if (entering && cfg.cheat == Cheat.TICKBASE_FUTURE) {
            lastShift = t;
            due += cfg.tickShift;
            skipTicks = cfg.tickShift;
            forceAttack = true;
        }
        if (t < pauseUntil) {
            pausedTicks = Math.min(cfg.tickShift, pausedTicks + due);
            return;
        }
        if (pausedTicks > 0) {
            int back = pausedTicks;
            if (cfg.tickShiftCatchUp > 0) {
                madeUp += sinceFrame * (cfg.tickShiftCatchUp - 1.0D);
                back = Math.min(pausedTicks, (int) madeUp);
                madeUp = back == pausedTicks ? 0.0D : madeUp - back;
            }
            due += back;
            pausedTicks -= back;
            forceAttack = true;
        }
        clickTicks = due;
        for (int k = 0; k < due; k++) {
            if (skipTicks > 0 && t > lastShift) {
                skipTicks--;
                continue;
            }
            tick(t, t);
            tickCount++;
            if (cfg.cheat == Cheat.TIMER_RANGE) {
                if (rangeTicks > 0) {
                    rangeTicks--;
                } else if (fighting(t) && inReachNow) {
                    if (nextRange < 0) {
                        nextRange = 30 + cheatRandom.nextInt(31);
                    }
                    if (--nextRange == 0) {
                        rangeTicks = 10;
                        nextRange = -1;
                    }
                }
            }
        }
    }
}
