package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.live.net.LagProxy;
import com.rajozost.anticheat.live.net.TcpLines;
import com.rajozost.anticheat.live.script.Bridger;
import com.rajozost.anticheat.live.script.Duelist;
import com.rajozost.anticheat.live.script.Fighter;
import com.rajozost.anticheat.live.script.Parkour;
import com.rajozost.anticheat.live.script.Swimmer;
import com.rajozost.anticheat.live.script.Walker;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntSupplier;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Synthetic legit corpus (docs/LIVE-TEST.md, "Menneskelige bots"): legit 1.8.9 bots that play like people (sneak
 * bridging, parkour, swimming, PvP with drifting click rates, jumps and block-hits) on the real server, each behaviour
 * on a clean link and through {@link LagProxy} links (ping, jitter, loss). Every bot is legit: any confirmed violation
 * fails the run. Each bot's trace is copied to {@code live-test/build/live/humans/corpus/} as
 * {@code synthetic-legit_<behaviour>_<link>.actrace} with {@code manifest.tsv}: the synthetic legit corpus.
 * Run: {@code LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=humans}.
 */
class LiveHumansTest {

    /** A link: name in file names, profile (null: straight to the server). */
    static final class Link {
        final String tag;
        final LagProxy.Profile profile;
        /** On {@link TcpLines}: the line as it reads it. {@link #profile} is then a machine in between (a VPN). */
        String tcp;

        Link(String tag, LagProxy.Profile profile) {
            this.tag = tag;
            this.profile = profile;
        }

        Link tcp(String line) {
            tcp = line;
            return this;
        }

        /** {@code what} of the TCP line ({@code tools/lines.c}), 0 if it has none. */
        private double line(String what) {
            for (String part : tcp == null ? new String[0] : tcp.split(" ")) {
                if (part.startsWith(what + "=")) {
                    return Double.parseDouble(part.substring(what.length() + 1));
                }
            }
            return 0.0D;
        }

        /** Round trip and jitter in ms and loss in percent, the machine in between included: the manifest's columns. */
        String columns() {
            return String.format(Locale.ROOT, "%.0f\t%.0f\t%.1f",
                    2.0D * (line("delay") + (profile == null ? 0 : profile.oneWayMs)),
                    line("jitter") + (profile == null ? 0 : profile.jitterMs),
                    line("loss") + (profile == null ? 0.0D : profile.lossPercent));
        }

        String describe() {
            String way = profile == null ? "direkte" : profile.toString();
            return tcp == null ? way : profile == null ? tcp : tcp + ", then " + way;
        }
    }

    static final Link[] LINKS = {
        new Link("clean", null),
        new Link("60ms", new LagProxy.Profile("60 ms", 30, 5, 0.5D).fastRetransmit()),
        new Link("150ms", new LagProxy.Profile("150 ms", 75, 15, 1.0D).fastRetransmit()),
        new Link("300ms", new LagProxy.Profile("300 ms", 150, 40, 3.0D).fastRetransmit()),
    };

    /** Frame rates people play at; each bot draws one. */
    private static final int[] FPS = {40, 60, 75, 120, 144};

    static final class Human {
        final String name;
        final String behaviour;
        final Link link;
        final long seed;
        final double x;
        final double y;
        final double z;
        final float yaw;
        final Bot.Script script;
        /** A control cheat (not in the corpus): one of these must flag it. Empty: legit. */
        final List<String> expected = new ArrayList<>();
        /** Client protocol: 47 (1.8.9, {@link Bot}), {@link LegacyBot#V1_7_10} or a {@link ModernBot} release. */
        int protocol = 47;
        final List<String> setup = new ArrayList<>();
        /** Commands sent while the bots play, one a second, over and over. */
        final List<String> everySecond = new ArrayList<>();
        /** Commands sent once, when every bot is ready. */
        final List<String> atStart = new ArrayList<>();
        /** Where the bot stands while its course is built: 1.8 builds only in loaded chunks (view distance 4). */
        double setupX = Double.NaN;
        /** Fixed frame rate, 0 = one of {@link #FPS}; frame hitches per second. */
        int fps;
        double hitches;
        /** A slow or freezing one (null = neither), and its name for the report. */
        Computer computer;
        String machine = "";
        String activity;
        IntSupplier activityCount;
        int activityMin;
        /** The other one of a duel: together they must have hit {@link #PAIR_ATTACKS} times. */
        Human rival;
        LagProxy proxy;
        Bot bot;
        /** Where it was a second ago, and how far it has come in all: a bot that stood still was not tested. */
        double lastX = Double.NaN;
        double lastZ;
        double moved;

        Human(String name, String behaviour, Link link, long seed, double x, double y, double z, float yaw,
              Bot.Script script) {
            this.name = name;
            this.behaviour = behaviour;
            this.link = link;
            // Another number plays the same scenario with other hands and choices.
            this.seed = seed + 100_000L * Long.getLong("live.humans.seed", 0L);
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.script = script;
        }

        Human frames(int rate, double hitchesPerSecond) {
            fps = rate;
            hitches = hitchesPerSecond;
            return this;
        }

        Human client(int p) {
            protocol = p;
            return this;
        }

        void track() {
            double nowX = bot.p.x;
            double nowZ = bot.p.z;
            if (!Double.isNaN(lastX)) {
                moved += Math.hypot(nowX - lastX, nowZ - lastZ);
            }
            lastX = nowX;
            lastZ = nowZ;
        }

        /** What a bot that did not do its part was up to. */
        String where() {
            return String.format(Locale.ROOT, "moved %.0f blocks, last at %.2f %.2f %.2f, %s, %d respawns", moved,
                    bot.p.x, bot.p.y, bot.p.z, bot.onChunk ? "chunk there" : "no chunk under it", bot.respawns);
        }

        String clientName() {
            return protocol == ModernBot.V1_12_2 ? "1.12.2" : protocol == ModernBot.V1_16_5 ? "1.16.5"
                    : protocol == ModernBot.V1_20_1 ? "1.20.1" : protocol == ModernBot.V1_21_4 ? "1.21.4"
                    : protocol == LegacyBot.V1_7_10 ? "1.7.10" : "1.8.9";
        }

        /** The client; it holds the dirt it was given from the start if it reads no items. */
        Bot client() {
            if (protocol == 47) {
                return new Bot(name, seed, script);
            }
            if (protocol == LegacyBot.V1_7_10) {
                return new LegacyBot(name, seed, script);
            }
            Bot b = new ModernBot(name, seed, script, protocol);
            for (int k = 0; k < dirtStacks; k++) {
                b.inventory[36 + k] = new int[] {3, 64, 0};
            }
            return b;
        }

        /** Killed every {@link #KILL_SECONDS} s while playing, and respawned where it started. */
        boolean killed;

        /** Stacks the server gives ({@code give}); a newer client holds them from the start (no slot decoding). */
        int dirtStacks;
        /** The server gives it a sword with Knockback: {@link Bot#knockbackSword}. */
        boolean knockbackSword;

        Human activity(String what, int min, IntSupplier count) {
            activity = what;
            activityMin = min;
            activityCount = count;
            return this;
        }
    }

    /** Ground blocks' top (a player on the ground stands at 4). */
    private static final int GROUND = 4;

    private static final int KILL_SECONDS = 15;

    static List<Human> humans() {
        List<Human> h = new ArrayList<>();
        long seed = 0x4E4D;
        for (int i = 0; i < LINKS.length; i++) {
            Link l = LINKS[i];
            int row = i * 200;
            String t = l.tag.replace("ms", "");
            // Sneak bridging from a 4-block platform two blocks above the ground.
            int bridgeZ = row;
            Bridger bridger = new Bridger(GROUND + 2, bridgeZ, 300);
            Human b = new Human("SynBridge" + t, "bridge", l, seed++, -1.5, GROUND + 3, bridgeZ + 0.5, 90.0F, bridger)
                    .activity("blocks placed", 15, () -> bridger.placed);
            b.setup.add(String.format(Locale.ROOT, "fill -3 %d %d 0 %d %d stone", GROUND + 2, bridgeZ, GROUND + 2,
                    bridgeZ));
            for (int k = 0; k < 6; k++) {
                b.setup.add("give " + b.name + " dirt 64");
            }
            h.add(b);
            // Parkour lane, platforms one above the ground.
            int parkourZ = row + 40;
            Parkour parkour = new Parkour(GROUND, parkourZ, 0, 69);
            Human p = new Human("SynParkour" + t, "parkour", l, seed++, 1.5, GROUND + 1, parkourZ + 0.5, -90.0F,
                    parkour).activity("gap jumps landed", 8, () -> parkour.jumps);
            p.setup.addAll(Parkour.course(0, 70, GROUND, parkourZ, seed * 31L));
            h.add(p);
            // A pool 10 x 6, three deep.
            int poolZ = row + 80;
            Swimmer swimmer = new Swimmer(0, poolZ, 9, poolZ + 5);
            Human s = new Human("SynSwim" + t, "swim", l, seed++, -2.5, GROUND, poolZ + 2.5, -90.0F, swimmer)
                    .activity("ticks in water", 200, () -> swimmer.waterTicks);
            s.setup.add(Swimmer.pool(0, poolZ, 9, poolZ + 5, GROUND - 1));
            h.add(s);
            // A PvP pair fighting each other: one with jump approaches, one block-hitting with a sword.
            int pvpZ = row + 120;
            Fighter a = new Fighter("SynPvpB" + t);
            a.cps = 8.0D;
            a.cpsDrift = 1.0D;
            a.cpsMin = 5.5D;
            a.cpsMax = 12.0D;
            a.jumpChance = 0.04D;
            a.skill = nextHand();
            Fighter c = new Fighter("SynPvpA" + t);
            c.cps = 10.5D;
            c.cpsDrift = 1.5D;
            c.cpsMin = 7.0D;
            c.cpsMax = 14.0D;
            c.keepDistance = 2.7D;
            c.rightClickChance = 0.03D;
            c.skill = nextHand();
            Human pa = new Human("SynPvpA" + t, "pvp", l, seed++, 0.5, GROUND, pvpZ + 0.5, -90.0F, a);
            Human pb = new Human("SynPvpB" + t, "pvp-blockhit", l, seed++, 4.5, GROUND, pvpZ + 0.5, 90.0F, c);
            pa.activity("attacks", 15, () -> pa.bot.attacksSent);
            pb.activity("attacks", 15, () -> pb.bot.attacksSent);
            pb.setup.add("give " + pb.name + " iron_sword 1");
            h.add(pa);
            h.add(pb);
        }
        return h;
    }

    /** Fewest attacks of a duel, both together. */
    private static final int PAIR_ATTACKS = 30;

    /** Links of the PvP scenarios: steady and unsteady, up to 300 ms. */
    private static final Link[] PVP_LINKS = {
        new Link("clean", null),
        new Link("60ms", new LagProxy.Profile("60 ms", 30, 5, 0.5D).fastRetransmit()),
        new Link("jitter", new LagProxy.Profile("80 ms, unsteady", 40, 35, 2.0D).fastRetransmit()),
        new Link("150ms", new LagProxy.Profile("150 ms", 75, 15, 1.0D).fastRetransmit()),
        new Link("300ms", new LagProxy.Profile("300 ms", 150, 40, 3.0D).fastRetransmit()),
    };
    /** Low and unsteady frame rates: every pair has one such player against a smooth one. */
    private static final int[] LOW_FPS = {30, 20, 15, 25, 12};

    private static int hands;

    /** The hand of one corpus player each, with that player's sensitivity (docs/HUMAN-MODEL.md). */
    static HumanHand.Skill nextHand() {
        return HumanHand.CORPUS[hands++ % HumanHand.CORPUS.length];
    }

    static Duelist duelist(String target, double cps, double reset, double block, double jumpReset) {
        Duelist d = new Duelist(target);
        d.cps = cps;
        d.cpsDrift = 1.5D;
        d.cpsMin = 5.5D;
        d.cpsMax = 14.0D;
        d.resetChance = reset;
        d.blockChance = block;
        d.jumpResetChance = jumpReset;
        d.jumpChance = 0.02D;
        d.skill = nextHand();
        return d;
    }

    /**
     * PvP in depth (scenarios {@code pvp}: 1.8.9, {@code viapvp}: every newer release), on every {@link #PVP_LINKS}
     * link, a low and unsteady frame rate against a smooth one: combos with sprint resets, Knockback II swords with
     * jumps into the knockback, sword blocking (1.8.9), a fight on a three-wide bridge with falls and climbs back, and
     * sneak bridging at a low frame rate.
     */
    static List<Human> pvp(int... clients) {
        List<Human> h = new ArrayList<>();
        long seed = 0x505650;
        String[] styles = {"combo", "knockback", "blockhit", "bridgefight"};
        int row = 0;
        for (int client : clients) {
            for (int i = 0; i < PVP_LINKS.length; i++) {
                Link l = PVP_LINKS[i];
                if (client != 47 && i != 0 && i != 2 && i != 4) {
                    continue; // newer releases: straight, unsteady and 300 ms
                }
                for (int k = 0; k < styles.length; k++) {
                    String style = styles[k];
                    if (client != 47 && style.equals("blockhit")) {
                        continue; // the newer bots hold no sword to block with (no slot decoding)
                    }
                    int z = row++ * 40;
                    String base = "P" + tag(client) + "CKBG".charAt(k) + l.tag.replace("ms", "");
                    boolean block = style.equals("blockhit");
                    boolean kb = style.equals("knockback");
                    boolean bridge = style.equals("bridgefight");
                    Duelist a = duelist(base + "b", 8.5D, 0.85D, block ? 0.35D : 0.0D, kb ? 0.4D : 0.1D);
                    Duelist b = duelist(base + "a", 10.5D, 0.6D, block ? 0.2D : 0.0D, kb ? 0.25D : 0.0D);
                    int y = bridge ? GROUND + 1 : GROUND;
                    Human ha = new Human(base + "a", style, l, seed++, 0.5, y, z + 0.5, -90.0F, a).client(client)
                            .frames(LOW_FPS[(i + k) % LOW_FPS.length], 0.15D);
                    Human hb = new Human(base + "b", style, l, seed++, 4.5, y, z + 0.5, 90.0F, b).client(client)
                            .frames(k % 2 == 0 ? 144 : 60, 0.03D);
                    // Knockback II can keep one of them out of reach for most of the fight: the pair must have fought.
                    ha.activity("attacks", 5, () -> ha.bot.attacksSent);
                    hb.activity("attacks", 5, () -> hb.bot.attacksSent);
                    ha.rival = hb;
                    if (bridge) {
                        ha.setup.add(String.format(Locale.ROOT, "fill -20 %d %d 25 %d %d stone", GROUND, z - 1, GROUND,
                                z + 1));
                    }
                    if (kb || block) {
                        String sword = " iron_sword 1 0" + (kb ? " {ench:[{id:19s,lvl:2s}]}" : "");
                        ha.setup.add("give " + ha.name + sword);
                        hb.setup.add("give " + hb.name + sword);
                        ha.knockbackSword = kb;
                        hb.knockbackSword = kb;
                    }
                    h.add(ha);
                    h.add(hb);
                }
                int z = row++ * 40;
                Bridger bridger = new Bridger(GROUND + 2, z, 300);
                Human hb = new Human("P" + tag(client) + "S" + l.tag.replace("ms", ""), "bridge-lowfps", l, seed++, -1.5,
                        GROUND + 3, z + 0.5, 90.0F, bridger).client(client).frames(LOW_FPS[i], 0.15D);
                hb.activity("blocks placed", 15, () -> bridger.placed);
                hb.setup.add(String.format(Locale.ROOT, "fill -3 %d %d 0 %d %d stone", GROUND + 2, z, GROUND + 2, z));
                hb.dirtStacks = 6;
                h.add(hb);
            }
            // A control: no flags on the legit bots means something only if the same client is judged when it cheats.
            int z = row++ * 40;
            Human cheat = new Human("P" + tag(client) + "Speed", "cheat-speed", PVP_LINKS[0], seed++, 0.5, GROUND,
                    z + 0.5, 0.0F, com.rajozost.anticheat.live.script.Cheats.speed(0.5D, z + 0.5D)).client(client);
            cheat.expected.add("PredictionA");
            cheat.activity("ticks", 600, () -> (int) cheat.bot.ticks);
            h.add(cheat);
        }
        return h;
    }

    private static final int[] MODERN = {ModernBot.V1_12_2, ModernBot.V1_16_5, ModernBot.V1_20_1, ModernBot.V1_21_4};

    private static String tag(int protocol) {
        return protocol == ModernBot.V1_12_2 ? "12" : protocol == ModernBot.V1_16_5 ? "16"
                : protocol == ModernBot.V1_20_1 ? "20" : protocol == ModernBot.V1_21_4 ? "21" : "8";
    }

    /**
     * Newer clients through ViaVersion on the server (scenario {@code via}): 1.12.2, 1.16.5, 1.20.1 and 1.21.4 PvP
     * pairs, a 1.21.4 player against a 1.8.9 one, walkers, sneak bridging and parkour of every release, swimming on
     * 1.12.2 (1.13+ water physics are not in the core's {@code PlayerPhysics}), straight; at 150 ms the PvP pairs and
     * the 1.16.5 and 1.21.4 bridgers and parkour runners. Two reach controls must be caught and lose hits, no legit bot
     * may ({@link RefusedHits}); two jump reset modules of 1.21.4 must be caught by the client's own keys.
     */
    static List<Human> viaHumans() {
        List<Human> h = new ArrayList<>();
        long seed = 0x5649;
        Link[] links = {LINKS[0], LINKS[2]};
        for (int i = 0; i < links.length; i++) {
            Link l = links[i];
            boolean clean = l.profile == null;
            String t = clean ? "c" : l.tag.replace("ms", "");
            int row = i * 400;
            int[][] pairs = {{MODERN[0], MODERN[0]}, {MODERN[1], MODERN[1]}, {MODERN[2], MODERN[2]},
                {MODERN[3], MODERN[3]}, {MODERN[3], 47}};
            for (int k = 0; k < pairs.length; k++) {
                int z = row + k * 30;
                String pt = k == 4 ? "21v8" : tag(pairs[k][0]);
                String an = "V" + pt + "A" + t;
                String bn = "V" + pt + "B" + t;
                Fighter a = new Fighter(bn);
                a.cps = 8.5D;
                a.cpsDrift = 1.2D;
                a.cpsMin = 5.5D;
                a.cpsMax = 13.0D;
                a.jumpChance = 0.04D;
                a.skill = nextHand();
                Fighter b = new Fighter(an);
                b.cps = 10.0D;
                b.cpsDrift = 1.5D;
                b.cpsMin = 6.5D;
                b.cpsMax = 14.0D;
                b.keepDistance = 2.7D;
                b.skill = nextHand();
                Human ha = new Human(an, "pvp", l, seed++, 0.5, GROUND, z + 0.5, -90.0F, a).client(pairs[k][0]);
                Human hb = new Human(bn, "pvp", l, seed++, 4.5, GROUND, z + 0.5, 90.0F, b).client(pairs[k][1]);
                ha.activity("attacks", 15, () -> ha.bot.attacksSent);
                hb.activity("attacks", 15, () -> hb.bot.attacksSent);
                h.add(ha);
                h.add(hb);
            }
            for (int k = 0; k < MODERN.length; k++) {
                int pr = MODERN[k];
                boolean full = clean || pr == ModernBot.V1_16_5 || pr == ModernBot.V1_21_4;
                if (!full) {
                    continue;
                }
                int bz = row + 160 + k * 20;
                Bridger bridger = new Bridger(GROUND + 2, bz, 300);
                Human hb = new Human("VBridge" + tag(pr) + t, "bridge", l, seed++, -1.5, GROUND + 3, bz + 0.5, 90.0F,
                        bridger).client(pr).activity("blocks placed", 15, () -> bridger.placed);
                hb.setup.add(String.format(Locale.ROOT, "fill -3 %d %d 0 %d %d stone", GROUND + 2, bz, GROUND + 2,
                        bz));
                hb.dirtStacks = 6;
                h.add(hb);
                int pz = bz + 10;
                Parkour parkour = new Parkour(GROUND, pz, 100, 169);
                Human hp = new Human("VParkour" + tag(pr) + t, "parkour", l, seed++, 101.5, GROUND + 1, pz + 0.5,
                        -90.0F, parkour).client(pr).activity("gap jumps landed", 8, () -> parkour.jumps);
                hp.setupX = 135.5;
                hp.setup.addAll(Parkour.course(100, 170, GROUND, pz, seed * 31L));
                h.add(hp);
            }
            if (clean) {
                int[] walkers = {MODERN[0], MODERN[1], MODERN[2], MODERN[3], 47};
                for (int k = 0; k < walkers.length; k++) {
                    int z = row + k * 25;
                    Walker w = new Walker(-60.5, z + 0.5, 8);
                    Human hw = new Human("VWalk" + tag(walkers[k]) + t, "walk", l, seed++, -60.5, GROUND, z + 0.5,
                            0.0F, w).client(walkers[k]);
                    hw.activity("ticks", 600, () -> (int) hw.bot.ticks);
                    h.add(hw);
                }
                // Players who die: a new player entity, its first packets and (1.21.2+) ViaVersion's own teleport.
                for (int k = 0; k < MODERN.length; k++) {
                    int z = row + 140 + k * 25;
                    Walker w = new Walker(-60.5, z + 0.5, 8);
                    Human hd = new Human("VDie" + tag(MODERN[k]) + t, "walk-die", l, seed++, -60.5, GROUND, z + 0.5,
                            0.0F, w).client(MODERN[k]);
                    hd.killed = true;
                    hd.activity("respawn packets", 4, () -> hd.bot.respawns);
                    hd.setup.add(String.format(Locale.ROOT, "spawnpoint %s %d %d %d", hd.name, -61, GROUND, z));
                    h.add(hd);
                }
                // Swimming: 1.12.2 (water physics as 1.8 up to 1.12).
                int poolZ = row + 260;
                Swimmer swimmer = new Swimmer(-70, poolZ, -61, poolZ + 5);
                Human sw = new Human("VSwim12" + t, "swim", l, seed++, -72.5, GROUND, poolZ + 2.5, -90.0F, swimmer)
                        .client(ModernBot.V1_12_2).activity("ticks in water", 200, () -> swimmer.waterTicks);
                sw.setup.add(Swimmer.pool(-70, poolZ, -61, poolZ + 5, GROUND - 1));
                h.add(sw);
                // Controls: a reach cheat of 1.12.2 and 1.21.4 must be caught (so the checks do judge them).
                int[] rel = {ModernBot.V1_12_2, ModernBot.V1_21_4};
                for (int k = 0; k < rel.length; k++) {
                    int z = row + 300 + k * 30;
                    String dn = "VDummy" + tag(rel[k]);
                    Human c = new Human("VReach" + tag(rel[k]), "cheat-reach", l, seed++, 0.5, GROUND, z + 0.5,
                            -90.0F, com.rajozost.anticheat.live.script.Cheats.reach(dn)).client(rel[k]);
                    c.expected.addAll(Arrays.asList("ReachA", "ReachB", "HitboxA", "HitboxB"));
                    c.activity("attacks", 10, () -> c.bot.attacksSent);
                    Human d = new Human(dn, "dummy", l, seed++, 4.5, GROUND, z + 0.5, 90.0F,
                            new com.rajozost.anticheat.live.script.Dummy()).client(rel[k]);
                    d.activity("ticks", 600, () -> (int) d.bot.ticks);
                    h.add(c);
                    h.add(d);
                }
                // Jump reset modules of a 1.21.4 client, whose keys Cryon reads in front of ViaVersion.
                for (int k = 0; k < 2; k++) {
                    int z = row + 352 + k * 22;
                    String cn = k == 0 ? "VJumpKey21" : "VJumpCall21";
                    String on = cn + "Foe";
                    Human c = new Human(cn, "cheat-jumpreset", l, seed++, 0.5, GROUND, z + 0.5, -90.0F,
                            com.rajozost.anticheat.live.script.Cheats.jumpReset(on, k == 0)).client(ModernBot.V1_21_4);
                    c.expected.add(k == 0 ? "VelocityI" : "JumpB");
                    c.activity("knockbacks", 30, () -> c.bot.knockbacks);
                    // A hand: Fighter's own aim has a top speed, which AimH finds in a long fight.
                    Fighter foe = new Fighter(cn);
                    foe.skill = nextHand();
                    Human o = new Human(on, "pvp", l, seed++, 4.5, GROUND, z + 0.5, 90.0F, foe);
                    o.activity("attacks", 15, () -> o.bot.attacksSent);
                    h.add(c);
                    h.add(o);
                }
            }
        }
        return h;
    }

    /**
     * Legit 1.8.9 players who jump while the console sets and removes blocks over them (scenario {@code arena}): four
     * blocks, then 10,000 each, which the server sends as whole sections after a stall. No Bukkit event tells of them.
     */
    static List<Human> arena() {
        List<Human> h = new ArrayList<>();
        long seed = 0x415245;
        for (int i = 0; i < 40; i++) {
            int z = i * 40;
            Human x = new Human("Arena" + i, "jump", PVP_LINKS[i % PVP_LINKS.length], seed++, -1.5, GROUND, z + 0.5,
                    90.0F, new com.rajozost.anticheat.live.script.Dummy() {
                        @Override
                        public void tick(Bot b) {
                            b.jump = true;
                        }
                    });
            x.activity("ticks", 400, () -> (int) x.bot.ticks);
            String few = "fill -3 " + (GROUND + 2) + " " + z + " 0 " + (GROUND + 2) + " " + z;
            String many = "fill -10 " + (GROUND + 2) + " " + (z - 8) + " 8 " + (GROUND + 32) + " " + (z + 8);
            // The large ones two seconds apart: the server is back at its pace when the next comes.
            x.everySecond.addAll(Arrays.asList(many + " stone", "", many + " air", "", many + " stone", "",
                    many + " air", few + " stone", few + " air"));
            h.add(x);
        }
        return h;
    }

    @Test
    void live() throws Exception {
        String scenario = System.getProperty("live.scenario");
        if ("humans".equals(scenario)) {
            run(humans(), false, "humans", "live-humans-report.md",
                    "Menneskelige bots (syntetisk legit-corpus, rigtig Paper 1.8.8, ");
        } else if ("pvp".equals(scenario)) {
            run(pvp(47), false, "pvp", "live-pvp-report.md",
                    "1.8.9-PvP: combos, knockback, blockhit og bridging (syntetisk legit-corpus, Paper 1.8.8, ");
        } else if ("rough".equals(scenario)) {
            run(RoughRoster.of(Long.getLong("live.humans.seed", 0L), System.getProperty("live.rough.ways", "")), false,
                    "rough", "live-rough-report.md",
                    "Honest 1.8.9 players on bad lines and slow computers (Paper 1.8.8, ");
        } else if ("arena".equals(scenario)) {
            run(arena(), false, "arena", "live-arena-report.md",
                    "Blocks set and removed by commands over players who jump (Paper 1.8.8, ");
        } else if ("viapvp".equals(scenario)) {
            run(pvp(MODERN), true, "viapvp", "live-viapvp-report.md",
                    "PvP på 1.12.2-1.21.4 gennem ViaVersion 5.13.1 (syntetisk legit-corpus, Paper 1.8.8, ");
        } else if ("versions".equals(scenario)) {
            run(VersionRoster.humans(), true, "versions", "live-versions-report.md",
                    "1.7.10 through ViaRewind, 1.12.2-1.21.4 through ViaVersion: mobs, digging, chests, teleports ("
                            + "Paper 1.8.8, ");
        } else if ("via".equals(scenario)) {
            run(viaHumans(), true, "via", "live-via-report.md",
                    "1.12.2- og 1.21.4-bots gennem ViaVersion 5.13.1 (syntetisk legit-corpus, Paper 1.8.8, ");
        }
    }

    private void run(List<Human> humans, boolean via, String outName, String reportName, String title)
            throws Exception {
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        String testJava = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        // ViaVersion 5 needs Java 17+: the via scenario runs the server on live.java17 (default: the test JVM).
        Path java = Paths.get(via ? System.getProperty("live.java17", testJava)
                : System.getProperty("live.java", testJava));
        Path plugin = Paths.get(System.getProperty("live.plugin"));
        long seconds = Long.getLong("live.humans.seconds", 120L);
        String only = System.getProperty("live.only");
        if (only != null && !only.isEmpty()) {
            List<String> names = Arrays.asList(only.split(","));
            humans.removeIf(x -> !names.contains(x.name));
        }
        List<String> problems = new ArrayList<>();
        StringBuilder report = new StringBuilder();
        StringBuilder starts = new StringBuilder();
        Path out = dir.resolve(outName);
        boolean rough = "rough".equals(outName);
        long seed = Long.getLong("live.humans.seed", 0L);
        List<String> tcp = new ArrayList<>();
        for (Human x : humans) {
            tcp.add(x.link.tcp);
        }
        try (TcpLines lines = rough ? new TcpLines(out.resolve("lines"), Paths.get("tools", "lines.c"), tcp,
                seed) : null;
             TestServer server = new TestServer(out.resolve("server"), cache, java, plugin)) {
            if (rough) {
                server.at(TcpLines.SERVER, lines.onServer());
            }
            String helper = System.getProperty("live.helper");
            if (helper != null) {
                server.helper(Paths.get(helper));
            }
            if (via) {
                server.via(cache);
            }
            boolean versions = "versions".equals(outName);
            if (versions) {
                server.rewind(cache);
                server.mobs();
            }
            server.start(null);
            if (versions) {
                // Peaceful has no slimes and zombies; by day the zombies burn.
                server.command("difficulty 1");
                server.command("gamerule doMobSpawning false");
                server.command("gamerule doDaylightCycle false");
                server.command("time set 14000");
            }
            for (Human x : humans) {
                server.command("ac trace " + x.name);
            }
            for (Human x : humans) {
                x.bot = x.client();
                for (Human other : humans) {
                    x.bot.knowPlayer(other.name);
                }
                for (int k = 0; k < x.dirtStacks; k++) {
                    x.setup.add("give " + x.name + " dirt 64");
                }
                x.bot.sensitivity = 0.3F + (float) x.bot.random.nextInt(9) * 0.05F;
                x.bot.fps = FPS[x.bot.random.nextInt(FPS.length)];
                if (x.fps > 0) {
                    x.bot.fps = x.fps;
                }
                x.bot.hitchPerSecond = x.hitches;
                x.bot.carrySubCounts = true;
                x.bot.knockbackSword = x.knockbackSword;
                x.bot.computer = x.computer;
                connect(x, rough ? TcpLines.address(humans.indexOf(x)) : null, server.port);
                Thread.sleep(120);
            }
            waitUntil(() -> humans.stream().allMatch(x -> x.bot.spawned || !x.bot.connected()), 60);
            problems.addAll(new Starts(server, humans, starts).place());
            for (Human x : humans) {
                for (String command : x.atStart) {
                    server.command(command);
                }
            }
            for (Human x : humans) {
                x.bot.go = true;
            }
            ServerStops stops = rough ? ServerStops.start(out.resolve("server"), seed) : null;
            boolean debug = Boolean.getBoolean("live.humans.debug");
            for (long s = 0; s < seconds; s++) {
                // Not a whole number of server ticks: the commands come at every place in the drains' rhythm.
                Thread.sleep(1000L + (System.nanoTime() >>> 10) % 67);
                for (Human x : humans) {
                    x.track();
                    String command = x.everySecond.isEmpty() ? ""
                            : x.everySecond.get((int) (s % x.everySecond.size()));
                    if (!command.isEmpty()) {
                        server.command(command);
                    }
                }
                if (s % KILL_SECONDS == KILL_SECONDS - 1 && s + 8 < seconds) {
                    for (Human x : humans) {
                        if (x.killed) {
                            server.command("kill " + x.name);
                        }
                    }
                }
                if (debug && s % 5 == 0) {
                    for (Human x : humans) {
                        System.out.printf(Locale.ROOT, "[%3ds] %s %.2f %.2f %.2f ground=%s water=%s %s=%d%n", s, x.name,
                                x.bot.p.x, x.bot.p.y, x.bot.p.z, x.bot.p.onGround, x.bot.p.inWater, x.activity,
                                x.activityCount.getAsInt());
                        if (Boolean.getBoolean("live.humans.blocks")) {
                            StringBuilder sb = new StringBuilder("      blocks");
                            int bx = Bot.floor(x.bot.p.x), bz = Bot.floor(x.bot.p.z);
                            for (int dx = -2; dx <= 2; dx++) {
                                sb.append(' ').append(bx + dx).append(':');
                                for (int dy = 2; dy <= 6; dy++) {
                                    sb.append(x.bot.world.state(bx + dx, dy, bz)).append(',');
                                }
                            }
                            System.out.println(sb);
                        }
                    }
                }
            }
            if (stops != null) {
                report.append(stops.end()).append("\n\n");
            }
            for (Human x : humans) {
                x.bot.go = false;
            }
            Thread.sleep(2000);
            if (via) {
                problems.addAll(BlockCheckCounts.unjudged(humans, BlockCheckCounts.read(server, humans), seconds,
                        report));
                problems.addAll(RefusedHits.problems(server, humans));
            }
            if ("pvp".equals(outName)) {
                problems.addAll(HeldHits.problemsOf(server, humans, report));
            }
            if (rough) {
                problems.addAll(HonestCost.problems(server, humans, report));
            }
            for (Human x : humans) {
                if (x.bot.disconnectReason != null) {
                    problems.add(x.name + " lost its connection: " + x.bot.disconnectReason);
                }
                x.bot.disconnect();
            }
            Thread.sleep(3000);
            server.close();
            for (String e : LiveServerTest.pluginErrors(server.output(0))) {
                problems.add("server log: " + e);
            }
            Violations v = Violations.read(server.dataFolder().resolve("violations.log"));
            Path corpus = out.resolve("corpus");
            Files.createDirectories(corpus);
            StringBuilder manifest = new StringBuilder(
                    "file\tbehaviour\tclient\tlink\trtt_ms\tjitter_ms\tloss_pct\tseed\tfps\tsensitivity\tseconds"
                            + "\tactivity\tfailures\tconfirmed\n");
            StringBuilder windows = new StringBuilder();
            report.append("## ").append(title).append(humans.size())
                    .append(" bots, ").append(seconds).append(" s)\n\n");
            report.append("| Bot | Klient | Adfærd | Link | FPS | Aktivitet | Fejl (ubekræftet) | Bekræftet | Resultat |\n")
                    .append("|---|---|---|---|---|---|---|---|---|\n");
            for (Human x : humans) {
                int confirmed = 0;
                Map<String, Integer> all = v.byCheck(x.name);
                StringBuilder conf = new StringBuilder();
                for (Violations.Entry e : v.of(x.name)) {
                    if (e.confirmed) {
                        confirmed++;
                        if (conf.indexOf(e.check) < 0) {
                            conf.append(conf.length() == 0 ? "" : ", ").append(e.check);
                        }
                    }
                }
                String result = "OK";
                if (!x.expected.isEmpty()) {
                    boolean caught = false;
                    for (String c : x.expected) {
                        caught |= conf.indexOf(c) >= 0;
                    }
                    result = caught ? "OK (snyd fanget)" : "FEJL: snyd ikke fanget";
                    if (!caught) {
                        problems.add(x.name + " (control cheat) was not caught by " + x.expected + "; flags: " + all
                                + "; " + x.where());
                    }
                } else if (confirmed > 0) {
                    problems.add(x.name + " (legit, " + x.behaviour + ", " + x.link.tag + ") confirmed: " + conf);
                    result = "FEJL: bekræftet flag";
                }
                int n = x.activityCount.getAsInt();
                if (n < x.activityMin) {
                    problems.add(x.name + " did too little: " + n + " " + x.activity + " (at least " + x.activityMin
                            + "), " + x.where());
                    result = "FEJL: for lidt aktivitet";
                }
                if (x.rival != null && n + x.rival.activityCount.getAsInt() < PAIR_ATTACKS) {
                    problems.add(x.name + " and " + x.rival.name + " did too little: "
                            + (n + x.rival.activityCount.getAsInt()) + " attacks (at least " + PAIR_ATTACKS + ")");
                    result = "FEJL: for lidt aktivitet";
                }
                String file = String.format(Locale.ROOT, "synthetic-legit_%s_%s_%s_s%d.actrace", x.clientName(),
                        x.behaviour, x.link.tag, x.seed);
                Path trace = x.expected.isEmpty() ? findTrace(server.dataFolder().resolve("traces"), x.name) : null;
                if (!x.expected.isEmpty()) {
                    file = "-"; // control cheats are not part of the legit corpus
                } else if (trace != null) {
                    Files.copy(trace, corpus.resolve(file), StandardCopyOption.REPLACE_EXISTING);
                    if (confirmed > 0) {
                        windows.append("\n").append(x.name).append(":\n")
                                .append(String.join("\n", FlagWindow.of(trace, true))).append('\n');
                    }
                    if (rough && problems.stream().anyMatch(p -> HonestCost.refusedHit(p, x))) {
                        windows.append("\n").append(x.name).append(":\n")
                                .append(String.join("\n", RefusedWindow.of(trace))).append('\n');
                    }
                } else {
                    problems.add(x.name + ": no trace written");
                    file = "-";
                }
                manifest.append(file).append('\t').append(x.behaviour).append('\t').append(x.clientName()).append('\t').append(x.link.tag)
                        .append('\t').append(x.link.columns())
                        .append('\t').append(x.seed).append('\t').append(x.bot.fps)
                        .append('\t').append(String.format(Locale.ROOT, "%.2f", x.bot.sensitivity))
                        .append('\t').append(seconds).append('\t').append(n).append(' ').append(x.activity)
                        .append('\t').append(all.isEmpty() ? "-" : all.toString().replaceAll("[{} ]", ""))
                        .append('\t').append(confirmed).append('\n');
                report.append("| ").append(x.name).append(" | ").append(x.clientName()).append(" | ")
                        .append(x.behaviour).append(" | ")
                        .append(x.link.describe()).append(" | ").append(x.bot.fps).append(' ').append(x.machine).append(" | ").append(n).append(' ')
                        .append(x.activity).append(" | ").append(all.isEmpty() ? "-" : all.toString()
                                .replaceAll("[{}]", "")).append(" | ").append(conf.length() == 0 ? "-" : conf)
                        .append(" | ").append(result).append(" |\n");
            }
            Files.write(corpus.resolve("manifest.tsv"), manifest.toString().getBytes(StandardCharsets.UTF_8));
            if (starts.length() > 0) {
                report.append("\n### Bots placeret igen før start\n\n").append(starts);
            }
            if (!problems.isEmpty()) {
                report.append("\n### Problemer\n\n");
                for (String p : problems) {
                    report.append("- ").append(p.replace("|", "\\|")).append('\n');
                }
            }
            if (windows.length() > 0) {
                report.append("\n### Omkring flagene og de afviste slag\n\n```").append(windows).append("```\n");
            }
            report.append("\nTraces: artifact `live-test-build<run>`, `").append(outName).append("/corpus/` (manifest.tsv). Alle bots er")
                    .append(" syntetiske (scriptede klienter), ingen rigtige spillere.\n");
            report.append("\n<details><summary>violations.log</summary>\n\n```\n");
            for (Violations.Entry e : v.entries) {
                report.append(e.line).append('\n');
            }
            report.append("```\n</details>\n");
            if (via) {
                for (Human x : humans) {
                    if (x.bot instanceof ModernBot && x.protocol == ModernBot.V1_21_4) {
                        report.append("\n").append(x.name).append(" attributes (1.21.4 registry id = base): ")
                                .append(((ModernBot) x.bot).attributeBases).append('\n');
                        break;
                    }
                }
            }
            Files.write(dir.resolve(reportName), report.toString().getBytes(StandardCharsets.UTF_8));
            System.out.println(report);
        } finally {
            for (Human x : humans) {
                if (x.bot != null) {
                    x.bot.disconnect();
                }
                if (x.proxy != null) {
                    x.proxy.close();
                }
            }
        }
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    /** Straight to the server or through a {@link LagProxy}; {@code from}: its own address on {@link TcpLines}. */
    private static void connect(Human x, InetAddress from, int port) throws IOException {
        String host = from == null ? "127.0.0.1" : TcpLines.SERVER;
        if (x.link.profile == null) {
            x.bot.from = from;
            x.bot.connect(host, port);
            return;
        }
        x.proxy = new LagProxy(new InetSocketAddress(host, port), from, x.link.profile,
                x.seed * 7919L + x.name.hashCode());
        x.bot.connect("127.0.0.1", x.proxy.port);
    }

    /** The bot's trace: {@code <nr>_<player>-<time>.actrace}, the newest if there are several. */
    static Path findTrace(Path traces, String player) throws IOException {
        if (!Files.isDirectory(traces)) {
            return null;
        }
        Path best = null;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(traces, "*_" + player + "-*.actrace")) {
            for (Path p : ds) {
                if (best == null || Files.getLastModifiedTime(p).compareTo(Files.getLastModifiedTime(best)) > 0) {
                    best = p;
                }
            }
        }
        return best;
    }

    private static void waitUntil(LiveServerTest.Check c, int seconds) throws InterruptedException, IOException {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        while (!c.ok()) {
            if (System.nanoTime() > end) {
                throw new IOException("timed out");
            }
            Thread.sleep(100);
        }
    }
}
