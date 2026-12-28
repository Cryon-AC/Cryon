package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class StaffCommandsTest {

    @Test
    void everyCanonicalCommandHasHelpAndUniqueCompletion() {
        List<String> roots = StaffCommands.roots("", true);
        assertEquals(StaffCommands.Entry.values().length, roots.size());
        assertEquals(roots.size(), roots.stream().distinct().count());
        for (StaffCommands.Entry entry : StaffCommands.Entry.values()) {
            assertSame(entry, StaffCommands.entry(entry.command.toUpperCase(Locale.ROOT)));
            assertTrue(entry.usage.startsWith(entry.command));
            assertFalse(entry.description.isEmpty());
        }
    }

    @Test
    void aliasesResolveAndConsoleDoesNotSuggestPlayerOnlyCommands() {
        assertSame(StaffCommands.Entry.ALTS, StaffCommands.entry("alt"));
        assertSame(StaffCommands.Entry.REPLAYS, StaffCommands.entry("replay"));
        assertSame(StaffCommands.Entry.BANWAVE, StaffCommands.entry("bw"));
        assertSame(StaffCommands.Entry.MARGINS, StaffCommands.entry("margin"));
        assertNull(StaffCommands.entry("unknown"));
        List<String> console = StaffCommands.roots("", false);
        assertFalse(console.contains("menu"));
        assertFalse(console.contains("debug"));
        assertFalse(console.contains("alerts"));
        assertTrue(console.contains("help"));
        assertTrue(console.contains("view"));
    }

    @Test
    void fixedCompletionFiltersCaseInsensitiveAndNeverSuggestsInvalidArguments() {
        assertEquals(Collections.singletonList("help"), StaffCommands.fixed(new String[]{"HE"}, true));
        assertEquals(Collections.singletonList("reset"), StaffCommands.fixed(new String[]{"margin", "R"}, true));
        assertEquals(Collections.singletonList("cancel"), StaffCommands.fixed(new String[]{"bw", "CAn"}, true));
        assertEquals(Collections.emptyList(), StaffCommands.fixed(new String[]{"preset", "invalid"}, true));
        assertEquals(Collections.emptyList(), StaffCommands.fixed(new String[]{"version", ""}, true));
        assertEquals(Collections.emptyList(), StaffCommands.fixed(new String[]{"unknown", ""}, true));
        List<String> types = Arrays.stream(Check.values()).map(Check::label).collect(Collectors.toList());
        assertEquals(types, StaffCommands.fixed(new String[]{"toggle", ""}, true));
        assertTrue(StaffCommands.fixed(new String[]{"toggle", "ReAcH"}, true).stream()
                .allMatch(id -> id.startsWith("Reach")));
        assertTrue(StaffCommands.fixed(new String[]{"toggle", "Reach"}, true).containsAll(Arrays.asList("Reach", "ReachA")));
        assertEquals(Collections.singletonList("Reach"), StaffCommands.fixed(new String[]{"checks", "Reach"}, true));
    }

    @Test
    void bukkitFallbackIsOnlyUsedForPlayerArguments() {
        assertTrue(StaffCommands.playerArgument(new String[]{"info", ""}));
        assertTrue(StaffCommands.playerArgument(new String[]{"bw", "add", ""}));
        assertTrue(StaffCommands.playerArgument(new String[]{"test", "list", ""}));
        assertFalse(StaffCommands.playerArgument(new String[]{"view", "trace", ""}));
        assertFalse(StaffCommands.playerArgument(new String[]{"toggle", ""}));
        assertFalse(StaffCommands.playerArgument(new String[]{"probe", "p", ""}));
        assertFalse(StaffCommands.playerArgument(new String[]{"banwave", "cancel", ""}));
    }

    /** Command sender without Bukkit server state; only help and completion routes are exercised. */
    private static CommandSender sender(boolean allowed, List<String> messages) {
        return (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "hasPermission": return allowed;
                        case "sendMessage": messages.add(ChatColor.stripColor((String) args[0])); return null;
                        default: throw new AssertionError("Unexpected call: " + method.getName());
                    }
                });
    }

    @Test
    void commandIntegrationDoesNotRequireLivePlayerLookup(@TempDir File directory) throws Exception {
        Diagnostics d = new Diagnostics(null, new SessionRegistry(null), null, null, directory, null, null, null, null);
        List<String> messages = new ArrayList<>();
        CommandSender allowed = sender(true, messages);
        assertEquals(Collections.emptyList(), d.onTabComplete(sender(false, messages), null, "ac", new String[]{""}));
        assertEquals(Collections.singletonList("help"), d.onTabComplete(allowed, null, "ac", new String[]{"he"}));
        assertTrue(d.onCommand(allowed, null, "ac", new String[]{"help", "toggle"}));
        assertTrue(messages.get(0).contains("/cryon toggle <check>"));
        messages.clear();
        assertTrue(d.onCommand(allowed, null, "ac", new String[]{"not-real", "p"}));
        assertTrue(messages.get(0).contains("/cryon help"));
        messages.clear();
        assertTrue(d.onCommand(allowed, null, "ac", new String[0]));
        assertTrue(messages.stream().anyMatch(line -> line.contains("/cryon trace <player>")));
        assertFalse(messages.stream().anyMatch(line -> line.startsWith("/cryon menu")));
        Files.createFile(new File(directory, "12_test.actrace").toPath());
        Files.createFile(new File(directory, "34_test.actrace").toPath());
        assertEquals(Collections.singletonList("12"), d.onTabComplete(allowed, null, "ac",
                new String[]{"view", "trace", "1"}));
        assertEquals(Collections.emptyList(), d.onTabComplete(allowed, null, "ac", new String[]{"version", ""}));
    }
}
