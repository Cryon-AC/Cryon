package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.check.RuleGroups;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Static command metadata for help and completion; called only on staff command requests. */
final class StaffCommands {

    enum Entry {
        HELP("help [command]", "Show this guide or help for one command."),
        MENU("menu", "Open the check and settings menu (in game).", true),
        CHECKS("checks [check]", "List the checks, or one check's rules and settings."),
        TOGGLE("toggle <check>", "Toggle a check (Reach) or one of its rules (ReachA) and save it."),
        ALERTS("alerts", "Toggle your own chat alerts (in game).", true),
        RELOAD("reload", "Reload configuration."),
        VERSION("version", "Show the installed build."),
        INFO("info <player> [verbose]", "Show the player's client, ping and VL; verbose adds every check's counters."),
        DEBUG("debug <player>", "Toggle live combat diagnostics (in game).", true),
        TRACE("trace <player>", "Start/stop a trace, or arm the next join."),
        LOOKUP("lookup <player> [page]", "List a player's flags, also offline."),
        PROFILE("profile <player>", "Show the long-term combat profile."),
        ALTS("alts <player>", "Show account similarity information."),
        REPLAYS("replays [player | keep <nr>]", "List or keep automatic replays."),
        VIEW("view <nr> | view trace <nr>", "Create a replay or trace viewer."),
        PLAY("play <nr> [seconds] | play pause | slow | again | eyes | stop",
                "See a replay's fight again in the world; only you see it (in game).", true),
        TEST("test [on | off | list [player] | zip | clear]", "Manage test replay capture and files."),
        RECORD("record [on | off]", "Record every player all the time, under pseudonyms."),
        LASTHIT("lasthit [add <player> | remove <player> | clear]",
                "Choose who is tested with the last-hit trap at the next guard kill."),
        PROBE("probe <player> autofish [variant] | automine | lasthit | totem [pop] | velocity",
                "Request one staff diagnostic probe."),
        WATCH("watch [on | off]",
                "Only watch: flag and alert, but stop nobody. Shows what Cryon would have done."),
        PRESET("preset " + ClaudeConfig.NAME, "Apply the named configuration preset."),
        BANWAVE("banwave [run | cancel <player> | add <player> [reason] | clear | on | off]",
                "Manage the ban-wave queue."),
        PERF("perf [reset | detail [seconds]]", "Inspect anti-cheat performance."),
        MARGINS("margins [reset]", "Inspect measured check margins."),
        NET("net [player]", "Inspect network measurement status."),
        TELEMETRY("telemetry", "Show today's aggregate telemetry."),
        UPLOAD("upload [now]", "Inspect or trigger the private uploader.");

        final String usage;
        final String description;
        final boolean playerOnly;
        final String command;

        Entry(String usage, String description) {
            this(usage, description, false);
        }

        Entry(String usage, String description, boolean playerOnly) {
            this.usage = usage;
            this.description = description;
            this.playerOnly = playerOnly;
            this.command = name().toLowerCase(Locale.ROOT);
        }
    }

    private StaffCommands() { }

    static Entry entry(String input) {
        String command = input.toLowerCase(Locale.ROOT);
        switch (command) {
            case "alt": command = "alts"; break;
            case "replay": command = "replays"; break;
            case "bw": command = "banwave"; break;
            case "watch-only": command = "watch"; break;
            case "margin": command = "margins"; break;
            default: break;
        }
        for (Entry entry : Entry.values()) {
            if (entry.command.equals(command)) {
                return entry;
            }
        }
        return null;
    }

    static List<String> roots(String prefix, boolean player) {
        List<String> options = new ArrayList<>();
        for (Entry entry : Entry.values()) {
            if (player || !entry.playerOnly) {
                options.add(entry.command);
            }
        }
        return matching(prefix, options);
    }

    static List<String> matching(String prefix, List<String> options) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> matches = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase(Locale.ROOT).startsWith(lower)) {
                matches.add(option);
            }
        }
        return matches;
    }

    /** Null means the caller may need a contextual completion (players, files, or a queue). */
    static List<String> fixed(String[] args, boolean player) {
        if (args.length <= 1) {
            return roots(args.length == 0 ? "" : args[0], player);
        }
        Entry entry = entry(args[0]);
        if (entry == null || entry.playerOnly && !player) {
            return Collections.emptyList();
        }
        if (args.length == 3 && entry == Entry.INFO) {
            return matching(args[2], Collections.singletonList("verbose"));
        }
        if (args.length != 2) {
            return null;
        }
        List<String> options;
        switch (entry) {
            case HELP: return roots(args[1], player);
            case CHECKS:
            case TOGGLE:
                options = new ArrayList<>();
                for (Check check : Check.values()) {
                    options.add(check.label());
                }
                if (entry == Entry.TOGGLE && !args[1].isEmpty()) {
                    // The rules only once something is typed, so the list starts with the checks.
                    for (CheckType type : RuleGroups.leads()) {
                        options.add(type.id());
                    }
                }
                break;
            case PRESET: options = Collections.singletonList(ClaudeConfig.NAME); break;
            case BANWAVE: options = Arrays.asList("run", "cancel", "add", "clear", "on", "off"); break;
            case MARGINS: options = Collections.singletonList("reset"); break;
            case WATCH:
            case RECORD: options = Arrays.asList("on", "off"); break;
            case UPLOAD: options = Collections.singletonList("now"); break;
            case PERF: options = Arrays.asList("reset", "detail"); break;
            case TEST: options = Arrays.asList("on", "off", "list", "zip", "clear"); break;
            case INFO: case DEBUG: case TRACE: case LOOKUP: case PROFILE: case ALTS:
            case REPLAYS: case VIEW: case PLAY: case PROBE: case NET: case LASTHIT:
                return null;
            default: return Collections.emptyList();
        }
        return matching(args[1], options);
    }

    /** Whether Bukkit's online-player completion is appropriate in this argument position. */
    static boolean playerArgument(String[] args) {
        if (args.length < 2) {
            return false;
        }
        Entry entry = entry(args[0]);
        if (entry == null) {
            return false;
        }
        if (args.length == 2) {
            switch (entry) {
                case INFO: case DEBUG: case TRACE: case LOOKUP: case PROFILE: case ALTS:
                case PROBE: case NET: case REPLAYS: return true;
                default: return false;
            }
        }
        return args.length == 3 && (entry == Entry.BANWAVE && "add".equalsIgnoreCase(args[1])
                || entry == Entry.TEST && "list".equalsIgnoreCase(args[1]));
    }
}
