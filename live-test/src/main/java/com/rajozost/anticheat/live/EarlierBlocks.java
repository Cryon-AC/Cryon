package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/**
 * The block states of a client before 1.20, out of a 1.20.1 server's: the same in the same order, without those that came
 * later, as the real clients have them ({@code ReleaseBlocks}).
 */
final class EarlierBlocks {

    /** The states that 1.20 gave to blocks that were there. */
    private static final Pattern SINCE_1_20 = Pattern.compile(".*Block\\{minecraft:decorated_pot}\\[cracked=true.*");
    /** And 1.19.3. */
    private static final Pattern SINCE_1_19_3 = Pattern.compile(".*Block\\{minecraft:note_block}\\[instrument="
            + "(zombie|skeleton|creeper|dragon|wither_skeleton|piglin|custom_head),.*");
    /** And 1.19: leaves that hold water. */
    private static final Pattern SINCE_1_19 = Pattern.compile(".*_leaves}\\[.*waterlogged=true.*");
    /** And 1.17: rails that hold water. */
    private static final Pattern SINCE_1_17 = Pattern.compile(".*rail}\\[.*waterlogged=true.*");
    /** Water stood in the cauldron itself until 1.17. */
    private static final String CAULDRON = "Block{minecraft:cauldron}";
    /** A state that 1.20 took away stood behind it. */
    private static final String TORCHFLOWER = "Block{minecraft:torchflower_crop}[age=1]";

    /** And 1.16.2: lanterns that hold water, and chains that do not stand. */
    private static final Pattern SINCE_1_16_2 = Pattern.compile(
            ".*lantern}\\[.*waterlogged=true.*|.*Block\\{minecraft:chain}\\[axis=[xz].*");
    /** And 1.15: bells with a signal. */
    private static final Pattern SINCE_1_15 = Pattern.compile(".*Block\\{minecraft:bell}.*powered=true.*");
    /** Up to 1.15.2 each side of a wall was there or not, in that order. */
    private static final Pattern WALL = Pattern.compile(".*_wall}\\[east=.*,up=.*");
    private static final String JIGSAW = "Block{minecraft:jigsaw}[orientation=";
    private static final String[] JIGSAWS = {"north", "east", "south", "west", "up", "down"};

    private EarlierBlocks() {
    }

    static String[] of(int protocol, String[] states) throws IOException {
        if (protocol >= Protocols.V1_20) {
            return states;
        }
        Set<String> later = since(protocol);
        List<String> had = new ArrayList<>();
        for (String line : states) {
            String name = line.substring(line.indexOf("minecraft:") + 10, line.indexOf('}'));
            if (later.contains(name) || SINCE_1_20.matcher(line).matches()
                    || protocol < Protocols.V1_19_3 && SINCE_1_19_3.matcher(line).matches()
                    || protocol < Protocols.V1_19 && SINCE_1_19.matcher(line).matches()
                    || protocol < Protocols.V1_17 && SINCE_1_17.matcher(line).matches()
                    || protocol < Protocols.V1_16_2 && SINCE_1_16_2.matcher(line).matches()
                    || protocol < Protocols.V1_15 && SINCE_1_15.matcher(line).matches()) {
                continue;
            }
            had.add(line);
            if (line.contains(TORCHFLOWER)) {
                had.add(line.replace("age=1", "age=2"));
            }
            for (int level = 1; protocol < Protocols.V1_17 && line.contains(CAULDRON) && level <= 3; level++) {
                had.add(line);
            }
        }
        return (protocol < Protocols.V1_16 ? before116(had) : had).toArray(new String[0]);
    }

    private static List<String> before116(List<String> states) {
        List<String> had = new ArrayList<>();
        List<String> wall = new ArrayList<>();
        String block = "";
        for (String line : states) {
            boolean ofWall = WALL.matcher(line).matches();
            String now = ofWall ? state(line).substring(0, state(line).indexOf('}')) : "";
            if (!now.equals(block)) {
                wall.sort(Comparator.comparing(EarlierBlocks::state).reversed());
                had.addAll(wall);
                wall.clear();
                block = now;
            }
            if (ofWall && !line.contains("=tall")) {
                wall.add(line.replace("=low", "=true").replace("=none", "=false"));
            } else if (line.contains(JIGSAW + "down_east")) {
                for (String facing : JIGSAWS) {
                    had.add(line.replace("orientation=down_east", "facing=" + facing));
                }
            } else if (!ofWall && !line.contains(JIGSAW)) {
                had.add(line);
            }
        }
        return had;
    }

    /** "Block{…}[…]" of a line. */
    private static String state(String line) {
        return line.split("\t", -1)[2];
    }

    /** The names that the plugin has for the releases after {@code protocol}. */
    private static Set<String> since(int protocol) throws IOException {
        Set<String> since = new HashSet<>();
        try (ZipFile plugin = new ZipFile(System.getProperty("live.plugin"));
             BufferedReader lines = new BufferedReader(new InputStreamReader(
                     plugin.getInputStream(plugin.getEntry("blocks-since.txt")), StandardCharsets.UTF_8))) {
            boolean newer = false;
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                if (line.startsWith("    ") && newer) {
                    since.addAll(Arrays.asList(line.trim().split(" ")));
                } else if (!line.startsWith(" ") && !line.startsWith("#")) {
                    newer = Integer.parseInt(line) > protocol;
                }
            }
        }
        return since;
    }
}
