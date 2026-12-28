package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.live.LiveHumansTest.Human;
import com.rajozost.anticheat.live.LiveHumansTest.Link;
import com.rajozost.anticheat.live.script.Bridger;
import com.rajozost.anticheat.live.script.Cheats;
import com.rajozost.anticheat.live.script.ChestUser;
import com.rajozost.anticheat.live.script.Dummy;
import com.rajozost.anticheat.live.script.Duelist;
import com.rajozost.anticheat.live.script.Miner;
import com.rajozost.anticheat.live.script.MobHunter;
import com.rajozost.anticheat.live.script.Parkour;
import com.rajozost.anticheat.live.script.Swimmer;
import com.rajozost.anticheat.live.script.Walker;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The scenario {@code versions}: what the other scenarios leave out for the clients that are not 1.8.9. Each of 1.7.10,
 * 1.12.2, 1.16.5, 1.20.1 and 1.21.4 hunts slimes, young and grown mobs in a pen, digs a wall, empties a chest, walks over
 * slabs, stairs, ice and the like, is teleported while it walks and while it fights, and fights a player of another
 * release. 1.7.10 also does what {@code via} has the newer ones do: it bridges, jumps, swims, dies, fights at 150 ms, and
 * has two controls that must be caught.
 */
final class VersionRoster {

    static final int[] CLIENTS = {LegacyBot.V1_7_10, ModernBot.V1_12_2, ModernBot.V1_16_5, ModernBot.V1_20_1,
        ModernBot.V1_21_4};
    /** A player on the ground stands at this height. */
    private static final int GROUND = 4;
    private static final int ROW = 24;
    private static final int PEN = 8;

    private static final Link CLEAN = LiveHumansTest.LINKS[0];
    private static final Link FAR = LiveHumansTest.LINKS[2];

    private final List<Human> humans = new ArrayList<>();
    private long seed = 0x5645;
    private int row;
    private int hands;

    static List<Human> humans() {
        VersionRoster r = new VersionRoster();
        for (int i = 0; i < CLIENTS.length; i++) {
            int client = CLIENTS[i];
            r.hunter(client);
            r.miner(client);
            r.chest(client);
            r.terrain(client);
            r.teleported(client);
            // 1.7.10 against 1.8.9, and every newer release against the one before it.
            r.duel(client, i == 0 ? 47 : CLIENTS[i - 1], CLEAN, "x", false);
            r.duel(client, client, CLEAN, "t", true);
        }
        r.legacy();
        return r.humans;
    }

    private static String tag(int client) {
        return client == LegacyBot.V1_7_10 ? "7" : client == ModernBot.V1_12_2 ? "12" : client == ModernBot.V1_16_5 ? "16"
                : client == ModernBot.V1_20_1 ? "20" : client == ModernBot.V1_21_4 ? "21" : "8";
    }

    private int nextZ() {
        return row++ * ROW;
    }

    private Human add(String name, String behaviour, Link link, double x, double y, double z, float yaw, int client,
                      Bot.Script script) {
        Human h = new Human(name, behaviour, link, seed++, x, y, z, yaw, script).client(client);
        humans.add(h);
        return h;
    }

    private static String fill(int x0, int y0, int z0, int x1, int y1, int z1, String block) {
        return String.format(Locale.ROOT, "fill %d %d %d %d %d %d %s", x0, y0, z0, x1, y1, z1, block);
    }

    // ---- mobs ----------------------------------------------------------------------------------------------------

    private void hunter(int client) {
        int z = nextZ();
        MobHunter script = new MobHunter(0.5D, z + 0.5D, PEN);
        script.cps = 9.0D;
        script.cpsDrift = 1.2D;
        script.cpsMin = 5.5D;
        script.cpsMax = 13.0D;
        script.jumpChance = 0.03D;
        script.keepDistance = 2.2D;
        script.skill = nextHand();
        Human h = add("Mobs" + tag(client), "mobs", CLEAN, 0.5, GROUND, z + 0.5, 0.0F, client, script);
        h.activity("hits on slimes, young and grown mobs (the fewest, times three)", 15,
                () -> 3 * Math.min(script.slimeHits, Math.min(script.babyHits, script.grownHits)));
        h.setup.add(fill(-PEN, GROUND, z - PEN, PEN, GROUND + 3, z - PEN, "glass"));
        h.setup.add(fill(-PEN, GROUND, z + PEN, PEN, GROUND + 3, z + PEN, "glass"));
        h.setup.add(fill(-PEN, GROUND, z - PEN, -PEN, GROUND + 3, z + PEN, "glass"));
        h.setup.add(fill(PEN, GROUND, z - PEN, PEN, GROUND + 3, z + PEN, "glass"));
        h.setup.add(fed(h));
        // They must not die: Resistance V, and no mob that despawns.
        String lasting = "PersistenceRequired:1b,ActiveEffects:[{Id:11b,Amplifier:4b,Duration:1000000}]";
        for (String mob : new String[] {"Slime %d %d {Size:0,", "Slime %d %d {Size:1,", "Slime %d %d {Size:3,",
            "Zombie %d %d {IsBaby:1b,", "Zombie %d %d {", "Cow %d %d {Age:-1000000,", "Cow %d %d {",
            "Chicken %d %d {Age:-1000000,"}) {
            int i = h.atStart.size();
            h.atStart.add("summon " + String.format(Locale.ROOT, mob.replaceFirst("%d", "%d " + GROUND), i % 4 * 3 - 5,
                    z + (i < 4 ? -4 : 4)) + lasting + "}");
        }
    }

    /** With mobs about the world is not peaceful, so players get hungry. */
    private static String fed(Human h) {
        return "effect " + h.name + " 23 100000 0 true";
    }

    // ---- blocks --------------------------------------------------------------------------------------------------

    private void miner(int client) {
        int z = nextZ();
        int length = 70;
        Miner script = new Miner(0, length, GROUND, z);
        Human h = add("Mine" + tag(client), "mine", CLEAN, 1.5, GROUND, z + 2.2, 180.0F, client, script);
        h.activity("blocks dug", 20, () -> h.bot.blocksDug);
        h.setupX = length / 2.0D;
        h.setup.add(fill(0, GROUND, z, length, GROUND, z, "dirt"));
        h.setup.add(fill(0, GROUND + 1, z, length, GROUND + 1, z, "gravel"));
        h.setup.add(fed(h));
    }

    private void chest(int client) {
        int z = nextZ();
        ChestUser script = new ChestUser(3, GROUND, z);
        Human h = add("Chest" + tag(client), "chest", CLEAN, 0.5, GROUND, z + 0.5, -90.0F, client, script);
        h.activity("stacks taken", 8, () -> script.taken);
        h.setup.add("setblock 3 " + GROUND + " " + z + " chest 4 replace {Items:[" + LiveServerTest.chestItems() + "]}");
        h.setup.add(fed(h));
    }

    /** Low blocks and slippery ones, three apart, so no stair or slab touches another. */
    private void terrain(int client) {
        int z = nextZ();
        Walker script = new Walker(0.5D, z + 0.5D, 8);
        Human h = add("Ground" + tag(client), "terrain", CLEAN, 0.5, GROUND, z + 0.5, 0.0F, client, script);
        h.activity("ticks", 600, () -> (int) h.bot.ticks);
        String[] blocks = {"stone_slab 0", "oak_stairs 0", "stone 0", "oak_stairs 3", "carpet 0", "stone_slab 8",
            "oak_stairs 1", "ladder 2", "oak_stairs 2"};
        int n = 0;
        for (int x = -9; x <= 9; x += 3) {
            for (int dz = -9; dz <= 9; dz += 3) {
                if (x != 0 || dz != 0) {
                    h.setup.add("setblock " + x + " " + GROUND + " " + (z + dz) + " " + blocks[n++ % blocks.length]);
                }
            }
        }
        h.setup.add(fill(-8, GROUND - 1, z - 8, -4, GROUND - 1, z + 8, "ice"));
        h.setup.add(fill(4, GROUND - 1, z - 8, 8, GROUND - 1, z + 8, "soul_sand"));
        h.setup.add(fill(1, GROUND - 1, z - 8, 3, GROUND - 1, z + 8, "slime"));
        h.setup.add(fed(h));
    }

    // ---- teleports -----------------------------------------------------------------------------------------------

    private void teleported(int client) {
        int z = nextZ();
        Walker script = new Walker(0.5D, z + 0.5D, 6);
        Human h = add("Tele" + tag(client), "teleport", CLEAN, 0.5, GROUND, z + 0.5, 0.0F, client, script);
        h.activity("teleports", 15, () -> h.bot.teleportsReceived);
        h.setup.add(fed(h));
        String tp = "tp " + h.name + " ";
        h.everySecond.addAll(Arrays.asList("", tp + "0.5 " + GROUND + " " + (z + 0.5D) + " 725 10", "", tp + "~ ~1 ~",
                tp + "~2 ~ ~-1 ~45 ~", "", tp + "3.5 " + (GROUND + 3) + " " + (z + 2.5D), tp + "~ ~ ~", tp + "~ ~ ~", ""));
    }

    // ---- fights --------------------------------------------------------------------------------------------------

    private HumanHand.Skill nextHand() {
        return HumanHand.CORPUS[hands++ % HumanHand.CORPUS.length];
    }

    private Duelist duelist(String target, double cps, double reset) {
        Duelist d = new Duelist(target);
        d.cps = cps;
        d.cpsDrift = 1.5D;
        d.cpsMin = 5.5D;
        d.cpsMax = 14.0D;
        d.resetChance = reset;
        d.jumpResetChance = 0.1D;
        d.jumpChance = 0.02D;
        d.skill = nextHand();
        return d;
    }

    private void duel(int first, int second, Link link, String kind, boolean teleports) {
        int z = nextZ();
        String base = "D" + tag(first) + "v" + tag(second) + kind;
        Human a = add(base + "a", teleports ? "pvp-teleport" : "pvp", link, 0.5, GROUND, z + 0.5, -90.0F, first,
                duelist(base + "b", 9.0D, 0.7D));
        Human b = add(base + "b", teleports ? "pvp-teleport" : "pvp", link, 4.5, GROUND, z + 0.5, 90.0F, second,
                duelist(base + "a", 10.5D, 0.5D));
        a.activity("attacks", 5, () -> a.bot.attacksSent);
        b.activity("attacks", 5, () -> b.bot.attacksSent);
        a.rival = b;
        a.setup.add(fed(a));
        b.setup.add(fed(b));
        if (teleports) {
            a.everySecond.addAll(Arrays.asList("", "", "tp " + a.name + " ~ ~ ~", "", "",
                    "tp " + a.name + " 0.5 " + GROUND + " " + (z + 0.5D)));
            b.everySecond.addAll(Arrays.asList("", "tp " + b.name + " ~ ~0.5 ~", "", "", "", "tp " + b.name + " 3.5 "
                    + GROUND + " " + (z + 0.5D) + " 90 0"));
        }
    }

    // ---- 1.7.10 only ---------------------------------------------------------------------------------------------

    private void legacy() {
        int client = LegacyBot.V1_7_10;
        for (Link link : new Link[] {CLEAN, FAR}) {
            String t = link == CLEAN ? "c" : "150";
            duel(client, client, link, t, false);
            int bridgeZ = nextZ();
            Bridger bridger = new Bridger(GROUND + 2, bridgeZ, 300);
            Human b = add("Bridge7" + t, "bridge", link, -1.5, GROUND + 3, bridgeZ + 0.5, 90.0F, client, bridger)
                    .activity("blocks placed", 15, () -> bridger.placed);
            b.setup.add(fill(-3, GROUND + 2, bridgeZ, 0, GROUND + 2, bridgeZ, "stone"));
            b.dirtStacks = 6;
            int laneZ = nextZ();
            Parkour parkour = new Parkour(GROUND, laneZ, 0, 69);
            Human p = add("Parkour7" + t, "parkour", link, 1.5, GROUND + 1, laneZ + 0.5, -90.0F, client, parkour)
                    .activity("gap jumps landed", 8, () -> parkour.jumps);
            p.setupX = 35.5D;
            p.setup.addAll(Parkour.course(0, 70, GROUND, laneZ, seed * 31L));
            p.setup.add(fed(p));
        }
        int poolZ = nextZ();
        Swimmer swimmer = new Swimmer(0, poolZ, 9, poolZ + 5);
        Human s = add("Swim7", "swim", CLEAN, -2.5, GROUND, poolZ + 2.5, -90.0F, client, swimmer)
                .activity("ticks in water", 200, () -> swimmer.waterTicks);
        s.setup.add(Swimmer.pool(0, poolZ, 9, poolZ + 5, GROUND - 1));
        int dieZ = nextZ();
        Human d = add("Die7", "walk-die", CLEAN, 0.5, GROUND, dieZ + 0.5, 0.0F, client,
                new Walker(0.5D, dieZ + 0.5D, 8));
        d.killed = true;
        d.activity("respawn packets", 4, () -> d.bot.respawns);
        d.setup.add("spawnpoint " + d.name + " 0 " + GROUND + " " + dieZ);
        int speedZ = nextZ();
        Human speed = add("Speed7", "cheat-speed", CLEAN, 0.5, GROUND, speedZ + 0.5, 0.0F, client,
                Cheats.speed(0.5D, speedZ + 0.5D));
        speed.expected.add("PredictionA");
        speed.activity("ticks", 600, () -> (int) speed.bot.ticks);
        int reachZ = nextZ();
        Human reach = add("Reach7", "cheat-reach", CLEAN, 0.5, GROUND, reachZ + 0.5, -90.0F, client,
                Cheats.reach("Dummy7"));
        reach.expected.addAll(Arrays.asList("ReachA", "ReachB", "HitboxA", "HitboxB"));
        reach.activity("attacks", 10, () -> reach.bot.attacksSent);
        Human dummy = add("Dummy7", "dummy", CLEAN, 4.5, GROUND, reachZ + 0.5, 90.0F, client, new Dummy());
        dummy.activity("ticks", 600, () -> (int) dummy.bot.ticks);
    }
}
