package com.rajozost.anticheat.replay;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.UUID;

/**
 * A pseudonymized copy of a trace for sharing ({@code /cryon report}): the header names a pseudonym and a derived
 * UUID instead of the player, and the real names given are scrubbed from flag details. Traces carry no addresses, chat
 * or other players' names (other players are entity ids only), so header and flag details are all that can identify
 * anyone. The pseudonym is HMAC-SHA256(server key, uuid): the same player always gets the same one on one server,
 * and it cannot be turned back into the player without the key. Allocates freely; for a background thread.
 */
public final class TraceAnonymizer {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private TraceAnonymizer() {
    }

    /** {@code prefix} and 8 hex digits of the HMAC of {@code uuid}. */
    public static String pseudonym(byte[] key, UUID uuid, String prefix) {
        byte[] h = hmac(key, uuid);
        StringBuilder b = new StringBuilder(prefix);
        for (int i = 0; i < 4; i++) {
            b.append(HEX[h[i] >> 4 & 15]).append(HEX[h[i] & 15]);
        }
        return b.toString();
    }

    /** A version-4-shaped UUID from the HMAC of {@code uuid} (never the real one). */
    public static UUID pseudonymUuid(byte[] key, UUID uuid) {
        ByteBuffer h = ByteBuffer.wrap(hmac(key, uuid), 8, 16);
        long most = h.getLong() & ~0xF000L | 0x4000L;
        long least = h.getLong() & 0x3FFFFFFFFFFFFFFFL | 0x8000000000000000L;
        return new UUID(most, least);
    }

    /**
     * Writes {@code trace} to {@code out} as a complete trace with the given header; flag details have {@code scrub}
     * (the real name, for one) replaced. A truncated trace is copied up to its last complete record. Does not close
     * {@code out}.
     */
    public static void copy(byte[] trace, OutputStream out, String name, UUID uuid, String comment, String... scrub)
            throws IOException {
        TraceReader reader = new TraceReader(new ByteArrayInputStream(trace));
        TraceWriter writer = new TraceWriter(new NonClosing(out), name, uuid, comment).scrub(scrub);
        reader.replay(writer);
        writer.close();
    }

    private static byte[] hmac(byte[] key, UUID uuid) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update("cryon-report:".getBytes(StandardCharsets.US_ASCII));
            mac.update(ByteBuffer.allocate(16).putLong(uuid.getMostSignificantBits())
                    .putLong(uuid.getLeastSignificantBits()).array());
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Lets the writer write its end marker without closing the caller's stream. */
    private static final class NonClosing extends java.io.FilterOutputStream {
        NonClosing(OutputStream out) {
            super(out);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void close() throws IOException {
            out.flush();
        }
    }
}
