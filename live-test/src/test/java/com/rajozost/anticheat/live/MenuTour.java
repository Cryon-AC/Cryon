package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.live.script.Dummy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A server updated from the time every rule was a check of its own: its config.yml must move to the merged checks with a
 * copy beside it, and an operator opens every check in {@code /ac menu} and switches one off and on.
 */
final class MenuTour {

    /** Two of the owner's own values a check with every rule off and a rule deleted since, under the names of before. */
    static final String OLD_CONFIG = "checks:\n  ReachA:\n    alerts: false\n  MisplaceA:\n    ban-vl: 9\n"
            + "  HitboxA:\n    enabled: false\n  HitboxB:\n    enabled: false\n  HitboxD:\n    enabled: false\n"
            + "  NoSlowA:\n    alerts: false\n";

    /** The categories on the detections page. */
    private static final int[] CATEGORIES = {11, 13, 15, 29, 31, 33};
    private static final int DETECTIONS = 20;
    private static final int BACK = 36;
    /** The detections page's switch for what nobody on this server can fail. */
    private static final int HIDE_UNUSED = 40;
    /** The whole check's on/off button on a check's page. */
    private static final int CHECK_ENABLED = 1;

    private MenuTour() {
    }

    static void run(TestServer server, List<String> problems, StringBuilder report) throws Exception {
        Path config = server.dataFolder().resolve("config.yml");
        moved(server, config, problems);
        Bot staff = new Bot("Staff1", 77L, new Dummy());
        staff.connect("127.0.0.1", server.port);
        long end = System.nanoTime() + 30_000_000_000L;
        while (!staff.spawned && System.nanoTime() < end) {
            Thread.sleep(100);
        }
        server.command("op Staff1");
        Thread.sleep(2000);
        staff.chatMessage("/ac menu");
        Thread.sleep(1000);
        click(staff, DETECTIONS);
        List<String> shown = open(staff, config, problems);
        if (shown.contains(Check.CRYSTAL.label())) {
            problems.add("/ac menu shows Crystal, which 1.8.8 does not have");
        }
        click(staff, HIDE_UNUSED);
        if (!read(config).contains("hide-unused: false")) {
            problems.add("the menu did not save menu.hide-unused");
        }
        List<String> seen = open(staff, config, problems);
        for (Check check : Check.values()) {
            if (!seen.contains(check.label())) {
                problems.add("/ac menu did not open " + check.label() + " (last title " + staff.windowTitle + ")");
            }
        }
        int from = server.lines();
        server.command("ac checks");
        server.command("ac checks Reach");
        Thread.sleep(500);
        String out = String.join("\n", server.output(from));
        if (!Pattern.compile("ON\\W.*Reach").matcher(out).find() || !out.contains("MisplaceA")) {
            problems.add("/ac checks does not list Reach and its rules: " + out);
        }
        staff.disconnect();
        report.append("- Menu: ").append(seen.size()).append(" checks åbnet (").append(shown.size())
                .append(" før de skjulte blev vist); gammel config flyttet\n");
    }

    /** Opens every check from the detections page and comes back to it; the checks it met. */
    private static List<String> open(Bot staff, Path config, List<String> problems) throws Exception {
        List<String> seen = new ArrayList<>();
        for (int category : CATEGORIES) {
            click(staff, category);
            for (int slot = 9; slot < BACK; slot++) {
                if (staff.windowSlots == null || staff.windowSlots[slot] == null) {
                    continue;
                }
                click(staff, slot);
                String title = staff.windowTitle;
                for (Check check : Check.values()) {
                    if (title.contains("| " + check.label() + "\"") || title.endsWith(check.label() + "\"")
                            || title.contains(check.label() + "\"}")) {
                        seen.add(check.label());
                        if (check == Check.WALL) {
                            toggle(staff, config, problems);
                        }
                    }
                }
                click(staff, BACK);
            }
            click(staff, BACK);
        }
        return seen;
    }

    private static void moved(TestServer server, Path config, List<String> problems) throws Exception {
        String now = read(config);
        String old = read(server.dataFolder().resolve("config-before-merge.yml"));
        if (!old.equals(OLD_CONFIG)) {
            problems.add("config-before-merge.yml is not the old config.yml: " + old);
        }
        for (String part : new String[]{"  Reach:\n    rules:\n      A:\n        alerts: false\n",
                "      MisplaceA:\n        ban-vl: 9\n", "  Hitbox:\n    enabled: false\n"}) {
            if (!now.contains(part)) {
                problems.add("config.yml after the move misses\n" + part + "it is\n" + now);
            }
        }
        if (now.contains("ReachA:") || now.contains("HitboxA:") || now.contains("NoSlow")) {
            problems.add("config.yml still has old names:\n" + now);
        }
    }

    private static void toggle(Bot staff, Path config, List<String> problems) throws Exception {
        click(staff, CHECK_ENABLED);
        if (!read(config).contains("  Wall:\n    enabled: false\n")) {
            problems.add("the menu did not turn Wall off in config.yml");
        }
        click(staff, CHECK_ENABLED);
        if (read(config).contains("  Wall:")) {
            problems.add("the menu did not turn Wall on again in config.yml");
        }
    }

    private static void click(Bot staff, int slot) throws InterruptedException {
        if (staff.windowSlots != null) {
            staff.click(slot, 0);
        }
        Thread.sleep(400);
    }

    private static String read(Path file) throws Exception {
        return Files.exists(file) ? new String(Files.readAllBytes(file), StandardCharsets.UTF_8).replace("\r", "") : "";
    }
}
