package com.rajozost.anticheat.live;

import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import com.rajozost.anticheat.replay.TraceReader;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What a trace holds right before and after its first flags: the client's moves and what the server told it
 * about its own movement. A false flag that comes once in many runs can then be read from the run that had it.
 */
public final class FlagWindow extends NoOpConnectionEvents {

    private static final int BEFORE = 60;
    private static final int AFTER_MOVES = 5;
    private static final int MAX_FLAGS = 3;
    /** Only says that the client came through ViaVersion. */
    private static final String VIA = "ClientE";

    private final ArrayDeque<String> before = new ArrayDeque<>();
    private final List<String> lines = new ArrayList<>();
    private long start = Long.MIN_VALUE;
    private int self = Integer.MIN_VALUE;
    private int flags;
    private int movesLeft;
    /** Only the confirmed ones count. */
    private final boolean confirmedOnly;

    private FlagWindow(boolean confirmedOnly) {
        this.confirmedOnly = confirmedOnly;
    }

    /**
     * For the test's log: the lines around the first flags of each player in {@code v} whose name starts with {@code
     * names}, out of the newest of its traces in {@code dir}.
     */
    public static void print(Path dir, Violations v, String names) throws IOException {
        for (String player : v.entries.stream().filter(e -> !e.check.equals(VIA)).map(e -> e.player)
                .filter(name -> name.startsWith(names)).collect(Collectors.toCollection(TreeSet::new))) {
            List<Path> traces;
            try (Stream<Path> all = Files.list(dir)) {
                traces = all.filter(f -> f.getFileName().toString().contains("_" + player + "-"))
                        .collect(Collectors.toList());
            }
            Path newest = null;
            FileTime at = null;
            for (Path trace : traces) {
                FileTime time = Files.getLastModifiedTime(trace);
                if (at == null || time.compareTo(at) > 0) {
                    newest = trace;
                    at = time;
                }
            }
            System.out.println("Around the first flags of " + player + ":\n"
                    + (newest == null ? "no trace" : String.join("\n", of(newest, false))));
        }
    }

    /** The lines around the first flags of {@code trace}. */
    static List<String> of(Path trace, boolean confirmedOnly) throws IOException {
        FlagWindow window = new FlagWindow(confirmedOnly);
        try (InputStream in = new BufferedInputStream(Files.newInputStream(trace))) {
            new TraceReader(in).replay(window);
        }
        return window.lines;
    }

    private void add(long nanos, String format, Object... values) {
        if (start == Long.MIN_VALUE) {
            start = nanos;
        }
        String line = String.format(Locale.ROOT, "%8.1f ms ", (nanos - start) / 1e6)
                + String.format(Locale.ROOT, format, values);
        if (movesLeft > 0) {
            lines.add(line);
            return;
        }
        before.addLast(line);
        if (before.size() > BEFORE) {
            before.removeFirst();
        }
    }

    @Override
    public void traceFlag(long nanos, String check, boolean confirmed, int count, float magnitude, int pingMillis,
                          String detail) {
        if ((confirmed || !confirmedOnly) && !check.equals(VIA) && flags < MAX_FLAGS) {
            flags++;
            lines.addAll(before);
            before.clear();
            movesLeft = AFTER_MOVES;
        }
        add(nanos, "%s %s x%d ping %d: %s", confirmed ? "FLAG" : "fail", check, count, pingMillis, detail);
    }

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                             float pitch, boolean onGround) {
        add(nanos, "client %s%s%s", hasPos ? String.format(Locale.ROOT, "%.4f %.4f %.4f", x, y, z) : "no position",
                hasLook ? String.format(Locale.ROOT, " look %.1f %.1f", yaw, pitch) : "", onGround ? " ground" : "");
        movesLeft = Math.max(0, movesLeft - 1);
    }

    @Override
    public void clientEntityAction(long nanos, int action) {
        add(nanos, "client action %d", action);
    }

    @Override
    public void clientDigging(long nanos, int action) {
        add(nanos, "client dig %d", action);
    }

    @Override
    public void clientInput(long nanos, int flags) {
        add(nanos, "client keys %d", flags);
    }

    @Override
    public void serverSelfFlags(long nanos, int flags) {
        add(nanos, "  server own flags %d", flags);
    }

    @Override
    public void serverEntityPose(long nanos, int entityId, int pose) {
        if (entityId == self) {
            add(nanos, "  server own pose %d", pose);
        }
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        add(nanos, "client transaction %d", actionId);
    }

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        add(nanos, "  server transaction %d", actionId);
    }

    @Override
    public void serverOpenWindow(long nanos, int windowId) {
        add(nanos, "  server window %d", windowId);
    }

    @Override
    public void clientCloseWindow(long nanos, int windowId) {
        add(nanos, "client closed window %d", windowId);
    }

    @Override
    public void serverJoinGame(long nanos, int selfEntityId) {
        self = selfEntityId;
    }

    @Override
    public void serverEntityVelocity(long nanos, int entityId, int velX, int velY, int velZ) {
        if (entityId == self) {
            add(nanos, "  server velocity %.4f %.4f %.4f", velX / 8000.0D, velY / 8000.0D, velZ / 8000.0D);
        }
    }

    @Override
    public void serverExplosion(long nanos, float motionX, float motionY, float motionZ) {
        add(nanos, "  server explosion %.4f %.4f %.4f", motionX, motionY, motionZ);
    }

    @Override
    public void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch,
                                    int relativeFlags) {
        add(nanos, "  server teleport %.4f %.4f %.4f (%d)", x, y, z, relativeFlags);
    }

    @Override
    public void serverHealth(long nanos, float health, int food) {
        add(nanos, "  server health %.1f", health);
    }

    @Override
    public void traceBlock(long nanos, int x, int y, int z, int state) {
        add(nanos, "  block %d %d %d = %d:%d", x, y, z, state >> 4, state & 15);
    }
}
