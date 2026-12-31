package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.rating.Severity;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscordFlagsTest {

    private static final long SECOND = TimeUnit.SECONDS.toNanos(1L);
    private static final String REACH = "ray 3.134 > 3.0 (vanilla rotation 3.140)";

    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> warnings = new CopyOnWriteArrayList<>();
    private final DiscordFlags discord = new DiscordFlags(null, FlagTexts.load(), warnings::add);
    private volatile int code = 204;
    private volatile String retryAfter;
    private HttpServer server;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            bodies.add(new String(readAll(x.getRequestBody()), StandardCharsets.UTF_8));
            if (retryAfter != null) {
                x.getResponseHeaders().add("Retry-After", retryAfter);
            }
            x.sendResponseHeaders(code, -1);
            x.close();
        });
        server.start();
        discord.target("http://127.0.0.1:" + server.getAddress().getPort() + "/secret-token", 10);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void flagsOfOnePlayerBecomeOneMessage() {
        discord.flag(violation(1, "alfa", CheckType.REACH_A, REACH, 0.134D), flag(false));
        discord.flag(violation(1, "alfa", CheckType.REACH_A, "ray 3.400 > 3.0", 0.4D), flag(false));
        discord.flag(violation(1, "alfa", CheckType.REACH_A, REACH, 0.134D), flag(false));
        discord.flag(violation(1, "alfa", CheckType.KILLAURA_A, "no swing", 1.0D), flag(true));
        long now = System.nanoTime();
        discord.tick(now + 5L * SECOND);
        assertEquals(0, bodies.size(), "still gathering");
        discord.tick(now + 11L * SECOND);
        assertEquals(1, bodies.size());
        String body = bodies.get(0);
        assertTrue(body.contains("\"name\":\"alfa\""), body);
        assertTrue(body.contains("**Reach** 3.40 blocks (max 3.0) x3\\nHit something further away than the game allows."),
                body);
        assertTrue(body.contains("This can be a mistake"), body);
        assertTrue(body.contains("Reach (A), KillAura (A)"), body);
        assertFalse(body.contains("%"), "no percentage: " + body);
        assertEquals(1, body.split("\"author\"", -1).length - 1);
        discord.tick(now + 60L * SECOND);
        assertEquals(1, bodies.size(), "sent once");
    }

    @Test
    void aNameNeverPingsOrFormats() {
        discord.flag(violation(1, "@everyone\u00a7c\"\n\u202e", CheckType.REACH_A, REACH, 0.1D), flag(false));
        discord.last();
        String body = bodies.get(0);
        assertTrue(body.contains("\"allowed_mentions\":{\"parse\":[]}"), body);
        assertTrue(body.contains("\"author\":{\"name\":\"@everyone\\\"\"}"), body);
        assertEquals(1, body.split("@everyone", -1).length - 1, "only in the plain author field");
        assertTrue(parsed(body).get("embeds").toString().contains("{name=@everyone\"}"), body);
        assertEquals("?", DiscordGroups.name("\u00a7a"));
    }

    @Test
    void waitsAsLongAsDiscordSaysAndLosesNothing() {
        code = 429;
        retryAfter = "30";
        discord.flag(violation(1, "alfa", CheckType.REACH_A, REACH, 0.1D), flag(false));
        long now = System.nanoTime();
        discord.tick(now + 11L * SECOND);
        assertEquals(1, bodies.size());
        code = 204;
        retryAfter = null;
        discord.flag(violation(1, "alfa", CheckType.REACH_A, REACH, 0.1D), flag(false));
        discord.tick(now + 20L * SECOND);
        assertEquals(1, bodies.size(), "waits");
        discord.tick(now + 40L * SECOND);
        assertEquals(2, bodies.size());
        assertTrue(bodies.get(1).contains(" x2"), bodies.get(1));
        assertEquals(0, warnings.size(), warnings.toString());
    }

    @Test
    void anOutageIsRetriedAndSaidOnce() {
        code = 503;
        discord.flag(violation(1, "alfa", CheckType.REACH_A, REACH, 0.1D), flag(false));
        long now = System.nanoTime();
        discord.tick(now + 11L * SECOND);
        discord.tick(now + 30L * SECOND);
        assertEquals(2, bodies.size());
        code = 204;
        discord.tick(now + 100L * SECOND);
        discord.tick(now + 200L * SECOND);
        assertEquals(3, bodies.size());
        assertEquals(1, warnings.size(), warnings.toString());
    }

    @Test
    void aDeletedWebhookIsNotTriedAgain() {
        for (int gone : new int[]{401, 404}) {
            bodies.clear();
            warnings.clear();
            code = gone;
            discord.target("http://127.0.0.1:" + server.getAddress().getPort() + "/secret-token", 10);
            for (int i = 0; i < 3; i++) {
                discord.flag(violation(1, "alfa", CheckType.REACH_A, REACH, 0.1D), flag(false));
                discord.tick(System.nanoTime() + (11L + 10L * i) * SECOND);
            }
            assertEquals(1, bodies.size());
            assertEquals(1, warnings.size(), warnings.toString());
            assertFalse(warnings.get(0).contains("secret-token"), warnings.get(0));
        }
    }

    @Test
    void onlyDiscordWebhooksAreAccepted() {
        for (String url : new String[]{"http://discord.com/api/webhooks/1/secret", "https://example.com/secret"}) {
            warnings.clear();
            discord.configure(url, 10);
            assertEquals(1, warnings.size());
            assertFalse(warnings.get(0).contains("secret"), warnings.get(0));
        }
        warnings.clear();
        discord.configure("", 10);
        discord.flag(violation(1, "alfa", CheckType.REACH_A, REACH, 0.1D), flag(false));
        discord.last();
        assertEquals(0, bodies.size() + warnings.size());
    }

    /** A flood stays inside Discord's limits (10 embeds, 4096 and 6000 characters) and says what is missing. */
    @Test
    void aFloodStaysWithinDiscordsLimits() {
        FlagTexts texts = FlagTexts.load();
        DiscordGroups groups = new DiscordGroups();
        for (int player = 0; player < DiscordGroups.MAX_PLAYERS + 5; player++) {
            for (CheckType type : player < 3 ? CheckType.values() : new CheckType[]{CheckType.REACH_A}) {
                Violation v = violation(player, "player" + player, type, REACH, 0.1D);
                groups.add(v, flag(true), texts.of(v), 0L, 0L);
            }
        }
        int sent = 0;
        int messages = 0;
        for (DiscordGroups.Message m; (m = groups.next(SECOND, 0L)) != null; groups.sent(m)) {
            assertEquals(embeds(m.json), ((List<?>) parsed(m.json).get("embeds")).size());
            int embeds = embeds(m.json);
            assertTrue(embeds <= 10);
            // JSON around the texts counts here too, but not at Discord.
            assertTrue(m.json.length() - embeds * 120 <= 6000, "length " + m.json.length());
            assertEquals(messages == 0, m.json.contains("5 more flags"), m.json);
            sent += embeds;
            messages++;
        }
        assertEquals(DiscordGroups.MAX_PLAYERS, sent);
        assertNull(groups.next(SECOND, 0L));
    }

    /** Stuck in a block: the same flags for ten minutes come ever more rarely, another kind as soon as ever. */
    @Test
    void theSameFlagsAgainAndAgainComeMoreRarely() {
        FlagTexts texts = FlagTexts.load();
        DiscordGroups groups = new DiscordGroups();
        int messages = 0;
        for (long s = 0; s < 600L; s++) {
            Violation v = violation(1, "alfa", CheckType.PHASE_C, "moved 0.1 into the shape of block 1,2,3", 0.1D);
            groups.add(v, flag(false), texts.of(v), s * SECOND, 0L);
            DiscordGroups.Message m = groups.next(s * SECOND, 10L * SECOND);
            if (m != null) {
                groups.sent(m);
                messages++;
            }
        }
        assertEquals(5, messages);
        Violation news = violation(1, "alfa", CheckType.REACH_A, REACH, 0.1D);
        groups.add(news, flag(false), texts.of(news), 600L * SECOND, 0L);
        DiscordGroups.Message m = groups.next(600L * SECOND, 10L * SECOND);
        assertTrue(m.json.contains("**Reach**"), m.json);
        assertTrue(m.json.contains(" x"), "those that waited are counted: " + m.json);
    }

    private static int embeds(String json) {
        return json.split("\"author\"", -1).length - 1;
    }

    /** JSON is YAML too; throws if the message is neither. */
    private static Map<?, ?> parsed(String json) {
        return (Map<?, ?>) new Yaml().load(json);
    }

    private static Alerts.Flag flag(boolean unsure) {
        Alerts.Flag f = new Alerts.Flag();
        f.severity = Severity.MEDIUM;
        f.unsure = unsure;
        f.speed = 1.0D;
        return f;
    }

    private static Violation violation(int player, String name, CheckType type, String detail, double magnitude) {
        return new Violation(type, new UUID(1L, player), name, 4, true, 3.0D, magnitude, detail, 40_000_000L);
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) > 0; ) {
            b.write(buf, 0, n);
        }
        return b.toByteArray();
    }
}
