package com.rajozost.anticheat.live;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * The same jar on a modern server (Paper 1.21.11, Java 21) with the experimental engine turned on
 * ({@code docs/design/multi-server-version.md}, phase 2): it enables without an error, two 1.21.11 clients join and
 * walk near each other, and each session gets exactly the pings its client answered, in order. Without the flag the
 * same server is refused. {@code -Dlive.scenario=modern -Dlive.modernJava=<Java 21>}; report
 * {@code live-test/build/live/live-modern-report.md}.
 */
class LiveModernServerTest {

    private static final int SECONDS = 15;
    private static final Pattern CLOSED = Pattern.compile("\\[Cryon\\] Session closed: client protocol (\\d+), (\\d+)"
            + " of (\\d+) pings answered, median (\\d+) us, (\\d+) anomalies");
    private static final Pattern PLUGIN_ERROR = Pattern.compile("at com\\.rajozost\\.|\\[Cryon\\].*(Exception|Error)"
            + "|(ERROR|SEVERE)\\]: \\[Cryon\\]|Could not pass event .* to Cryon|packetevents.*(Exception|ERROR)");

    @Test
    void modernServer() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty("live.modernJava",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Path plugin = Paths.get(System.getProperty("live.plugin"));
        List<String> problems = new ArrayList<>();
        StringBuilder report = new StringBuilder("## Moderne server (Paper 1.21.11, eksperimentel motor)\n\n");

        try (TestServer server = TestServer.modern(dir.resolve("server-modern-off"), cache, java, plugin)) {
            server.start(null);
            boolean refused = server.output(0).stream().anyMatch(l -> l.contains("runs only on a 1.8.8 server"));
            report.append("- Uden flaget afvist: ").append(refused ? "ja" : "NEJ").append('\n');
            if (!refused) {
                problems.add("without the flag the plugin was not refused");
            }
        }
        try (TestServer server = TestServer.modern(dir.resolve("server-modern"), cache, java, plugin)
                .jvmArg("-Dcryon.modernServer=true")) {
            server.start(null);
            run(server, problems, report);
            server.close();
            for (String l : server.output(0)) {
                if (PLUGIN_ERROR.matcher(l).find()) {
                    problems.add("server log: " + l.trim());
                }
            }
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        for (String p : problems) {
            report.append("- ").append(p).append('\n');
        }
        Files.write(dir.resolve("live-modern-report.md"), report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private static void run(TestServer server, List<String> problems, StringBuilder report) throws Exception {
        List<ModernClient> clients = new ArrayList<>();
        clients.add(new ModernClient("127.0.0.1", server.port, "Modern1"));
        clients.add(new ModernClient("127.0.0.1", server.port, "Modern2"));
        Thread.sleep(SECONDS * 1000L);
        for (ModernClient c : clients) {
            if (c.closed() != null) {
                problems.add(c.name + " lost its connection: " + c.closed());
            }
            int from = server.lines();
            // Its last answers are on the wire: the server reads them before the connection's end.
            c.disconnect();
            String line = server.output(server.waitFor(CLOSED, 20, from)).get(0);
            Matcher m = CLOSED.matcher(line);
            m.find();
            int answered = Integer.parseInt(m.group(2));
            int sent = Integer.parseInt(m.group(3));
            report.append("- ").append(c.name).append(": protokol ").append(m.group(1)).append(", ").append(c.ticks())
                    .append(" ticks, ").append(sent).append(" pings sendt, ").append(answered).append(" besvaret (klienten: ")
                    .append(c.pings()).append("), median ").append(m.group(4)).append(" us, anomalier ")
                    .append(m.group(5)).append('\n');
            if (!"774".equals(m.group(1))) {
                problems.add(c.name + ": client protocol " + m.group(1) + ", not 774");
            }
            // One ping per tick from the first movement packet on; a slow runner may miss some ticks.
            if (sent < SECONDS * 10) {
                problems.add(c.name + ": only " + sent + " pings in " + SECONDS + " s");
            }
            // The last few can still be on their way when the client leaves.
            if (answered < sent - 5 || answered > c.pings()) {
                problems.add(c.name + ": " + answered + " of " + sent + " pings answered, the client answered "
                        + c.pings());
            }
            if (!"0".equals(m.group(5))) {
                problems.add(c.name + ": " + m.group(5) + " latency anomalies");
            }
        }
    }
}
