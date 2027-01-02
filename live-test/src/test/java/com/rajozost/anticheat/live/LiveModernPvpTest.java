package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.LagProxy;
import com.rajozost.anticheat.live.pvp.AnchorFighter;
import com.rajozost.anticheat.live.pvp.CrystalFighter;
import com.rajozost.anticheat.live.pvp.TotemFighter;
import com.rajozost.anticheat.live.pvp.TriggerFighter;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;
import java.util.regex.Matcher;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * End crystals, respawn anchors, totems and triggerbots on a real Paper 1.21.11 ({@code docs/checks/crystalaura.md},
 * {@code anchoraura.md}, {@code autototem.md}, {@code killaura.md}): players with lag that fight with them by hand, each on a spot of its own, may
 * not be flagged at all; modules must be, by their own check. {@code -Dlive.scenario=modern}; report {@code
 * live-test/build/live/live-modern-pvp-report.md}.
 */
class LiveModernPvpTest {

    private static final long SECONDS = Long.getLong("live.pvp.seconds", 90L);
    private static final int PROBE_SECONDS = 90;
    /** These have their items from a kit: a look-alike must have all they have of their own. */
    private static final List<String> KITS = Arrays.asList("LegitSwitcher", "LegitInventory", "LegitCharger", "HeldCrystal",
            "SlowTotem", "HeldAnchor");
    private static final String KIT = "[custom_name='\"Kit item\"',lore=['\"of a kit\"'],repair_cost=2,"
            + "enchantments={unbreaking:1},custom_data={kit:\"pvp\"}]";
    private static final int Y = ModernServer.GROUND;
    private static final int X = 300;
    /** Between two fighters. */
    private static final int APART = 40;
    private static final long POP_MS = 100L;
    /** No pop this long after a hit could have come: the server refused it. */
    private static final long REFUSED_MS = 2500L;

    /** One of the fighters: what it does, how often it did it, how often it must have, and the rules that may name it. */
    private static final class Fighter {
        private final ModernClient.Script script;
        private final Runnable start;
        private final Runnable stop;
        private final IntSupplier done;
        private final int least;
        private final String floor;
        private final String[] items;
        /** The first must flag it; none: it is legit. */
        private final List<String> flags;
        private ModernClient client;

        Fighter(ModernClient.Script script, Runnable start, Runnable stop, IntSupplier done, int least, String floor,
                String items, String... flags) {
            this.script = script;
            this.start = start;
            this.stop = stop;
            this.done = done;
            this.least = least;
            this.floor = floor;
            this.items = items.split(",");
            this.flags = Arrays.asList(flags);
        }
    }

    private final Map<String, Fighter> fighters = new LinkedHashMap<>();
    private final List<TotemFighter> totems = new ArrayList<>();
    private final List<String> totemNames = new ArrayList<>();
    /** By name; a player of its own stands before each. */
    private final Map<String, TriggerFighter> triggers = new LinkedHashMap<>();

    private void crystals(String name, long seed, CrystalFighter.Way way, String... flags) {
        CrystalFighter f = new CrystalFighter(seed, way);
        boolean always = way == CrystalFighter.Way.HAND || way == CrystalFighter.Way.AURA; // the others hold a sword too
        boolean stops = way == CrystalFighter.Way.MODULE_LOOKS; // as long as it is given look-alikes
        fighters.put(name, new Fighter(f, () -> f.on(true), () -> f.on(false), () -> f.hits,
                (int) (always ? SECONDS : stops ? SECONDS / 4 : SECONDS / 2),
                "obsidian", "hotbar.0 with end_crystal 64,hotbar.1 with diamond_sword", flags));
    }

    private void anchors(String name, AnchorFighter f, String... flags) {
        // No fire on barriers.
        fighters.put(name, new Fighter(f, () -> f.on(true), () -> f.on(false), () -> f.exploded, (int) SECONDS / 2,
                "barrier", "hotbar.0 with respawn_anchor 64,hotbar.1 with glowstone 64,hotbar.2 with diamond_sword",
                flags));
    }

    private void totems(String name, long seed, TotemFighter.Way way, String... flags) {
        TotemFighter f = new TotemFighter(seed, way);
        totems.add(f);
        totemNames.add(name);
        StringBuilder items = new StringBuilder("weapon.offhand with totem_of_undying");
        for (int i = 0; i < 9; i++) {
            items.append(",hotbar.").append(i).append(i == 0 && way.sword
                    ? " with diamond_sword" : " with totem_of_undying");
        }
        for (int i = 0; i < 27; i++) {
            items.append(",inventory.").append(i).append(" with totem_of_undying");
        }
        fighters.put(name, new Fighter(f, () -> f.on(true), () -> f.on(false), () -> f.pops,
                (int) SECONDS / (way == TotemFighter.Way.MODULE_LOOKS ? 4 : 2), "obsidian", items.toString(), flags));
    }

    /** {@code least}: hits. */
    private void triggers(String name, long seed, boolean module, int least, String... flags) {
        TriggerFighter f = new TriggerFighter(seed, module);
        triggers.put(name, f);
        fighters.put(name, new Fighter(f, () -> f.on(true), () -> f.on(false), () -> f.hits, least,
                "obsidian", "hotbar.0 with diamond_sword", flags));
    }

    @Test
    void crystalsAnchorsTotemsAndTriggerbots() throws Exception {
        if (!"modern".equals(System.getProperty("live.scenario"))) {
            return;
        }
        ModernServer on = ModernServer.chosen();
        crystals("LegitCrystal", 1L, CrystalFighter.Way.HAND);
        crystals("LegitSwitcher", 12L, CrystalFighter.Way.SWITCHES);
        anchors("LegitAnchor", new AnchorFighter(2L, 62.0D, false));
        totems("LegitTotem", 3L, TotemFighter.Way.KEYS);
        totems("LegitInventory", 4L, TotemFighter.Way.INVENTORY);
        crystals("SlowCrystal", 5L, CrystalFighter.Way.AURA, "KillAuraG");
        if (on.hasItemModels()) {
            crystals("HeldCrystal", 13L, CrystalFighter.Way.MODULE_LOOKS, "CrystalAuraB");
            totems("SlowTotem", 11L, TotemFighter.Way.MODULE_LOOKS, "AutoTotemB");
            totems("PopTotem", 16L, TotemFighter.Way.MODULE_POPS, "AutoTotemC");
        }
        anchors("FastAnchor", new AnchorFighter(6L, 1, 1, false), "AnchorAuraA");
        anchors("SlowAnchor", new AnchorFighter(7L, 2, 5, false), "ScaffoldD");
        anchors("ExactAnchor", new AnchorFighter(10L, 3, 9, true), "AnchorAuraA", "BadPacketsK");
        totems("FastTotem", 8L, TotemFighter.Way.MODULE_KEYS, "AutoTotemA");
        totems("OpensInventory", 9L, TotemFighter.Way.MODULE_INVENTORY, "RefillB");
        triggers("LegitSword", 12L, false, (int) SECONDS / 6);
        triggers("Trigger", 13L, true, (int) SECONDS / 4, "TriggerBotC", "TriggerBotA", "TriggerBotB");
        anchors("LegitCharger", new AnchorFighter(14L, 105.0D, false));
        if (on.hasItemModels()) {
            anchors("HeldAnchor", new AnchorFighter(15L, 70.0D, true), "AnchorAuraB");
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        List<String> problems = new ArrayList<>();
        StringBuilder report = new StringBuilder("## Crystals, ankre, totems og triggerbots (" + on + ")\n\n");
        try (TestServer server = on.in("server-modern-pvp")) {
            server.start(null);
            try (LagProxy near = new LagProxy(server.joinPort(), new LagProxy.Profile("near", 15, 4, 0.0D), 1L);
                 LagProxy far = new LagProxy(server.joinPort(), new LagProxy.Profile("far", 45, 10, 0.0D), 2L)) {
                fight(server, near, far, problems);
            }
            for (String l : server.output(0)) {
                if (LiveModernServerTest.PLUGIN_ERROR.matcher(l).find()) {
                    problems.add("server log: " + l.trim());
                }
            }
            flags(Violations.read(server.dataFolder().resolve("violations.log")), problems, report);
        }
        report.append(problems.isEmpty() ? "\nResultat: OK\n" : "\nResultat: FEJL\n");
        for (String p : problems) {
            report.append("- ").append(p).append('\n');
        }
        Files.write(dir.resolve("live-modern-pvp-report" + on.suffix() + ".md"),
                report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(report);
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    private void fight(TestServer server, LagProxy near, LagProxy far, List<String> problems) throws Exception {
        int n = 0;
        for (Map.Entry<String, Fighter> e : fighters.entrySet()) {
            Fighter f = e.getValue();
            int port = (n % 2 == 0 ? near : far).port;
            f.client = new ModernClient("127.0.0.1", port, e.getKey(), f.script);
            server.command("cryon trace " + e.getKey()); // for whoever reads why the test failed
            n++;
        }
        Map<String, ModernClient> rivals = new LinkedHashMap<>();
        for (String name : triggers.keySet()) {
            String rival = "Rival" + rivals.size();
            // Never told to fight: it stands where it is put.
            rivals.put(name, new ModernClient("127.0.0.1", near.port, rival, new TriggerFighter(rivals.size(), false)));
        }
        List<ModernClient> all = new ArrayList<>(rivals.values());
        fighters.values().forEach(f -> all.add(f.client));
        server.awaitJoined(all);
        server.command("gamerule block_drops false");
        n = 0;
        for (Map.Entry<String, Fighter> e : fighters.entrySet()) {
            int x = X + n++ * APART;
            server.command("forceload add " + (x - 8) + " -8 " + (x + 8) + " 8");
            Thread.sleep(200L);
            server.command("fill " + (x - 7) + " " + (Y - 1) + " -7 " + (x + 7) + " " + (Y - 1) + " 7 minecraft:"
                    + e.getValue().floor);
            if (rivals.containsKey(e.getKey())) {
                // First, so that its rival's client is told of it where it stands.
                String rival = rivals.get(e.getKey()).name;
                server.command("tp " + rival + " " + (x + 0.5D) + " " + Y + " 3.0 180 0");
                server.command("attribute " + rival + " minecraft:knockback_resistance base set 1");
                server.command("effect give " + rival + " minecraft:resistance infinite 255 true");
                Thread.sleep(200L);
            }
            server.command("gamemode survival " + e.getKey());
            server.command("tp " + e.getKey() + " " + (x + 0.5D) + " " + Y + " 0.5 0 0");
            server.command(ModernServer.chosen().unmovedByExplosions(e.getKey()));
            server.command("effect give " + e.getKey() + " minecraft:saturation infinite 255 true");
            if (!(e.getValue().script instanceof TotemFighter)) {
                server.command("effect give " + e.getKey() + " minecraft:resistance infinite 255 true");
            }
            give(server, e.getKey(), e.getValue());
        }
        Thread.sleep(3000L);
        fighters.values().forEach(f -> f.start.run());
        long end = System.currentTimeMillis() + SECONDS * 1000L;
        long[] nextHit = new long[totems.size()];
        int[] popped = new int[totems.size()];
        for (int round = 0; System.currentTimeMillis() < end; round++) {
            long now = System.currentTimeMillis();
            for (int i = 0; i < totems.size(); i++) {
                // A server behind on its ticks still shields it from the last pop, and refuses the hit: then once more.
                boolean refused = totems.get(i).pops == popped[i] && now >= nextHit[i] + REFUSED_MS;
                if (refused || totems.get(i).ready() && now >= nextHit[i]) {
                    popped[i] = totems.get(i).pops;
                    totems.get(i).hit();
                    // Half a second in which nothing hurts the player it popped for.
                    nextHit[i] = now + 850L + (long) (400L * Math.random());
                    server.command("damage " + totemNames.get(i) + " 1000 minecraft:magic");
                }
            }
            if (round % 20 == 0) {
                for (Map.Entry<String, Fighter> e : fighters.entrySet()) {
                    give(server, e.getKey(), e.getValue());
                }
            }
            Thread.sleep(POP_MS);
        }
        // Nobody fills up the others' items any more.
        fighters.values().stream().filter(f -> !(f.script instanceof TotemFighter)).forEach(f -> f.stop.run());
        Thread.sleep(1500L);
        Map<String, String> says = new LinkedHashMap<>();
        if (ModernServer.chosen().hasItemModels()) {
            says.put("LegitTotem", "nothing replaces its totem");
            says.put("SlowTotem", "AutoTotem. ");
            probe(server, "totem", says, problems);
        }
        server.command("item replace entity LegitInventory hotbar.0 with air"); // a totem in the main hand would pop first
        says.clear();
        says.put("LegitInventory", "no answer faster than a hand");
        says.put("FastTotem", "AutoTotem. ");
        probe(server, "totem pop", says, problems);
        fighters.values().forEach(f -> f.stop.run());
        Thread.sleep(1500L);
        triggers.forEach((name, f) -> {
            System.out.println(name + ": " + f.shown + " traps, " + f.taken + " clicked");
            if (f.shown == 0 || f.left > 0) {
                problems.add(name + " was shown " + f.shown + " traps, and still has " + f.left);
            }
        });
        rivals.values().forEach(ModernClient::disconnect);
        for (Fighter f : fighters.values()) {
            if (f.client.closed() != null) {
                problems.add(server.lost(f.client.name, f.client.closed()));
            }
            f.client.disconnect();
        }
        Thread.sleep(1000L);
    }

    /**
     * {@code /cryon probe <player> <what>} with nobody hurt: the module answers the look-alikes and the hand sees none; at
     * a pop that only its client sees the hand is slower than the module.
     */
    private static void probe(TestServer server, String what, Map<String, String> says, List<String> problems)
            throws Exception {
        int from = server.output(0).size();
        for (String name : says.keySet()) {
            server.command("cryon probe " + name + " " + what);
        }
        for (int i = 0; i < PROBE_SECONDS && !says.isEmpty(); i++) {
            Thread.sleep(1000L);
            for (String line : server.output(from)) {
                says.entrySet().removeIf(e -> line.contains("Totem probe on " + e.getKey() + ": ") && line.contains(e.getValue()));
            }
        }
        for (String name : says.keySet()) {
            problems.add("the probe on " + name + " should say '" + says.get(name) + "': " + server.output(from).stream()
                    .filter(l -> l.contains("probe on " + name)).collect(Collectors.toList()));
        }
    }

    private static void give(TestServer server, String name, Fighter f) throws Exception {
        for (String item : f.items) {
            // The totem in the off hand only at the start: a pop empties it, and the fighter fills it.
            if (!item.startsWith("weapon.offhand") || f.done.getAsInt() == 0) {
                server.command("item replace entity " + name + " " + (!KITS.contains(name) || !ModernServer.chosen().hasItemModels() ? item
                        : item.replaceFirst("totem_of_undying|end_crystal|glowstone", "$0" + Matcher.quoteReplacement(KIT))));
            }
        }
    }

    private void flags(Violations v, List<String> problems, StringBuilder report) {
        for (Map.Entry<String, Fighter> e : fighters.entrySet()) {
            Fighter f = e.getValue();
            Map<String, Integer> seen = v.byCheck(e.getKey());
            report.append("- ").append(e.getKey()).append(": ").append(f.done.getAsInt()).append(" gange, ")
                    .append(seen).append('\n');
            if (f.done.getAsInt() < f.least) {
                problems.add(e.getKey() + " did it only " + f.done.getAsInt() + " times");
            }
            if (f.flags.isEmpty()) {
                for (Violations.Entry flag : v.of(e.getKey())) {
                    problems.add("legit client flagged: " + flag.line);
                }
            } else if (Collections.disjoint(seen.keySet(), f.flags.subList(0, 1))) {
                problems.add(e.getKey() + " should be flagged by " + f.flags.get(0) + ": " + seen);
            }
        }
    }
}
