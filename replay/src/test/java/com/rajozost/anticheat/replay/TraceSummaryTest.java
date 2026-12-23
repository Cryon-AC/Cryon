package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Compact text summary of a trace for fix threads: header, flags per check, and only the ticks around each flag.
 * {@code ./gradlew :replay:traceSummary -Dsummary=<file.actrace or folder> [-Dsummary.check=ReachA,Timer]
 * [-Dsummary.window=10] [-Dsummary.windows=6] [-Dsummary.out=<file or folder>]}. See docs/TRACE-SUMMARY.md.
 */
class TraceSummaryTest {

    private static final int MAX_FLAG_LINES = 40;
    private static final int MAX_DETAIL = 240;

    @Test
    void summary() throws IOException {
        String path = System.getProperty("summary");
        if (path == null) {
            return;
        }
        String[] filter = splitFilter(System.getProperty("summary.check", ""));
        int window = Integer.getInteger("summary.window", 10);
        int maxWindows = Integer.getInteger("summary.windows", 6);
        String out = System.getProperty("summary.out");
        File in = new File(path);
        File[] files = in.isDirectory() ? in.listFiles((d, n) -> n.endsWith(".actrace")) : new File[]{in};
        if (files == null || files.length == 0) {
            throw new IOException("no .actrace at " + path);
        }
        Arrays.sort(files);
        for (File f : files) {
            File target = out == null ? new File(f.getPath() + ".summary.txt")
                    : files.length > 1 || new File(out).isDirectory() ? new File(out, f.getName() + ".summary.txt")
                    : new File(out);
            if (target.getParentFile() != null) {
                target.getParentFile().mkdirs();
            }
            try (PrintWriter w = new PrintWriter(target, "UTF-8")) {
                summarize(f, filter, window, maxWindows, w);
            }
            System.out.println("summary " + target.getAbsolutePath() + " (" + target.length() + " bytes)");
        }
    }

    private static String[] splitFilter(String s) {
        return s.trim().isEmpty() ? new String[0] : s.trim().split("\\s*,\\s*");
    }

    private static boolean wanted(String id, String[] filter) {
        if (filter.length == 0) {
            return true;
        }
        for (String f : filter) {
            if (id.regionMatches(true, 0, f, 0, f.length())) {
                return true;
            }
        }
        return false;
    }

    static void summarize(File file, String[] filter, int window, int maxWindows, PrintWriter w) throws IOException {
        Timeline line = new Timeline();
        String[] header = new String[2];
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            TraceReader reader = new TraceReader(in);
            header[0] = reader.playerName();
            header[1] = reader.comment();
        }
        CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
        String[] corpusLine = new String[1];
        TraceWorld world = new TraceWorld();
        PredictionChecks prediction = new PredictionChecks(() -> cfg, line::flag);
        CorpusTest.run("", file.getName(), () -> new FileInputStream(file), "pending", "", () -> cfg,
                new CorpusTest.Probe() {
                    @Override
                    public void onViolation(Violation v) {
                        line.flag(v);
                    }

                    @Override
                    public ConnectionEvents tap() {
                        return new ConnectionEventsTee(line, new NoOpConnectionEvents() {
                            @Override
                            public void traceBlock(long nanos, int x, int y, int z, int state) {
                                world.block(x, y, z, state);
                            }

                            @Override
                            public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
                                world.chunk(kind, chunkX, chunkZ, line.ctx.latency().sentSequence());
                            }
                        });
                    }

                    @Override
                    public void attach(PlayerContext ctx) {
                        ctx.addTickListener((p, nanos) -> {
                            if (p.self().hasPosition() && p.self().positionExact()) {
                                world.position(p.self().x(), p.self().y(), p.self().z(), p.self().onGround());
                            }
                        });
                        ctx.addTickListener(prediction);
                        ctx.addMotionListener(prediction);
                        ctx.addItemUseListener(prediction);
                        ctx.addAttackListener(prediction);
                        ctx.addFlagListener(prediction);
                        ctx.addTickListener((p, nanos) -> prediction.drain(world));
                        line.ctx = ctx;
                    }

                    @Override
                    public void summary(String s) {
                        corpusLine[0] = s;
                    }
                });

        double seconds = (line.lastNanos - line.firstNanos) / 1e9;
        w.printf(Locale.ROOT, "# %s%nplayer %s, comment \"%s\"%n", file.getName(), header[0], header[1]);
        w.printf(Locale.ROOT, "%.1f s, %d ticks (%.2f/s), %d attacks, %d swings, tx %d/%d, blocks %s, RTT median %.0f ms%n",
                seconds, line.ticks.size(), seconds > 0 ? line.ticks.size() / seconds : 0, line.attacks, line.swings,
                line.txOut, line.txIn, world.recorded() ? "yes" : "no",
                line.ctx == null ? -1 : line.ctx.latency().medianRttNanos() / 1e6);
        if (corpusLine[0] != null) {
            // Only the checks that judged or failed something: "ID 0/0" entries say nothing.
            w.println("stats: " + corpusLine[0].replaceAll(" [A-Za-z]+[A-Z] 0/0( \\([^)]*\\))?(?=[ ;]|$)", "").trim());
        }

        if (!world.recorded()) {
            // PredictionA needs the trace's blocks; without them every wall and step looks like a cheat.
            line.flags.removeIf(f -> f.v.check.family().equals("Prediction"));
            w.println("PredictionA skipped: trace has no blocks");
        }
        Map<String, int[]> perCheck = new TreeMap<>();
        for (Flag f : line.flags) {
            int[] c = perCheck.computeIfAbsent(f.v.check.id(), k -> new int[2]);
            c[0]++;
            if (f.v.confirmed) {
                c[1]++;
            }
        }
        StringBuilder counts = new StringBuilder("flags:");
        perCheck.forEach((id, c) -> counts.append(' ').append(id).append(' ').append(c[0]).append(" (").append(c[1])
                .append(" conf)"));
        w.println(perCheck.isEmpty() ? "flags: none" : counts.toString());

        List<Flag> shown = new ArrayList<>();
        for (Flag f : line.flags) {
            if (wanted(f.v.check.id(), filter)) {
                shown.add(f);
            }
        }
        if (filter.length > 0) {
            w.println("filter " + String.join(",", filter) + ": " + shown.size() + " flags");
        }
        w.println();
        w.println("## flags (tick, s from start)");
        for (int i = 0; i < shown.size() && i < MAX_FLAG_LINES; i++) {
            Flag f = shown.get(i);
            Violation v = f.v;
            String d = v.detail == null ? "" : v.detail;
            if (d.length() > MAX_DETAIL) {
                d = d.substring(0, MAX_DETAIL) + "...";
            }
            w.printf(Locale.ROOT, "t%d %.2fs %s x%d%s buf %.2f mag %.4f ping %s | %s%n", f.tick,
                    (f.nanos - line.firstNanos) / 1e9, v.check.id(), v.count, v.confirmed ? " CONF" : "", v.buffer,
                    v.magnitude, v.pingNanos < 0 ? "-" : String.format(Locale.ROOT, "%.0fms", v.pingNanos / 1e6), d);
        }
        if (shown.size() > MAX_FLAG_LINES) {
            w.println("... " + (shown.size() - MAX_FLAG_LINES) + " more flags");
        }

        // Windows: flags closer than the window merge into one.
        List<int[]> windows = new ArrayList<>();
        for (Flag f : shown) {
            int from = Math.max(0, f.tick - window);
            int to = Math.min(line.ticks.size() - 1, f.tick + window);
            int[] last = windows.isEmpty() ? null : windows.get(windows.size() - 1);
            if (last != null && from <= last[1] + 1) {
                last[1] = Math.max(last[1], to);
            } else {
                windows.add(new int[]{from, to});
            }
        }
        w.println();
        w.println("## ticks around flags (+ms since last tick, pos, delta, yaw/pitch, G=ground; events since last tick)");
        w.println("events: A attack, S swing, I interact, H hidden attack, ea entity action (0/1 sneak +/-, 3/4 sprint +/-),"
                + " tx>/tx< transaction out/in, ka>/ka< keep-alive, vel self velocity, TP server teleport, use item,"
                + " dig/place, em entity moves, FLAG");
        for (int i = 0; i < windows.size() && i < maxWindows; i++) {
            int[] win = windows.get(i);
            w.printf(Locale.ROOT, "--- ticks %d..%d%n", win[0], win[1]);
            int fi = 0;
            for (int t = win[0]; t <= win[1]; t++) {
                w.print(line.ticks.get(t));
                for (; fi < shown.size() && shown.get(fi).tick <= t; fi++) {
                    if (shown.get(fi).tick == t) {
                        w.print(" FLAG " + shown.get(fi).v.check.id());
                    }
                }
                w.println();
            }
        }
        if (windows.size() > maxWindows) {
            w.println("... " + (windows.size() - maxWindows) + " more windows (-Dsummary.windows)");
        }
    }

    private static final class Flag {
        final int tick;
        final long nanos;
        final Violation v;

        Flag(int tick, long nanos, Violation v) {
            this.tick = tick;
            this.nanos = nanos;
            this.v = v;
        }
    }

    /** One text line per Flying with the packets since the previous one; sees each packet before the context. */
    private static final class Timeline extends NoOpConnectionEvents {
        final List<String> ticks = new ArrayList<>();
        final List<Flag> flags = new ArrayList<>();
        final StringBuilder events = new StringBuilder();
        PlayerContext ctx;
        long firstNanos = -1;
        long lastNanos;
        long lastFlying = -1;
        int selfId = Integer.MIN_VALUE;
        int entityMoves;
        int attacks;
        int swings;
        int txOut;
        int txIn;
        double x;
        double y;
        double z;
        float yaw;
        float pitch;
        boolean known;
        String runKind;
        int runCount;

        void flag(Violation v) {
            flags.add(new Flag(Math.max(0, ticks.size() - 1), lastNanos, v));
        }

        private void at(long nanos) {
            if (firstNanos < 0) {
                firstNanos = nanos;
            }
            lastNanos = nanos;
        }

        private void ev(long nanos, String s) {
            at(nanos);
            flushRun();
            events.append(' ').append(s);
        }

        /** Repeated packets of one kind in a row become one token with a count, e.g. {@code tx>4}. */
        private void run(long nanos, String kind) {
            at(nanos);
            if (!kind.equals(runKind)) {
                flushRun();
                runKind = kind;
            }
            runCount++;
        }

        private void flushRun() {
            if (runKind != null) {
                events.append(' ').append(runKind);
                if (runCount > 1) {
                    events.append(runCount);
                }
                runKind = null;
                runCount = 0;
            }
        }

        @Override
        public void clientFlying(long nanos, boolean hasPos, double nx, double ny, double nz, boolean hasLook,
                                 float nyaw, float npitch, boolean onGround) {
            at(nanos);
            flushRun();
            double dx = hasPos && known ? nx - x : 0;
            double dy = hasPos && known ? ny - y : 0;
            double dz = hasPos && known ? nz - z : 0;
            if (hasPos) {
                x = nx;
                y = ny;
                z = nz;
                known = true;
            }
            if (hasLook) {
                yaw = nyaw;
                pitch = npitch;
            }
            StringBuilder b = new StringBuilder(96);
            b.append(String.format(Locale.ROOT, "%6d %+4d %s %.4f,%.4f,%.4f d %+.4f/%+.4f/%+.4f %s%.2f/%.2f%s",
                    ticks.size(), lastFlying < 0 ? 0 : (nanos - lastFlying) / 1_000_000L, hasPos ? "P" : "-",
                    x, y, z, dx, dy, dz, hasLook ? "L" : "-", yaw, pitch, onGround ? " G" : ""));
            if (entityMoves > 0) {
                b.append(" em").append(entityMoves);
                entityMoves = 0;
            }
            b.append(events);
            events.setLength(0);
            ticks.add(b.toString());
            lastFlying = nanos;
        }

        @Override
        public void clientAttack(long nanos, int entityId) {
            attacks++;
            ev(nanos, "A" + entityId);
        }

        @Override
        public void clientSwing(long nanos) {
            swings++;
            run(nanos, "S");
        }

        @Override
        public void clientInteractEntity(long nanos, int entityId, boolean at, float ix, float iy, float iz) {
            ev(nanos, "I" + entityId);
        }

        @Override
        public void clientHiddenAttack(long nanos, int entityId) {
            ev(nanos, "H" + entityId);
        }

        @Override
        public void clientEntityAction(long nanos, int action) {
            ev(nanos, "ea" + action);
        }

        @Override
        public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
            txIn++;
            run(nanos, "tx<");
        }

        @Override
        public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
            txOut++;
            run(nanos, "tx>");
        }

        @Override
        public void clientKeepAlive(long nanos, long id) {
            run(nanos, "ka<");
        }

        @Override
        public void serverKeepAlive(long nanos, long id) {
            run(nanos, "ka>");
        }

        @Override
        public void clientDigging(long nanos, int action) {
            ev(nanos, "dig" + action);
        }

        @Override
        public void clientBlockPlace(long nanos, int face) {
            ev(nanos, "place" + face);
        }

        @Override
        public void clientHeldItemChange(long nanos, int slot) {
            ev(nanos, "slot" + slot);
        }

        @Override
        public void traceItemUse(long nanos, int kind) {
            ev(nanos, "use" + kind);
        }

        @Override
        public void serverJoinGame(long nanos, int selfEntityId) {
            selfId = selfEntityId;
            ev(nanos, "JOIN");
        }

        @Override
        public void serverEntityVelocity(long nanos, int entityId, int vx, int vy, int vz) {
            if (entityId == selfId || selfId == Integer.MIN_VALUE) {
                ev(nanos, String.format(Locale.ROOT, "vel%s(%.3f,%.3f,%.3f)", entityId == selfId ? "" : entityId,
                        vx / 8000.0, vy / 8000.0, vz / 8000.0));
            } else {
                at(nanos);
            }
        }

        @Override
        public void serverExplosion(long nanos, float mx, float my, float mz) {
            ev(nanos, String.format(Locale.ROOT, "expl(%.3f,%.3f,%.3f)", mx, my, mz));
        }

        @Override
        public void serverPlayerPosLook(long nanos, double px, double py, double pz, float pyaw, float ppitch,
                                        int flags) {
            ev(nanos, String.format(Locale.ROOT, "TP(%.3f,%.3f,%.3f f%d)", px, py, pz, flags));
        }

        @Override
        public void serverEntityRelativeMove(long nanos, int entityId, int dx, int dy, int dz, boolean onGround) {
            at(nanos);
            entityMoves++;
        }

        @Override
        public void serverEntityTeleport(long nanos, int entityId, int fx, int fy, int fz, boolean onGround) {
            at(nanos);
            entityMoves++;
        }

        @Override
        public void serverSpawnPlayer(long nanos, int entityId, int fx, int fy, int fz) {
            ev(nanos, "spawn" + entityId);
        }

        @Override
        public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
            if (entityId == selfId) {
                ev(nanos, "eff" + effectId + "/" + amplifier);
            }
        }

        @Override
        public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
            ev(nanos, "click" + slot);
        }

        @Override
        public void clientCloseWindow(long nanos, int windowId) {
            ev(nanos, "close");
        }

        @Override
        public void serverOpenWindow(long nanos, int windowId) {
            ev(nanos, "open");
        }

        @Override
        public void serverRespawn(long nanos) {
            ev(nanos, "RESPAWN");
        }

        @Override
        public void serverSelfDeath(long nanos) {
            ev(nanos, "DEATH");
        }

        @Override
        public void serverGameMode(long nanos, int gameMode) {
            ev(nanos, "gm" + gameMode);
        }

        @Override
        public void serverHealth(long nanos, float health, int food) {
            ev(nanos, String.format(Locale.ROOT, "hp%.1f", health));
        }
    }
}
