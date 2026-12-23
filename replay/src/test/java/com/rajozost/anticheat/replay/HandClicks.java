package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Recorded hand clicks for the red team's playback clicker: the click ticks of delta002's own clicking (archive
 * {@code LEGITCPS} trace, the fastest sure hand reference), as {@code NetworkSimulation.Config.playbackTicks}.
 */
final class HandClicks {

    private static final String[] TRACES = {"/archive/velocity-LEGITCPS029_delta002-20261022-161227.actrace"};

    private static int[] ticks;
    private static double cps;

    private HandClicks() {
    }

    /** The tick of every click (one entry per click), -1 between recordings. */
    static synchronized int[] ticks() {
        if (ticks == null) {
            load();
        }
        return ticks;
    }

    /** Mean rate of the recording within click series (gaps up to 20 ticks), clicks per second. */
    static synchronized double cps() {
        if (ticks == null) {
            load();
        }
        return cps;
    }

    private static void load() {
        List<Integer> all = new ArrayList<>();
        long gaps = 0;
        long sum = 0;
        for (String res : TRACES) {
            int first = all.size();
            try (InputStream in = new BufferedInputStream(HandClicks.class.getResourceAsStream(res))) {
                TraceReader reader = new TraceReader(in);
                PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                int[] tick = {0};
                ctx.addTickListener((p, n) -> {
                    for (int k = 0; k < p.clicks().clicksThisTick(); k++) {
                        all.add(tick[0]);
                    }
                    tick[0]++;
                });
                reader.replay(ctx);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            for (int i = first + 1; i < all.size(); i++) {
                int g = all.get(i) - all.get(i - 1);
                if (g <= 20) {
                    gaps++;
                    sum += g;
                }
            }
            all.add(-1);
        }
        int[] out = new int[all.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = all.get(i);
        }
        ticks = out;
        cps = sum == 0 ? 0.0D : 20.0D * gaps / sum;
    }
}
