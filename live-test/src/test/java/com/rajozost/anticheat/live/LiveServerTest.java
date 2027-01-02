package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.script.Builder;
import com.rajozost.anticheat.live.script.ChestUser;
import com.rajozost.anticheat.live.script.Cheats;
import com.rajozost.anticheat.live.script.CritBlocker;
import com.rajozost.anticheat.live.script.Dummy;
import com.rajozost.anticheat.live.script.Eater;
import com.rajozost.anticheat.live.script.Fighter;
import com.rajozost.anticheat.live.script.GhostEater;
import com.rajozost.anticheat.live.script.Walker;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * The live test (docs/LIVE-TEST.md): a real PaperSpigot 1.8.8 server with PacketEvents and the plugin's jar, and
 * scripted 1.8.9 bots side by side for {@code live.seconds} (default 60). Legit bots walk, sprint, jump, sneak, fight,
 * build and use a chest: every one must end with 0 violations. Cheat bots each change one thing (reach, timer, NoSlow,
 * Phase, AirPlace, Scaffold without rotation, Blink, Velocity, KeepSprint, Fly, multi-target aura, aura through a wall,
 * aura with an AntiBot): every one must be flagged by a check of its kind. The plugin must not throw, and no bot may be
 * kicked. Every bot is traced from its join ({@code /ac trace}); the traces, the server log and {@code violations.log}
 * are kept in {@code live-test/build/live/} (CI uploads them), and {@code live-test-report.md} lists every flag.
 */
class LiveServerTest {

    /** Walks and jumps among boats, onto them and off them, while the server moves them; and through minecarts. */
    private static Role boater() {
        int[] atBoat = new int[1];
        Role role = new Role("LegitBoater", true, 720.5, GROUND, 500.5, 0.0F, new Dummy() {
            @Override
            public void tick(Bot b) {
                b.forward = 1;
                b.sprintKey = b.random.nextInt(8) > 0;
                b.jump = b.random.nextInt(12) == 0;
                double dx = 720.5D - b.p.x;
                double dz = 500.5D - b.p.z;
                // Turned to, as a mouse does: the client never wraps its yaw.
                b.yaw += dx * dx + dz * dz > 25.0D
                        ? (float) Math.IEEEremainder(Math.toDegrees(Math.atan2(-dx, dz)) - b.yaw, 360.0D)
                        : (float) (b.random.nextGaussian() * 12.0D);
                atBoat[0] += b.atBoat() ? 1 : 0;
            }
        });
        for (int k = 0; k < 9; k++) {
            role.setup.add("summon Boat " + (717 + k % 3 * 3) + ".5 " + GROUND + " " + (497 + k / 3 * 3) + ".5");
        }
        role.setup.add("summon MinecartRideable 722.0 " + GROUND + " 502.0");
        role.setup.add("summon MinecartRideable 719.0 " + GROUND + " 499.0");
        String one = "tp @e[type=Boat,x=720,y=" + GROUND + ",z=500,r=14,c=" ;
        role.rounds.add(one + "1] ~1.3 ~ ~0.4");
        role.rounds.add(one + "-1] 721.2 " + GROUND + " 499.3");
        role.rounds.add(one + "3] ~-0.7 ~0.5 ~-0.2");
        role.activity = "ticks at a boat";
        role.activityCount = () -> atBoat[0];
        role.activityMin = 30;
        return role;
    }

    /** One bot: where it starts, what it holds, what it does and which checks must (or must not) flag it. */
    /** {@link Role#rounds}: seconds from one to the next. */
    static final int ROUND_SECONDS = 2;

    static final class Role {
        final String name;
        final boolean legit;
        final double x;
        final double y;
        final double z;
        final float yaw;
        final Bot.Script script;
        final Set<String> expected = new LinkedHashSet<>();
        final List<String> setup = new ArrayList<>();
        /** Commands sent while the bots play, one entry (its lines in one server tick) every {@link #ROUND_SECONDS}. */
        final List<String> rounds = new ArrayList<>();
        int round;
        /** Frame rate (0: {@code live.fps}), on a fixed schedule; transaction answers delayed (ms, a cheat). */
        int fps;
        boolean steadyFrames;
        long transactionDelayMs;
        Bot bot;
        /** A check the bot's activity must show (e.g. hits sent), or null. */
        String activity;
        java.util.function.IntSupplier activityCount;
        int activityMin;
        /** What must not happen to the bot, or null. */
        String never;
        java.util.function.IntSupplier neverCount;
        /** What is known about each time it did, or null. */
        java.util.function.Supplier<Object> neverWhy;
        int rejoins;

        Role(String name, boolean legit, double x, double y, double z, float yaw, Bot.Script script, String... checks) {
            this.name = name;
            this.legit = legit;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.script = script;
            expected.addAll(Arrays.asList(checks));
        }

        /** Tabbed out with an unfocused FPS cap: frames on a fixed schedule at {@code fps}. */
        Role frameCap(int fps) {
            this.fps = fps;
            this.steadyFrames = true;
            return this;
        }

        Role give(String item, int n) {
            setup.add("give " + name + " " + item + " " + n);
            return this;
        }
    }

    private static final int GROUND = 4;
    /** The same bots on a modern server ({@code -Dlive.modern=true}). */
    private static final boolean MODERN = ModernServer.OLD_CLIENTS;

    /**
     * Known false positives on legit bots, open in their own task: shown in the report, not failing the run. Remove an
     * entry as soon as its fix is merged.
     */
    private static final Map<String, String> KNOWN = new java.util.HashMap<>();

    static Role find(List<Role> roles, String name) {
        for (Role role : roles) {
            if (role.name.equals(name)) {
                return role;
            }
        }
        return null;
    }

    /** Disconnects the role's bot and joins again under the same name (a fresh client). */
    static void rejoin(Role role, int port, long seed) throws Exception {
        if (role == null) {
            return;
        }
        Bot old = role.bot;
        old.disconnect();
        Thread.sleep(1500);
        Bot bot = new Bot(role.name, seed, new Dummy());
        bot.sensitivity = old.sensitivity;
        bot.fps = old.fps;
        bot.steadyFrames = role.steadyFrames;
        bot.transactionDelayNanos = role.transactionDelayMs * 1_000_000L;
        bot.connect("127.0.0.1", port);
        waitUntil(() -> bot.spawned || !bot.connected(), 15);
        bot.go = true;
        role.bot = bot;
        role.rejoins++;
    }

    /**
     * Why a flag on a legit bot does not fail the run, or null. Statistical checks on human input (Aim, AutoClicker:
     * aim curves, click rhythm; ScaffoldE: the same 1/16 cell twice, about 1 in 64 per click for the Builder's random
     * aim point) are measured on real traces: a scripted bot is not a human.
     */
    static String known(String check) {
        if (check.matches("(Aim|AutoClicker)[A-Z]|ScaffoldE")) {
            return "menneske-heuristik: måles på rigtige traces, ikke på scriptede bots";
        }
        return KNOWN.get(check);
    }

    static List<Role> roles() {
        List<Role> r = new ArrayList<>();
        // ---- legit, side by side around (0, 0) ----
        Fighter fighter = new Fighter("LegitTarget");
        Role f = new Role("LegitFighter", true, 0.5, GROUND, 0.5, -90.0F, fighter);
        r.add(f);
        r.add(new Role("LegitTarget", true, 3.5, GROUND, 0.5, 90.0F, target(3.5, 0.5)));
        r.add(new Role("LegitWalker", true, 0.5, GROUND, 30.5, 0.0F, new Walker(0.5, 30.5, 9)));
        Builder builder = new Builder(30.5, 0.5);
        r.add(new Role("LegitBuilder", true, 30.5, GROUND, 0.5, 0.0F, builder).give("dirt", 64));
        ChestUser chest = new ChestUser(33, GROUND, 30);
        Role c = new Role("LegitChest", true, 30.5, GROUND, 30.5, -90.0F, chest);
        c.setup.add(0, "setblock 33 " + GROUND + " 30 chest 0 replace {Items:[" + chestItems() + "]}");
        r.add(c);
        // Tabbed out (no input) with an unfocused FPS cap: frames locked to the server's ticks (PingSpoofG flagged
        // The owner like this on 2026-12-19).
        r.add(new Role("LegitTabbedOut20", true, 0.5, GROUND, 60.5, 0.0F, idle()).frameCap(20));
        r.add(new Role("LegitTabbedOut10", true, 3.5, GROUND, 60.5, 0.0F, idle()).frameCap(10));
        // ---- cheats, each in its own arena (100 blocks apart: out of each other's tracking range) ----
        r.add(new Role("CheatReach", false, 300.5, GROUND, 0.5, -90.0F, Cheats.reach("ReachDummy"),
                "ReachA", "ReachB", "HitboxA", "HitboxB"));
        r.add(new Role("ReachDummy", true, 304.5, GROUND, 0.5, 90.0F, new Dummy()));
        r.add(new Role("CheatKeepSprint", false, 300.5, GROUND, 100.5, -90.0F, Cheats.keepSprint("SprintDummy"),
                "PredictionA"));
        r.add(new Role("SprintDummy", true, 304.5, GROUND, 100.5, 90.0F, target(304.5, 100.5)));
        r.add(new Role("CheatVelocity", false, 303.5, GROUND, 200.5, 90.0F, Cheats.velocity(),
                "PredictionA"));
        r.add(new Role("VeloHitter", true, 300.5, GROUND, 200.5, -90.0F, new Fighter("CheatVelocity")));
        r.add(new Role("CheatAura", false, 300.5, GROUND, 300.5, 0.0F, Cheats.multiAura("AuraDummyA", "AuraDummyB"),
                "HitboxA", "KillAuraA"));
        r.add(new Role("AuraDummyA", true, 302.0, GROUND, 300.5, 90.0F, new Dummy()));
        r.add(new Role("AuraDummyB", true, 300.5, GROUND, 302.0, 180.0F, new Dummy()));
        // ItemUseFix: a meal the client left is over on the server at the first hit, an honest one is not.
        GhostEater ghost = new GhostEater("GhostDummy");
        Role ghostEater = new Role("CheatGhostEater", false, 700.5, GROUND, 0.5, -90.0F, ghost, "AutoBlockC")
                .give("golden_apple", 40);
        ghostEater.activity = "meals ended at a hit (0 if one was finished)";
        ghostEater.activityCount = ghost::ended;
        ghostEater.activityMin = 5;
        r.add(ghostEater);
        r.add(new Role("GhostDummy", true, 702.5, GROUND, 0.5, 90.0F, new Dummy()));
        Eater eater = new Eater("EaterDummy");
        Role legitEater = new Role("LegitEater", true, 700.5, GROUND, 100.5, -90.0F, eater).give("golden_apple", 20);
        legitEater.activity = "golden apples eaten";
        legitEater.activityCount = () -> eater.eaten;
        legitEater.activityMin = 4;
        r.add(legitEater);
        r.add(new Role("EaterDummy", true, 703.5, GROUND, 100.5, 90.0F, target(703.5, 100.5)));
        // Through a wall it keeps clicking and digging at; the dummy stands in a cell, so no hit moves it away. The wall is
        // 2 s old when it starts. Not on z 200: CheatScaffold comes by there and stands between the clicks and the wall.
        Role wallAura = new Role("CheatWallAura", false, 600.9, GROUND, 300.5, -90.0F, Cheats.wallAura("WallDummy"),
                "WallA");
        for (String wall : new String[]{"602 %d 298 602 %d 302", "604 %d 298 604 %d 302", "603 %d 299 603 %d 299",
                "603 %d 301 603 %d 301"}) {
            wallAura.setup.add("fill " + String.format(Locale.ROOT, wall, GROUND, GROUND + 3) + " stone");
        }
        r.add(wallAura);
        r.add(new Role("WallDummy", true, 603.5, GROUND, 300.5, 90.0F, new Dummy()));
        // The same cell with a doorway in the wall, a painting (1 x 2) over it. Open trapdoors along its side hold the
        // painting and leave the way free: no block stops the look.
        Role paintAura = new Role("CheatPaintAura", false, 600.9, GROUND, 500.5, -90.0F, Cheats.paintingAura("PaintDummy"),
                "WallB", "WallE");
        for (String wall : new String[]{"602 %d 498 602 %d 502", "604 %d 498 604 %d 502", "603 %d 499 603 %d 499",
                "603 %d 501 603 %d 501"}) {
            paintAura.setup.add("fill " + String.format(Locale.ROOT, wall, GROUND, GROUND + 3) + " stone");
        }
        paintAura.setup.add("fill 602 " + GROUND + " 500 602 " + (GROUND + 1) + " 500 trapdoor 5");
        // The summon's position is the painting's centre: 1/32 off the wall.
        paintAura.setup.add("summon Painting 601.96875 " + (GROUND + 1)
                + " 500.5 {Facing:1b,Motive:\"Graham\",TileX:601,TileY:"
                + GROUND + ",TileZ:500}");
        r.add(paintAura);
        r.add(new Role("PaintDummy", true, 603.5, GROUND, 500.5, 90.0F, new Dummy()));
        r.add(new Role("CheatTimer", false, 400.5, GROUND, 0.5, 0.0F, Cheats.timer(400.5, 0.5, 1.05D),
                "TimerA", "TimerB"));
        r.add(new Role("CheatNoSlow", false, 400.5, GROUND, 100.5, 0.0F, Cheats.noSlow(400.5, 100.5),
                "PredictionA").give("iron_sword", 1));
        r.add(new Role("CheatBlink", false, 400.5, GROUND, 200.5, 0.0F, Cheats.blink(400.5, 200.5, 50, 120),
                "BlinkB", "BlinkD", "BlinkE", "BlinkF", "FakeLagA", "FakeLagC"));
        r.add(new Role("CheatFly", false, 400.5, GROUND, 300.5, 0.0F, Cheats.fly(400.5, 300.5),
                "PredictionA", "GroundSpoofA", "GroundSpoofB"));
        // Strafe, Step and NoStop: SpeedB, SpeedC, StepA and StepB judged them until 2026-12-22, PredictionA does now.
        r.add(new Role("CheatStrafe", false, 800.5, GROUND, 0.5, 0.0F, Cheats.strafe(800.5, 0.5), "PredictionA"));
        Role step = new Role("CheatStep", false, 800.5, GROUND, 100.5, 0.0F, Cheats.step(800.5, 100.5, GROUND),
                "PredictionA");
        for (int x = 792; x <= 810; x += 6) {
            step.setup.add("fill " + x + " " + GROUND + " 88 " + (x + 2) + " " + GROUND + " 112 stone");
        }
        r.add(step);
        r.add(new Role("CheatNoStop", false, 800.5, GROUND, 200.5, 0.0F, Cheats.silentSprint(800.5, 200.5),
                "PredictionA"));
        // Brought down 14 blocks by setbacks alone: they must count as its fall (11 half hearts, #334).
        Role hover = new Role("CheatHover", false, 400.5, GROUND, 400.5, -90.0F, Cheats.hover(402.0), "PredictionA");
        hover.setup.add("fill 399 " + (GROUND + 13) + " 399 401 " + (GROUND + 13) + " 401 stone");
        hover.setup.add("tp CheatHover 400.5 " + (GROUND + 14) + " 400.5 -90 0");
        hover.setup.add("effect CheatHover clear");
        // PredictionA sets it down a tick's fall at a time: it must not get down unhurt.
        hover.never = "landings with less than 8 half hearts of fall damage";
        hover.neverCount = () -> hover.bot.p.y < GROUND + 1 && hover.bot.healthLost < 8 ? 1 : 0;
        r.add(hover);
        // Falls 11 of the 14 blocks for real and only then hovers: no setback may put it back on the platform.
        Cheats.Hover lateHover = Cheats.hover(422.0, GROUND + 3);
        Role late = new Role("CheatLateHover", false, 420.5, GROUND, 400.5, -90.0F, lateHover, "PredictionA");
        late.setup.add("fill 419 " + (GROUND + 13) + " 399 421 " + (GROUND + 13) + " 401 stone");
        late.setup.add("tp CheatLateHover 420.5 " + (GROUND + 14) + " 400.5 -90 0");
        late.setup.add("effect CheatLateHover clear");
        late.activity = "half hearts of fall damage";
        late.activityCount = () -> (int) late.bot.healthLost;
        late.activityMin = 8;
        late.never = "setbacks out of its fall";
        late.neverCount = () -> lateHover.lifts;
        r.add(late);
        // Blocks a command sets are in the server's world before the client is sent them: a teleport and the platform under
        // it in one server tick (a rescue platform). The bot falls into it for a tick (#422). 19 fps, so its ticks sweep
        // through the server's. Taken down again before the platform goes.
        Role platform = new Role("LegitPlatform", true, 460.5, GROUND, 400.5, -90.0F, idle()).frameCap(19);
        String floor = "fill 459 " + (GROUND + 9) + " 399 461 " + (GROUND + 9) + " 401 ";
        platform.rounds.add("tp LegitPlatform 460.5 " + (GROUND + 10) + " 400.5 -90 0\n" + floor + "stone");
        platform.rounds.add("tp LegitPlatform 460.5 " + GROUND + " 400.5 -90 0");
        platform.rounds.add(floor + "air");
        platform.activity = "teleports and platforms";
        platform.activityCount = () -> platform.round;
        platform.activityMin = 12;
        r.add(platform);
        // The ground it walks on, taken away from the console, each time in a new place: gone in the server's world a
        // tick before the client is sent that. It walks in small circles.
        Role floorless = new Role("LegitFloor", true, 480.5, GROUND, 400.5, 0.0F, new Dummy() {
            @Override
            public void tick(Bot b) {
                b.forward = 1;
                b.yaw += 20.0F;
            }
        });
        for (int k = 0; k < 15; k++) {
            int x = 480 + 12 * k;
            floorless.rounds.add("tp LegitFloor " + x + ".5 " + GROUND + " 400.5 0 0");
            floorless.rounds.add("fill " + (x - 4) + " " + (GROUND - 2) + " 396 " + (x + 4) + " " + (GROUND - 1) + " 404 air");
        }
        floorless.activity = "teleports and floors taken away";
        floorless.activityCount = () -> floorless.round;
        floorless.activityMin = 12;
        r.add(floorless);
        r.add(boater());
        Role phase = new Role("CheatPhase", false, 500.5, GROUND, 0.5, -90.0F, Cheats.phase(503, 0.5),
                "PhaseA", "PhaseB", "PredictionA");
        phase.setup.add("fill 503 " + GROUND + " -3 503 " + (GROUND + 2) + " 4 stone");
        r.add(phase);
        r.add(new Role("CheatAirPlace", false, 500.5, GROUND, 100.5, -90.0F, Cheats.airPlace(), "ScaffoldF")
                .give("dirt", 64));
        Role scaffold = new Role("CheatScaffold", false, 500.5, 10, 200.5, 90.0F, Cheats.scaffold(500, 9, 200),
                "ScaffoldA", "ScaffoldB", "ScaffoldC", "ScaffoldE").give("dirt", 64);
        scaffold.setup.add(0, "fill 497 9 200 500 9 200 stone");
        r.add(scaffold);
        Fighter blockHitter = Cheats.blockHitter("BlockHitTarget");
        Role bh = new Role("LegitBlockHitter", true, -30.5, GROUND, 0.5, -90.0F, blockHitter);
        r.add(bh);
        r.add(new Role("BlockHitTarget", true, -27.5, GROUND, 0.5, 90.0F, target(-27.5, 0.5)));
        // The wear of the sword waits for the end of the block: the server ends none of an honest client's, and the first
        // release a client keeps back shows.
        Role critBlocker = new Role("LegitCritBlocker", true, -30.5, GROUND, 100.5, -90.0F,
                new CritBlocker("CritDummy", false)).give("diamond_sword", 1);
        critBlocker.activity = "sword blocks released";
        critBlocker.activityCount = () -> critBlocker.bot.usesReleased;
        critBlocker.activityMin = 15;
        critBlocker.never = "sword blocks ended by a slot packet (beyond one in ten)";
        critBlocker.neverCount = () -> Math.max(0, critBlocker.bot.usesEndedByServer - critBlocker.bot.usesReleased / 10);
        r.add(critBlocker);
        r.add(new Role("CritDummy", true, -28.5, GROUND, 100.5, 90.0F, new Dummy()));
        r.add(new Role("CheatNoRelease", false, -30.5, GROUND, 200.5, -90.0F, new CritBlocker("NoReleaseDummy", true),
                "PredictionA", "BadPacketsG", "AutoBlockC", "AutoBlockA").give("diamond_sword", 1));
        r.add(new Role("NoReleaseDummy", true, -28.5, GROUND, 200.5, 90.0F, new Dummy()));
        Role misplace = new Role("CheatMisplace", false, 600.5, GROUND, 0.5, -90.0F, Cheats.misplace("MisplaceDummy"),
                "MisplaceA");
        r.add(misplace);
        r.add(new Role("MisplaceDummy", true, 603.5, GROUND, 0.5, 90.0F, target(603.5, 0.5)));
        bh.activity = "block-hits";
        bh.activityCount = () -> bh.bot.entityClicks;
        bh.activityMin = 5;
        misplace.activity = "block-hits";
        misplace.activityCount = () -> misplace.bot.entityClicks;
        misplace.activityMin = 5;
        r.add(new Role("CheatSlotClick", false, 600.5, GROUND, 100.5, 0.0F, Cheats.slotBeyondWindow(), "CrasherB"));
        Role pingSpoof = new Role("CheatPingSpoof", false, 500.5, GROUND, 300.5, 0.0F, idle(), "PingSpoofG");
        pingSpoof.transactionDelayMs = 100;
        r.add(pingSpoof);
        // ---- join, rejoin and respawn (LiveHelper: spawn-on-join teleport, a slow join, respawn at spawn) ----
        Role rejoin = new Role("LegitRejoin", true, -100.5, GROUND, 0.5, 0.0F, new Dummy());
        rejoin.activity = "rejoins";
        rejoin.activityCount = () -> rejoin.rejoins;
        rejoin.activityMin = 2;
        r.add(rejoin);
        Role respawn = new Role("LegitRespawn", true, -100.5, GROUND, 4.5, 0.0F, new Dummy());
        respawn.activity = "respawns";
        respawn.activityCount = () -> respawn.bot.respawns;
        respawn.activityMin = 2;
        r.add(respawn);
        f.activity = "attacks";
        f.activityCount = () -> f.bot.attacksSent;
        f.activityMin = 10;
        Role b = r.get(3);
        b.activity = "blocks placed";
        b.activityCount = () -> builder.placements;
        b.activityMin = 5;
        c.activity = "stacks taken from the chest";
        c.activityCount = () -> chest.taken;
        c.activityMin = 2;
        return r;
    }

    private static String teleport(Role role) {
        return String.format(Locale.ROOT, "tp %s %.2f %.2f %.2f %.1f 0", role.name, role.x, role.y, role.z, role.yaw);
    }

    private static boolean inGround(Role role) {
        return role.bot.p.y < GROUND;
    }

    /**
     * A client sinks 0.1 a tick where its chunk has not arrived. One the server did not stop at the ground (likely
     * because it was still loading the chunk) stays below it for good: the server only stops a player that comes from
     * outside the blocks. So it is moved back until it stands, more than once where the chunk is late again.
     */
    private static void stand(TestServer server, List<Role> roles, List<String> sunk)
            throws IOException, InterruptedException {
        for (int i = 0; i < 10 && roles.stream().anyMatch(LiveServerTest::inGround); i++) {
            for (Role role : roles) {
                if (inGround(role)) {
                    sunk.add(String.format(Locale.ROOT, "%s (y=%.1f)", role.name, role.bot.p.y));
                    server.command(teleport(role));
                }
            }
            Thread.sleep(1000);
        }
    }

    /** Stands still with no input (tabbed out, or a cheat that changes only its packets). */
    private static Bot.Script idle() {
        return b -> {
            b.forward = 0;
            b.strafe = 0;
        };
    }

    private static Walker target(double x, double z) {
        Walker w = new Walker(x, z, 3);
        w.inventory = false;
        return w;
    }

    static String chestItems() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 27; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{Slot:").append(i).append("b,id:\"minecraft:").append(i % 2 == 0 ? "cobblestone" : "dirt")
                    .append("\",Count:16b}");
        }
        return sb.toString();
    }

    @Test
    void live() throws Exception {
        if (System.getProperty("live.scenario") != null && !"all".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        long seconds = Long.getLong("live.seconds", 60L);
        List<Role> roles = roles();
        if (MODERN) {
            // From 1.9 on the server ends a meal itself when the player changes slot.
            roles.removeIf(ro -> ro.name.equals("CheatGhostEater") || ro.name.equals("GhostDummy"));
        }
        String only = System.getProperty("live.only");
        if (only != null && !only.isEmpty()) {
            List<String> names = Arrays.asList(only.split(","));
            roles.removeIf(ro -> !names.contains(ro.name));
        }
        List<String> problems = new ArrayList<>();
        List<String> known = new ArrayList<>();
        List<String> sunk = new ArrayList<>();
        StringBuilder report = new StringBuilder();
        try (TestServer server = ModernServer.forOldClients("server")) {
            String helper = System.getProperty("live.helper");
            if (helper != null && !MODERN) {
                server.helper(Paths.get(helper));
            }
            // Bots join from this machine: without this their sockets are not taken for the players' own (BlinkG,
            // PingSpoofC/D and every rule that needs the client machine's acknowledgements would see nothing).
            server.start("local-network-test: true\n");
            // Every bot is traced from its join (the trace is armed while it is offline).
            for (Role role : roles) {
                server.command("ac trace " + role.name);
            }
            long seed = 0x5EED;
            for (Role role : roles) {
                role.bot = new Bot(role.name, seed++, role.script);
                role.bot.sensitivity = 0.35F + (float) (role.bot.random.nextInt(6)) * 0.05F;
                role.bot.fps = role.fps > 0 ? role.fps : Integer.getInteger("live.fps", 60);
                role.bot.steadyFrames = role.steadyFrames;
                role.bot.transactionDelayNanos = role.transactionDelayMs * 1_000_000L;
                role.bot.connect("127.0.0.1", server.port);
                Thread.sleep(120);
                if (MODERN) {
                    // One at a time: a login that takes longer than a second loses a keep-alive, and the next one ends it.
                    waitUntil(() -> role.bot.spawned || !role.bot.connected(), 10);
                }
            }
            waitUntil(() -> roles.stream().allMatch(ro -> ro.bot.spawned || !ro.bot.connected()), 30);
            for (Role role : roles) {
                server.command(teleport(role));
                server.command("effect " + role.name + " 11 100000 255 true");
            }
            // Arenas are built once a bot stands in them (the chunks are loaded), and later than BlockSync's 3 s window
            // after the chunks: only a settled chunk shows a check that is a tick ahead of the client.
            Thread.sleep(3500);
            stand(server, roles, sunk);
            for (Role role : roles) {
                for (String cmd : role.setup) {
                    server.command(cmd);
                }
            }
            Thread.sleep(2000);
            stand(server, roles, sunk);
            for (Role role : roles) {
                if (inGround(role)) {
                    problems.add(role.name + " stood in the ground at the start (y=" + role.bot.p.y + ")");
                }
            }
            int from = server.lines();
            for (Role role : roles) {
                role.bot.go = true;
            }
            ServerStops stops = ServerStops.start(server, seed, ServerStops.Kind.NONE);
            long begin = System.nanoTime();
            long end = begin + seconds * 1_000_000_000L;
            // Respawns and rejoins while the others play (the join and respawn S08s, BadPacketsM at join).
            String[] events = {"kill", "rejoin", "kill", "rejoin"};
            int next = 0;
            while (System.nanoTime() < end) {
                // Not a whole number of server ticks: the commands come at every place in the drains' rhythm.
                Thread.sleep(220 + (System.nanoTime() >>> 10) % 67);
                long at = (System.nanoTime() - begin) / 1_000_000_000L;
                for (Role role : roles) {
                    if (!role.rounds.isEmpty() && at >= (long) ROUND_SECONDS * (role.round + 1)) {
                        for (String cmd : role.rounds.get(role.round++ % role.rounds.size()).split("\n")) {
                            server.command(cmd);
                        }
                    }
                }
                if (next < events.length && at >= 10L * (next + 1) && at + 8 < seconds) {
                    if (events[next].equals("kill")) {
                        if (find(roles, "LegitRespawn") != null) {
                            server.command("kill LegitRespawn");
                        }
                    } else {
                        rejoin(find(roles, "LegitRejoin"), server.port, seed++);
                    }
                    next++;
                }
            }
            report.append(stops.end());
            for (Role role : roles) {
                role.bot.go = false;
            }
            Thread.sleep(1500);
            for (Role role : roles) {
                if (role.bot.disconnectReason != null) {
                    problems.add(role.name + " lost its connection: " + role.bot.disconnectReason);
                }
                role.bot.disconnect();
            }
            Thread.sleep(2500);
            server.close();
            List<String> errors = pluginErrors(server.output(0));
            for (String e : errors) {
                problems.add("server log: " + e);
            }
            Violations v = Violations.read(server.dataFolder().resolve("violations.log"));
            report.append("## Live-test (" + (MODERN ? "1.8.9-klienter på Paper " + System.getProperty("live.server")
                    : "rigtig Paper 1.8.8-server") + ", ").append(roles.size()).append(" bots, ")
                    .append(seconds).append(" s)\n\n");
            report.append("| Bot | Type | Flag | Forventet | Aktivitet | Resultat |\n|---|---|---|---|---|---|\n");
            for (Role role : roles) {
                Map<String, Integer> flags = v.byCheck(role.name);
                String result;
                if (role.legit) {
                    Map<String, Integer> unknown = new TreeMap<>(flags);
                    unknown.keySet().removeIf(c -> known(c) != null);
                    result = unknown.isEmpty() ? (flags.isEmpty() ? "OK (0 flag)" : "OK (kun kendte fejl)")
                            : "FEJL: falske flag";
                    if (!unknown.isEmpty()) {
                        problems.add(role.name + " (legit) was flagged: " + unknown);
                    }
                    for (String c : flags.keySet()) {
                        if (known(c) != null) {
                            known.add(role.name + ": " + c + " (" + known(c) + ")");
                        }
                    }
                } else {
                    boolean caught = false;
                    for (String c : role.expected) {
                        caught |= flags.containsKey(c);
                    }
                    result = caught ? "OK (fanget)" : "FEJL: ikke fanget";
                    int keptBack = keptBackUntilCaught(role, v);
                    if (keptBack > 2) {
                        problems.add(role.name + " kept back " + keptBack + " releases before it was caught");
                    }
                    if (!caught) {
                        problems.add(role.name + " (cheat) was not caught by " + role.expected + "; flags: " + flags);
                    }
                }
                String activity = "";
                if (role.activity != null) {
                    int n = role.activityCount.getAsInt();
                    activity = n + " " + role.activity;
                    if (n < role.activityMin) {
                        problems.add(role.name + " did too little: " + activity + " (at least " + role.activityMin
                                + ")");
                        result = "FEJL: for lidt aktivitet";
                    }
                }
                if (role.never != null) {
                    int n = role.neverCount.getAsInt();
                    activity += (activity.isEmpty() ? "" : ", ") + n + " " + role.never;
                    if (n > 0) {
                        problems.add(role.name + ": " + n + " " + role.never
                                + (role.neverWhy == null ? "" : " " + role.neverWhy.get()));
                        result = "FEJL: " + role.never;
                    }
                }
                report.append("| ").append(role.name).append(" | ").append(role.legit ? "legit" : "cheat")
                        .append(" | ").append(flags.isEmpty() ? "-" : flags.toString().replaceAll("[{}]", ""))
                        .append(" | ").append(role.legit ? "0 flag" : String.join(", ", role.expected))
                        .append(" | ").append(activity.isEmpty() ? role.bot.ticks + " ticks" : activity)
                        .append(String.format(Locale.ROOT, ", ender %.1f %.1f %.1f, %d teleports", role.bot.p.x,
                                role.bot.p.y, role.bot.p.z, role.bot.teleportsReceived))
                        .append(" | ").append(result).append(" |\n");
            }
            if (!known.isEmpty()) {
                report.append("\n### Flag på legit-bots, der ikke fejler testen\n\n");
                for (String k : known) {
                    report.append("- ").append(k.replace("|", "\\|")).append('\n');
                }
            }
            if (!sunk.isEmpty()) {
                report.append("\nSunket i jorden, før chunken var indlæst, og sat på plads igen før start: ")
                        .append(String.join(", ", sunk)).append(".\n");
            }
            if (!problems.isEmpty()) {
                report.append("\n### Problemer\n\n");
                for (String p : problems) {
                    report.append("- ").append(p.replace("|", "\\|")).append('\n');
                }
            }
            report.append("\nDetaljer: artifact `live-test-build<run>` (violations.log, server-log, traces pr. bot).\n");
            report.append("\n<details><summary>violations.log</summary>\n\n```\n");
            for (Violations.Entry e : v.entries) {
                report.append(e.line).append('\n');
            }
            report.append("```\n</details>\n");
            Files.write(dir.resolve(MODERN ? "live-old-client-report.md" : "live-test-report.md"),
                    report.toString().getBytes(StandardCharsets.UTF_8));
            System.out.println(report);
            if (from < 0) {
                fail("unreachable");
            }
        } finally {
            for (Role role : roles) {
                if (role.bot != null) {
                    role.bot.disconnect();
                }
            }
        }
        if (!problems.isEmpty()) {
            fail(problems.size() + " problem(s):\n" + String.join("\n", problems));
        }
    }

    /** NoItemRelease: how many releases the bot had kept back at its first confirmed violation. */
    private static int keptBackUntilCaught(Role role, Violations v) {
        long caught = v.of(role.name).stream().filter(e -> e.confirmed).mapToLong(Violations.Entry::millis).min()
                .orElse(Long.MAX_VALUE);
        return (int) role.bot.keptBack.stream().filter(at -> at <= caught).count();
    }

    /**
     * Lines of the server log that show the plugin failing: a stack frame of the plugin, a SEVERE/ERROR line, or a
     * packet task that threw on the main thread.
     */
    static List<String> pluginErrors(List<String> log) {
        List<String> out = new ArrayList<>();
        Pattern frame = Pattern.compile("at com\\.rajozost\\.");
        // FATAL "Error executing task": a packet handler threw on the server's main thread (e.g. a click on a slot
        // beyond the window that CrasherB let through).
        Pattern severe = Pattern.compile("(ERROR|SEVERE)\\]:|FATAL\\]: Error executing task");
        for (int i = 0; i < log.size(); i++) {
            String line = log.get(i);
            if (MODERN && (line.contains("yggdrasil") || line.contains("ViaVersion is already loaded"))) {
                continue; // no internet on the test machine; what ViaVersion says after each /reload
            }
            if (frame.matcher(line).find() || severe.matcher(line).find()) {
                // The exception line above the first frame says what happened.
                int start = i;
                while (start > 0 && log.get(start - 1).trim().startsWith("at ")) {
                    start--;
                }
                out.add((start > 0 ? log.get(start - 1).trim() + " / " : "") + line.trim());
                if (out.size() >= 10) {
                    break;
                }
            }
        }
        return out;
    }

    interface Check {
        boolean ok();
    }

    private static void waitUntil(Check c, int seconds) throws InterruptedException, IOException {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        while (!c.ok()) {
            if (System.nanoTime() > end) {
                throw new IOException("timed out");
            }
            Thread.sleep(100);
        }
    }
}
