package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.fail;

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
 * AutoMine on a real modern server ({@code docs/checks/automine.md}): a hand and a mining bot ({@link ModernMiner}) each
 * empty a stone wall that grows again, at the pickaxe's own speed. The hand may not be flagged and digs none of the
 * baits; the bot takes them. {@code -Dlive.scenario=modern}; report {@code
 * live-test/build/live/live-modern-mining-report.md}.
 */
class LiveModernMiningTest {

    private static final int BAITS = Integer.getInteger("live.mining.baits", 2);
    /** Two baits are at most 80 s apart. */
    private static final int LONGEST_SECONDS = 20 + 80 * BAITS;
    private static final int GROWS_EVERY = 10;
    private static final int APART = 40;

    private final Map<String, ModernMiner> miners = new LinkedHashMap<>();
    private final List<ModernClient> clients = new ArrayList<>();
    private final List<String> problems = new ArrayList<>();

    @Test
    void minesByHandAndByBot() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernServer on = ModernServer.chosen();
        StringBuilder report = new StringBuilder("## Minedrift på en moderne server (" + on + ")\n\n");
        try (TestServer server = on.in("server-modern-mining")) {
            server.start(null);
            join(server, on.states(server, "modern-mining-states"));
            miners.values().forEach(m -> m.on(true));
            for (int s = 0; s < LONGEST_SECONDS && miners.values().stream().anyMatch(m -> m.baits() < BAITS); s++) {
                if (s % GROWS_EVERY == 0) {
                    grow(server);
                }
                Thread.sleep(1000L);
            }
            Thread.sleep(5000L); // as long as a bait is there
            miners.values().forEach(m -> m.on(false));
            Thread.sleep(1000L);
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
            judge(Violations.read(server.dataFolder().resolve("violations.log")), report);
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        problems.forEach(p -> report.append("- ").append(p).append('\n'));
        Path file = Paths.get(System.getProperty("live.dir"), "live-modern-mining-report" + on.suffix() + ".md");
        Files.write(file, report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private void join(TestServer server, ModernStates states) throws Exception {
        for (String name : new String[] {"Hand", "Bot"}) {
            int x = x(miners.size());
            ModernMiner miner = new ModernMiner(name.equals("Bot"), 1L + miners.size(), x - 2, y(), z() + 2);
            miner.region(states, x - 2, y(), z() + 2, 5, 3, 2);
            miners.put(name, miner);
            clients.add(new ModernClient("127.0.0.1", server.joinPort(), name, miner));
        }
        server.awaitJoined(clients);
        server.command("gamerule block_drops false");
        server.command("gamerule spawn_mobs false");
        for (int i = 0; i < clients.size(); i++) {
            String name = clients.get(i).name;
            server.command("gamemode survival " + name);
            server.command("forceload add " + x(i) + " " + z());
            server.command("item replace entity " + name + " hotbar.0 with diamond_pickaxe");
            server.command("tp " + name + " " + (x(i) + 0.5D) + " " + y() + " " + (z() + 0.5D) + " 0 0");
            server.command("cryon trace " + name); // for whoever reads why the test failed
        }
        grow(server);
        Thread.sleep(3000L);
    }

    /** The holes in both walls close, whatever was dug. */
    private void grow(TestServer server) throws Exception {
        for (int i = 0; i < clients.size(); i++) {
            server.command("fill " + (x(i) - 2) + " " + y() + " " + (z() + 2) + " " + (x(i) + 2) + " " + (y() + 2) + " "
                    + (z() + 3) + " stone replace air");
        }
    }

    private static int x(int i) {
        return LiveModernPhaseTest.FROM[0] + APART * i;
    }

    private static int y() {
        return LiveModernPhaseTest.FROM[1];
    }

    private static int z() {
        return LiveModernPhaseTest.FROM[2];
    }

    private void judge(Violations v, StringBuilder report) {
        for (Map.Entry<String, ModernMiner> e : miners.entrySet()) {
            ModernMiner m = e.getValue();
            report.append("- ").append(e.getKey()).append(": ").append(m.digs()).append(" blokke, ").append(m.baits())
                    .append(" lokkeblokke, ").append(v.byCheck(e.getKey())).append('\n');
            if (m.baits() < BAITS || m.digs() < 60) {
                problems.add(e.getKey() + " saw " + m.baits() + " baits and dug " + m.digs() + " blocks");
            }
            if (m.shown()) {
                problems.add(e.getKey() + " still sees a bait");
            }
        }
        // By hand about 1 in 250 blocks is hit within 0.1 degrees of a middle: one such fail means nothing.
        v.of("Hand").stream().filter(f -> !f.check.equals("AutoMineB") || f.line.contains("confirmed=true"))
                .forEach(f -> problems.add("legit client flagged: " + f.line));
        if (v.of("Bot").stream().noneMatch(f -> f.check.equals("AutoMineA"))) {
            problems.add("the bot takes no bait: " + v.byCheck("Bot"));
        }
        if (v.of("Bot").stream().noneMatch(f -> f.check.equals("AutoMineB") && f.line.contains("confirmed=true"))) {
            problems.add("AutoMineB does not confirm the bot: " + v.byCheck("Bot"));
        }
    }
}
