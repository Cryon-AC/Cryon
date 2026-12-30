package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Simulated 1.8.9 client clock against the server, for the timer checks and TickBase. Produces the server-side wire log
 * ({@link ConnectionEvents} calls in arrival order) of one connection:
 * <ul>
 *   <li>the server writes one own transaction per tick (50 ms, optionally with lagging server ticks);</li>
 *   <li>the client runs frames; each frame first processes every packet that has arrived (answering transactions)
 *       and then runs the ticks {@code Minecraft.Timer} grants: elapsed time (none after a frame gap over 1 s)
 *       times {@code timeSyncAdjustment}, clamped to 1 s, times {@code timerSpeed} and 20, whole ticks taken, at
 *       most 10 per frame; one flying packet per tick;</li>
 *   <li>both directions are TCP streams: per-packet delay plus jitter (shared by packets sent in the same moment),
 *       never reordered, with optional stalls that
 *       hold every packet until the stall ends (packets then arrive in one clump).</li>
 * </ul>
 * {@code timerSpeed} above 1 is a timer cheat; a legitimate client with a fast clock is a speed of, say, 1.0005.
 */
public final class TimerSimulation {

    public static final class Profile {
        String name = "ideal";
        public double pingMs = 20;
        public double jitterMs = 0;
        public double fps = 60;
        public double fpsJitter = 0.2;
        /** Chance per second of a client freeze (a frame that takes long), and its length range. */
        public double freezePerSecond = 0;
        public double freezeMinMs = 100;
        public double freezeMaxMs = 2000;
        /** The freeze is in the frame's last tick, before that sends its packet, and not after the ticks. */
        boolean freezeInTick;
        /** Chance per second of an uplink (client to server) stall, and its length range. */
        public double uplinkStallPerSecond = 0;
        public double downlinkStallPerSecond = 0;
        public double stallMinMs = 200;
        public double stallMaxMs = 3000;
        /**
         * Chance that a packet's segment is lost: it waits for its retransmission (200-250 ms and a round trip) and
         * everything behind it with it, also the later packets of the same frame.
         */
        public double packetLoss = 0;
        /** Chance per server tick that it overruns, and by how much at most. */
        public double serverLagPerTick = 0;
        public double serverLagMaxMs = 300;
        /** Own transactions written between two ticks' (one follows every packet that moves a target), per second. */
        public double extraTransactionsPerSecond = 0;
        /** Length of the loading freeze before the first frame. */
        double joinFreezeMs = 1500;
        /** Death screen / world loading: chance per second, and length range, of a pause without any tick. */
        public double tickPausePerSecond = 0;
        double tickPauseMinMs = 1000;
        double tickPauseMaxMs = 8000;
        /**
         * Cheat only, from {@code cheatFromMs} on: the client holds every outgoing packet for {@code cheatHoldMs}
         * every {@code cheatHoldEveryMs} (a short Blink), so the server sees a tick gap without lost ticks.
         */
        double cheatHoldEveryMs = 0;
        double cheatHoldMs = 0;
        /**
         * Cheat only, from {@code cheatFromMs} on: pulse timer. {@code pulseFastMs} at the cheat speed, then
         * {@code pulseSlowMs} at {@code pulseSlowSpeed} (0 = no ticks while the game keeps running), repeated.
         */
        double pulseFastMs = 0;
        double pulseSlowMs = 0;
        double pulseSlowSpeed = 1.0D;
        /**
         * Frames on a fixed schedule ({@code Display.sync}, an FPS cap such as an unfocused limit) instead of jittered
         * frame times. A freeze is then a frame that takes long: within two frame times the schedule keeps its phase,
         * after that it restarts from the frame's end ({@code nextFrame = max(nextFrame + interval, now)}).
         */
        boolean steadyFrames;
        /**
         * Chance per frame, and most length, of a pause between the client reading its clock for the frame (which fixes
         * the frame's ticks) and handling the packets that have arrived: a loaded machine gives the CPU to others there.
         */
        double clockPauseChance = 0;
        double clockPauseMs = 0;
        /** Steady frames: the sleep before a frame ends late by this much on average. */
        double sleepOvershootMs = 0;
        /** Tabbed out (frames at {@code tabOutFps}) for a random length in the range, every this many ms (0: never). */
        double tabOutEveryMs = 0;
        double tabOutMinMs;
        double tabOutMaxMs;
        double tabOutFps = 10;
        /**
         * Extra one-way delay {fromMs, toMs, extraMs} by send time, on top of ping and jitter: a congested downlink
         * (bufferbloat while something downloads) or uplink. Packets still never overtake each other.
         */
        double[][] downlinkExtra = new double[0][];
        double[][] uplinkExtra = new double[0][];
        /**
         * Windows {fromMs, toMs} of server time: the server puts the client's camera on another entity ({@code S43})
         * after the first transaction from {@code fromMs} on and back after the first from {@code toMs} on. While the
         * client has processed the first and not the second it runs its ticks but sends no flying packet (client
         * reference M1); transactions are still answered.
         */
        double[][] cameraAway = new double[0][];
        /**
         * Windows {fromMs, toMs} in which the whole server stands still (a stop-the-world GC pause): nothing is written
         * and nothing is read. Transactions due meanwhile are written at its end, packets that arrive meanwhile are
         * read at its end.
         */
        double[][] serverPauses = new double[0][];
        /**
         * A modern client ({@code DeltaTracker.Timer}, 1.21.11): no clock sync, no 1 s limit, the frame's ticks counted
         * before its packets are processed, and ticks as long as the server's {@code /tick} makes them.
         */
        boolean modern;
        /**
         * When the client handles what arrived: at the start of a frame, and what comes meanwhile in the next one
         * (1.8-1.13, the lock on {@code scheduledTasks}).
         */
        Handling handling = Handling.FRAME;
        /** Packets that take the client long (chunks, a new world): bursts per second, packets in one, ms for each. */
        public double loadsPerSecond = 0;
        int loadPackets = 20;
        public double loadMs = 5;
        /** Windows instead of chunks. */
        boolean loadsWindows;
        /** Something that a client takes long over only in the first seconds of a game: nobody is told of it. */
        boolean loadsUntold;
        /** How long a tick takes the client, up to twice as long, and while it is busy (chance per second, for up to). */
        double tickMs = 0;
        double busyPerSecond = 0;
        double busyMaxMs = 3000;
        double busyTickMs = 0;
        /** Chance that a frame turns the view: the mouse is read once a frame, after its ticks. */
        public double turning = 0;
        /** Every tick moves the player. */
        boolean walks;
        /** Modern server: {atMs, rate, frozen (1), steps}: {@code /tick rate}, {@code freeze} and {@code step}. */
        double[][] tickRates = new double[0][];
        /** The timer runs only until this time (ms); after it the client keeps real time again. */
        double cheatUntilMs = Double.MAX_VALUE;

        /** The timer and the packet handling of a client of {@code protocol}. */
        public Profile client(int protocol) {
            modern = protocol == Protocols.V1_21_11;
            handling = Protocols.legacy(protocol) ? Handling.TICK
                    : protocol >= Protocols.V1_14 ? Handling.DRAIN : Handling.FRAME;
            return this;
        }

        Profile named(String n) {
            name = n;
            return this;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    enum Handling {
        FRAME,
        /** 1.14+ ({@code BlockableEventLoop.runAllTasks}): until nothing waits, also what arrives meanwhile. */
        DRAIN,
        /** 1.7 ({@code NetworkManager.processReceivedPackets}): in every tick, until nothing waits. */
        TICK
    }

    private static final int SERVER_TX = 0;
    private static final int CLIENT_TX = 1;
    private static final int CLIENT_FLYING = 2;
    private static final int SERVER_CAMERA = 3;
    private static final int SERVER_JOIN = 4;
    private static final int SERVER_TICK_RATE = 5;
    private static final int SERVER_LOAD = 6;
    /** {@link #SERVER_CAMERA} ids: onto another entity, back onto the player. */
    private static final short CAMERA_AWAY = 1;
    private static final short CAMERA_BACK = 0;
    private static final int SELF = 1;

    private static final class Ev {
        final double t;
        final long order;
        final int type;
        final short id;

        Ev(double t, long order, int type, short id) {
            this.t = t;
            this.order = order;
            this.type = type;
            this.id = id;
        }
    }

    private final Profile p;
    private final Random rnd;
    private final List<Ev> events = new ArrayList<>();
    private long order;

    // Stall windows, generated up front: [start, end) pairs in ms.
    private final List<double[]> uplinkStalls = new ArrayList<>();
    private final List<double[]> downlinkStalls = new ArrayList<>();
    private final List<double[]> tabOuts = new ArrayList<>();
    private double lastUplink;
    private double lastUplinkSent = Double.NaN;
    private double lastUplinkDelay;

    // The client: packets on their way to it {arrival, id, type}, the next one it handles, and what they told it.
    private final List<double[]> downlink = new ArrayList<>();
    private int next;
    private boolean silent;
    /** The view, and the one that was last sent. */
    private short view = 1;
    private short sentView = 1;
    private double tickMs = 50;
    private boolean frozen;
    private int steps;

    public TimerSimulation(Profile profile, long seed) {
        this.p = profile;
        this.rnd = new Random(seed);
    }

    /**
     * Simulates {@code durationMs} of play. The client runs at {@code timerSpeed} from {@code cheatFromMs} on (1.0
     * before). Returns the number of ticks the client ran.
     */
    public long run(double durationMs, double timerSpeed, double cheatFromMs, ConnectionEvents sink) {
        stalls(uplinkStalls, p.uplinkStallPerSecond, durationMs);
        stalls(downlinkStalls, p.downlinkStallPerSecond, durationMs);
        for (double h = p.tabOutEveryMs; p.tabOutEveryMs > 0 && h < durationMs; h += p.tabOutEveryMs) {
            tabOuts.add(new double[]{h, h + p.tabOutMinMs + rnd.nextDouble() * (p.tabOutMaxMs - p.tabOutMinMs)});
        }
        if (p.cheatHoldEveryMs > 0) {
            for (double h = cheatFromMs + p.cheatHoldEveryMs; h < durationMs; h += p.cheatHoldEveryMs) {
                uplinkStalls.add(new double[]{h, h + p.cheatHoldMs});
            }
        }

        // Server: transaction writes (and camera packets right behind them) and their arrival at the client.
        double lastDown = 0;
        double s = 0;
        int k = 0;
        int rates = 0;
        int camera = 0;
        boolean away = false;
        if (p.cameraAway.length > 0) {
            add(0, SERVER_JOIN, (short) SELF);
        }
        for (double[] w : p.serverPauses) {
            uplinkStalls.add(new double[]{w[0], w[1]});
        }
        while (s < durationMs) {
            short id = (short) (-1 - (k % 32767));
            double write = s;
            for (double[] w : p.serverPauses) {
                if (write >= w[0] && write < w[1]) {
                    write = w[1];
                }
            }
            add(write, SERVER_TX, id);
            double arrive = Math.max(lastDown, write + oneWay() + extra(p.downlinkExtra, write));
            arrive = stalled(downlinkStalls, arrive) + lost();
            lastDown = arrive;
            downlink.add(new double[]{arrive, id, SERVER_TX});
            if (camera < p.cameraAway.length && write >= p.cameraAway[camera][away ? 1 : 0]) {
                short which = away ? CAMERA_BACK : CAMERA_AWAY;
                add(write, SERVER_CAMERA, which);
                downlink.add(new double[]{arrive, which, SERVER_CAMERA});
                camera += away ? 1 : 0;
                away = !away;
            }
            if (rates < p.tickRates.length && write >= p.tickRates[rates][0]) {
                add(write, SERVER_TICK_RATE, (short) rates);
                downlink.add(new double[]{arrive, rates, SERVER_TICK_RATE});
                rates++;
            }
            if (p.loadsPerSecond > 0 && rnd.nextDouble() < p.loadsPerSecond / 20.0D) {
                for (int i = 0; i < p.loadPackets; i++) {
                    add(write, SERVER_LOAD, (short) i);
                    downlink.add(new double[]{arrive, p.loadMs * 2 * rnd.nextDouble(), SERVER_LOAD});
                }
            }
            k++;
            if (p.extraTransactionsPerSecond > 0 && rnd.nextDouble() < p.extraTransactionsPerSecond / 20.0D) {
                double at = Math.max(write, s + rnd.nextDouble() * 50);
                id = (short) (-1 - (k % 32767));
                add(at, SERVER_TX, id);
                lastDown = stalled(downlinkStalls, Math.max(lastDown, at + oneWay() + extra(p.downlinkExtra, at)))
                        + lost();
                downlink.add(new double[]{lastDown, id, SERVER_TX});
                k++;
            }
            // The server's own ticks (and so its transactions) follow the rate too, also while the game is frozen.
            s += (rates == 0 ? 50 : 1000.0D / p.tickRates[rates - 1][1]) + (rnd.nextDouble() < p.serverLagPerTick ? rnd.nextDouble() * p.serverLagMaxMs : 0);
        }

        // Client frames.
        long ticks = 0;
        double t = p.joinFreezeMs;
        double lastTimer = 0;
        double lastFrame = t;
        double lastSyncSys = 0;
        double lastSyncHr = 0;
        double syncAccumulated = 0;
        double syncAdjustment = 1.0D;
        double partial = 0;
        double pauseUntil = -1;
        double nextFrame = t;
        boolean runs = true;
        double busyUntil = -1;
        while (t < durationMs) {
            double targetMs = runs ? Math.max(50, tickMs) : 50;
            double clock = t;
            if (p.clockPauseChance > 0 && rnd.nextDouble() < p.clockPauseChance) {
                t += rnd.nextDouble() * p.clockPauseMs;
            }
            double now = p.handling == Handling.TICK ? t : handle(t, p.handling == Handling.DRAIN);
            t = clock;
            double speed = t >= cheatFromMs && t < p.cheatUntilMs ? timerSpeed : 1.0D;
            if (t >= cheatFromMs && p.pulseFastMs > 0
                    && (t - cheatFromMs) % (p.pulseFastMs + p.pulseSlowMs) >= p.pulseFastMs) {
                speed = p.pulseSlowSpeed;
            }
            // Minecraft.Timer.updateTimer, with the system and high-resolution clocks equal. A frame more than 1 s
            // after the previous one gets no time at all, and the next clock sync (which then spans the freeze)
            // pulls timeSyncAdjustment down, so the client runs slow for some seconds after a long freeze.
            double sinceSync = t - lastSyncSys;
            if (sinceSync >= 0 && sinceSync <= 1000) {
                syncAccumulated += sinceSync;
                if (syncAccumulated > 1000) {
                    double ratio = syncAccumulated / (t - lastSyncHr);
                    syncAdjustment += (ratio - syncAdjustment) * 0.20000000298023224D;
                    lastSyncHr = t;
                    syncAccumulated = 0;
                }
            } else {
                lastTimer = t;
            }
            lastSyncSys = t;
            double elapsed = Math.min(1.0D, Math.max(0.0D, (t - lastTimer) / 1000.0D * syncAdjustment));
            if (p.modern) {
                partial += (t - lastFrame) / targetMs * speed;
            } else {
                partial += elapsed * speed * 20.0D;
            }
            lastFrame = t;
            lastTimer = t;
            int n = (int) partial;
            partial -= n;
            n = Math.min(n, 10);
            if (t >= pauseUntil) {
                if (p.busyPerSecond > 0 && t >= busyUntil && rnd.nextDouble() < p.busyPerSecond * n / 20.0D) {
                    busyUntil = t + rnd.nextDouble() * p.busyMaxMs;
                }
                for (int i = 0; i < n; i++) {
                    if (p.handling == Handling.TICK) {
                        now = handle(now, true);
                    }
                    double cost = t < busyUntil ? p.busyTickMs : p.tickMs;
                    now += cost > 0 ? cost * 2 * rnd.nextDouble() : 0;
                    if (p.freezeInTick && i == n - 1 && rnd.nextDouble() < p.freezePerSecond * n / 20.0D) {
                        now += freeze();
                    }
                    if (!silent) {
                        uplink(now, CLIENT_FLYING, view == sentView ? 0 : view);
                        sentView = view;
                    }
                    ticks++;
                    // TickRateManager.tick
                    runs = !frozen || steps > 0;
                    steps = Math.max(0, steps - 1);
                }
            }
            if (p.turning > 0 && rnd.nextDouble() < p.turning) {
                view = (short) (view % 1000 + 1);
            }
            double fps = p.fps;
            for (double[] w : tabOuts) {
                if (t >= w[0] && t < w[1]) {
                    fps = p.tabOutFps;
                }
            }
            double frame = 1000.0D / fps * (p.steadyFrames ? 1.0D
                    : 1.0D + (rnd.nextDouble() * 2 - 1) * p.fpsJitter);
            double work = 0.0D;
            if (!p.freezeInTick && rnd.nextDouble() < p.freezePerSecond * frame / 1000.0D) {
                work = freeze();
                frame = work;
            }
            if (t >= pauseUntil && rnd.nextDouble() < p.tickPausePerSecond * frame / 1000.0D) {
                pauseUntil = t + p.tickPauseMinMs + rnd.nextDouble() * (p.tickPauseMaxMs - p.tickPauseMinMs);
            }
            if (p.steadyFrames) {
                // Display.sync: sleep until the frame's slot, then the next slot is one interval later, or now when
                // the frame ran past it (the schedule restarts with a new phase).
                double end = Math.max(Math.max(t + work, now), nextFrame);
                nextFrame = Math.max(nextFrame + 1000.0D / fps, end);
                t = end + (p.sleepOvershootMs > 0 ? -Math.log(1 - rnd.nextDouble()) * p.sleepOvershootMs : 0);
            } else {
                t = Math.max(t + frame, now > clock ? now + 2 : 0);
            }
        }

        events.sort((a, b) -> a.t != b.t ? Double.compare(a.t, b.t) : Long.compare(a.order, b.order));
        double walked = 0;
        for (Ev e : events) {
            long nanos = Math.round(e.t * 1e6);
            walked += e.type == CLIENT_FLYING && p.walks ? 0.2D : 0.0D;
            switch (e.type) {
                case SERVER_TX:
                    sink.serverTransaction(nanos, 0, e.id, false);
                    break;
                case SERVER_JOIN:
                    sink.serverJoinGame(nanos, SELF);
                    break;
                case SERVER_TICK_RATE:
                    double[] to = p.tickRates[e.id];
                    sink.serverTickRate(nanos, (float) to[1], to[2] != 0);
                    if (to[3] > 0) {
                        sink.serverTickSteps(nanos, (int) to[3]);
                    }
                    break;
                case SERVER_CAMERA:
                    sink.serverCamera(nanos, e.id == CAMERA_AWAY ? SELF + 1 : SELF);
                    break;
                case SERVER_LOAD:
                    if (p.loadsWindows) {
                        sink.serverOpenWindow(nanos, 1);
                    } else if (!p.loadsUntold) {
                        sink.traceChunk(nanos, ConnectionEvents.CHUNK_LOAD, e.id, 0);
                    }
                    break;
                case CLIENT_TX:
                    sink.clientTransaction(nanos, 0, e.id, true);
                    break;
                default:
                    sink.clientFlying(nanos, p.walks, walked, 0, 0, e.id != 0, e.id * 0.3F, 0, true);
                    break;
            }
        }
        return ticks;
    }

    private double freeze() {
        return p.freezeMinMs + rnd.nextDouble() * (p.freezeMaxMs - p.freezeMinMs);
    }

    /**
     * The client handles what had arrived when it began at {@code t}, with {@code drain} also what arrives meanwhile.
     * Returns when it is done.
     */
    private double handle(double t, boolean drain) {
        double now = t;
        while (next < downlink.size() && downlink.get(next)[0] <= (drain ? now : t)) {
            double[] in = downlink.get(next++);
            if (in[2] == SERVER_LOAD) {
                now += in[1];
            } else if (in[2] == SERVER_CAMERA) {
                silent = in[1] == CAMERA_AWAY;
            } else if (in[2] == SERVER_TICK_RATE) {
                double[] to = p.tickRates[(int) in[1]];
                tickMs = 1000.0D / to[1];
                frozen = to[2] != 0;
                steps = (int) to[3];
            } else {
                uplink(now, CLIENT_TX, (short) in[1]);
            }
        }
        return now;
    }

    private void uplink(double sentAt, int type, short id) {
        double delay = oneWay();
        if (sentAt == lastUplinkSent) {
            // Packets written in the same moment (a frame's answers and its ticks) travel back to back.
            delay = lastUplinkDelay;
        }
        lastUplinkSent = sentAt;
        lastUplinkDelay = delay;
        double arrive = Math.max(lastUplink, sentAt + delay + extra(p.uplinkExtra, sentAt));
        arrive = stalled(uplinkStalls, arrive) + lost();
        lastUplink = arrive;
        add(arrive, type, id);
    }

    private double lost() {
        return p.packetLoss > 0 && rnd.nextDouble() < p.packetLoss ? 200 + p.pingMs + rnd.nextDouble() * 50 : 0;
    }

    private double oneWay() {
        return p.pingMs / 2 + rnd.nextDouble() * p.jitterMs;
    }

    private void add(double t, int type, short id) {
        events.add(new Ev(t, order++, type, id));
    }

    private void stalls(List<double[]> out, double perSecond, double durationMs) {
        if (perSecond <= 0) {
            return;
        }
        double t = 0;
        while (true) {
            t += -Math.log(1 - rnd.nextDouble()) / perSecond * 1000.0D;
            if (t >= durationMs) {
                return;
            }
            double len = p.stallMinMs + rnd.nextDouble() * (p.stallMaxMs - p.stallMinMs);
            out.add(new double[]{t, t + len});
            t += len;
        }
    }

    private static double extra(double[][] windows, double sentAt) {
        for (double[] w : windows) {
            if (sentAt >= w[0] && sentAt < w[1]) {
                return w[2];
            }
        }
        return 0.0D;
    }

    private static double stalled(List<double[]> stalls, double arrive) {
        for (double[] w : stalls) {
            if (arrive >= w[0] && arrive < w[1]) {
                return w[1];
            }
        }
        return arrive;
    }
}
