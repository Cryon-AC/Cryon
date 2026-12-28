package com.rajozost.anticheat.replay.clip;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.replay.ConnectionEventsTee;
import com.rajozost.anticheat.replay.ReplayRecorder;
import com.rajozost.anticheat.replay.TraceReader;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reads a saved replay into a {@link FightClip}. The trace runs through a {@link PlayerContext} of its own, as it does for
 * the checks, so the others stand where the flagged player's client had them and a hit has the reach the checks saw.
 * Takes as long as replaying the trace: never on the main or a network thread.
 */
public final class ClipReader {

    /** Players shown besides the flagged one. */
    static final int MAX_OPPONENTS = 4;

    private ClipReader() {
    }

    /**
     * The clip from {@code before} seconds before the flag to {@code after} seconds after it, never across a respawn or a
     * change of world.
     *
     * @throws IOException not a trace, or no movement in it
     */
    public static FightClip read(InputStream trace, int before, int after) throws IOException {
        TraceReader reader = new TraceReader(trace);
        PlayerContext context = new PlayerContext(reader.uuid(), reader.playerName());
        ClipFrames all = new ClipFrames(context);
        context.addAttackListener(all);
        ConnectionEventsTee both = new ConnectionEventsTee(context, all);
        while (!all.full() && reader.step(both)) {
            // Each step replays one record.
        }
        if (all.frames() == 0) {
            throw new IOException("no movement in it");
        }
        String comment = reader.comment();
        int at = comment.indexOf(ReplayRecorder.WORLD);
        String world = at < 0 ? null : comment.substring(at + ReplayRecorder.WORLD.length());
        String kind = at < 0 ? comment : comment.substring(0, at);
        int focus = focus(all, checks(kind), after);
        int from = Math.max(all.worldStart(focus), focus - before * FightClip.FRAMES_PER_SECOND);
        int to = Math.min(all.worldEnd(focus), focus + after * FightClip.FRAMES_PER_SECOND + 1);
        return cut(all, reader.playerName(), world, from, to, focus);
    }

    /** The checks a replay was saved for: {@code auto-replay ReachA,HitboxA}. */
    private static List<String> checks(String kind) {
        return Arrays.asList(kind.substring(kind.lastIndexOf(' ') + 1).split(","));
    }

    /** The frame of the first confirmed flag of {@code checks}; in test mode it may not be confirmed. */
    private static int focus(ClipFrames all, List<String> checks, int after) {
        FightClip.Flag best = null;
        int rank = 0;
        for (FightClip.Flag f : all.flags) {
            int r = (checks.contains(f.check) ? 2 : 0) + (f.confirmed ? 1 : 0) + 1;
            if (r > rank) {
                best = f;
                rank = r;
            }
        }
        // Replays from before flags were recorded: the flag came as long before the end as recording went on after it.
        return best != null ? best.frame : Math.max(0, all.frames() - 1 - after * FightClip.FRAMES_PER_SECOND);
    }

    private static FightClip cut(ClipFrames all, String player, String world, int from, int to, int focus) {
        List<Figure> figures = new ArrayList<>();
        figures.add(all.flagged.cut(from, to));
        for (Figure f : opponents(all, from, to)) {
            figures.add(f.cut(from, to));
        }
        List<FightClip.Flag> flags = new ArrayList<>();
        for (FightClip.Flag f : all.flags) {
            if (f.frame >= from && f.frame < to) {
                flags.add(new FightClip.Flag(f.frame - from, f.check, f.confirmed, f.detail));
            }
        }
        return new FightClip(player, world, to - from, focus - from, figures, flags,
                Arrays.copyOfRange(all.hits, from, to), Arrays.copyOfRange(all.pings, from, to));
    }

    /** Who it hit, the most hit first; if nobody, who came nearest. */
    private static List<Figure> opponents(ClipFrames all, int from, int to) {
        List<Figure> hit = new ArrayList<>();
        Figure nearest = null;
        double least = Double.POSITIVE_INFINITY;
        for (Figure f : all.others()) {
            if (f.count(Figure.ATTACKED, from, to) > 0) {
                hit.add(f);
            }
            double d = f.nearest(all.flagged, from, to);
            if (d < least) {
                least = d;
                nearest = f;
            }
        }
        if (hit.isEmpty() && nearest != null) {
            hit.add(nearest);
        }
        hit.sort((a, b) -> b.count(Figure.ATTACKED, from, to) - a.count(Figure.ATTACKED, from, to));
        return hit.size() > MAX_OPPONENTS ? hit.subList(0, MAX_OPPONENTS) : hit;
    }

    /** Where the client most likely shows {@code p}: the middle of where it can, in {@code box} (min, then max). */
    static boolean position(PlayerContext context, TrackedPlayer p, double[] box) {
        if (!p.spawnedOnClient(context.latency().ackedSequence())) {
            return false;
        }
        p.positionBox(false, box);
        for (int i = 0; i < 3; i++) {
            box[i] = (box[i] + box[i + 3]) / 2.0D;
        }
        // Empty (nothing known yet) is infinite.
        return !Double.isNaN(box[0]) && !Double.isInfinite(box[0]);
    }
}
