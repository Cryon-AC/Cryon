package com.rajozost.anticheat.core.alt;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.util.Arrays;

/**
 * Keyed 64-bit hashes (HMAC-SHA256) of an address and of its network (/24 for IPv4, /48 for IPv6), so accounts can be
 * linked by address without storing one: without the server's key a hash cannot be turned back into an address, not
 * even by trying all 2^32 IPv4 addresses. One thread only (a {@link Mac} is not thread-safe).
 */
public final class AddressHasher {

    private static final byte TAG_IP = 1;
    private static final byte TAG_NET = 2;

    private final Mac mac;

    public AddressHasher(byte[] key) {
        if (key == null || key.length < 16) {
            throw new IllegalArgumentException("key needs at least 16 bytes");
        }
        try {
            mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The address's hash (never 0), or 0 for null or an address of the wrong length. */
    public long ip(byte[] address) {
        return valid(address) ? hash(TAG_IP, address, address.length) : 0L;
    }

    /** The hash of the address's network: its first 3 (IPv4) or 6 (IPv6) bytes; 0 like {@link #ip}. */
    public long subnet(byte[] address) {
        return valid(address) ? hash(TAG_NET, address, address.length == 4 ? 3 : 6) : 0L;
    }

    private static boolean valid(byte[] a) {
        return a != null && (a.length == 4 || a.length == 16);
    }

    private long hash(byte tag, byte[] address, int length) {
        mac.update(tag);
        mac.update((byte) address.length);
        mac.update(address, 0, length);
        byte[] d = mac.doFinal();
        long h = 0L;
        for (int i = 0; i < 8; i++) {
            h = (h << 8) | (d[i] & 0xFF);
        }
        Arrays.fill(d, (byte) 0);
        return h == 0L ? 1L : h;
    }
}
