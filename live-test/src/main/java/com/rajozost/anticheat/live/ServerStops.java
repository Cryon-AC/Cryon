package com.rajozost.anticheat.live;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Random;

/**
 * Stands the server still now and then. The whole of it, as a long garbage collection or a busy machine does (SIGSTOP):
 * its kernel goes on and acknowledges what comes, and the server reads it all at once afterwards. Or its main thread
 * alone, as a slow plugin does ({@code livelag} of LiveHelper): nothing is written, but everything is read in time. None
 * of that is a player's doing.
 */
public final class ServerStops {

    /** What kind of server it is ({@code -Dlive.stops}). */
    public enum Kind {
        /** One that never stands still. */
        NONE(0, 0, 0, 0),
        /** One that is fine but for a stop now and then, of either sort. */
        NORMAL(300, 1_400, 5_000, 15_000),
        /** Little memory: collects garbage all the time. */
        SHORT(100, 400, 500, 2_000),
        /** A machine that gives it no time for seconds. */
        LONG(2_000, 8_000, 12_000, 25_000),
        /** Plugins that hold the main thread. */
        MAIN(300, 3_000, 2_000, 8_000),
        /** The server is fine, but the players' computers stop, all of them at once: their kernels go on, their games do not. */
        PLAYERS(200, 600, 1_000, 4_000),
        /** More to do in every tick than it has time for: 8 to 15 ticks a second. */
        SLOW(65, 125, 0, 0);

        final int least;
        final int most;
        final int leastBetween;
        final int mostBetween;

        Kind(int least, int most, int leastBetween, int mostBetween) {
            this.least = least;
            this.most = most;
            this.leastBetween = leastBetween;
            this.mostBetween = mostBetween;
        }
    }

    private final Kind kind;
    private final TestServer server;
    private String pid;
    private final Random random;
    private final Thread thread;
    private volatile boolean ended;
    private int stops;
    private int longest;
    private String problem = "";

    private ServerStops(Kind kind, TestServer server, long seed) {
        this.kind = kind;
        this.server = server;
        random = new Random(seed);
        thread = new Thread(this::run, "server-stops");
        thread.setDaemon(true);
    }

    /** From now on, as {@code -Dlive.stops} says, and {@code otherwise} without it. */
    public static ServerStops start(TestServer server, long seed, Kind otherwise) throws IOException {
        ServerStops s = new ServerStops(asked(otherwise), server, seed);
        if (s.kind != Kind.NONE) {
            s.pid = s.kind == Kind.PLAYERS ? Paths.get("/proc/self").toRealPath().getFileName().toString()
                    : jvm(server.dir.toRealPath());
            s.thread.start();
        }
        return s;
    }

    /** What {@code -Dlive.stops} says, and {@code otherwise} without it. */
    public static Kind asked(Kind otherwise) {
        return Kind.valueOf(System.getProperty("live.stops", otherwise.name()));
    }

    /** The Java process there: {@code sudo} and {@code ip}, which may have started it, are none. */
    private static String jvm(Path dir) throws IOException {
        try (DirectoryStream<Path> processes = Files.newDirectoryStream(Paths.get("/proc"), "[0-9]*")) {
            for (Path p : processes) {
                try {
                    if (p.resolve("cwd").toRealPath().equals(dir)
                            && p.resolve("exe").toRealPath().getFileName().toString().equals("java")) {
                        return p.getFileName().toString();
                    }
                } catch (IOException notOurs) {
                    // or just gone
                }
            }
        }
        throw new IOException("no server runs in " + dir);
    }

    /** No more of them. Returns what they were, for the report. */
    public String end() throws InterruptedException, IOException {
        if (kind == Kind.NONE) {
            return "";
        }
        ended = true;
        thread.interrupt();
        thread.join();
        if (kind == Kind.SLOW) {
            server.command("livelag 0 0");
            return "The server had too much to do in every tick.\n\n";
        }
        return String.format(Locale.ROOT, (kind == Kind.PLAYERS ? "The players' computers" : "The server")
                + " stood still %d times, for %d ms at most%s.\n\n", stops, longest,
                problem);
    }

    private void run() {
        try {
            if (kind == Kind.SLOW) {
                server.command("livelag " + kind.least + " " + kind.most);
                return;
            }
            while (!ended) {
                Thread.sleep(kind.leastBetween + random.nextInt(kind.mostBetween - kind.leastBetween));
                int ms = kind.least + random.nextInt(kind.most - kind.least);
                if (kind == Kind.MAIN || kind == Kind.NORMAL && random.nextBoolean()) {
                    server.command("livelag " + ms);
                    Thread.sleep(ms);
                } else if (kind == Kind.PLAYERS) {
                    ownStop(ms);
                } else {
                    stop(ms);
                }
                stops++;
                longest = Math.max(longest, ms);
            }
        } catch (InterruptedException over) {
            // end()
        } catch (IOException e) {
            problem = " (" + e.getMessage() + ")";
        }
    }

    /** This very process, in which the bots play: a shell lets it go on. */
    private void ownStop(int ms) throws IOException, InterruptedException {
        new ProcessBuilder("sh", "-c", String.format(Locale.ROOT, "kill -STOP %s; sleep %.3f; kill -CONT %s", pid, ms / 1e3,
                pid)).inheritIO().start().waitFor();
    }

    private void stop(int ms) throws IOException, InterruptedException {
        signal("-STOP");
        try {
            Thread.sleep(ms);
        } finally {
            signal("-CONT");
        }
    }

    private void signal(String which) throws IOException {
        Process kill = new ProcessBuilder("kill", which, pid).inheritIO().start();
        boolean interrupted = false;
        while (true) {
            try {
                if (kill.waitFor() != 0) {
                    throw new IOException("kill " + which + " " + pid + " failed");
                }
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
