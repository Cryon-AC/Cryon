package com.rajozost.anticheat.proxyprobe;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.UUID;

/**
 * BlinkG behind a proxy: the backend asks the proxy, on the player's own server connection, whether the proxy's TCP
 * send queue to that client is empty; the proxy answers on the same connection.
 *
 * <p>The question travels in-band (a plugin message from the backend, after the transaction it is about), so when the
 * proxy reads it, the proxy has already forwarded that transaction to the client: an empty queue sampled after that
 * means the client's kernel acknowledged it. Answers are signed with HMAC-SHA256 over the nonce, status and player
 * UUID with a secret shared by the proxy and the backend; a client cannot answer for the proxy (the proxy drops
 * client messages on this channel, and could not sign them anyway).
 *
 * <pre>
 * request (backend -&gt; proxy): [version 1][type 1][nonce: 8 bytes]                          = 10 bytes
 * reply   (proxy -&gt; backend): [version 1][type 2][nonce: 8 bytes][status][mac: 16 bytes]   = 27 bytes
 * </pre>
 *
 * <p>PingSpoofC asks the proxy for the kernel's smoothed TCP round trip ({@code tcpi_rtt}) to the client and to the
 * backend, the network's own ping, which a client cannot delay by holding packets in the game:
 * <pre>
 * rtt request (backend -&gt; proxy): [version 1][type 3][nonce: 8 bytes]                                   = 10 bytes
 * rtt reply   (proxy -&gt; backend): [version 1][type 4][nonce: 8 bytes][status]
 *                                  [client rtt µs: 4][backend rtt µs: 4][mac: 16 bytes]                 = 35 bytes
 * </pre>
 * Status {@link #ACKED} means both round trips were read; {@link #UNKNOWN} (no epoll socket, HAProxy) carries zeros.
 *
 * <p>The client's own protocol version as the proxy sees it (with ViaVersion on the proxy the backend only sees the
 * proxy's 1.8 connection), asked once per session:
 * <pre>
 * version request (backend -&gt; proxy): [version 1][type 5][nonce: 8 bytes]                          = 10 bytes
 * version reply   (proxy -&gt; backend): [version 1][type 6][nonce: 8 bytes][protocol: 4][mac: 16]   = 30 bytes
 * </pre>
 * Big-endian. Fixed lengths, no allocation beyond the returned array.
 */
public final class ProbeProtocol {

    /** Plugin message channel; at most 20 characters for 1.8. */
    public static final String CHANNEL = "ac189:probe";
    public static final byte VERSION = 1;
    public static final byte REQUEST = 1;
    public static final byte REPLY = 2;
    public static final byte RTT_REQUEST = 3;
    public static final byte RTT_REPLY = 4;
    public static final byte VERSION_REQUEST = 5;
    public static final byte VERSION_REPLY = 6;
    /** The proxy's send queue to the client was empty: every byte forwarded to it was acknowledged. */
    public static final byte ACKED = 0;
    /** Bytes were still unacknowledged in the proxy's send queue (the network holds them). */
    public static final byte QUEUED = 1;
    /** The proxy found no socket row for the client (not Linux, HAProxy/TCPShield, loopback). Never a proof. */
    public static final byte UNKNOWN = 2;

    public static final int REQUEST_LENGTH = 10;
    public static final int MAC_LENGTH = 16;
    public static final int REPLY_LENGTH = 11 + MAC_LENGTH;
    private static final int RTT_HEAD = 19;
    public static final int RTT_REPLY_LENGTH = RTT_HEAD + MAC_LENGTH;
    private static final int VERSION_HEAD = 14;
    public static final int VERSION_REPLY_LENGTH = VERSION_HEAD + MAC_LENGTH;
    /** Shortest accepted secret (characters). */
    public static final int MIN_SECRET_LENGTH = 24;
    /** Returned by {@link #verifyReply} for anything that is not a correctly signed reply to this nonce. */
    public static final int INVALID = -1;

    private static final String ALGORITHM = "HmacSHA256";
    private static final char[] SECRET_CHARS =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789".toCharArray();

    private ProbeProtocol() {
    }

    public static byte[] request(long nonce) {
        byte[] b = new byte[REQUEST_LENGTH];
        b[0] = VERSION;
        b[1] = REQUEST;
        putLong(b, 2, nonce);
        return b;
    }

    public static byte[] rttRequest(long nonce) {
        byte[] b = request(nonce);
        b[1] = RTT_REQUEST;
        return b;
    }

    public static boolean isRttRequest(byte[] data) {
        return data != null && data.length == REQUEST_LENGTH && data[0] == VERSION && data[1] == RTT_REQUEST;
    }

    /** A signed round-trip reply; round trips in microseconds, clamped to 0..Integer.MAX_VALUE. */
    public static byte[] rttReply(Mac mac, UUID player, long nonce, byte status, long clientMicros, long backendMicros) {
        byte[] b = new byte[RTT_REPLY_LENGTH];
        b[0] = VERSION;
        b[1] = RTT_REPLY;
        putLong(b, 2, nonce);
        b[10] = status;
        putInt(b, 11, clamp(clientMicros));
        putInt(b, 15, clamp(backendMicros));
        byte[] full = sign(mac, player, b, RTT_HEAD);
        System.arraycopy(full, 0, b, RTT_HEAD, MAC_LENGTH);
        return b;
    }

    /** True if {@code data} has the shape of a round-trip reply (signed or not). */
    public static boolean isRttReply(byte[] data) {
        return data != null && data.length == RTT_REPLY_LENGTH && data[0] == VERSION && data[1] == RTT_REPLY;
    }

    /**
     * The status of a correctly signed round-trip reply for {@code player} to {@code nonce}, or {@link #INVALID};
     * read the round trips with {@link #clientRttMicros} and {@link #backendRttMicros}.
     */
    public static int verifyRttReply(Mac mac, UUID player, long nonce, byte[] data) {
        if (!isRttReply(data) || getLong(data, 2) != nonce || data[10] < ACKED || data[10] > UNKNOWN) {
            return INVALID;
        }
        byte[] full = sign(mac, player, data, RTT_HEAD);
        int diff = 0;
        for (int i = 0; i < MAC_LENGTH; i++) {
            diff |= full[i] ^ data[RTT_HEAD + i];
        }
        return diff == 0 ? data[10] : INVALID;
    }

    public static byte[] versionRequest(long nonce) {
        byte[] b = request(nonce);
        b[1] = VERSION_REQUEST;
        return b;
    }

    public static boolean isVersionRequest(byte[] data) {
        return data != null && data.length == REQUEST_LENGTH && data[0] == VERSION && data[1] == VERSION_REQUEST;
    }

    /** A signed version reply: {@code protocol} is the client's protocol number at the proxy. */
    public static byte[] versionReply(Mac mac, UUID player, long nonce, int protocol) {
        byte[] b = new byte[VERSION_REPLY_LENGTH];
        b[0] = VERSION;
        b[1] = VERSION_REPLY;
        putLong(b, 2, nonce);
        putInt(b, 10, protocol);
        byte[] full = sign(mac, player, b, VERSION_HEAD);
        System.arraycopy(full, 0, b, VERSION_HEAD, MAC_LENGTH);
        return b;
    }

    /** True if {@code data} has the shape of a version reply (signed or not). */
    public static boolean isVersionReply(byte[] data) {
        return data != null && data.length == VERSION_REPLY_LENGTH && data[0] == VERSION && data[1] == VERSION_REPLY;
    }

    /**
     * The client protocol in a correctly signed version reply for {@code player} to {@code nonce}, or {@link #INVALID}
     * (a protocol number is never negative).
     */
    public static int verifyVersionReply(Mac mac, UUID player, long nonce, byte[] data) {
        if (!isVersionReply(data) || getLong(data, 2) != nonce) {
            return INVALID;
        }
        int protocol = getInt(data, 10);
        if (protocol < 0) {
            return INVALID;
        }
        byte[] full = sign(mac, player, data, VERSION_HEAD);
        int diff = 0;
        for (int i = 0; i < MAC_LENGTH; i++) {
            diff |= full[i] ^ data[VERSION_HEAD + i];
        }
        return diff == 0 ? protocol : INVALID;
    }

    public static long clientRttMicros(byte[] reply) {
        return getInt(reply, 11) & 0xFFFFFFFFL;
    }

    public static long backendRttMicros(byte[] reply) {
        return getInt(reply, 15) & 0xFFFFFFFFL;
    }

    /** True if {@code data} is a request this version understands; its nonce is {@link #nonce(byte[])}. */
    public static boolean isRequest(byte[] data) {
        return data != null && data.length == REQUEST_LENGTH && data[0] == VERSION && data[1] == REQUEST;
    }

    public static long nonce(byte[] data) {
        return getLong(data, 2);
    }

    /** A signed reply. {@code mac} is one {@link #mac(String)} per thread (a Mac is not thread-safe). */
    public static byte[] reply(Mac mac, UUID player, long nonce, byte status) {
        byte[] b = new byte[REPLY_LENGTH];
        b[0] = VERSION;
        b[1] = REPLY;
        putLong(b, 2, nonce);
        b[10] = status;
        byte[] full = sign(mac, player, b);
        System.arraycopy(full, 0, b, 11, MAC_LENGTH);
        return b;
    }

    /**
     * The status of a correctly signed reply for {@code player} to {@code nonce}, or {@link #INVALID}. Constant-time
     * comparison of the MAC.
     */
    public static int verifyReply(Mac mac, UUID player, long nonce, byte[] data) {
        if (data == null || data.length != REPLY_LENGTH || data[0] != VERSION || data[1] != REPLY
                || getLong(data, 2) != nonce || data[10] < ACKED || data[10] > UNKNOWN) {
            return INVALID;
        }
        byte[] full = sign(mac, player, data);
        byte[] expected = new byte[MAC_LENGTH];
        System.arraycopy(full, 0, expected, 0, MAC_LENGTH);
        byte[] got = new byte[MAC_LENGTH];
        System.arraycopy(data, 11, got, 0, MAC_LENGTH);
        return MessageDigest.isEqual(expected, got) ? data[10] : INVALID;
    }

    /** True if {@code data} has the shape of a reply (signed or not). */
    public static boolean isReply(byte[] data) {
        return data != null && data.length == REPLY_LENGTH && data[0] == VERSION && data[1] == REPLY;
    }

    private static byte[] sign(Mac mac, UUID player, byte[] head) {
        return sign(mac, player, head, 11);
    }

    private static byte[] sign(Mac mac, UUID player, byte[] head, int length) {
        mac.reset();
        mac.update(head, 0, length);
        byte[] id = new byte[16];
        putLong(id, 0, player.getMostSignificantBits());
        putLong(id, 8, player.getLeastSignificantBits());
        mac.update(id);
        return mac.doFinal();
    }

    /** A Mac keyed with {@code secret}; throws IllegalArgumentException for a secret that is too short. */
    public static Mac mac(String secret) {
        if (!validSecret(secret)) {
            throw new IllegalArgumentException("secret must be at least " + MIN_SECRET_LENGTH + " characters");
        }
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.trim().getBytes(StandardCharsets.UTF_8), ALGORITHM));
            return mac;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    public static boolean validSecret(String secret) {
        return secret != null && secret.trim().length() >= MIN_SECRET_LENGTH;
    }

    /** A new random secret: 32 characters without look-alikes (0/O, 1/l/I). */
    public static String newSecret(SecureRandom random) {
        char[] c = new char[32];
        for (int i = 0; i < c.length; i++) {
            c[i] = SECRET_CHARS[random.nextInt(SECRET_CHARS.length)];
        }
        return new String(c);
    }

    private static void putLong(byte[] b, int at, long v) {
        for (int i = 7; i >= 0; i--) {
            b[at + i] = (byte) v;
            v >>>= 8;
        }
    }

    private static int clamp(long v) {
        return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, v));
    }

    private static void putInt(byte[] b, int at, int v) {
        b[at] = (byte) (v >>> 24);
        b[at + 1] = (byte) (v >>> 16);
        b[at + 2] = (byte) (v >>> 8);
        b[at + 3] = (byte) v;
    }

    private static int getInt(byte[] b, int at) {
        return ((b[at] & 0xFF) << 24) | ((b[at + 1] & 0xFF) << 16) | ((b[at + 2] & 0xFF) << 8) | (b[at + 3] & 0xFF);
    }

    private static long getLong(byte[] b, int at) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v = (v << 8) | (b[at + i] & 0xFF);
        }
        return v;
    }
}
