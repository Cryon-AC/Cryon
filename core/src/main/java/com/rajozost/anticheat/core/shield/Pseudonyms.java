package com.rajozost.anticheat.core.shield;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The names one viewer sees other players under: 8 to 12 letters and digits derived from HMAC-SHA256(server key,
 * viewer UUID, target UUID). The same viewer always sees the same target under the same name, across rejoins and
 * restarts, so friend lists, target filters and team filters keyed by name keep working; another viewer sees another
 * name, and the real name cannot be derived without the server's key. No shared prefix, never longer than 16
 * characters, unique per viewer, and never the name of a player that is online when it is assigned. Computed once per
 * target and cached. Owned by the viewer's connection thread.
 */
public final class Pseudonyms {

    static final int MIN_LENGTH = 8;
    static final int MAX_LENGTH = 12;
    private static final char[] ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789".toCharArray();
    private static final int LETTERS = 52;

    private final byte[] key;
    private final UUID viewer;
    private final Map<UUID, String> byTarget = new HashMap<>();
    private final Set<String> used = new HashSet<>();
    private Mac mac;

    /** {@code key}: the server's secret (at least 16 bytes), the same for every viewer and kept across restarts. */
    public Pseudonyms(byte[] key, UUID viewer) {
        if (key == null || key.length < 16) {
            throw new IllegalArgumentException("pseudonym key must be at least 16 bytes");
        }
        this.key = key.clone();
        this.viewer = viewer == null ? new UUID(0, 0) : viewer;
    }

    /** The target's pseudonym, assigning one if needed; {@code taken} rejects names already in use elsewhere. */
    public String of(UUID target, Predicate<String> taken) {
        String name = byTarget.get(target);
        if (name != null) {
            return name;
        }
        int attempt = 0;
        do {
            name = candidate(target, attempt++);
        } while (used.contains(name) || taken.test(name));
        byTarget.put(target, name);
        used.add(name);
        return name;
    }

    /** Candidate {@code attempt} for the target: a pure function of key, viewer, target and attempt. */
    String candidate(UUID target, int attempt) {
        byte[] input = ByteBuffer.allocate(36)
                .putLong(viewer.getMostSignificantBits()).putLong(viewer.getLeastSignificantBits())
                .putLong(target.getMostSignificantBits()).putLong(target.getLeastSignificantBits())
                .putInt(attempt).array();
        byte[] h = mac().doFinal(input);
        int length = MIN_LENGTH + (h[0] & 0xFF) % (MAX_LENGTH - MIN_LENGTH + 1);
        char[] out = new char[length];
        out[0] = ALPHABET[(h[1] & 0xFF) % LETTERS];
        for (int i = 1; i < length; i++) {
            out[i] = ALPHABET[(h[i + 1] & 0xFF) % ALPHABET.length];
        }
        return new String(out);
    }

    private Mac mac() {
        if (mac == null) {
            try {
                mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(key, "HmacSHA256"));
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("HmacSHA256 unavailable", e);
            }
        }
        return mac;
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
