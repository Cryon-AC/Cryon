package com.rajozost.anticheat.spigot;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Decides whether a socket's peer is the player's own machine, so that kernel TCP data (BlinkG's send queue,
 * PingSpoofC's round trip) may be read from it. A machine that terminates TCP in front of the server (a host's
 * DDoS proxy, TCPShield/HAProxy, a BungeeCord without IP forwarding) acknowledges for the client: its round trip is
 * the proxy's, and lag behind it looks like a client holding packets. Every rule here only removes players from
 * judging, never adds one.
 *
 * <p>Not judged when the address is
 * <ul>
 *   <li>{@link Verdict#RESERVED}: loopback, wildcard, link-local, private (10/8, 172.16/12, 192.168/16, fc00::/7)
 *       or carrier-grade NAT (100.64/10): a proxy on the host's own network, or a LAN;</li>
 *   <li>{@link Verdict#SHARED}: seen with two different accounts (now or earlier, remembered across restarts as salted
 *       hashes, at most {@value #MAX_SHARED}) on a server not yet proven direct, or with more than
 *       {@value #HOUSEHOLD_ACCOUNTS};</li>
 *   <li>{@link Verdict#HOUSEHOLD}: seen with two to {@value #HOUSEHOLD_ACCOUNTS} on a server that is. Each connection is
 *       judged once it shows itself that the player's machine is at its other end ({@link OwnMachine});</li>
 *   <li>{@link Verdict#UNCONFIRMED}: the server has not yet proven that players reach it directly. A TCP proxy in front
 *       without forwarding makes every player come from its address, so two accounts online together from two
 *       different public addresses (judged within {@value #CONFIRM_WINDOW_SECONDS} s of each other) prove that
 *       sockets are the players' own. Remembered across restarts. Until then (e.g. one person testing alone behind a
 *       host's proxy) nobody is judged.</li>
 * </ul>
 *
 * <p>{@link #setTestLocal} (a local test server, never production) judges every address as {@link Verdict#OWN} and
 * records nothing, so the saved file is the same after the test.
 *
 * <p>Thread-safe (synchronized). Called once per player per second or less, never per packet; an address is hashed
 * only the first time it is seen and when it is marked shared.
 */
final class PeerGuard {

    /** Why a peer is or is not judged. */
    public enum Verdict {
        OWN("direct"),
        RESERVED("private/local address (proxy in front)"),
        SHARED("shared IP (several accounts: proxy in front or household)"),
        HOUSEHOLD("shared IP (a few accounts: not yet shown that the player's own machine answers)"),
        UNCONFIRMED("waiting for proof of direct connections (two players from different IPs online at once)");

        public final String text;

        Verdict(String text) {
            this.text = text;
        }
    }

    public static final int MAX_SHARED = 4_096;
    /** More accounts than this from one address are a proxy's, or a network's too large to tell from one. */
    static final int HOUSEHOLD_ACCOUNTS = 4;
    static final int MAX_SEEN = 8_192;
    static final int CONFIRM_WINDOW_SECONDS = 10;
    private static final long CONFIRM_WINDOW_NANOS = CONFIRM_WINDOW_SECONDS * 1_000_000_000L;
    private static final String DIRECT = "direct";

    /** After the hash of an address that more than {@value #HOUSEHOLD_ACCOUNTS} accounts used. */
    private static final String CROWDED = "+";

    private static final class Seen {
        /** At most one more than {@link #HOUSEHOLD_ACCOUNTS}. */
        final Set<UUID> accounts = new HashSet<>(4);
        boolean shared;
        boolean crowded;
    }

    private final byte[] salt;
    private final MessageDigest sha;
    /** Per address, hashed: true if it is crowded. */
    private final Map<String, Boolean> sharedHashes = new LinkedHashMap<>();
    private final Map<InetAddress, Seen> seen = new LinkedHashMap<InetAddress, Seen>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<InetAddress, Seen> eldest) {
            return size() > MAX_SEEN;
        }
    };
    private boolean confirmed;
    private InetAddress lastAddress;
    private UUID lastAccount;
    private long lastNanos;
    private boolean dirty;
    private volatile boolean testLocal;

    /**
     * @param saved lines from {@link #save()}: the salt, then {@code direct} once confirmed, then one hash per line;
     *              null or unreadable starts fresh
     */
    public PeerGuard(List<String> saved) {
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        byte[] s = saved == null || saved.isEmpty() ? null : hex(saved.get(0).trim());
        if (s == null || s.length != 16) {
            s = new byte[16];
            new SecureRandom().nextBytes(s);
            dirty = true;
        } else {
            for (int i = 1; i < saved.size(); i++) {
                String line = saved.get(i).trim();
                if (line.equals(DIRECT)) {
                    confirmed = true;
                } else if (sharedHashes.size() < MAX_SHARED) {
                    boolean crowded = line.endsWith(CROWDED);
                    String hash = crowded ? line.substring(0, line.length() - CROWDED.length()) : line;
                    if (hash.length() == 32 && hex(hash) != null) {
                        sharedHashes.put(hash, crowded);
                    }
                }
            }
        }
        this.salt = s;
    }

    /** True for addresses that cannot be a player's own internet connection. */
    public static boolean reserved(InetAddress a) {
        if (a == null || a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress()) {
            return true;
        }
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) {
            return (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64 // 100.64.0.0/10
                    || (b[0] & 0xFF) == 0;
        }
        return a instanceof Inet6Address && (b[0] & 0xFE) == 0xFC; // fc00::/7
    }

    /** Test servers only: every address is the player's own (private too, no proof needed), nothing is recorded. */
    public void setTestLocal(boolean on) {
        testLocal = on;
    }

    public boolean testLocal() {
        return testLocal;
    }

    /** The verdict for {@code player} connected from {@code address}, judged at {@code nanos}. */
    public synchronized Verdict judge(InetAddress address, UUID player, long nanos) {
        if (testLocal && address != null) {
            return Verdict.OWN;
        }
        if (reserved(address)) {
            return Verdict.RESERVED;
        }
        Seen s = record(address, player);
        if (s.shared) {
            return confirmed && !s.crowded ? Verdict.HOUSEHOLD : Verdict.SHARED;
        }
        if (!confirmed) {
            if (lastAddress != null && !lastAddress.equals(address) && !lastAccount.equals(player)
                    && nanos - lastNanos <= CONFIRM_WINDOW_NANOS) {
                Seen other = seen.get(lastAddress);
                if (other != null && !other.shared) {
                    confirmed = true;
                    dirty = true;
                }
            }
            lastAddress = address;
            lastAccount = player;
            lastNanos = nanos;
            if (!confirmed) {
                return Verdict.UNCONFIRMED;
            }
        }
        return Verdict.OWN;
    }

    /**
     * {@code player} is online from this address. Every player is added before the first is judged, so all who share an
     * address get the same verdict, whoever comes first.
     */
    public synchronized void add(InetAddress address, UUID player) {
        if (!testLocal && !reserved(address)) {
            record(address, player);
        }
    }

    private Seen record(InetAddress address, UUID player) {
        Seen s = seen(address);
        if (!s.crowded && s.accounts.add(player) && s.accounts.size() > 1) {
            s.shared = true;
            s.crowded = s.accounts.size() > HOUSEHOLD_ACCOUNTS;
            addShared(address, s.crowded);
        }
        return s;
    }

    private Seen seen(InetAddress address) {
        Seen s = seen.get(address);
        if (s == null) {
            s = new Seen();
            Boolean crowded = sharedHashes.get(hash(address));
            s.shared = crowded != null;
            s.crowded = s.shared && crowded;
            seen.put(address, s);
        }
        return s;
    }

    /** True once two players were seen online together from their own public addresses (or a saved file said so). */
    public synchronized boolean confirmed() {
        return confirmed;
    }

    public synchronized int sharedCount() {
        return sharedHashes.size();
    }

    /** True once, after a change that {@link #save()} has not written yet. */
    public synchronized boolean takeDirty() {
        boolean d = dirty;
        dirty = false;
        return d;
    }

    /** The salt, {@code direct} once confirmed, and the shared hashes, one per line, for the next {@link #PeerGuard}. */
    public synchronized List<String> save() {
        List<String> out = new ArrayList<>(sharedHashes.size() + 2);
        out.add(hexString(salt, salt.length));
        if (confirmed) {
            out.add(DIRECT);
        }
        sharedHashes.forEach((hash, crowded) -> out.add(crowded ? hash + CROWDED : hash));
        return out;
    }

    private void addShared(InetAddress address, boolean crowded) {
        String hash = hash(address);
        Boolean before = sharedHashes.get(hash);
        if (before == null || crowded && !before) {
            sharedHashes.put(hash, crowded);
            dirty = true;
            if (sharedHashes.size() > MAX_SHARED) {
                sharedHashes.remove(sharedHashes.keySet().iterator().next());
            }
        }
    }

    /** Salted SHA-256 of the address, first 16 bytes as hex: the file never holds an IP. */
    String hash(InetAddress address) {
        sha.reset();
        sha.update(salt);
        sha.update(address.getAddress());
        return hexString(sha.digest(), 16);
    }

    private static String hexString(byte[] b, int n) {
        StringBuilder sb = new StringBuilder(n * 2);
        for (int i = 0; i < n; i++) {
            sb.append(Character.forDigit((b[i] >> 4) & 0xF, 16)).append(Character.forDigit(b[i] & 0xF, 16));
        }
        return sb.toString();
    }

    private static byte[] hex(String s) {
        if (s.length() % 2 != 0) {
            return null;
        }
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(2 * i), 16);
            int lo = Character.digit(s.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) {
                return null;
            }
            out[i] = (byte) (hi << 4 | lo);
        }
        return out;
    }
}
