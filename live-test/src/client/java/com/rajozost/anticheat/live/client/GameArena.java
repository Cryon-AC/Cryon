package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.live.TestServer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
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
        "fill -210 -63 -210 -204 -61 -204 minecraft:water", "fill -196 -61 -210 -190 -61 -206 minecraft:ice",
        "fill -188 -60 -204 -188 -58 -198 minecraft:stone",
        "fill -189 -60 -204 -189 -58 -200 minecraft:ladder[facing=west]",
        "fill -202 -60 -190 -198 -60 -190 minecraft:oak_fence", "fill -212 -60 -200 -210 -60 -198 minecraft:cobweb",
        "fill -200 -61 -212 -198 -61 -208 minecraft:soul_sand",
        "fill -186 -61 -196 -184 -61 -190 minecraft:slime_block",
        "setblock " + GamePlayer.HOME + " -60 " + GamePlayer.HOME + " minecraft:chest"};
    /** The same of the blocks a 1.8.8 server does not have. Soul sand and magma under water: a column of bubbles. */
    private static final String[] NEW_GROUND = {
        "fill -210 -63 -210 -209 -63 -204 minecraft:soul_sand", "fill -205 -63 -210 -204 -63 -204 minecraft:magma_block",
        "fill -214 -61 -197 -211 -61 -193 minecraft:honey_block", "fill -190 -61 -214 -186 -61 -210 minecraft:mud",
        "fill -213 -60 -191 -211 -60 -189 minecraft:sweet_berry_bush[age=3]",
        "fill -208 -62 -189 -205 -61 -187 minecraft:powder_snow",
        "fill -203 -60 -188 -203 -57 -188 minecraft:scaffolding[distance=0]"};
    /** Its player right-clicks who it fights with this: every other two nights a spear (1.21.11+), which aims its own way. */
    private static final String POINTED = LiveGameTest.SEED % 4L >= 2L
            && System.getProperty("live.server", "1.21.11").matches("1\\.21\\.11|26\\..*") ? "diamond_spear" : "crossbow";
    /** A mount, as every server here writes its saddle. */
    private static final String TAMED = "{Tame:1b,Invulnerable:1b,SaddleItem:{id:\"minecraft:saddle\",Count:1b,count:1},"
            + "equipment:{saddle:{id:\"minecraft:saddle\",count:1}}}";
    private static final String HARNESSED = "{Invulnerable:1b,Tags:[ghast],equipment:{body:{id:\"minecraft:red_harness\",count:1}}}";
    private static final int[] FULL = {0, 3, 5, 9, 12, 17, 20, 26};
    /** The hotbar as {@link GamePlayer} knows it: a sword, blocks, a pickaxe, and what it uses. */
    private static final String[] HOTBAR = {"iron_sword", "cobblestone 64", "iron_pickaxe", "cooked_beef 64", "bow",
        "snowball 16", "ender_pearl 16", "shield"};
    /** What a new game brought (the mace and the wind charge: 1.21), in the names 1.20.5 and later have for it. */
    static final String[] NEW_HOTBAR = {"mace[enchantments={density:3,wind_burst:1}]", "cobblestone 64", "iron_pickaxe",
        "firework_rocket 64", "trident[enchantments={riptide:2}]", "wind_charge 64", POINTED, "shield"};
    /** What else a hand of today can use: on a modern server five of them, others every night, end an old hotbar. */
    private static final List<String> THINGS = Arrays.asList("bow", "shield", "crossbow", "trident", "diamond_spear",
            "cooked_beef 64", "golden_apple 64", "chorus_fruit 64", "honey_bottle 16", "ominous_bottle 16", "milk_bucket",
            "potion", "splash_potion", "experience_bottle 64", "snowball 16", "egg 16", "ender_pearl 16", "wind_charge 64",
            "fishing_rod", "goat_horn", "spyglass", "brush", "bundle", "lead 16", "flint_and_steel", "diamond_chestplate",
            "carved_pumpkin", "mace");
    private static final String[] NEW_ARMOR = {"armor.chest with minecraft:elytra[unbreakable={}]",
        "armor.legs with minecraft:iron_leggings[enchantments={swift_sneak:3}]",
        "armor.feet with minecraft:iron_boots[enchantments={depth_strider:3,soul_speed:2,feather_falling:4}]",
        "weapon.offhand with minecraft:totem_of_undying"};
    private static final String[] EFFECTS = {"speed 8 1", "jump_boost 8 1", "slow_falling 6 0", "levitation 2 1",
        "dolphins_grace 8 0", "slowness 5 1", "wind_charged 8 0", "weaving 8 0", "haste 8 1", "mining_fatigue 5 0"};

    static final int GROUND_18 = 4;
    /** The only coordinates here with two digits. */
    private static final Pattern HEIGHT = Pattern.compile(" -([56]\\d)(?= )");
    private static final String[][] NAMES_18 = {{"oak_slab", "wooden_slab"}, {"oak_fence", "fence"}, {"cobweb", "web"},
        {"slime_block", "slime"}, {"ladder[facing=west]", "ladder 4"}, {"spawn_mobs", "doMobSpawning"},
        {"summon minecraft:cow", "summon Cow"}, {"summon minecraft:boat", "summon Boat"},
        {"summon minecraft:horse", "summon EntityHorse"},
        {"effect give ", "effect "}, {"minecraft:resistance infinite", "resistance 100000"},
        {"minecraft:regeneration infinite", "regeneration 100000"}, {"minecraft:hunger infinite", "hunger 100000"}};

    private GameArena() {
    }

    /**
     * Once somebody is there: a server only keeps the chunks around a player. {@code floor}: its block, or empty.
     * {@code modern}: what 1.8.8 does not have, too, and rain, for a trident only throws its player in rain or water.
     */
    static void build(TestServer server, String floor, boolean modern) throws IOException {
        if (!floor.isEmpty()) {
            server.command("fill -214 " + (floor.equals("water") ? -63 : -61) + " -214 -186 -61 -186 minecraft:" + floor);
        }
        for (String command : GROUND) {
            server.command(command);
        }
        if (modern) {
            for (String command : NEW_GROUND) {
                server.command(command);
            }
            server.command("weather rain 1000000");
            for (int i = 1; i <= 2; i++) {
                server.command("summon minecraft:camel -20" + i + ".5 -59 -20" + (i + 4) + ".5 " + TAMED);
                server.command("summon minecraft:happy_ghast " + ghast(i) + " " + HARNESSED.replace("ghast", "ghast" + i));
                server.command("summon minecraft:nautilus -20" + (i + 5) + ".5 -62 -207.5 "
                        + TAMED.replace("Tame:1b", "Owner:[I;1,2,3,4]"));
            }
        }
        server.command(OTHER_NAME);
        for (int slot : FULL) {
            server.command("item replace block " + GamePlayer.HOME + " -60 " + GamePlayer.HOME + " container." + slot
                    + " with minecraft:stone 32");
        }
        for (int i = 1; i <= 2; i++) {
            server.command("summon minecraft:horse -20" + i + ".5 -59 -20" + i + ".5 " + TAMED);
        }
        for (int i = 1; i <= 5; i++) {
            server.command("summon minecraft:cow -19" + i + " -59 -20" + i);
            for (String boat : new String[] {"oak_boat", "boat"}) {
                server.command("summon minecraft:" + boat + " -20" + i + ".5 -59 -19" + i + ".5"
                        + (i % 2 == 0 ? "" : " {Passengers:[{id:\"minecraft:cow\"}]}"));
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

    /** A happy ghast floats away, out of reach of who wants to ride it: one that nobody is near comes back. */
    static void ghastsBack(TestServer server) throws IOException {
        for (int i = 1; i <= 2; i++) {
            server.command("execute as @e[tag=ghast" + i + "] at @s unless entity @p[distance=..6] run tp @s "
                    + ghast(i));
        }
    }

    private static String ghast(int i) {
        return "-190.5 -58.5 -19" + (5 * i - 4) + ".5";
    }

    /** One of the effects of a potion or a beacon, for some seconds. */
    static void effect(TestServer server, String name, Random random) throws IOException {
        server.command("effect give " + name + " minecraft:" + EFFECTS[random.nextInt(EFFECTS.length)]);
        strengthen(server, name); // a fall from high up on its enemy's mace may have killed it
    }

    /** It hardly ever dies, and it gets hungry fast enough to eat now and then. {@code modern}: {@link #NEW_HOTBAR}. */
    static void equip(TestServer server, String name, boolean modern) throws IOException {
        server.command("tp " + name + " -200 -60 -204");
        String[] hotbar = modern ? NEW_HOTBAR : "1.8.8".equals(System.getProperty("live.server")) ? HOTBAR : things();
        for (int slot = 0; slot < hotbar.length; slot++) {
            server.command("item replace entity " + name + " hotbar." + slot + " with minecraft:" + hotbar[slot]);
        }
        for (String armor : modern ? NEW_ARMOR : new String[0]) {
            server.command("item replace entity " + name + " " + armor);
        }
        server.command("item replace entity " + name + " inventory.0 with minecraft:arrow 64");
        server.command("item replace entity " + name + " inventory.5 with minecraft:cobblestone 64");
        server.command("spawnpoint " + name + " -200 -60 -204");
        strengthen(server, name);
    }

    private static String[] things() {
        String[] hotbar = HOTBAR.clone();
        List<String> things = new ArrayList<>(THINGS);
        Collections.shuffle(things, new Random(LiveGameTest.SEED));
        for (int slot = 3; slot < hotbar.length; slot++) {
            hotbar[slot] = things.get(slot);
        }
        return hotbar;
    }

    private static void strengthen(TestServer server, String name) throws IOException {
        server.command("effect give " + name + " minecraft:resistance infinite 3 true");
        server.command("effect give " + name + " minecraft:regeneration infinite 1 true");
        server.command("effect give " + name + " minecraft:hunger infinite 20 true");
    }
}
