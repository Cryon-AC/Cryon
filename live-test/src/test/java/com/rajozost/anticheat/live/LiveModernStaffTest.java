package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.fail;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.live.net.ClientSays;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * What staff have on a modern server: an operator opens every check in {@code /cryon menu}, switches one off and on
 * again and reads the alert about a cheater, and the console runs every command. {@code -Dlive.scenario=modern
 * -Dlive.server=<release>}.
 */
class LiveModernStaffTest {

    private static final int DETECTIONS = 20;
    /** The detections page's switch for what nobody on this server can fail. */
    private static final int HIDE_UNUSED = 40;
    private static final int[] CATEGORIES = {11, 13, 15, 29, 31, 33};
    private static final int BACK = 36;
    private static final int CHECK_ENABLED = 1;
    private static final String CHEATER = "CheatBrand";

    /** Every command the console may run, and what its answer has. */
    private static final String[][] COMMANDS = {
            {"help", "/cryon trace <player>"}, {"version", "Minecraft"}, {"checks", "Reach"},
            {"checks Reach", "MisplaceA"}, {"toggle ReachA", "OFF"}, {"toggle ReachA", "ON"},
            {"reload", "reloaded"},
            {"info " + CHEATER, CHEATER}, {"lookup " + CHEATER, "Client"}, {"profile " + CHEATER, CHEATER},
            {"alts " + CHEATER, ""}, {"watch", "atch"}, {"perf", "ms"}, {"net", ""}, {"net " + CHEATER, ""},
            {"margins", ""}, {"telemetry", "elemetry"}, {"record on", "ecord"}, {"record", "ecord"},
            {"record off", "ecord"}, {"banwave", ""}, {"test list", CHEATER}, {"test off", "est"}, {"replays", ""},
            {"trace " + CHEATER, "Tracing"}, {"trace " + CHEATER, "race"}, {"debug " + CHEATER, ""},
            {"lasthit", "1.8.8"}, {"play 1", ""}, {"probe " + CHEATER + " velocity", "1.8.8"},
            {"probe " + CHEATER + " autofish", ""}, {"preset ClaudeConfig", "ClaudeConfig"}};

    private final List<String> problems = new ArrayList<>();

    @Test
    void staff() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernServer on = ModernServer.chosen();
        StringBuilder report = new StringBuilder("## /cryon og menuen (" + on + ")\n\n");
        try (TestServer server = on.in("server-modern-staff")) {
            server.start(null);
            server.command("cryon test on");
            ModernStaff hands = new ModernStaff();
            ModernClient staff = new ModernClient("127.0.0.1", server.joinPort(), "Staff1", hands);
            Thread.sleep(3000L);
            server.command("op Staff1");
            Thread.sleep(500L);
            ModernClient cheater = new ModernClient("127.0.0.1", server.joinPort(), CHEATER, new ModernStaff(),
                    new ClientSays("LiquidBounce"));
            Thread.sleep(2000L);
            if (!hands.heard(CHEATER, "Client")) {
                problems.add("Staff1 got no alert about " + CHEATER);
            }
            menu(hands, server.dataFolder().resolve("config.yml"), report);
            Thread.sleep(15_000L); // the flag's replay ends
            console(server, report);
            for (ModernClient c : new ModernClient[]{staff, cheater}) {
                if (c.closed() != null) {
                    problems.add(server.lost(c.name, c.closed()));
                }
                c.disconnect();
            }
            Thread.sleep(1000L);
            for (String l : server.output(0)) {
                if (LiveModernServerTest.PLUGIN_ERROR.matcher(l).find()) {
                    problems.add("server log: " + l.trim());
                }
            }
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        problems.stream().limit(40).forEach(p -> report.append("- ").append(p).append('\n'));
        Path file = Paths.get(System.getProperty("live.dir"), "live-modern-staff-report" + on.suffix() + ".md");
        Files.write(file, report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private void menu(ModernStaff hands, Path config, StringBuilder report) throws Exception {
        hands.command("cryon menu");
        Thread.sleep(500L);
        Set<String> seen = new TreeSet<>();
        click(hands, DETECTIONS);
        click(hands, HIDE_UNUSED);
        if (!read(config).contains("hide-unused: false")) {
            problems.add("the menu did not save menu.hide-unused");
        }
        for (int category : CATEGORIES) {
            click(hands, category);
            for (int slot = 9; slot < BACK; slot++) {
                if (!click(hands, slot)) {
                    continue; // nothing there
                }
                for (Check check : Check.values()) {
                    if (Pattern.compile("\u00bb " + check.label() + "(?!\\w)").matcher(hands.title()).find()) {
                        seen.add(check.label());
                        if (check == Check.WALL) {
                            toggle(hands, config);
                        }
                    }
                }
                click(hands, BACK);
            }
            click(hands, BACK);
        }
        for (Check check : Check.values()) {
            if (!seen.contains(check.label())) {
                problems.add("/cryon menu did not open " + check.label() + " (last title " + hands.title() + ")");
            }
        }
        report.append("- Menu: ").append(seen.size()).append(" checks \u00e5bnet\n");
    }

    private void toggle(ModernStaff hands, Path config) throws Exception {
        Pattern off = Pattern.compile("Wall:\\s+enabled: false");
        click(hands, CHECK_ENABLED);
        if (!off.matcher(read(config)).find()) {
            problems.add("the menu did not turn Wall off in config.yml");
        }
        click(hands, CHECK_ENABLED);
        if (off.matcher(read(config)).find()) {
            problems.add("the menu did not turn Wall on again in config.yml");
        }
    }

    /** Whether the click opened another page. */
    private static boolean click(ModernStaff hands, int slot) throws InterruptedException {
        int before = hands.opened();
        hands.click(slot);
        for (int i = 0; i < 6 && hands.opened() == before; i++) {
            Thread.sleep(50L);
        }
        Thread.sleep(50L); // its content
        return hands.opened() != before;
    }

    private void console(TestServer server, StringBuilder report) throws Exception {
        for (String[] command : COMMANDS) {
            int from = server.lines();
            server.command("cryon " + command[0]);
            Thread.sleep(700L);
            String out = String.join("\n", server.output(from));
            if (out.isEmpty() || !out.contains(command[1])) {
                problems.add("/cryon " + command[0] + " answered: " + out);
            }
        }
        report.append("- Kommandoer: ").append(COMMANDS.length).append(" k\u00f8rt\n");
    }

    private static String read(Path file) throws Exception {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }
}
