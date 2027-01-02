package com.rajozost.anticheat.live;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Random;

/**
 * Stands the server still now and then, as a long garbage collection or a busy machine does (SIGSTOP): its kernel goes
 * on and acknowledges what comes, and the server reads it all at once afterwards. None of that is a player's doing.
 */
public final class ServerStops {

    private static final int LEAST_MS = 300;
    private static final int MOST_MS = 1_400;
    private static final int LEAST_BETWEEN_MS = 5_000;
    private static final int MOST_BETWEEN_MS = 15_000;

    private final String pid;
    private final Random random;
    private final Thread thread;
    private volatile boolean ended;
    private int stops;
    private int longest;
    private String problem = "";

    private ServerStops(String pid, long seed) {
        this.pid = pid;
        random = new Random(seed);
        thread = new Thread(this::run, "server-stops");
        thread.setDaemon(true);
    }

    /** For the server that runs in {@code dir}. */
    public static ServerStops start(Path dir, long seed) throws IOException {
        ServerStops s = new ServerStops(jvm(dir.toRealPath()), seed);
        s.thread.start();
        return s;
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
    public String end() throws InterruptedException {
        ended = true;
        thread.interrupt();
        thread.join();
        return String.format(Locale.ROOT, "The server stood still %d times, for %d ms at most%s.", stops, longest, problem);
    }

    private void run() {
        try {
            while (!ended) {
                Thread.sleep(LEAST_BETWEEN_MS + random.nextInt(MOST_BETWEEN_MS - LEAST_BETWEEN_MS));
                int ms = LEAST_MS + random.nextInt(MOST_MS - LEAST_MS);
                signal("-STOP");
                try {
                    Thread.sleep(ms);
                } finally {
                    signal("-CONT");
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
