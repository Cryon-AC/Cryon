package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.replay.ConnectionEventsTee;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import com.rajozost.anticheat.replay.TraceReader;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Why a hit was refused as Backtrack ({@link HitValidator#BACKTRACK}): the trace played again, and what the client, the
 * server and the server's kernel said in the last seconds before the first ones. An honest hit that is refused once in
 * thousands can then be read from the run that had it.
 */
public final class RefusedWindow extends NoOpConnectionEvents implements AttackListener {

    private static final long BEFORE_NANOS = 2_500_000_000L;
    private static final int MOST = 400;
    private static final int MAX_HITS = 2;
    private static final CheckConfig CONFIG = CheckConfig.defaults();

    private final ArrayDeque<String> before = new ArrayDeque<>();
    private final ArrayDeque<Long> times = new ArrayDeque<>();
    private final List<String> lines = new ArrayList<>();
    private long start = Long.MIN_VALUE;
    private int hits;

    private RefusedWindow() {
    }

    /** The lines around the first refused hits of {@code trace}; empty without one. */
    static List<String> of(Path trace) throws IOException {
        RefusedWindow window = new RefusedWindow();
        PlayerContext player = new PlayerContext(new UUID(0L, 0L), "replay");
        player.addListeners(window);
        try (InputStream in = new BufferedInputStream(Files.newInputStream(trace))) {
            new TraceReader(in).replay(new ConnectionEventsTee(window, player));
        }
        return window.lines;
    }

    private void add(long nanos, String format, Object... values) {
        if (start == Long.MIN_VALUE) {
            start = nanos;
        }
        before.addLast(String.format(Locale.ROOT, "%9.1f ms ", (nanos - start) / 1e6)
                + String.format(Locale.ROOT, format, values));
        times.addLast(nanos);
        while (before.size() > MOST || nanos - times.peekFirst() > BEFORE_NANOS) {
            before.removeFirst();
            times.removeFirst();
        }
    }

    @Override
    public boolean acceptsMobs() {
        return true;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        if (hits == MAX_HITS || HitValidator.verdict(CONFIG, a) != HitValidator.BACKTRACK) {
            return;
        }
        hits++;
        add(a.arrivalNanos, "REFUSED hit on %d: %s, view held %.0f ms over the %.0f ms floor (window +%.0f), ray %.3f on it, "
                        + "%.3f within the window (reach %.1f), answers held %s, held often %s, upload full %s",
                a.targetId, a.status, a.heldNanos / 1e6, a.floorNanos / 1e6, a.windowNanos / 1e6, a.minRayDistance,
                a.freshRayDistance, a.freshReachLimit, a.answersHeld, a.heldOften, a.uploadFull);
        lines.addAll(before);
        before.clear();
        times.clear();
    }

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                             float pitch, boolean onGround) {
        add(nanos, "client tick");
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
        add(nanos, "client attack %d", entityId);
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        add(nanos, "client transaction %d", actionId);
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
        add(nanos, "client keep-alive");
    }

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        add(nanos, "  server transaction %d", actionId);
    }

    @Override
    public void socketSample(long nanos, long readNanos, int peer, long writtenNanos, long inOrderSince, int rttMicros,
                             int queuedBytes) {
        add(nanos, "  kernel, read %.1f ms: peer %d has all before %s, in order since %s, round trip %.1f ms, %d bytes wait",
                (readNanos - start) / 1e6, peer, at(writtenNanos, Long.MIN_VALUE), at(inOrderSince, Long.MAX_VALUE),
                rttMicros / 1e3, queuedBytes);
    }

    private String at(long nanos, long unknown) {
        return nanos == unknown ? "?" : String.format(Locale.ROOT, "%.1f ms", (nanos - start) / 1e6);
    }
}
