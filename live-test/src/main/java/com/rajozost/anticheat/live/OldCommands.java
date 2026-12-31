package com.rajozost.anticheat.live;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The 1.8 commands of the live tests with 1.8 clients as a modern server takes them. */
final class OldCommands {

    private static final Pattern EFFECT = Pattern.compile("effect (\\S+) (\\w+) (\\d+) (\\d+)( \\S+)?");
    private static final Pattern CHEST = Pattern.compile("setblock (\\S+ \\S+ \\S+) chest 0 replace (.*)");
    private static final Pattern FILL = Pattern.compile("fill (.*) (\\w+) 0 replace (\\w+)");
    private static final Pattern ARMOR = Pattern.compile("replaceitem entity (\\S+) slot\\.armor\\.(\\w+) (\\S+)");
    private static final Pattern TP_ONE = Pattern.compile("tp @e\\[type=Boat,(.*),r=(\\d+),c=(-?)(\\d+)] (.*)");
    private static final Pattern PAINTING = Pattern.compile("summon Painting (\\S+) \\S+ \\S+ \\{Facing:(\\d)b,"
            + "Motive:\"(\\w+)\",TileX:(-?\\d+),TileY:(-?\\d+),TileZ:(-?\\d+)}");

    private OldCommands() {
    }

    static String modern(String command, ModernServer server) {
        Matcher effect = EFFECT.matcher(command);
        if (effect.matches()) {
            return "effect give " + effect.group(1) + " " + effect(effect.group(2)) + " " + effect.group(3) + " "
                    + effect.group(4) + (effect.group(5) == null ? "" : effect.group(5));
        }
        if (command.startsWith("effect ") && command.endsWith(" clear")) {
            return "effect clear " + command.split(" ")[1];
        }
        Matcher chest = CHEST.matcher(command);
        if (chest.matches()) {
            return "setblock " + chest.group(1) + " chest" + chest.group(2).replaceAll("Count:(\\d+)b", "count:$1")
                    + " replace";
        }
        Matcher fill = FILL.matcher(command);
        if (fill.matches()) {
            return "fill " + fill.group(1) + " " + fill.group(2) + " replace " + fill.group(3);
        }
        Matcher armor = ARMOR.matcher(command);
        if (armor.matches()) {
            return "item replace entity " + armor.group(1) + " armor." + armor.group(2) + " with " + armor.group(3);
        }
        if (command.startsWith("scoreboard ")) {
            return scoreboard(command, server);
        }
        return entities(command, server).replace("gamerule doTileDrops", "gamerule block_drops")
                .replace(" trapdoor 5", " oak_trapdoor[facing=south,open=true]")
                .replaceFirst("^reload$", "bukkit:reload confirm");
    }

    /** Teams have a command of their own. */
    private static String scoreboard(String command, ModernServer server) {
        return command.replace("scoreboard teams option", "team modify").replace("scoreboard teams", "team")
                .replace("setdisplay belowName", server.belowName());
    }

    private static String entities(String command, ModernServer server) {
        Matcher tp = TP_ONE.matcher(command);
        if (tp.matches()) {
            return "execute as @e[type=" + server.boat() + "," + tp.group(1) + ",distance=.." + tp.group(2) + ",limit="
                    + tp.group(4) + ",sort=" + (tp.group(3).isEmpty() ? "nearest" : "furthest") + "] at @s run tp @s "
                    + tp.group(5);
        }
        Matcher painting = PAINTING.matcher(command);
        if (painting.matches()) {
            // By its block: a modern server hangs it in the one that it is summoned in. Its data is read before it is
            // there, and a block far from its own position is refused.
            String x = painting.group(4);
            String y = painting.group(5);
            String z = painting.group(6);
            return "summon painting " + x + ".5 " + y + ".5 " + z + ".5 {Pos:[" + x + ".5d," + y + ".5d," + z
                    + ".5d],facing:" + painting.group(2) + "b,variant:\"minecraft:"
                    + painting.group(3).toLowerCase(Locale.ROOT) + "\",block_pos:[I;" + x + "," + y + "," + z
                    + "],TileX:" + x + ",TileY:" + y + ",TileZ:" + z + "}";
        }
        return command.replace("summon Boat ", "summon " + server.boat() + " ")
                .replace("summon MinecartRideable", "summon minecart");
    }

    private static String effect(String effect) {
        switch (effect) {
            case "1":
                return "speed";
            case "6":
                return "instant_health";
            case "7":
                return "instant_damage";
            case "10":
                return "regeneration";
            case "11":
                return "resistance";
            case "21":
                return "health_boost";
            case "22":
                return "absorption";
            default:
                if (Character.isDigit(effect.charAt(0))) {
                    throw new IllegalArgumentException("effect " + effect);
                }
                return effect;
        }
    }
}
