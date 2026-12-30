package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.live.TestServer;

import java.io.IOException;
import java.util.regex.Pattern;

/** Where {@link GamePlayer} plays: what it finds around its home, and what it holds. */
final class GameArena {

    /** A new game asks for these in screens, waits for the monitor, and stops when another window is in front. */
    static final String OPTIONS = String.join("\n", "onboardAccessibility:false", "skipMultiplayerWarning:true",
            "joinedFirstServer:true", "tutorialStep:none", "pauseOnLostFocus:false", "enableVsync:false", "maxFps:60",
            "graphicsPreset:\"fast\"", "renderDistance:4", "simulationDistance:5", "guiScale:1", "autoJump:false",
            "soundCategory_master:0.0", "narrator:0", "");

    /** Before 1.21.11 this has another name; a server says of one it does not know that it does not. */
    private static final String OTHER_NAME = "gamerule keepInventory true";
    /** Every block that makes a player slide, climb, sink, bounce or stick lies on the flat ground around the home. */
    private static final String[] GROUND = {
        "gamerule spawn_mobs false", "gamerule keep_inventory true", "time set day", "difficulty easy",
        "fill -196 -60 -196 -190 -60 -190 minecraft:oak_slab", "fill -208 -60 -196 -204 -60 -192 minecraft:oak_stairs",
        "fill -210 -61 -210 -204 -61 -204 minecraft:water", "fill -196 -61 -210 -190 -61 -206 minecraft:ice",
        "fill -188 -60 -204 -188 -58 -198 minecraft:stone",
        "fill -189 -60 -204 -189 -58 -200 minecraft:ladder[facing=west]",
        "fill -202 -60 -190 -198 -60 -190 minecraft:oak_fence", "fill -212 -60 -200 -210 -60 -198 minecraft:cobweb",
        "fill -200 -61 -212 -198 -61 -208 minecraft:soul_sand",
        "fill -186 -61 -196 -184 -61 -190 minecraft:slime_block",
        "setblock " + GamePlayer.HOME + " -60 " + GamePlayer.HOME + " minecraft:chest"};
    private static final int[] FULL = {0, 3, 5, 9, 12, 17, 20, 26};
    /** The hotbar as {@link GamePlayer} knows it: a sword, blocks, a pickaxe, and what it uses. */
    private static final String[] HOTBAR = {"iron_sword", "cobblestone 64", "iron_pickaxe", "cooked_beef 64", "bow",
        "snowball 16", "ender_pearl 16", "shield"};

    static final int GROUND_18 = 4;
    /** The only coordinates here with two digits. */
    private static final Pattern HEIGHT = Pattern.compile(" -([56]\\d)(?= )");
    private static final String[][] NAMES_18 = {{"oak_slab", "wooden_slab"}, {"oak_fence", "fence"}, {"cobweb", "web"},
        {"slime_block", "slime"}, {"ladder[facing=west]", "ladder 4"}, {"spawn_mobs", "doMobSpawning"},
        {"summon minecraft:cow", "summon Cow"}, {"summon minecraft:boat", "summon Boat"},
        {"effect give ", "effect "}, {"minecraft:resistance infinite", "resistance 100000"},
        {"minecraft:regeneration infinite", "regeneration 100000"}, {"minecraft:hunger infinite", "hunger 100000"}};

    private GameArena() {
    }

    /** Once somebody is there: a server only keeps the chunks around a player. */
    static void build(TestServer server) throws IOException {
        String floor = System.getProperty("game.floor");
        if (floor != null) {
            server.command("fill -214 -61 -214 -186 -61 -186 minecraft:" + floor);
        }
        for (String command : GROUND) {
            server.command(command);
        }
        server.command(OTHER_NAME);
        for (int slot : FULL) {
            server.command("item replace block " + GamePlayer.HOME + " -60 " + GamePlayer.HOME + " container." + slot
                    + " with minecraft:stone 32");
        }
        for (int i = 1; i <= 5; i++) {
            server.command("summon minecraft:cow -19" + i + " -59 -20" + i);
            for (String boat : new String[] {"oak_boat", "boat"}) {
                server.command("summon minecraft:" + boat + " -20" + i + ".5 -59 -19" + i + ".5");
            }
        }
    }

    /** The commands here as a 1.8.8 server has them, whose flat ground lies at y 4 instead of -60. */
    static String as18(String command) {
        String c = HEIGHT.matcher(command).replaceAll(y -> " " + (GROUND_18 + 60 - Integer.parseInt(y.group(1))));
        for (String[] name : NAMES_18) {
            c = c.replace(name[0], name[1]);
        }
        return c.replaceFirst("^item replace entity (\\S+) (\\w+\\.\\d+) with", "replaceitem entity $1 slot.$2")
                .replaceFirst("^item replace block (.*) (container\\.\\d+) with", "replaceitem block $1 slot.$2");
    }

    /** It does not die, and it gets hungry fast enough to eat now and then. */
    static void equip(TestServer server, String name) throws IOException {
        server.command("tp " + name + " -200 -60 -204");
        for (int slot = 0; slot < HOTBAR.length; slot++) {
            server.command("item replace entity " + name + " hotbar." + slot + " with minecraft:" + HOTBAR[slot]);
        }
        server.command("item replace entity " + name + " inventory.0 with minecraft:arrow 64");
        server.command("item replace entity " + name + " inventory.5 with minecraft:cobblestone 64");
        server.command("effect give " + name + " minecraft:resistance infinite 3 true");
        server.command("effect give " + name + " minecraft:regeneration infinite 1 true");
        server.command("effect give " + name + " minecraft:hunger infinite 20 true");
    }
}
