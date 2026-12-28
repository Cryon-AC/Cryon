package com.rajozost.anticheat.live;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the plugin cost honest players, from the console's {@code /ac info <name> verbose}: refused and dropped hits,
 * dropped movement and setbacks. All of it must be 0, and enough hits must have been held and judged for that to mean
 * something. One cost has no cure and is only reported: behind a machine that ends TCP the server cannot tell a full upload
 * from a client that holds its answers, and refuses such a hit without a flag.
 */
final class HonestCost {

    /** Fewer judged hits say nothing about a rule that refuses one in hundreds. */
    private static final int LEAST = 200;
    private static final String BACKTRACK = "hits refused as Backtrack";
    private static final Pattern PASSED = Pattern.compile("hit validation on: hits passed (\\d+)");
    /** The last line that is read here. */
    private static final Pattern LAST = Pattern.compile("timer mitigation on: (\\d+) movement packets dropped");
    private static final Map<String, Pattern> COSTS = new LinkedHashMap<>();

    static {
        COSTS.put("impossible hits cancelled", Pattern.compile("impossible hits cancelled (\\d+)"));
        COSTS.put("hits refused for reach", Pattern.compile("refused reach (\\d+)"));
        COSTS.put("hits refused for hitbox", Pattern.compile("refused reach \\d+, hitbox (\\d+)"));
        COSTS.put(BACKTRACK, Pattern.compile(", backtrack (\\d+), wall"));
        COSTS.put("hits refused behind a wall", Pattern.compile(", wall (\\d+), aimed"));
        COSTS.put("hits refused as aimed through a wall", Pattern.compile("aimed through a wall (\\d+)"));
        COSTS.put("hits without a tick end", Pattern.compile("no tick end (\\d+)"));
        COSTS.put("hits dropped after a confirmed check", Pattern.compile("confirmed combat check (\\d+)"));
        COSTS.put("hits dropped by the CPS cap", Pattern.compile("by the CPS cap (\\d+)"));
        COSTS.put("setbacks", Pattern.compile(", setbacks (\\d+)"));
        COSTS.put("movement packets dropped", LAST);
    }

    private HonestCost() {
    }

    /** While the bots are still online. */
    static List<String> problems(TestServer server, List<LiveHumansTest.Human> humans, StringBuilder report)
            throws IOException, InterruptedException {
        List<String> problems = new ArrayList<>();
        int passed = 0;
        int unseen = 0;
        for (LiveHumansTest.Human x : humans) {
            if (x.bot.disconnectReason != null) {
                continue;
            }
            int from = server.lines();
            server.command("ac info " + x.name + " verbose");
            server.waitFor(LAST, 20, from);
            String info = String.join("\n", server.output(from));
            passed += count(PASSED, info);
            for (Map.Entry<String, Pattern> cost : COSTS.entrySet()) {
                int n = count(cost.getValue(), info);
                if (n > 0 && cost.getKey().equals(BACKTRACK) && x.link.profile != null && x.link.profile.uploads()) {
                    unseen += n;
                } else if (n != 0) {
                    problems.add(x.name + " (" + x.behaviour + ", " + x.link.tag + ", " + x.machine + "): " + n + " "
                            + cost.getKey());
                }
            }
        }
        report.append("Hits held and judged on the server: ").append(passed).append(" passed, ").append(unseen)
                .append(" refused in uploads behind a VPN.\n\n");
        if (passed < LEAST) {
            problems.add("only " + passed + " hits were judged on the server (at least " + LEAST + "): are they held?");
        }
        return problems;
    }

    /** -1: the line is not there, which is a problem too. */
    private static int count(Pattern of, String info) {
        Matcher m = of.matcher(info);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }
}
