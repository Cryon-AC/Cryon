package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.script.Cheats;
import com.rajozost.anticheat.live.script.Dummy;
import org.junit.jupiter.api.Test;

import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code /cryon probe <player> velocity} on a real server: {@code -Dlive.scenario=velocityprobe}. */
class LiveVelocityProbeTest {

    @Test
    void probe() throws Exception {
        if (!"velocityprobe".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Bot honest = new Bot("Stander", 1L, new Dummy());
        Bot cheat = new Bot("NoKnock", 2L, Cheats.velocity());
        try (TestServer server = ModernServer.forOldClients("server-velocityprobe")) {
            server.helper(Paths.get(System.getProperty("live.helper")));
            server.start(null);
            for (Bot bot : Arrays.asList(honest, cheat)) {
                bot.connect("127.0.0.1", server.port);
                for (int i = 0; i < 300 && !bot.spawned; i++) {
                    Thread.sleep(100);
                }
                assertTrue(bot.spawned, () -> bot.name + " did not spawn: " + server.tail(30));
            }
            server.command("tp Stander 0.5 4 0.5 0 0");
            server.command("tp NoKnock 60.5 4 0.5 0 0");
            Thread.sleep(6_000); // out of combat for 5 s
            cheat.go = true;
            assertTrue(result(server, honest).contains("passed"), () -> server.tail(10).toString());
            assertTrue(result(server, cheat).contains("FAILED"), () -> server.tail(10).toString());
            honest.disconnect();
            cheat.disconnect();
            server.close();
            Violations log = Violations.read(server.dataFolder().resolve("violations.log"));
            assertEquals("{}", log.byCheck("Stander").toString());
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    private static String result(TestServer server, Bot bot) throws Exception {
        int from = server.lines();
        server.command("cryon probe " + bot.name + " velocity");
        int at = server.waitFor(Pattern.compile("Velocity probe on " + bot.name + ": "), 10, from);
        String line = server.output(at).get(0);
        System.out.println(line);
        return line;
    }
}
