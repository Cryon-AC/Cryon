package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.sim.AutomationSimulation;
import com.rajozost.anticheat.core.sim.AutomationSimulation.Activity;
import com.rajozost.anticheat.core.sim.AutomationSimulation.Config;
import com.rajozost.anticheat.core.sim.AutomationSimulation.Module;
import com.rajozost.anticheat.core.sim.BridgeSimulation;
import com.rajozost.anticheat.core.sim.BridgeSimulation.Technique;
import com.rajozost.anticheat.core.sim.HurtBlockSimulation;
import com.rajozost.anticheat.core.sim.HurtBlockSimulation.Blocker;
import com.rajozost.anticheat.core.sim.MiningSimulation;
import com.rajozost.anticheat.core.sim.MiningSimulation.Digger;
import com.rajozost.anticheat.core.sim.MovementSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.PathBotSimulation;
import com.rajozost.anticheat.core.sim.SwordFightSimulation;
import com.rajozost.anticheat.replay.SimScenarios.Scenario;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * Patterns for the rules that fewer than three tests made fail (counted on 2026-12-22 over the core and replay suites),
 * and the player who does the same by hand for each kind of action. Part of {@link SimScenarios#all()}.
 */
final class CoverageScenarios {

    private static final long MS = 1_000_000L;

    private CoverageScenarios() {
    }

    static List<Scenario> all() {
        List<Scenario> s = new ArrayList<>();
        packets(s);
        lag(s);
        building(s);
        fights(s);
        digging(s);
        walking(s);
        return s;
    }

    /** What a tick of a 1.8.9 client can send: BadPackets, PacketOrder, Crasher, InventoryWalk and AntiFireball. */
    private static void packets(List<Scenario> s) {
        s.add(legit("sim-legit-sprint-lane", "sprints a lane; blocks with the sword, opens the inventory and a compass"
                + " menu on the way", 401, Activity.SPRINT_LANE, c -> { }));
        s.add(legit("sim-legit-sprint-lane-150ms", "the same on a 150 ms line, jitter 50, 144 fps", 402,
                Activity.SPRINT_LANE, c -> line(c, 150, 50, 144)));
        s.add(legit("sim-legit-sparring", "fights a player who leaves and comes back; looks round meanwhile, is killed now"
                + " and then", 403, Activity.SPARRING, c -> { }));
        s.add(legit("sim-legit-sparring-150ms", "the same on a 150 ms line, jitter 50, 144 fps", 404, Activity.SPARRING,
                c -> line(c, 150, 50, 144)));
        s.add(legit("sim-legit-sparring-300ms", "the same on a 300 ms line, jitter 100, 30 fps", 405, Activity.SPARRING,
                c -> line(c, 300, 100, 30)));
        s.add(legit("sim-legit-sort-inventory", "sorts the inventory: pickups, or shift-clicks with the odd shift double"
                + " click", 406, Activity.SORT_INVENTORY, c -> { }));
        s.add(cheat("sim-invmove-sprint", "InventoryWalkA,InventoryWalkD", "InventoryMove while sprinting: the inventory and"
                + " a server's menu", 407, Activity.SPRINT_LANE, Module.INVMOVE, c -> { }));
        s.add(cheat("sim-invmove-sprint-150ms", "InventoryWalkA,InventoryWalkD", "the same on a 150 ms line, jitter 50, 144"
                + " fps", 408, Activity.SPRINT_LANE, Module.INVMOVE, c -> line(c, 150, 50, 144)));
        s.add(cheat("sim-aura-lets-go-late", "BadPacketsU", "KillAura that hits its target for 2 s after it left the"
                + " client's world, 150 ms, jitter 50", 409, Activity.SPARRING, Module.AURA_LETS_GO_LATE,
                c -> line(c, 150, 50, 60)));
        s.add(cheat("sim-autosoup-while-dead", "BadPacketsN", "AutoSoup that eats on on the death screen", 410,
                Activity.DEATHS, Module.AUTOSOUP, c -> { }));
        s.add(cheat("sim-fly-toggled", "BadPacketsO", "Fly switched on and off every 5-10 s without flight allowed", 411,
                Activity.IDLE, Module.FLY, c -> { }));
        s.add(cheat("sim-disabler-input", "BadPacketsP", "Disabler, input mode: a second C0C with the largest float on a"
                + " horse", 412, Activity.HORSE, Module.DISABLER_INPUT, c -> { }));
        s.add(cheat("sim-spectator-teleport", "BadPacketsW", "SpectatorTeleport in survival, one C18 every 5-10 s", 413,
                Activity.IDLE, Module.SPECTATOR_TELEPORT, c -> { }));
        s.add(cheat("sim-crasher-far", "CrasherD", "Crasher: 5 positions far outside the world every 5-10 s", 414,
                Activity.IDLE, Module.CRASHER_FAR, c -> { }));
        s.add(cheat("sim-invmanager-compact", "PacketOrderE", "InvManager, compact: a gathering double click and a"
                + " shift-click in one tick", 415, Activity.SORT_INVENTORY, Module.INVMANAGER_COMPACT, c -> { }));
        s.add(cheat("sim-antifireball-small-no-rotate", "AntiFireballB", "AntiFireball with rotations off against a blaze",
                416, Activity.SMALL_FIREBALLS, Module.ANTIFIREBALL_NO_ROTATE, c -> c.durationMs = 300_000));
    }

    /** What travels over the line and when: PingSpoof and KnockbackDelay. */
    private static void lag(List<Scenario> s) {
        // The two pings taken before the player is in a world: the server list's (PingSpoofE) and the join's (PingSpoofF).
        s.add(reference("sim-legit-status-ping", "legit", "-", "a 300 ms line, jitter 40, 1 % loss, the server list"
                + " measured 300 ms", 422, sink -> sink.statusPing(0L, 300 * MS, 20_000 * MS), c -> {
            c.down.baseMs = c.up.baseMs = 150;
            c.down.jitterMs = c.up.jitterMs = 40;
            c.down.loss = c.up.loss = 0.01D;
        }));
        s.add(reference("sim-legit-status-ping-tabbed-out", "legit", "-", "tabbed out from the join at a steady 10 fps, the"
                + " server list measured the line's 20 ms", 423, sink -> sink.statusPing(0L, 20 * MS, 20_000 * MS), c -> {
            c.fps = 10;
            c.steadyFrames = true;
            c.fights = new long[0][];
        }));
        s.add(reference("sim-legit-join-ping", "legit", "-", "a 150 ms line, jitter 40, the join measured 150 ms", 424,
                sink -> sink.joinPing(0L, 150 * MS), c -> {
            c.down.baseMs = c.up.baseMs = 75;
            c.down.jitterMs = c.up.jitterMs = 40;
        }));
        s.add(reference("sim-constant-delay-200-status-ping", "cheat", "PingSpoofE", "own packets delayed 200 ms from the"
                + " start, the server list measured 20 ms", 425, sink -> sink.statusPing(0L, 20 * MS, 20_000 * MS), c -> {
            c.cheat = NetworkSimulation.Cheat.CONSTANT_DELAY;
            c.cheatMs = 200;
        }));
        s.add(reference("sim-constant-delay-100-join-ping", "cheat", "PingSpoofF", "own packets delayed 100 ms from the"
                + " start, the join measured 20 ms", 426, sink -> sink.joinPing(0L, 20 * MS), c -> {
            c.cheat = NetworkSimulation.Cheat.CONSTANT_DELAY;
            c.cheatMs = 100;
        }));
        s.add(reference("sim-pingspoof-150-join-ping", "cheat", "PingSpoofF", "keep-alives and transactions held 150 ms, the"
                + " join measured 80 ms", 427, sink -> sink.joinPing(0L, 80 * MS), c -> {
            c.down.baseMs = c.up.baseMs = 40;
            c.cheat = NetworkSimulation.Cheat.PINGSPOOF;
            c.cheatMs = 150;
        }));
        // A duel (MovementSimulation: 1.8.9 movement, a hit every 14-25 ticks), with and without a timer on the knockback.
        s.add(duel("sim-legit-duel", "legit", "-", "takes a hit every 14-25 ticks, 5 min", 428, m -> { }));
        s.add(duel("sim-knockback-timer-0.73", "cheat", "KnockbackDelayD", "5 ticks at 0.73x after each hit, then caught up"
                + " at 1.45x", 429, m -> {
            m.kbTimerSpeed = 0.73D;
            m.kbTimerTicks = 5;
            m.kbTimerCatchUp = 1.45D;
        }));
        s.add(duel("sim-knockback-timer-0.8", "cheat", "KnockbackDelayD", "2 ticks at 0.8x after each hit, then caught up at"
                + " 1.3x", 430, m -> {
            m.kbTimerSpeed = 0.8D;
            m.kbTimerTicks = 2;
            m.kbTimerCatchUp = 1.3D;
        }));
    }

    /** {@link BridgeSimulation} for 5 minutes in a trace that names the boxes the platform read. */
    private static Scenario build(String name, String label, String expected, String notes, long seed, Technique technique,
                                  Consumer<BridgeSimulation> tweak) {
        return SimScenarios.bridge(name, label, expected, "-", notes, seed, technique, b -> {
            b.scans = true;
            tweak.accept(b);
        });
    }

    /** Block clicks no hand can make, or not that fast: Scaffold and FastPlace. */
    private static void building(List<Scenario> s) {
        s.add(build("sim-scaffold-expand-3", "cheat", "ScaffoldA", "places up to 3 blocks ahead on the far side of the last"
                + " block", 444, Technique.SCAFFOLD, b -> b.expand = 3));
        s.add(build("sim-scaffold-expand-6", "cheat", "ScaffoldA,ScaffoldC", "the same up to 6 blocks ahead", 445,
                Technique.SCAFFOLD, b -> b.expand = 6));
        s.add(build("sim-scaffold-expand-6-keepy", "cheat", "ScaffoldA,ScaffoldC", "the same while sprint-jumping (keep-Y),"
                + " smooth turns", 446, Technique.SCAFFOLD, b -> {
            b.expand = 6;
            b.keepY = true;
            b.rotations = BridgeSimulation.Rotations.SMOOTH;
            b.turnSpeed = 60.0D;
        }));
        s.add(build("sim-scaffold-airplace", "cheat", "ScaffoldF", "AirPlace: clicks the empty cell under the player", 447,
                Technique.SCAFFOLD, b -> b.airPlace = true));
        s.add(build("sim-scaffold-airplace-expand", "cheat", "ScaffoldF", "AirPlace up to 3 cells ahead, smooth turns", 448,
                Technique.SCAFFOLD, b -> {
            b.airPlace = true;
            b.expand = 3;
            b.rotations = BridgeSimulation.Rotations.SMOOTH;
            b.turnSpeed = 60.0D;
        }));
        s.add(build("sim-fastplace-delay-3", "cheat", "FastPlaceC", "FastPlace: the held button clicks every 3rd tick on a"
                + " speed bridge", 450, Technique.SPEED, b -> b.clickDelay = 3));
    }

    /** Whom and when the player hits: HitSelect, BlockHit and KillAuraM. */
    private static void fights(List<Scenario> s) {
        // Ten minutes: the module waits about once in 35 s here, and HitSelectB reports it at the 8th wait or so.
        s.add(cheat("sim-hitselect-first-hit", "HitSelectB", "HitSelect that waits for the first hit: no click next to the"
                + " opponent until it hits, then one every other tick", 461, Activity.SPARRING, Module.WAIT_FOR_HIT,
                c -> c.durationMs = 600_000));
        s.add(cheat("sim-hitselect-first-hit-150ms", "HitSelectB", "the same on a 150 ms line, jitter 50, 144 fps", 462,
                Activity.SPARRING, Module.WAIT_FOR_HIT, c -> {
            line(c, 150, 50, 144);
            c.durationMs = 600_000;
        }));
        s.add(cheat("sim-hitselect-swing-only", "HitSelectC", "HitSelect that takes the hits away but keeps the swings, by"
                + " hand every 2-5 ticks", 495, Activity.SPARRING, Module.SWING_ONLY, c -> { }));
        s.add(cheat("sim-hitselect-swing-only-150ms", "HitSelectC", "the same on a 150 ms line, jitter 50, 60 fps", 496,
                Activity.SPARRING, Module.SWING_ONLY, c -> line(c, 150, 50, 60)));
        s.add(cheat("sim-blink-block", "BlockHitA", "Blink on block: holds its packets for 0.7 s every 2 s while it"
                + " blocks", 463, Activity.SPARRING, Module.BLINK_BLOCK, c -> { }));
        s.add(cheat("sim-aura-three-targets-200ms", "KillAuraM", "switch aura over three players, a hit every 4 ticks", 464,
                Activity.IDLE, Module.AURA_THREE_TARGETS, c -> c.moduleDelayMs = 200));
        s.add(blocks("sim-autoblock-hurt-time-50ms", "cheat", "BlockHitB", "AutoBlock that blocks 5 ticks after every hit"
                + " it takes, 50 ms", 491, c -> c.blocker = Blocker.MODULE));
        s.add(blocks("sim-autoblock-hurt-time-150ms", "cheat", "BlockHitB", "the same 7 ticks after, 150 ms, jitter 15,"
                + " 60 fps", 492, c -> {
            c.blocker = Blocker.MODULE;
            c.hurtTime = 2;
            c.latencyMs = 75;
            c.jitterMs = 15;
            c.fps = 60;
        }));
        s.add(blocks("sim-legit-block-next-hit", "legit", "-", "a hand that blocks for the next hit, 25 ms off", 493,
                c -> c.spreadMs = 25));
        s.add(blocks("sim-legit-block-spam", "legit", "-", "a hand that presses the block 6 times a second", 494, c -> {
            c.blocker = Blocker.SPAMS;
            c.cps = 6;
        }));
        // A crit fight: the sword's durability packet after each hit ends most blocks before the key is up.
        s.add(swords("sim-legit-crit-blockhit-50ms", "legit", "-", "a crit every jump and a block after each, 50 ms", 465,
                c -> { }));
        s.add(swords("sim-legit-crit-blockhit-200ms", "legit", "-", "the same on a 200 ms line, jitter 60, 30 fps", 466,
                c -> {
            c.latencyMs = 100;
            c.jitterMs = 60;
            c.fps = 30;
        }));
        s.add(swords("sim-noitemrelease-crits-50ms", "cheat", "AutoBlockA,BadPacketsG,AutoBlockC", "NoItemRelease in that"
                + " fight, 50 ms", 467, c -> c.noRelease = true));
        s.add(swords("sim-noitemrelease-crits-200ms", "cheat", "AutoBlockA,BadPacketsG,AutoBlockC", "the same on a 200 ms"
                + " line, jitter 60, 30 fps", 468, c -> {
            c.noRelease = true;
            c.latencyMs = 100;
            c.jitterMs = 60;
            c.fps = 30;
        }));
    }

    /** {@link HurtBlockSimulation} for 5 minutes. */
    private static Scenario blocks(String name, String label, String expected, String notes, long seed,
                                   Consumer<HurtBlockSimulation.Config> tweak) {
        return new Scenario(name, label, expected, "-", notes, new String[]{"AutoBlock", "BlockHit", "HitSelect",
                "AutoBlockC", "AutoBlockD", "BadPackets", "Timer"}, sink -> {
            HurtBlockSimulation.Config c = new HurtBlockSimulation.Config();
            c.seed = seed;
            tweak.accept(c);
            new HurtBlockSimulation(c, sink).run();
        });
    }

    /** {@link SwordFightSimulation} for 5 minutes: the opponent has no position, so only clicks, blocks and sprint count. */
    private static Scenario swords(String name, String label, String expected, String notes, long seed,
                                   Consumer<SwordFightSimulation.Config> tweak) {
        return new Scenario(name, label, expected, "-", notes, new String[]{"AutoBlock", "BlockHit", "AutoBlockC",
                "AutoBlockD", "BadPackets", "Timer"}, sink -> {
            SwordFightSimulation.Config c = new SwordFightSimulation.Config();
            c.seed = seed;
            c.durationMs = 300_000;
            tweak.accept(c);
            new SwordFightSimulation(c, sink).run();
        });
    }

    /** {@code C07} packets that name a block or a face the client could not have dug: NukerB and InteractE. */
    private static void digging(List<Scenario> s) {
        s.add(dig("sim-legit-mining", "legit", "-", "digs the floor, walls and ceiling of a stone room by hand", 471,
                Digger.HAND, m -> { }));
        s.add(dig("sim-legit-mining-150ms", "legit", "-", "the same on a 150 ms line, jitter 50", 472, Digger.HAND, m -> {
            m.pingMs = 150;
            m.jitterMs = 50;
        }));
        s.add(dig("sim-nuker-face-down", "cheat", "InteractE,AutoMineB", "Nuker, one block at a time with the pickaxe's own timing,"
                + " that names the bottom of every block", 473, Digger.NUKER_DOWN, m -> { }));
        s.add(dig("sim-nuker-face-up", "cheat", "InteractE,AutoMineB", "the same with the top of every block", 474, Digger.NUKER_UP,
                m -> { }));
        s.add(dig("sim-packetmine-rebreak", "cheat", "NukerB,BadPacketsX", "packet mine with instant rebreak: a FINISH at"
                + " the hole every 10 ticks until the block is back", 475, Digger.REBREAK, m -> { }));
        s.add(dig("sim-legit-mining-baits", "legit", "-", "by hand, with AutoMineA's baits", 476, Digger.HAND,
                m -> m.baits = true));
        s.add(dig("sim-automine-scanner", "cheat", "AutoMineA,AutoMineB", "mining bot: turns to the nearest block's exact"
                + " middle, digs it with vanilla's timing and face; with the baits", 477, Digger.SCANNER,
                m -> m.baits = true));
        s.add(dig("sim-automine-scanner-rounded", "cheat", "AutoMineA,AutoMineB", "the same with its look rounded to the steps of a"
                + " mouse", 478, Digger.SCANNER_ROUNDED, m -> m.baits = true));
        s.add(dig("sim-automine-route", "cheat", "AutoMineC", "macro: the button held down, a quarter turn every 2-3 s",
                479, Digger.ROUTE, m -> { }));
        s.add(pathBot("sim-path-bot", "AutoMineD", "software that walks and digs by itself, with a random offset of up to"
                + " a degree on its yaw every tick", 480, 1.0D));
        s.add(pathBot("sim-path-bot-exact", "AutoMineE", "the same without the offset", 482, 0.0D));
    }

    /** A legit walk over every kind of block. */
    private static void walking(List<Scenario> s) {
        s.add(walk("sim-legit-walk", "legit", "-", "walks, jumps, climbs, swims and falls, 5 min", 481,
                MovementSimulation.Cheat.NONE));
    }

    /** {@link MovementSimulation}: 6,000 ticks over a world the trace holds every cell of. */
    private static Scenario walk(String name, String label, String expected, String notes, long seed,
                                 MovementSimulation.Cheat cheat) {
        return new Scenario(name, label, expected, "-", notes, new String[]{"Prediction", "Timer"},
                sink -> new MovementSimulation(seed, 6_000, cheat, sink).run());
    }

    /** {@link MiningSimulation} for 5 minutes; the look is a hand's, but only what it digs is counted. */
    private static Scenario dig(String name, String label, String expected, String notes, long seed, Digger digger,
                                Consumer<MiningSimulation> tweak) {
        return new Scenario(name, label, expected, "-", notes, new String[]{"Nuker", "AutoMine", "Interact", "FastBreak", "AutoTool",
                "BadPackets", "PacketOrder"}, sink -> {
            MiningSimulation sim = new MiningSimulation(seed, 6_000, digger, sink);
            tweak.accept(sim);
            sim.run();
        });
    }

    /** {@link PathBotSimulation}: ten times 30 blocks on its way and ten to dig. */
    private static Scenario pathBot(String name, String expected, String notes, long seed, double offset) {
        return new Scenario(name, "cheat", expected, "-", notes, new String[]{"AutoMine"}, sink -> {
            PathBotSimulation bot = new PathBotSimulation(seed, offset, sink);
            for (int i = 0; i < 10; i++) {
                bot.walk(30);
                bot.dig(10);
            }
        });
    }

    /** {@link NetworkSimulation} for 3.5 minutes, after a ping the server measured before the join. */
    private static Scenario reference(String name, String label, String expected, String notes, long seed,
                                      Consumer<ConnectionEvents> ping, Consumer<NetworkSimulation.Config> tweak) {
        return new Scenario(name, label, expected, "-", notes, SimScenarios.NETWORK_SCOPE, sink -> {
            NetworkSimulation.Config c = new NetworkSimulation.Config();
            c.seed = seed;
            c.durationMs = 210_000;
            c.movingTarget = true;
            tweak.accept(c);
            ping.accept(sink);
            new NetworkSimulation(c, sink).run();
        });
    }

    /**
     * {@link MovementSimulation}: 6,000 ticks of 1.8.9 movement with a hit every 14-25 ticks, a transaction right before
     * and after each knockback as the plugin writes them. Counted: what is timed around the knockback, and Timer.
     */
    private static Scenario duel(String name, String label, String expected, String notes, long seed,
                                 Consumer<MovementSimulation> tweak) {
        return new Scenario(name, label, expected, "-", notes, new String[]{"KnockbackDelay", "Timer"}, sink -> {
            MovementSimulation sim = new MovementSimulation(seed, 6_000, MovementSimulation.Cheat.NONE, sink);
            sim.hitMin = 14;
            sim.hitRange = 12;
            sim.bracketKnockback = true;
            tweak.accept(sim);
            sim.run();
        });
    }

    private static void line(Config c, double pingMs, double jitterMs, double fps) {
        c.pingMs = pingMs;
        c.jitterMs = jitterMs;
        c.fps = fps;
    }

    /** Five minutes by hand. */
    private static Scenario legit(String name, String notes, long seed, Activity activity, Consumer<Config> tweak) {
        return play(name, "legit", "-", notes, seed, activity, Module.NONE, c -> {
            c.durationMs = 300_000;
            tweak.accept(c);
        });
    }

    private static Scenario cheat(String name, String expected, String notes, long seed, Activity activity, Module module,
                                  Consumer<Config> tweak) {
        return play(name, "cheat", expected, notes, seed, activity, module, tweak);
    }

    /** {@link AutomationSimulation}; the one that fights is also judged by when it hits. */
    private static Scenario play(String name, String label, String expected, String notes, long seed, Activity activity,
                                 Module module, Consumer<Config> tweak) {
        String[] scope = SimScenarios.AUTOMATION_SCOPE;
        if (activity == Activity.SPARRING) {
            scope = Arrays.copyOf(scope, scope.length + 2);
            scope[scope.length - 2] = "HitSelect";
            scope[scope.length - 1] = "BlockHit";
        }
        return new Scenario(name, label, expected, "-", notes, scope, sink -> {
            Config c = new Config();
            c.seed = seed;
            c.activity = activity;
            c.module = module;
            tweak.accept(c);
            new AutomationSimulation(c, sink).run();
        });
    }
}
