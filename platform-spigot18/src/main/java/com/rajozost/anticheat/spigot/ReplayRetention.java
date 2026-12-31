package com.rajozost.anticheat.spigot;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Which replays to delete. Beyond the limit the player with the most replays loses the oldest of theirs, so nobody can
 * flag on purpose until the replays of others are gone.
 */
final class ReplayRetention {

    private ReplayRetention() {
    }

    /** Those last modified before {@code cutoff}, and those beyond {@code maxFiles}. */
    static List<File> surplus(File[] files, int maxFiles, long cutoff) {
        List<File> surplus = new ArrayList<>();
        File[] oldestFirst = files.clone();
        Map<File, Long> times = new LinkedHashMap<>();
        for (File f : files) {
            times.put(f, f.lastModified());
        }
        Arrays.sort(oldestFirst, Comparator.comparing(times::get));
        // In the order of each player's oldest replay: of two with as many, the older one goes.
        Map<String, ArrayDeque<File>> players = new LinkedHashMap<>();
        int kept = 0;
        for (File f : oldestFirst) {
            if (times.get(f) < cutoff) {
                surplus.add(f);
            } else {
                players.computeIfAbsent(player(f.getName()), k -> new ArrayDeque<>()).add(f);
                kept++;
            }
        }
        for (; kept > maxFiles; kept--) {
            ArrayDeque<File> most = null;
            for (ArrayDeque<File> of : players.values()) {
                if (most == null || of.size() > most.size()) {
                    most = of;
                }
            }
            surplus.add(most.poll());
        }
        return surplus;
    }

    /** {@code <nr>_<player>-<time>-<checks>.actrace}; a name has no {@code -}. */
    private static String player(String file) {
        int from = file.indexOf('_') + 1;
        int to = file.indexOf('-', from);
        return to < 0 ? file : file.substring(from, to);
    }
}
