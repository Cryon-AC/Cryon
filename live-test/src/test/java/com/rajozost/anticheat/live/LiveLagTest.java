package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.LagProxy;
import com.rajozost.anticheat.live.script.Builder;
import com.rajozost.anticheat.live.script.Cheats;
import com.rajozost.anticheat.live.script.Dummy;
import com.rajozost.anticheat.live.script.Fighter;
import com.rajozost.anticheat.live.script.Runner;
import com.rajozost.anticheat.live.script.Walker;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Setbacks under lag (#78, docs/LIVE-TEST.md): the same real Paper 1.8.8 server, plugin and 1.8.9 bots as
 * {@link LiveServerTest}, but every bot plays through a {@link LagProxy}: 100, 200 or 300 ms round trip, jitter, and
 * 2 % of reads held for a retransmission (200-400 ms, then a burst). Legit bots (walk, sprint, jump, sneak, inventory,
 * fight with knockback both ways, build) must never be set back, neither during the setup nor once they play, get no
 * {@code S08} while playing except the server's own logged corrections ("moved wrongly"), and no flag of a check that
 * sets back by default ({@link #SETBACK_CHECKS}). Each movement cheat runs at 300 ms (and Speed at all three) on a
 * course that a legit twin with the same lag and seed runs too: with its setbacks it must end no farther ahead than
 * the twin (or, Phase, on its side of the wall; Velocity, pushed at least half as far as the twin). No setback loops:
 * once the cheats stop, after 2.5 s to settle, no legit bot gets a setback or teleport in the next 5 s and no cheat
 * more than one ({@link #loop}). Positions are
 * the server's (LiveHelper {@code livepos}), setbacks the plugin's ({@code /ac info}) and the bot's own count of
 * {@code S08}. Known gaps with their own issue ({@link #KNOWN}) are reported, not failed. Report:
 * {@code live-test/build/live/live-lag-report.md}. Runs with {@code -Dlive.scenario=lag} (its own CI step);
 * {@code -Dlive.scenario=vialag} plays {@link #viaRoles} the same way (report {@code live-vialag-report.md}).
 */
class LiveLagTest {

    static final LagProxy.Profile[] PROFILES = {
        new LagProxy.Profile("100 ms", 50, 10, 2.0D),
        new LagProxy.Profile("200 ms", 100, 20, 2.0D),
        new LagProxy.Profile("300 ms", 150, 30, 2.0D),
    };

    /** An answer takes longer than {@code SetbackTarget.SETBACK_HOLD_TICKS} (2 s). */
    static final LagProxy.Profile SLOW = new LagProxy.Profile("3 s", 1500, 100, 2.0D);
    private static final int SLOW_WALLS = 3;

    /**
     * The checks that set back with the default config: {@code Punishments.kind} SETBACK, minus those that do not
     * mitigate by default ({@code Rule.mitigates}). A flag of any
     * other check on a legit bot is listed in the table; {@code LiveServerTest} judges those without lag.
     */
    static final Pattern SETBACK_CHECKS = Pattern.compile(
            "TimerA|Phase[A-D]|PredictionA|Blink[BD-F]");

    /**
     * Known gaps, each open in its own issue: shown in the report, not failing the run. Remove an entry as soon as its
     * fix is merged. Each one is narrow: a bot, the problem's exact wording and, for a legit false positive, the
     * failures behind it (see {@link #known}).
     */
    static final class Known {
        final Pattern bot;
        final Pattern problem;
        final String why;

        Known(String bot, String problem, String why) {
            this.bot = Pattern.compile(bot);
            this.problem = Pattern.compile(problem);
            this.why = why;
        }
    }

    static final List<Known> KNOWN = Arrays.asList(
            new Known("LagVelocity6", "pushed [0-9.]+ per hit, its legit twin [0-9.]+"
                    + "|the server held it at y [0-9.]+, its twin at most [0-9.]+",
                    "#172: each is hit by its own fighter at its own times, so neither the way per hit (2.38-2.49"
                            + " against a twin's 2.46-2.96 between runs) nor the arcs (up to 0.08 above its highest"
                            + " point seen) are the anti-knockback bot's; LagVeloFixed6, with the same pushes at the"
                            + " same ticks, is judged on its setbacks"));

    /**
     * The fighter pair against its twin: the horizontal way the server held it per knockback taken, at least this share
     * of the twin's. Known (KNOWN): each is hit by its own fighter. The net way is no measure: the fighters stand where
     * they happen to (the twin alone 25-106 blocks between runs), and the fixed pair turns every 6 pushes (a small
     * difference of large ones).
     */
    static final double PUSH_PER_HIT = 0.70D;

    /**
     * The fixed pair, judged on what its setbacks do. A target is placed at most once a round trip, and only after a
     * failure, so how many of the pushes get one is the line's luck (62-84 % over 11 runs at 300 ms), and the way per
     * push follows that number alone (69-95 % of the twin's): both are too loose together to say whether the targets are
     * right. So the two are judged apart: at least this share of the pushes brings a setback, and
     */
    static final double SETBACKS_PER_PUSH = 0.50D;
    /**
     * each setback moves it at least this share of the twin's way per push (106-119 % in the same runs: a target covers
     * its push and part of the next). A target that does not follow the push (one tick of it per round trip, the first
     * #172: 18-47 % of the way per push offline) stays under 80 %.
     */
    static final double WAY_PER_SETBACK = 0.90D;
    /**
     * What one push of {@link #FIXED_VELOCITY} lifts a player: 0.36, then (v - 0.08) x 0.98 a tick. The highest point of
     * a run says little: it depends on how many pushes the jitter lets land in the air ({@link #HIGHEST_TWIN}), so it is
     * held against the highest of all the legit twins on that schedule ({@link #highest}) and may be one push above it.
     * That its setbacks lift it no more than the knockback would is judged on the mean rise per push (0.22-0.31 against
     * the twin's 0.41-0.46).
     */
    static final double ONE_PUSH_RISE = 0.961D;
    /**
     * The highest a legit twin on the fixed schedule got in any run: 6.47 to 8.67 over 107 of them (71 runs with the one
     * on 1.8.9, 9 with the four on newer clients). One twin alone is no limit: it is more than a push above the twin of
     * another run in 5 % of all pairs of runs.
     */
    static final double HIGHEST_TWIN = 8.67D;

    private static final int GROUND = 4;

    /**
     * The fixed knockback schedule ({@link Lagged#fixedKnockback}, LiveHelper {@code livekb}): the velocity of a punch
     * (0.4 away, 0.36 up: the server's motY/2 + 0.4 with a player's -0.0784), the gaps in ticks between the pushes (10
     * lands each arc first, 8 and 9 hit it on the way down, as a fighter's combo does), and the direction turned after
     * every 6 pushes so the pair stays near its chunks.
     */
    static final String FIXED_GAPS = "10,10,8,8,12,10,9,14";
    static final int FIXED_FLIP = 6;
    static final String FIXED_VELOCITY = "0.4 0.36 0";

    /** The legit bots' violation lines the report shows (they are few: a handful a run). */
    private static final int LEGIT_LINES_SHOWN = 60;

    /** How a cheat is judged against its course. */
    enum Measure { NONE, AHEAD, WALL, PUSHED }

    static final class Lagged {
        final String name;
        final boolean legit;
        final double x;
        final double z;
        final float yaw;
        final Bot.Script script;
        final LagProxy.Profile profile;
        final Set<String> expected = new LinkedHashSet<>();
        final List<String> setup = new ArrayList<>();
        long seed;
        Measure measure = Measure.NONE;
        /** The legit twin this cheat is compared with (same course, lag and seed). */
        String twin;
        /** Has a sword at go; {@link #lateSword}: gets it while it already holds the use key. */
        boolean sword;
        boolean lateSword;
        /** Phase: the wall's x. */
        int wallX;
        Bot bot;
        /** Client protocol: 47 (1.8.9, {@link Bot}) or a {@link ModernBot} release through ViaVersion. */
        int protocol = 47;
        /** Stacks of dirt; a newer client holds them from the start (it does not read slots). */
        int dirtStacks;
        LagProxy proxy;
        int s08AtGo;
        int s08Settled;
        int s08End;
        int keptLookAtGo;
        int keptLookEnd;
        int setbacksSettled = -1;
        int setbacksEnd = -1;
        /** Setbacks before go (the setup: joining, the far teleport to the course). */
        int setbacksAtGo = -1;
        /** The server's own corrections while playing ("moved wrongly", "moved too quickly"): S08 that are not ours. */
        int corrections;
        /** {@code /ac info}'s account of the requested setbacks at the end (requested, why some were not sent). */
        String setbackOutcomes = "?";
        /**
         * Server-side end position and highest y since go, then the knockback it took: hits, horizontal path, mean and
         * highest rise per hit (LiveHelper; NaN if the helper did not say).
         */
        double[] server;
        /** Where the bot itself stood then: a setback that did not reach it as sent leaves the two apart. */
        double[] clientEnd;
        /** Gets the same server velocity as the other such roles on a fixed schedule ({@code livekb}), not a hitter. */
        boolean fixedKnockback;

        Lagged(String name, boolean legit, double x, double z, float yaw, Bot.Script script, LagProxy.Profile profile,
                String... checks) {
            if (name.length() > 16) {
                // The server closes a login with a longer name before it answers (an EOF at the bot's login).
                throw new IllegalArgumentException("a player name has at most 16 characters: " + name);
            }
            this.name = name;
            this.legit = legit;
            this.x = x;
            this.z = z;
            this.yaw = yaw;
            this.script = script;
            this.profile = profile;
            expected.addAll(Arrays.asList(checks));
        }

        Lagged client(int p) {
            protocol = p;
            return this;
        }

        Lagged give(String item, int n) {
            setup.add("give " + name + " " + item + " " + n);
            return this;
        }
    }

    static List<Lagged> roles() {
        List<Lagged> r = new ArrayList<>();
        // ---- legit under every profile, each profile in its own row (z), 100 blocks apart ----
        for (int i = 0; i < PROFILES.length; i++) {
            LagProxy.Profile p = PROFILES[i];
            int n = 2 * (i + 1);
            double z = -1000.5 - 100.0D * i;
            r.add(new Lagged("LagWalker" + n, true, 0.5, z, 0.0F, new Walker(0.5, z, 9), p));
            r.add(new Lagged("LagFighter" + n, true, 100.5, z, -90.0F, new Fighter("LagTarget" + n), p));
            Walker target = new Walker(103.5, z, 3);
            target.inventory = false;
            r.add(new Lagged("LagTarget" + n, true, 103.5, z, 90.0F, target, p));
            r.add(new Lagged("LagBuilder" + n, true, 200.5, z, 0.0F, new Builder(200.5, z), p).give("dirt", 64));
        }
        // ---- courses: a cheat and its legit twin, same lag and seed, in lanes 100 blocks apart along +x ----
        long seed = 0x1A6;
        int lane = 0;
        for (int i = 0; i < PROFILES.length; i++) {
            Runner cheat = new Runner(0);
            cheat.speed = 1.3D;
            lane = course(r, "LagSpeed" + 2 * (i + 1), "LagRunTwin" + 2 * (i + 1), cheat, new Runner(0),
                    PROFILES[i], seed++, lane, "PredictionA");
        }
        LagProxy.Profile worst = PROFILES[PROFILES.length - 1];
        Runner timer = new Runner(0);
        timer.timer = 1.05D;
        lane = course(r, "LagTimer6", "LagTimerTwin6", timer, new Runner(0), worst, seed++, lane, "TimerA", "TimerB");
        Runner noSlow = new Runner(0);
        noSlow.block = true;
        noSlow.noSlow = true;
        Runner blocking = new Runner(0);
        blocking.block = true;
        lane = course(r, "LagNoSlow6", "LagBlockTwin6", noSlow, blocking, worst, seed++, lane,
                "PredictionA");
        Runner glide = new Runner(0);
        glide.jumpEvery = 15;
        glide.glide = true;
        Runner jumper = new Runner(0);
        jumper.jumpEvery = 15;
        lane = course(r, "LagGlide6", "LagJumpTwin6", glide, jumper, worst, seed++, lane,
                "PredictionA", "GroundSpoofA", "GroundSpoofB");
        for (int k = 1; k <= LATE_SWORDS; k++) {
            lane = course(r, "LagNoSlowLate" + k, "LagLateTwin" + k, noSlow, blocking, worst, seed++, lane,
                    "PredictionA");
        }
        for (Lagged l : r) {
            l.lateSword = l.name.startsWith("LagNoSlowLate") || l.name.startsWith("LagLateTwin");
            l.sword = l.name.equals("LagNoSlow6") || l.name.equals("LagBlockTwin6");
            if (l.sword) {
                l.give("iron_sword", 1);
            }
        }
        // ---- Phase through a 1-block wall at 300 ms: never stands on the other side ----
        r.add(phase("LagPhase6", 0, worst, seed++));
        // ---- the same where an answer takes longer than PredictionA holds its target (#486) ----
        for (int k = 1; k <= SLOW_WALLS; k++) {
            r.add(phase("LagPhaseSlow" + k, 100 * k, SLOW, 486L + k));
        }
        // ---- anti-knockback at 300 ms against a legit target with the same hitter ----
        Lagged velo = new Lagged("LagVelocity6", false, 3103.5, 0.5, 90.0F, Cheats.velocity(), worst,
                "PredictionA");
        velo.measure = Measure.PUSHED;
        velo.twin = "LagVeloTwin6";
        velo.seed = seed;
        r.add(velo);
        Lagged veloHitter = new Lagged("LagVeloHitter6", true, 3100.5, 0.5, -90.0F, new Fighter("LagVelocity6"), worst);
        veloHitter.seed = seed + 1;
        r.add(veloHitter);
        Lagged veloTwin = new Lagged("LagVeloTwin6", true, 3103.5, 100.5, 90.0F, new Dummy(), worst);
        veloTwin.seed = seed;
        r.add(veloTwin);
        Lagged twinHitter = new Lagged("LagTwinHitter6", true, 3100.5, 100.5, -90.0F, new Fighter("LagVeloTwin6"),
                worst);
        twinHitter.seed = seed + 1;
        r.add(twinHitter);
        // ---- the same at 300 ms, but the server sends both the same velocity on a fixed schedule (#235): hit the
        // same way, whatever a hitter would do, so the push and the height compare one to one ----
        Lagged fixed = new Lagged("LagVeloFixed6", false, 3300.5, 300.5, 90.0F, Cheats.velocity(), worst,
                "PredictionA");
        fixed.measure = Measure.PUSHED;
        fixed.twin = "LagFixedTwin6";
        fixed.seed = seed + 2;
        fixed.fixedKnockback = true;
        r.add(fixed);
        Lagged fixedTwin = new Lagged("LagFixedTwin6", true, 3300.5, 400.5, 90.0F, new Dummy(), worst);
        fixedTwin.seed = seed + 2;
        fixedTwin.fixedKnockback = true;
        r.add(fixedTwin);
        return r;
    }

    /**
     * 1.9+ clients through ViaVersion (scenario {@code vialag}): each release's walker, fighter pair and builder under
     * each lag, and the movement cheats that gain way or height with their legit twins.
     */
    static List<Lagged> viaRoles() {
        List<Lagged> r = new ArrayList<>();
        int[] releases = {ModernBot.V1_12_2, ModernBot.V1_16_5, ModernBot.V1_20_1, ModernBot.V1_21_4};
        String[] tags = {"12", "16", "20", "21"};
        long seed = 0x1F9;
        int lane = 0;
        for (int k = 0; k < releases.length; k++) {
            int from = r.size();
            for (int i = 0; i < PROFILES.length; i++) {
                LagProxy.Profile p = PROFILES[i];
                String n = tags[k] + "x" + 2 * (i + 1);
                double z = -1000.5 - 100.0D * i - 400.0D * k;
                r.add(new Lagged("ViaWalker" + n, true, 0.5, z, 0.0F, new Walker(0.5, z, 9), p));
                r.add(new Lagged("ViaFighter" + n, true, 100.5, z, -90.0F, new Fighter("ViaTarget" + n), p));
                Walker target = new Walker(103.5, z, 3);
                target.inventory = false;
                r.add(new Lagged("ViaTarget" + n, true, 103.5, z, 90.0F, target, p));
                Lagged builder = new Lagged("ViaBuilder" + n, true, 200.5, z, 0.0F, new Builder(200.5, z), p);
                builder.dirtStacks = 1;
                r.add(builder);
            }
            LagProxy.Profile worst = PROFILES[PROFILES.length - 1];
            Runner speed = new Runner(0);
            speed.speed = 1.3D;
            lane = course(r, "ViaSpeed" + tags[k], "ViaRunTwin" + tags[k], speed, new Runner(0),
                    PROFILES[k % PROFILES.length], seed++, lane, "PredictionA");
            Runner glide = new Runner(0);
            glide.jumpEvery = 15;
            glide.glide = true;
            Runner jumper = new Runner(0);
            jumper.jumpEvery = 15;
            lane = course(r, "ViaGlide" + tags[k], "ViaJumpTwin" + tags[k], glide, jumper, worst, seed++, lane,
                    "PredictionA", "GroundSpoofA", "GroundSpoofB");
            Runner timer = new Runner(0);
            timer.timer = 1.05D;
            lane = course(r, "ViaTimer" + tags[k], "ViaTimerTwin" + tags[k], timer, new Runner(0), worst, seed++, lane,
                    "TimerA", "TimerB");
            double wallZ = 0.5 + 100.0D * k;
            Lagged phase = new Lagged("ViaPhase" + tags[k], false, 3000.5, wallZ, -90.0F, Cheats.phase(3003, wallZ),
                    worst, "PhaseA", "PhaseB", "PhaseC", "PhaseD", "PredictionA");
            phase.setup.add(wall(Bot.floor(wallZ)));
            phase.measure = Measure.WALL;
            phase.wallX = 3003;
            phase.seed = seed++;
            r.add(phase);
            Lagged fixed = new Lagged("ViaVelo" + tags[k], false, 3300.5, 300.5 + 200.0D * k, 90.0F, Cheats.velocity(),
                    worst, "PredictionA");
            fixed.measure = Measure.PUSHED;
            fixed.twin = "ViaVeloTwin" + tags[k];
            fixed.seed = seed;
            fixed.fixedKnockback = true;
            r.add(fixed);
            Lagged fixedTwin = new Lagged(fixed.twin, true, 3300.5, 400.5 + 200.0D * k, 90.0F, new Dummy(), worst);
            fixedTwin.seed = seed++;
            fixedTwin.fixedKnockback = true;
            r.add(fixedTwin);
            for (Lagged l : r.subList(from, r.size())) {
                l.client(releases[k]);
            }
        }
        return r;
    }

    /**
     * NoSlow bots whose sword comes while they hold the use key: the block starts right behind the slot packet, before
     * the client answered the transaction written after it.
     */
    private static final int LATE_SWORDS = Integer.getInteger("live.lateSwords", 2);

    /** A cheat on a straight +x course and its legit twin in the next lane: same profile, seed and course. */
    private static int course(List<Lagged> r, String name, String twinName, Runner cheat, Runner legit,
            LagProxy.Profile p, long seed, int lane, String... checks) {
        double cz = 2000.5 + 100.0D * lane;
        double tz = cz + 100.0D;
        Runner c = withLine(cheat, cz);
        Runner t = withLine(legit, tz);
        Lagged ch = new Lagged(name, false, 1000.5, cz, -90.0F, c, p, checks);
        ch.measure = Measure.AHEAD;
        ch.twin = twinName;
        ch.seed = seed;
        r.add(ch);
        Lagged tw = new Lagged(twinName, true, 1000.5, tz, -90.0F, t, p);
        tw.seed = seed;
        r.add(tw);
        return lane + 2;
    }

    /** The same settings on the lane's line. */
    private static Runner withLine(Runner from, double z) {
        Runner to = new Runner(z);
        to.sprint = from.sprint;
        to.jumpEvery = from.jumpEvery;
        to.block = from.block;
        to.speed = from.speed;
        to.noSlow = from.noSlow;
        to.timer = from.timer;
        to.glide = from.glide;
        return to;
    }

    /** A Phase bot in front of its own 1-block wall at x 3003. */
    private static Lagged phase(String name, int z, LagProxy.Profile line, long seed) {
        Lagged phase = new Lagged(name, false, 3000.5, z + 0.5, -90.0F, Cheats.phase(3003, z + 0.5), line,
                "PhaseA", "PhaseB", "PredictionA");
        phase.setup.add(wall(z));
        phase.measure = Measure.WALL;
        phase.wallX = 3003;
        phase.seed = seed;
        return phase;
    }

    /**
     * The wall at x 3003. On its way through and back a bot wanders along it, up to 5 blocks in a minute at 3 s: it must
     * not come round the end.
     */
    private static String wall(int z) {
        return "fill 3003 " + GROUND + " " + (z - 16) + " 3003 " + (GROUND + 2) + " " + (z + 16) + " stone";
    }

    private static final Pattern SETBACKS = Pattern.compile(
            "hits cancelled after a confirmed combat check .*setbacks (\\d+)(?: \\((.*)\\))?");
    private static final Pattern LIVEPOS = Pattern.compile(
            "LIVEPOS (\\S+) (-?[0-9.]+) (-?[0-9.]+) (-?[0-9.]+) (-?[0-9.]+)(?: (\\d+) ([0-9.]+) (-?[0-9.]+) (-?[0-9.]+)"
                    + " (-?[0-9.]+))?");

    @Test
    void lag() throws Exception {
        String scenario = System.getProperty("live.scenario");
        if ("lag".equals(scenario)) {
            run(roles(), false, "lag");
        } else if ("vialag".equals(scenario)) {
            run(viaRoles(), true, "vialag");
        }
    }

    private void run(List<Lagged> all, boolean via, String outName) throws Exception {
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        // ViaVersion 5 needs Java 17+ (LiveHumansTest).
        Path java = Paths.get(System.getProperty(via ? "live.java17" : "live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        Path plugin = Paths.get(System.getProperty("live.plugin"));
        long seconds = Long.getLong("live.lag.seconds", 60L);
        List<Lagged> roles = new ArrayList<>(all);
        String only = System.getProperty("live.only");
        if (only != null && !only.isEmpty()) {
            List<String> names = Arrays.asList(only.split(","));
            roles.removeIf(ro -> !names.contains(ro.name));
        }
        List<String> problems = new ArrayList<>();
        List<String> knownProblems = new ArrayList<>();
        List<String> late = new ArrayList<>();
        StringBuilder report = new StringBuilder();
        try (TestServer server = new TestServer(dir.resolve(outName), cache, java, plugin)) {
            String helper = System.getProperty("live.helper");
            if (helper != null) {
                server.helper(Paths.get(helper));
            }
            if (via) {
                server.via(cache);
            }
            server.start(null);
            for (Lagged role : roles) {
                server.command("ac trace " + role.name);
            }
            for (Lagged role : roles) {
                role.proxy = new LagProxy(server.port, role.profile, role.seed * 7919L + role.name.hashCode());
                long botSeed = role.seed != 0 ? role.seed : role.name.hashCode();
                role.bot = role.protocol == 47 ? new Bot(role.name, botSeed, role.script)
                        : new ModernBot(role.name, botSeed, role.script, role.protocol);
                if (via) {
                    for (Lagged other : roles) {
                        role.bot.knowPlayer(other.name);
                    }
                }
                for (int k = 0; k < role.dirtStacks; k++) {
                    role.bot.inventory[36 + k] = new int[] {3, 64, 0};
                    role.give("dirt", 64);
                }
                role.bot.sensitivity = 0.35F + (float) (role.bot.random.nextInt(6)) * 0.05F;
                role.bot.fps = Integer.getInteger("live.fps", 60);
                role.bot.connect("127.0.0.1", role.proxy.port);
                Thread.sleep(120);
            }
            waitUntil(() -> roles.stream().allMatch(ro -> ro.bot.spawned || !ro.bot.connected()), 60);
            for (Lagged role : roles) {
                server.command(String.format(Locale.ROOT, "tp %s %.2f %d %.2f %.1f 0", role.name, role.x, GROUND,
                        role.z, role.yaw));
                server.command("effect " + role.name + " 11 100000 255 true");
            }
            Thread.sleep(4000);
            for (Lagged role : roles) {
                for (String cmd : role.setup) {
                    server.command(cmd);
                }
            }
            Thread.sleep(3000);
            waitUntil(() -> roles.stream().allMatch(ro -> !ro.sword || ro.bot.hotbarSlotOf(267) >= 0
                    || !ro.bot.connected()), 20);
            for (Lagged role : roles) {
                role.setbacksAtGo = setbacks(server, role.name, new String[1]);
            }
            server.command("livepos reset");
            StringBuilder pushed = new StringBuilder();
            for (Lagged role : roles) {
                if (role.fixedKnockback) {
                    pushed.append(' ').append(role.name);
                }
            }
            if (pushed.length() > 0) {
                server.command("livekb start " + FIXED_GAPS + " " + FIXED_FLIP + " " + FIXED_VELOCITY + pushed);
            }
            server.command("ac perf reset");
            int goLine = server.lines();
            for (Lagged role : roles) {
                role.s08AtGo = role.bot.teleportsReceived;
                role.keptLookAtGo = role.bot.lookKeepingTeleports;
                role.bot.go = true;
            }
            for (Lagged role : roles) {
                if (role.lateSword) {
                    Thread.sleep(37);
                    server.command("give " + role.name + " iron_sword 1");
                }
            }
            Thread.sleep(seconds * 1000L);
            // The plugin's main-thread cost over the play time, setbacks and their block resyncs included.
            int perfFrom = server.lines();
            server.command("ac perf");
            Thread.sleep(1500);
            List<String> perf = new ArrayList<>();
            for (String line : server.output(perfFrom)) {
                if (!line.replaceAll("\u00a7.", "").contains("[Cryon] ") && !line.contains(" WARN]: ")) { // alerts and warnings of the same 1.5 s
                    perf.add(line.replaceAll("\u00a7.", "").replaceFirst("^\\[\\d\\d:\\d\\d:\\d\\d INFO\\]: ", ""));
                }
            }
            server.command("livekb stop");
            for (Lagged role : roles) {
                // Every cheat stops here, also those that are bot flags rather than script hooks.
                role.bot.go = false;
                role.bot.timerSpeed = 1.0D;
                role.bot.noSlow = false;
                role.bot.ignoreVelocity = false;
            }
            // Settle: the setbacks for the last cheating ticks are on their way; then nothing more may come.
            Thread.sleep(2500);
            for (Lagged role : roles) {
                role.s08Settled = role.bot.teleportsReceived;
                role.setbacksSettled = setbacks(server, role.name, new String[1]);
            }
            Thread.sleep(5000);
            for (Lagged role : roles) {
                role.s08End = role.bot.teleportsReceived;
                role.keptLookEnd = role.bot.lookKeepingTeleports;
                String[] outcome = new String[1];
                role.setbacksEnd = setbacks(server, role.name, outcome);
                role.setbackOutcomes = outcome[0] == null ? "?" : outcome[0];
            }
            Map<String, double[]> positions = positions(server);
            for (Lagged role : roles) {
                role.clientEnd = new double[] {role.bot.p.x, role.bot.p.y, role.bot.p.z};
            }
            List<String> played = server.output(goLine);
            for (Lagged role : roles) {
                role.server = positions.get(role.name);
                role.corrections = corrections(played, role.name);
                if (role.bot.disconnectReason != null) {
                    problems.add(role.name + " lost its connection: " + role.bot.disconnectReason);
                }
            }
            for (Lagged role : roles) {
                role.bot.disconnect();
                role.proxy.close();
            }
            Thread.sleep(2500);
            server.close();
            for (String e : LiveServerTest.pluginErrors(server.output(0))) {
                problems.add("server log: " + e);
            }
            Violations v = Violations.read(server.dataFolder().resolve("violations.log"));
            Map<String, Lagged> byName = new HashMap<>();
            for (Lagged role : roles) {
                byName.put(role.name, role);
            }
            report.append("## Live-test: setbacks under lag (rigtig Paper 1.8.8-server, ").append(roles.size())
                    .append(" bots, ").append(seconds).append(" s)\n\n");
            report.append("Profiler: ");
            for (int i = 0; i < PROFILES.length; i++) {
                report.append(i > 0 ? "; " : "").append(PROFILES[i]);
            }
            report.append(". Tab = en læsning holdt 200-400 ms (TCP-retransmission), alt bag den venter.\n\n");
            report.append("| Bot | Type | Lag | Tab | Setbacks | S08 efter start | Server-slut x y z (max y) | Mål"
                    + " | Flag |"
                    + " Resultat |\n|---|---|---|---|---|---|---|---|---|---|\n");
            for (Lagged role : roles) {
                Map<String, Integer> flags = v.byCheck(role.name);
                List<String> mine = new ArrayList<>();
                int s08 = role.s08End - role.s08AtGo;
                String loop = loop(role);
                if (loop != null) {
                    mine.add(loop);
                } else if (role.setbacksSettled != role.setbacksEnd || role.s08Settled != role.s08End) {
                    late.add(role.name + ": " + (role.setbacksEnd - role.setbacksSettled) + " setback, "
                            + (role.s08End - role.s08Settled) + " S08");
                }
                String measured = "";
                int playSetbacks = role.setbacksEnd - role.setbacksAtGo;
                if (role.legit) {
                    if (role.setbacksAtGo != 0) {
                        mine.add("legit, set back " + role.setbacksAtGo + " times before play");
                    }
                    if (playSetbacks != 0) {
                        mine.add("legit, set back " + playSetbacks + " times while playing");
                    }
                    // Every S08 while playing is a setback of ours or a correction the server logged; else unexplained.
                    int unexplained = s08 - Math.max(0, playSetbacks) - role.corrections;
                    if (unexplained > 0) {
                        mine.add("legit, teleported " + unexplained + " times while playing, neither by a setback nor"
                                + " by a logged server correction");
                    }
                    Map<String, Integer> setbackFlags = new TreeMap<>(flags);
                    setbackFlags.keySet().removeIf(c -> !SETBACK_CHECKS.matcher(c).matches());
                    if (!setbackFlags.isEmpty()) {
                        mine.add("legit, flagged by setback checks " + setbackFlags);
                    }
                } else {
                    boolean caught = false;
                    for (String c : role.expected) {
                        caught |= flags.containsKey(c);
                    }
                    if (!caught) {
                        mine.add("cheat not caught by " + role.expected + "; flags " + flags);
                    }
                    if (role.setbacksEnd <= 0) {
                        mine.add("cheat never set back");
                    }
                    if (playSetbacks > 0 && role.keptLookEnd == role.keptLookAtGo) {
                        // mitigation.setback-keep-rotation: a setback's S08 turns the view by relative 0.
                        mine.add("set back " + playSetbacks + " times, none kept the client's look");
                    }
                    Lagged twin = byName.get(role.twin);
                    measured = measure(role, twin, highest(twin, roles), mine);
                }
                double apart = apart(role);
                if (apart > APART) {
                    mine.add(String.format(Locale.ROOT, "stands %.3f from where the server has it", apart));
                }
                List<String> knownHere = new ArrayList<>();
                for (String m : mine) {
                    String why = known(role, m);
                    if (why != null) {
                        knownHere.add(m);
                        knownProblems.add(role.name + ": " + m + " (" + why + ")");
                    } else {
                        problems.add(role.name + ": " + m);
                    }
                }
                mine.removeAll(knownHere);
                double[] s = role.server;
                report.append("| ").append(role.name).append(" | ").append(role.legit ? "legit" : "cheat")
                        .append(" | ").append(role.profile.name).append(" | ").append(role.proxy.stalls())
                        .append(" | ").append(playSetbacks)
                        .append(role.setbacksAtGo > 0 ? " (+" + role.setbacksAtGo + " før start)" : "")
                        .append(" | ").append(s08).append(" (").append(role.keptLookEnd - role.keptLookAtGo)
                        .append(" uden drejning) | ")
                        .append(s == null ? "?" : String.format(Locale.ROOT, "%.1f %.2f %.1f (%.3f)", s[0], s[1], s[2],
                                s[3]))
                        .append(" | ").append(measured.isEmpty() ? "-" : measured)
                        .append(" | ").append(flags.isEmpty() ? "-" : flags.toString().replaceAll("[{}]", ""))
                        .append(" | ").append(!mine.isEmpty() ? "FEJL" : knownHere.isEmpty() ? "OK" : "kendt")
                        .append(" |\n");
            }
            if (!problems.isEmpty()) {
                report.append("\n### Problemer\n\n");
                for (String p : problems) {
                    report.append("- ").append(p.replace("|", "\\|")).append('\n');
                }
            }
            if (!knownProblems.isEmpty()) {
                report.append("\n### Kendte (eget issue, fejler ikke kørslen)\n\n");
                for (String p : knownProblems) {
                    report.append("- ").append(p.replace("|", "\\|")).append('\n');
                }
            }
            report.append("\nServerens egne korrektioner under spillet (\"moved wrongly\"/\"too quickly\", S08 der"
                    + " ikke er vores): ");
            boolean anyCorrection = false;
            for (Lagged role : roles) {
                if (role.corrections > 0) {
                    report.append(anyCorrection ? ", " : "").append(role.name).append(' ').append(role.corrections);
                    anyCorrection = true;
                }
            }
            report.append(anyCorrection ? "" : "ingen").append(".\n");
            report.append("\nÉn sen setback efter stop (ingen løkke: en løkke gentager sig; fx TimerA's buffer, der"
                    + " holder en timer-snyder bekræftet ca. et minut): ")
                    .append(late.isEmpty() ? "ingen" : String.join("; ", late)).append(".\n");
            // A legit bot's lines can only be from checks that do not set back (any other fails above). Shown whole,
            // so the run itself says whether one confirmed: the artifact is not always at hand.
            List<Violations.Entry> legitLines = new ArrayList<>();
            for (Lagged role : roles) {
                if (role.legit) {
                    legitLines.addAll(v.of(role.name));
                }
            }
            int legitConfirmed = 0;
            for (Violations.Entry e : legitLines) {
                legitConfirmed += e.confirmed ? 1 : 0;
            }
            report.append("\nFejl på legit-bots fra checks, der ikke sætter tilbage, fejler ikke denne test (de er"
                    + " listet i tabellen); `LiveServerTest` dømmer dem uden lag: ").append(legitLines.size())
                    .append(" linjer, heraf ").append(legitConfirmed).append(" bekræftede.\n");
            if (!legitLines.isEmpty()) {
                report.append("\n<details><summary>violations.log-linjer for legit-bots</summary>\n\n```\n");
                for (int i = 0; i < Math.min(LEGIT_LINES_SHOWN, legitLines.size()); i++) {
                    report.append(legitLines.get(i).line).append('\n');
                }
                report.append(legitLines.size() > LEGIT_LINES_SHOWN ? "...\n" : "").append("```\n</details>\n");
            }
            report.append("\n<details><summary>Requested setbacks per bot (/ac info)</summary>\n\n");
            for (Lagged role : roles) {
                report.append("- ").append(role.name).append(": ").append(role.setbackOutcomes).append('\n');
            }
            report.append("\n</details>\n");
            report.append("\n<details><summary>Server console: warnings and setback notes</summary>\n\n```\n");
            int shown = 0;
            for (String line : server.output(0)) {
                if (!line.replaceAll("\u00a7.", "").contains("[Cryon] ") && CONSOLE.matcher(line).find() && shown++ < 200) {
                    report.append(line.replaceAll("\u00a7.", "")).append('\n');
                }
            }
            report.append("```\n</details>\n");
            report.append("\n<details><summary>/ac perf over the play time</summary>\n\n```\n");
            for (String line : perf) {
                report.append(line).append('\n');
            }
            report.append("```\n</details>\n");
            // The whole log is in the build artifact: here it would outgrow the build summary (1 MiB a step).
            report.append("\n`violations.log` (").append(v.entries.size())
                    .append(" lines): artifact `live-test-build<run>`, `lag/plugins/Cryon/violations.log`; the"
                    + " traces of every bot beside it.\n");
            Files.write(dir.resolve("live-" + outName + "-report.md"), report.toString().getBytes(StandardCharsets.UTF_8));
            System.out.println(report);
        } finally {
            for (Lagged role : roles) {
                if (role.bot != null) {
                    role.bot.disconnect();
                }
                if (role.proxy != null) {
                    role.proxy.close();
                }
            }
        }
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    /** How far the settled client stands from its server position (a client sends no move below 0.03 a tick). */
    static final double APART = 0.05D;

    private static double apart(Lagged role) {
        double[] s = role.server;
        double[] c = role.clientEnd;
        if (s == null || c == null) {
            return Double.POSITIVE_INFINITY;
        }
        return Math.sqrt((s[0] - c[0]) * (s[0] - c[0]) + (s[1] - c[1]) * (s[1] - c[1]) + (s[2] - c[2]) * (s[2] - c[2]));
    }

    /** The fixed pair: how many pushes brought a setback, and what each did ({@link #SETBACKS_PER_PUSH}). */
    private static void fixedPair(Lagged role, double[] twin, List<String> problems) {
        double[] s = role.server;
        int setbacks = role.setbacksEnd - role.setbacksAtGo;
        if (setbacks < SETBACKS_PER_PUSH * s[4]) {
            problems.add(String.format(Locale.ROOT, "%d setbacks for %.0f pushes", setbacks, s[4]));
        } else if (s[5] / setbacks < WAY_PER_SETBACK * (twin[5] / twin[4])) {
            problems.add(String.format(Locale.ROOT, "moved %.2f per setback, its legit twin %.2f per push",
                    s[5] / setbacks, twin[5] / twin[4]));
        }
        if (s[6] > twin[6]) {
            problems.add(String.format(Locale.ROOT, "lifted %.2f per push, its legit twin %.2f", s[6], twin[6]));
        }
    }

    /**
     * The highest y the server held {@code twin} at; for a twin on the fixed knockback schedule, the highest of all the
     * legit bots that got the same pushes over a line like its own, in this run or one before ({@link #HIGHEST_TWIN}).
     */
    static double highest(Lagged twin, List<Lagged> roles) {
        if (twin == null || twin.server == null) {
            return Double.NaN;
        }
        double y = twin.fixedKnockback ? Math.max(twin.server[3], HIGHEST_TWIN) : twin.server[3];
        for (Lagged l : roles) {
            if (twin.fixedKnockback && l.fixedKnockback && l.legit && l.profile == twin.profile && l.server != null) {
                y = Math.max(y, l.server[3]);
            }
        }
        return y;
    }

    /** Net blocks ahead of the twin (or past the wall, or the share of the twin's push), and the problems it shows. */
    static String measure(Lagged role, Lagged twin, double twinsMaxY, List<String> problems) {
        double[] s = role.server;
        if (s == null) {
            problems.add("no server position");
            return "";
        }
        switch (role.measure) {
            case AHEAD: {
                if (twin == null || twin.server == null) {
                    problems.add("no twin " + role.twin);
                    return "";
                }
                double mine = s[0] - role.x;
                double theirs = twin.server[0] - twin.x;
                double ahead = mine - theirs;
                if (ahead > 1.0D) {
                    problems.add(String.format(Locale.ROOT, "ended %.2f blocks ahead of its legit twin (%.1f vs %.1f)",
                            ahead, mine, theirs));
                }
                if (s[3] > twin.server[3] + 0.05D) {
                    problems.add(String.format(Locale.ROOT, "the server held it at y %.3f, its twin at most %.3f",
                            s[3], twin.server[3]));
                }
                return String.format(Locale.ROOT, "%.1f vs twin %.1f (%+.1f)", mine, theirs, ahead);
            }
            case WALL:
                if (s[0] >= role.wallX) {
                    problems.add(String.format(Locale.ROOT, "ended past the wall at x %.2f", s[0]));
                } else if (s[8] >= role.wallX + 1) {
                    problems.add(String.format(Locale.ROOT, "stood past the wall at x %.2f", s[8]));
                }
                return String.format(Locale.ROOT, "x %.2f, at most %.2f, wall %d", s[0], s[8], role.wallX);
            case PUSHED: {
                if (twin == null || twin.server == null) {
                    problems.add("no twin " + role.twin);
                    return "";
                }
                double mine = Math.hypot(s[0] - role.x, s[2] - role.z);
                double theirs = Math.hypot(twin.server[0] - twin.x, twin.server[2] - twin.z);
                if (!(s[4] >= 10.0D && twin.server[4] >= 10.0D)) {
                    problems.add(String.format(Locale.ROOT, "too few knockbacks to judge: %.0f, its twin %.0f", s[4],
                            twin.server[4]));
                } else if (role.fixedKnockback) {
                    fixedPair(role, twin.server, problems);
                } else if (s[5] / s[4] < PUSH_PER_HIT * (twin.server[5] / twin.server[4])) {
                    problems.add(String.format(Locale.ROOT, "pushed %.2f per hit, its legit twin %.2f", s[5] / s[4],
                            twin.server[5] / twin.server[4]));
                }
                // Its setbacks follow the knockback it refused: they must not hold it higher than a legit client
                // hit the same way.
                if (s[3] > twinsMaxY + (role.fixedKnockback ? ONE_PUSH_RISE : 0.05D)) {
                    problems.add(String.format(Locale.ROOT, "the server held it at y %.3f, its twin at most %.3f",
                            s[3], twinsMaxY));
                }
                double[] t = twin.server;
                return String.format(Locale.ROOT, "pushed %.1f vs twin %.1f; path per hit %.2f vs %.2f (%.0f vs %.0f"
                        + " hits); rise per hit %.2f vs %.2f, at most %.2f vs %.2f", mine, theirs, s[5] / s[4],
                        t[5] / t[4], s[4], t[4], s[6], t[6], s[7], t[7]);
            }
            default:
                return "";
        }
    }

    /**
     * The plugin's setback count for one player ({@code /ac info}), -1 if it did not answer; {@code outcome[0]} gets
     * its account of the requested setbacks.
     */
    static int setbacks(TestServer server, String name, String[] outcome) throws IOException, InterruptedException {
        int from = server.lines();
        server.command("ac info " + name);
        try {
            int at = server.waitFor(SETBACKS, 10, from);
            Matcher m = SETBACKS.matcher(server.output(at).get(0));
            if (!m.find()) {
                return -1;
            }
            outcome[0] = m.group(2);
            return Integer.parseInt(m.group(1));
        } catch (IOException e) {
            return -1;
        }
    }

    /** Why a problem is known ({@link #KNOWN}), or null. */
    static String known(Lagged role, String problem) {
        for (Known k : KNOWN) {
            if (k.bot.matcher(role.name).matches() && k.problem.matcher(problem).matches()) {
                return k.why;
            }
        }
        return null;
    }

    /**
     * A setback loop, or null: in the 5 s after the cheats stopped and settled, a legit bot gets no setback or S08 at
     * all, a cheat at most one of each. A loop repeats itself (each setback the cause of the next, a round trip
     * apart), so it shows as several; a single late one is a check's memory of the cheat: TimerA's buffer (decay 0.002
     * per tick, cap twice the threshold) keeps a timer cheat confirmed for about a minute after it stops, so one
     * failure from a lag burst confirms again (seen live: 1.03x, 7.5 s after the stop; its twin had no failure at
     * all). A line of {@link #SLOW} is still answering the play itself then.
     */
    static String loop(Lagged role) {
        if (role.profile == SLOW) {
            return null;
        }
        int setbacks = role.setbacksEnd - role.setbacksSettled;
        int s08 = role.s08End - role.s08Settled;
        int allowed = role.legit ? 0 : 1;
        if (setbacks > allowed || s08 > allowed) {
            return String.format(Locale.ROOT, "setback loop: %d setbacks and %d S08 in the 5 s after the cheats"
                    + " stopped and settled", setbacks, s08);
        }
        return null;
    }

    /** The server's logged movement corrections of {@code name} in {@code lines}: each one an S08 that is not ours. */
    static int corrections(List<String> lines, String name) {
        Pattern p = Pattern.compile("]: " + Pattern.quote(name) + " moved (wrongly|too quickly)!");
        int n = 0;
        for (String line : lines) {
            if (p.matcher(line).find()) {
                n++;
            }
        }
        return n;
    }

    /** Console lines worth reading next to the report: warnings, errors and the plugin's own notes, not alerts. */
    static final Pattern CONSOLE = Pattern.compile("WARN|ERROR|SEVERE|Setbacks for|moved (wrongly|too quickly)");

    /** Every player's server-side position and highest y since {@code livepos reset}: name to x, y, z, max y, ..., max x. */
    static Map<String, double[]> positions(TestServer server) throws IOException, InterruptedException {
        int from = server.lines();
        server.command("livepos");
        int end = server.waitFor(Pattern.compile("LIVEPOS end"), 10, from);
        Map<String, double[]> out = new HashMap<>();
        List<String> lines = server.output(from);
        for (int i = 0; i < lines.size() && i <= end - from; i++) {
            Matcher m = LIVEPOS.matcher(lines.get(i));
            if (m.find()) {
                double[] at = new double[9];
                for (int k = 0; k < at.length; k++) {
                    String g = m.group(k + 2);
                    at[k] = g == null ? Double.NaN : Double.parseDouble(g);
                }
                out.put(m.group(1), at);
            }
        }
        return out;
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
