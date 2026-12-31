package com.rajozost.anticheat.replay;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The repository is public, so every trace under {@code src/test/resources} names its player by a pseudonym and carries
 * no account UUID ({@code docs/TRACING.md}): the header's name is one of {@link #PSEUDONYMS}, its UUID is
 * {@link #pseudonymUuid} of that name (a real account's UUID can be looked up), and a {@code recorded by} comment names
 * a pseudonym too. The records carry no names or UUIDs (other players are entity ids), so the header is all there is.
 *
 * <p>{@code ./gradlew :replay:test --tests '*TracePrivacyTest*' -Dtraces.pseudonymize=true} rewrites the headers in
 * place: the UUID from the name, and with {@code -Dtraces.rename=old=new,old2=new2} the name (and the name in a
 * {@code recorded by} comment) first. Only the header changes; every record stays byte for byte.
 */
class TracePrivacyTest {

    private static final File RESOURCES = new File("src/test/resources");

    /**
     * Names the traces may carry: the testers' NATO pseudonyms and the live-test bots. A new tester gets a new
     * pseudonym here, never their account name.
     */
    static final Set<String> PSEUDONYMS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "alfa", "Bravo1", "Charli", "delta", "delta002", "echo", "Echoplayer", "foxtrot", "Foxtrotplayer", "golf", "Golf1",
            "hotel", "india", "tester",
            // Live-test bots (live-test/, LiveLagTest).
            "LagTwinHitter6")));
    private static final Pattern DATE = Pattern.compile("20\\d\\d-?[01]\\d-?[0-3]\\d");
    private static final String RECORDED_BY = "recorded by ";
    private static final String CONSOLE = "CONSOLE";

    /** The UUID a trace of {@code pseudonym} carries: name-based, so it says nothing about the account. */
    static UUID pseudonymUuid(String pseudonym) {
        return UUID.nameUUIDFromBytes(("cryon-trace:" + pseudonym).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void everyTraceIsPseudonymized() throws IOException {
        Map<String, String> rename = renames(System.getProperty("traces.rename", ""));
        boolean rewrite = Boolean.getBoolean("traces.pseudonymize");
        List<File> traces = traces();
        assertTrue(traces.size() > 100, "traces found under " + RESOURCES.getAbsolutePath() + ": " + traces.size());
        List<String> failures = new ArrayList<>();
        int rewritten = 0;
        for (File f : traces) {
            byte[] bytes = Files.readAllBytes(f.toPath());
            Header h = Header.read(bytes);
            String name = rename.getOrDefault(h.name, h.name);
            String comment = h.comment;
            if (comment.startsWith(RECORDED_BY)) {
                String by = comment.substring(RECORDED_BY.length());
                comment = RECORDED_BY + rename.getOrDefault(by, by);
            }
            UUID uuid = pseudonymUuid(name);
            if (rewrite && (!name.equals(h.name) || !comment.equals(h.comment) || !uuid.equals(h.uuid))) {
                Files.write(f.toPath(), h.withHeader(name, uuid, comment));
                rewritten++;
                h = Header.read(Files.readAllBytes(f.toPath()));
            }
            String where = RESOURCES.toPath().relativize(f.toPath()).toString();
            if (!PSEUDONYMS.contains(h.name)) {
                failures.add(where + ": player '" + h.name + "' is not a pseudonym (PSEUDONYMS)");
            }
            if (!h.uuid.equals(pseudonymUuid(h.name))) {
                failures.add(where + ": the UUID is not the pseudonym's (an account UUID?)");
            }
            if (h.comment.startsWith(RECORDED_BY)) {
                String by = h.comment.substring(RECORDED_BY.length());
                if (!by.equals(CONSOLE) && !PSEUDONYMS.contains(by)) {
                    failures.add(where + ": recorded by '" + by + "', not a pseudonym");
                }
            }
        }
        if (rewrite) {
            System.out.println("TracePrivacyTest: rewrote " + rewritten + " of " + traces.size() + " trace headers");
        }
        assertTrue(failures.isEmpty(), failures.size() + " trace(s) not pseudonymized (fix: -Dtraces.pseudonymize=true,"
                + " -Dtraces.rename=old=new):\n" + String.join("\n", failures));
    }

    /** A name or a header comment says what the trace shows ({@code docs/TRACING.md}, "Names"), never when it was made. */
    @Test
    void noTraceIsDated() throws IOException {
        List<String> dated = new ArrayList<>();
        for (File f : traces()) {
            String comment = Header.read(Files.readAllBytes(f.toPath())).comment;
            if (DATE.matcher(f.getName()).find() || DATE.matcher(comment).find()) {
                dated.add(f.getName() + ": " + comment);
            }
        }
        assertTrue(dated.isEmpty(), "dated traces: " + dated);
    }

    @Test
    void rewriteKeepsEveryRecord() throws IOException {
        File any = traces().get(0);
        byte[] bytes = Files.readAllBytes(any.toPath());
        Header h = Header.read(bytes);
        byte[] copy = Header.read(h.withHeader("hotel", pseudonymUuid("hotel"), "recorded by india")).withHeader(h.name,
                h.uuid, h.comment);
        assertTrue(Arrays.equals(bytes, copy), "a header rewrite and back gives the same file");
        Header renamed = Header.read(h.withHeader("hotel", pseudonymUuid("hotel"), "c"));
        assertEquals("hotel", renamed.name);
        assertEquals(pseudonymUuid("hotel"), renamed.uuid);
        assertEquals("c", renamed.comment);
    }

    private static List<File> traces() throws IOException {
        try (Stream<java.nio.file.Path> s = Files.walk(RESOURCES.toPath())) {
            return s.filter(p -> p.toString().endsWith(".actrace")).map(java.nio.file.Path::toFile).sorted()
                    .collect(Collectors.toList());
        }
    }

    private static Map<String, String> renames(String spec) {
        Map<String, String> m = new HashMap<>();
        for (String pair : spec.split(",")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                m.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
            }
        }
        return m;
    }

    /** A trace's header ({@link TraceFormat}) and where its records start. */
    private static final class Header {
        final int magic;
        final short version;
        final String name;
        final UUID uuid;
        final String comment;
        final byte[] bytes;
        final int recordsAt;

        private Header(int magic, short version, String name, UUID uuid, String comment, byte[] bytes, int recordsAt) {
            this.magic = magic;
            this.version = version;
            this.name = name;
            this.uuid = uuid;
            this.comment = comment;
            this.bytes = bytes;
            this.recordsAt = recordsAt;
        }

        static Header read(byte[] bytes) throws IOException {
            ByteArrayInputStream in = new ByteArrayInputStream(bytes);
            DataInputStream d = new DataInputStream(in);
            int magic = d.readInt();
            assertEquals(TraceFormat.MAGIC, magic, "not a trace");
            short version = d.readShort();
            String name = d.readUTF();
            UUID uuid = new UUID(d.readLong(), d.readLong());
            String comment = d.readUTF();
            return new Header(magic, version, name, uuid, comment, bytes, bytes.length - in.available());
        }

        /** The same trace with another header; the records are copied as they are. */
        byte[] withHeader(String newName, UUID newUuid, String newComment) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length + 64);
            DataOutputStream d = new DataOutputStream(out);
            d.writeInt(magic);
            d.writeShort(version);
            d.writeUTF(newName);
            d.writeLong(newUuid.getMostSignificantBits());
            d.writeLong(newUuid.getLeastSignificantBits());
            d.writeUTF(newComment);
            d.write(bytes, recordsAt, bytes.length - recordsAt);
            d.flush();
            return out.toByteArray();
        }
    }
}
