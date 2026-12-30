package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.fail;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.ClientSays;
import com.rajozost.anticheat.live.net.Connection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * What clients say of themselves on a real modern server ({@code docs/checks/client.md}): the game without mods and one
 * with Fabric may not be flagged, not even after the server configured them again; a cheat's brand, a forbidden channel, a
 * borrowed brand and a client that says nothing are. {@code -Dlive.scenario=modern}; report {@code
 * live-test/build/live/live-modern-client-report.md}.
 */
class LiveModernClientTest {

    /** More than the five seconds a client has to say it. */
    private static final long SECONDS = 9L;

    private static final class Joiner {
        final ClientSays says;
        final String[] flags;

        Joiner(ClientSays says, String... flags) {
            this.says = says;
            this.flags = flags;
        }
    }

    private static final class Stands implements ModernClient.Script {
        @Override
        public void packet(int id, Buf in) {
        }

        @Override
        public void tick(int tick, Connection out) {
        }

        @Override
        public float yaw(int tick, float now) {
            return now;
        }
    }

    private final List<String> problems = new ArrayList<>();

    private static Map<String, Joiner> joiners() {
        Map<String, Joiner> joiners = new LinkedHashMap<>();
        joiners.put("Vanilla", new Joiner(ClientSays.VANILLA));
        joiners.put("Fabric", new Joiner(new ClientSays("fabric", "c:version", "c:register",
                "fabric:registry/sync/direct")));
        joiners.put("CheatBrand", new Joiner(new ClientSays("LiquidBounce"), "ClientA"));
        joiners.put("Downloader", new Joiner(new ClientSays("fabric", "wdl:init"), "ClientC"));
        joiners.put("Borrowed", new Joiner(new ClientSays("vanilla",
                "fabric-screen-handler-api-v1:open_screen"), "ClientD"));
        joiners.put("Silent", new Joiner(ClientSays.NOTHING, "ClientD", "ClientG"));
        return joiners;
    }

    @Test
    void whatClientsSayOfThemselves() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernServer on = ModernServer.chosen();
        StringBuilder report = new StringBuilder("## Hvad klienter siger om sig selv (" + on + ")\n\n");
        try (TestServer server = on.in("server-modern-client")) {
            server.start(null);
            List<ModernClient> clients = new ArrayList<>();
            for (Map.Entry<String, Joiner> j : joiners().entrySet()) {
                clients.add(new ModernClient("127.0.0.1", server.joinPort(), j.getKey(), new Stands(),
                        j.getValue().says));
            }
            Thread.sleep(SECONDS * 1000L);
            if (on.ofTheBots()) { // ViaBackwards loses a client's registries then
                server.command("livereconfigure"); // a new session for each, which hears nothing more from its client
                Thread.sleep(SECONDS * 1000L);
            }
            for (ModernClient c : clients) {
                if (c.closed() != null) {
                    problems.add(c.name + " lost its connection: " + c.closed());
                }
                c.disconnect();
            }
            Thread.sleep(1000L);
            for (String l : server.output(0)) {
                if (LiveModernServerTest.PLUGIN_ERROR.matcher(l).find()) {
                    problems.add("server log: " + l.trim());
                }
            }
            Violations v = Violations.read(server.dataFolder().resolve("violations.log"));
            joiners().forEach((name, joiner) -> judge(v, name, joiner, report));
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        problems.forEach(p -> report.append("- ").append(p).append('\n'));
        Path file = Paths.get(System.getProperty("live.dir"), "live-modern-client-report" + on.suffix() + ".md");
        Files.write(file, report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private void judge(Violations v, String name, Joiner joiner, StringBuilder report) {
        report.append("- ").append(name).append(": ").append(v.byCheck(name)).append('\n');
        if (joiner.flags.length == 0) {
            v.of(name).forEach(f -> problems.add("legit client flagged: " + f.line));
        }
        for (String check : joiner.flags) {
            if (v.of(name).stream().noneMatch(f -> f.check.equals(check))) {
                problems.add(name + " should be flagged by " + check + ": " + v.byCheck(name));
            }
        }
    }
}
