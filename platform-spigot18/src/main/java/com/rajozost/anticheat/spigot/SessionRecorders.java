package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.replay.ConnectionEventsTee;
import com.rajozost.anticheat.replay.ContinuousRecorder;
import com.rajozost.anticheat.replay.ReplayRecorder;
import com.rajozost.anticheat.replay.TraceWriter;
import java.util.function.Consumer;


/**
 * Where one connection's packets go: its context, behind the recordings that run ({@code /ac trace}, the auto-replay,
 * the {@code /cryon report} buffer and the constant recording).
 */
final class SessionRecorders {

    private final User user;
    private final PlayerContext context;
    private volatile ConnectionEvents sink;
    /** {@code /ac trace} recording in front of everything, or null (network thread). */
    private volatile ConnectionEvents traceSink;
    /** Closes the {@code /ac trace} when a write to it fails, set while one runs (network thread). */
    private volatile Consumer<Throwable> onTraceFailure;
    /** Auto-replay buffer in front of the context, or null (network thread). */
    private volatile ReplayRecorder replay;
    /** {@code /cryon report} buffer (players with {@code cryon.report}), or null (network thread). */
    private volatile ReplayRecorder report;
    /** The constant recording ({@link RecordingService}), or null (network thread). */
    private volatile ContinuousRecorder recording;
    /** When any check last reported this player (any thread); auto-replay samples blocks while recent. */
    private volatile long lastFlagNanos = Long.MIN_VALUE;

    SessionRecorders(User user, PlayerContext context) {
        this.user = user;
        this.context = context;
        this.sink = context;
    }

    ConnectionEvents sink() {
        return sink;
    }

    /** Network thread: starts ({@code trace} non-null) or stops an {@code /ac trace} recording. */
    void setTraceSink(ConnectionEvents trace) {
        if (trace instanceof TraceWriter) {
            // A trace handed in directly (not wrapped in a Tee by TraceCommand): contain its write failures here so a
            // full disk drops the trace and still delivers the event to the context, rather than throwing.
            ((TraceWriter) trace).onWriteFailure(this::traceWriteFailed);
        }
        this.traceSink = trace;
        rebuildSink();
    }

    /** Network thread: the handler that closes the {@code /ac trace} on a write failure (null clears it). */
    void onTraceFailure(Consumer<Throwable> handler) {
        this.onTraceFailure = handler;
    }

    /**
     * Network thread: a write to the {@code /ac trace} failed (a full or broken disk). Drop the sink at once so the
     * broken file is written no more, and hand the cause to the handler, which closes the trace and logs one line.
     * Does nothing if no trace is running.
     */
    void traceWriteFailed(Throwable cause) {
        if (traceSink == null) {
            return;
        }
        setTraceSink(null);
        Consumer<Throwable> handler = onTraceFailure;
        onTraceFailure = null;
        if (handler != null) {
            handler.accept(cause);
        }
    }

    /** Network thread (or before the first packet): attaches or removes the auto-replay buffer. */
    void setReplay(ReplayRecorder recorder) {
        this.replay = recorder;
        rebuildSink();
    }

    ReplayRecorder replay() {
        return replay;
    }

    /** Network thread (or before the first packet): attaches or removes the {@code /cryon report} buffer. */
    void setReport(ReplayRecorder recorder) {
        this.report = recorder;
        rebuildSink();
    }

    ReplayRecorder report() {
        return report;
    }

    /** Network thread (or before the first packet): attaches or removes the constant recording. */
    void setRecording(ContinuousRecorder recorder) {
        this.recording = recorder;
        rebuildSink();
    }

    ContinuousRecorder recording() {
        return recording;
    }

    private void rebuildSink() {
        ReplayRecorder r = replay;
        ConnectionEvents base = r == null ? context : new ConnectionEventsTee(r, context);
        ReplayRecorder rep = report;
        if (rep != null) {
            base = new ConnectionEventsTee(rep, base);
        }
        ContinuousRecorder all = recording;
        if (all != null) {
            base = new ConnectionEventsTee(all, base);
        }
        ConnectionEvents t = traceSink;
        sink = t == null ? base : new ConnectionEventsTee(t, base);
    }

    void markFlag(long nanos) {
        lastFlagNanos = nanos;
    }

    /**
     * Any thread: writes the flag into a running {@code /ac trace} and the auto-replay buffer (on the network thread,
     * where both are written), so the staff viewer shows it. Nothing happens when neither records.
     */
    void recordFlag(Violation v, long nanos) {
        if (replay == null && traceSink == null && report == null && recording == null) {
            return;
        }
        ChannelHelper.runInEventLoop(user.getChannel(), () -> {
            // Read again here: a trace closed in between must not be written to.
            ReplayRecorder r = replay;
            ReplayRecorder rep = report;
            ContinuousRecorder all = recording;
            ConnectionEvents t = traceSink;
            int ping = v.pingNanos < 0 ? -1 : (int) Math.min(Integer.MAX_VALUE, v.pingNanos / 1_000_000L);
            if (r != null) {
                r.traceFlag(nanos, v.check.id(), v.confirmed, v.count, (float) v.magnitude, ping, v.detail);
            }
            if (rep != null) {
                rep.traceFlag(nanos, v.check.id(), v.confirmed, v.count, (float) v.magnitude, ping, v.detail);
            }
            if (all != null) {
                all.traceFlag(nanos, v.check.id(), v.confirmed, v.count, (float) v.magnitude, ping, v.detail);
            }
            if (t != null) {
                t.traceFlag(nanos, v.check.id(), v.confirmed, v.count, (float) v.magnitude, ping, v.detail);
            }
        });
    }

    long lastFlagNanos() {
        return lastFlagNanos;
    }
}
