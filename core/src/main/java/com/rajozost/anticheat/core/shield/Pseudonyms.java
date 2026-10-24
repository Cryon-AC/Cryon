package com.rajozost.anticheat.core.shield;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The names one viewer sees other players under: {@code Player} plus six random characters, assigned on first use
 * per target UUID and stable for the viewer's session (a target who leaves and rejoins keeps its pseudonym). Never
 * longer than 16 characters, unique per viewer, and never the name of a player that is online when it is assigned.
 * Owned by the viewer's connection thread.
 */
public final class Pseudonyms {

    static final String PREFIX = "Player";
    static final int RANDOM_CHARS = 6;
    private static final char[] ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

    private final Random random;
    private final Map<UUID, String> byTarget = new HashMap<>();
    private final Set<String> used = new HashSet<>();

    public Pseudonyms(Random random) {
        this.random = random;
    }

    /** The target's pseudonym, assigning one if needed; {@code taken} rejects names already in use elsewhere. */
    public String of(UUID target, Predicate<String> taken) {
        String name = byTarget.get(target);
        if (name != null) {
            return name;
        }
        do {
            StringBuilder b = new StringBuilder(PREFIX.length() + RANDOM_CHARS).append(PREFIX);
            for (int i = 0; i < RANDOM_CHARS; i++) {
                b.append(ALPHABET[random.nextInt(ALPHABET.length)]);
            }
            name = b.toString();
        } while (used.contains(name) || taken.test(name));
        byTarget.put(target, name);
        used.add(name);
        return name;
    }

    /** The target's pseudonym if one was assigned, else null. */
    public String get(UUID target) {
        return byTarget.get(target);
    }

    /**
     * The name the viewer sees for a score holder or team member called {@code name}: the pseudonym if it is an
     * online player other than the viewer ({@code online} maps an exact name to its UUID, or null), else the name
     * itself. Teams and scores also hold non-player entries (fake lines, mob UUIDs), which pass through.
     */
    public String name(String name, String viewerName, Function<String, UUID> online) {
        if (name == null || name.equals(viewerName)) {
            return name;
        }
        UUID target = online.apply(name);
        return target == null ? name : of(target, n -> online.apply(n) != null);
    }

    /** {@link #name} for every entry, in order; null when no entry changes. */
    public List<String> names(Collection<String> names, String viewerName, Function<String, UUID> online) {
        List<String> out = null;
        int i = 0;
        for (String n : names) {
            String spoofed = name(n, viewerName, online);
            if (out == null && spoofed != n) {
                out = new ArrayList<>(names.size());
                int j = 0;
                for (String earlier : names) {
                    if (j++ == i) {
                        break;
                    }
                    out.add(earlier);
                }
            }
            if (out != null) {
                out.add(spoofed);
            }
            i++;
        }
        return out;
    }

    public int size() {
        return byTarget.size();
    }
}
