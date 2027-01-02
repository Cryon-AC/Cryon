package com.rajozost.anticheat.live;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What server-side hit validation ({@code mitigation.validate-hits}) did with the hits of the legit bots, from the
 * console's {@code /ac info}: hits must have been held and judged, and none refused for its reach, its aim or a tick
 * that did not end. A hit made while a bad line hung may be refused as Backtrack, at most one in
 * {@value #PER_BACKTRACK}, or in {@value #PER_STOPPED} when the players' computers stop: their lines run in the same
 * process ({@link LagProxy}), and hang every few seconds as well.
 */
final class HeldHits {

    /** Fewer judged hits say nothing about a rule that refuses one in hundreds. */
    private static final int LEAST = 200;
    private static final int PER_BACKTRACK = 100;
    private static final int PER_STOPPED = 10;
    private static final Pattern LINE = Pattern.compile("hit validation on: hits passed (\\d+), refused reach (\\d+),"
            + " hitbox (\\d+), backtrack (\\d+), .*no tick end (\\d+)");

    private HeldHits() {
    }

    static List<String> problemsOf(TestServer server, List<LiveHumansTest.Human> humans, StringBuilder report)
            throws IOException, InterruptedException {
        List<String> legit = new ArrayList<>();
        for (LiveHumansTest.Human x : humans) {
            if (x.expected.isEmpty() && x.bot.disconnectReason == null) {
                legit.add(x.name);
            }
        }
        return problems(server, legit, LEAST, report);
    }

    /** Asks for every legit bot, of which at least {@code least} hits must have been judged, and says what is wrong. */
    static List<String> problems(TestServer server, List<String> legit, int least, StringBuilder report)
            throws IOException, InterruptedException {
        List<String> problems = new ArrayList<>();
        int passed = 0;
        int backtrack = 0;
        for (String name : legit) {
            int asked = server.lines();
            server.command("cryon info " + name);
            server.waitFor(LINE, 20, asked);
            for (String line : server.output(asked)) {
                Matcher m = LINE.matcher(line);
                if (!m.find()) {
                    continue;
                }
                passed += Integer.parseInt(m.group(1));
                backtrack += Integer.parseInt(m.group(4));
                if (!(m.group(2) + m.group(3) + m.group(5)).equals("000")) {
                    problems.add(name + " (legit) lost hits: " + m.group());
                }
            }
        }
        report.append("Hits judged on the server: ").append(passed).append(" passed, ").append(backtrack)
                .append(" refused as Backtrack.\n\n");
        if (passed < least) {
            problems.add("only " + passed + " hits were judged on the server (at least " + least + "): are they held?");
        }
        boolean stopped = ServerStops.asked(ServerStops.Kind.NONE) == ServerStops.Kind.PLAYERS;
        if (backtrack * (stopped ? PER_STOPPED : PER_BACKTRACK) > passed) {
            problems.add(backtrack + " legit hits refused as Backtrack, " + passed + " passed");
        }
        return problems;
    }
}
