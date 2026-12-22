package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.check.autototem.AutoTotemChecks;
import com.rajozost.anticheat.core.check.interact.ClickPointChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.check.refill.RefillChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.fasteat.FastEatChecks;
import com.rajozost.anticheat.core.check.regen.RegenChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackStepChecks;
import com.rajozost.anticheat.core.check.lag.FlushChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackWaitChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.antifireball.AntiFireballChecks;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.autorespawn.AutoRespawnChecks;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.pingspoof.KnockbackOrderChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.shift.ShiftChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.sprint.SprintChecks;
import com.rajozost.anticheat.core.strictness.AdaptiveStrictness;
import com.rajozost.anticheat.core.strictness.StrictnessPolicy;
import com.rajozost.anticheat.core.strictness.StrictnessSettings;
import com.rajozost.anticheat.core.check.lagscore.LagScoreChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwordBlocking;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.anchoraura.AnchorAuraChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalAuraChecks;
import com.rajozost.anticheat.core.rating.CheatRating;
import com.rajozost.anticheat.core.rating.CheckProfile;
import com.rajozost.anticheat.core.rating.LinkQuality;
import com.rajozost.anticheat.core.rating.Severity;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Replays every real trace in {@code corpus/corpus.tsv} through the core and the default checks. Legit traces must
 * not fail a single attack in any check (any failure is a model bug, never a threshold to raise); cheat traces must
 * raise violations in their expected checks, and fail no attack at all in a Reach/Hitbox check listed as {@code !ID}
 * (the hits must not be blamed on the wrong cheat). A legit trace listing {@code ~Family} was recorded with that
 * family's cheat on (an autoclicker in a legit fight): that family may fail it, every other may not. One listing
 * {@code ?ID} is unclear for that check: it may fail the trace, but not confirm it. Only the timer traces used a
 * timer, so no other trace may fail a timer check. WallA and WallC (and the hit gate of server-side hit validation) replay only traces with blocks (from
 * 2026-11-17, {@link TraceBlockView}): legit ones may not fail or refuse a single attack. SpeedB is not replayed; WallB
 * is, with every other player counting as cover (traces carry no deaths, game modes or mobs). Traces labelled
 * {@code pending} use a cheat no check can judge (FakeLag with a constant delay looks like real ping): they must
 * replay cleanly and may not fail a timer check, but other failures are allowed as the cheat may explain them.
 */
class CorpusTest {

    /** Adaptive strictness as shipped; {@code -Dadaptive.off=true} replays without it (research). */
    static final StrictnessSettings STRICTNESS = Boolean.getBoolean("adaptive.off") ? StrictnessSettings.OFF
            : StrictnessSettings.DEFAULTS;

    @TestFactory
    List<DynamicTest> corpus() throws IOException {
        CheckConfig defaults = withDisplace(CheckConfig.defaults());
        return corpus("", () -> defaults);
    }

    /** KnockbackDisplaceA/B are off by default (until they work live) but still measured on the corpus. */
    static CheckConfig withDisplace(CheckConfig c) {
        for (CheckType t : new CheckType[]{CheckType.KNOCKBACK_DISPLACE_A, CheckType.KNOCKBACK_DISPLACE_B,
                CheckType.KNOCKBACK_DISPLACE_C}) {
            c = c.with(t, c.get(t).withEnabled(true));
        }
        for (String id : System.getProperty("checks.off", "").split(",")) {
            if (!id.isEmpty()) {
                CheckType t = CheckType.byId(id);
                c = c.with(t, c.get(t).withEnabled(false));
            }
        }
        return c;
    }

    /** The same corpus under the ClaudeConfig preset: still 0 legit failures, every cheat still raised. */
    @TestFactory
    List<DynamicTest> corpusClaudeConfig() throws IOException {
        CheckConfig claude = withDisplace(ClaudeConfig.checks());
        return corpus("ClaudeConfig ", () -> claude);
    }

    private static List<DynamicTest> corpus(String prefix, Supplier<CheckConfig> cfg) throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        try (BufferedReader manifest = new BufferedReader(new InputStreamReader(
                resource("corpus.tsv"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = manifest.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.split("\t");
                tests.add(DynamicTest.dynamicTest(prefix + f[0], () -> check(prefix, f[0], f[1], f[2], cfg)));
            }
        }
        assertTrue(tests.size() >= 8);
        return tests;
    }

    /** {@code base}, except that a box holding a recorded block that changes the motion is not clear or calm. */
    static MotionView recorded(MotionView base, TraceWorld blocks) {
        return new MotionView() {
            @Override
            public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                return base.clear(a, b, c, d, e, f, acked) && (!blocks.recorded() || openCells(blocks, a, b, c, d, e, f,
                        false));
            }

            @Override
            public boolean calm(double a, double b, double c, double d, double e, double f, long acked) {
                return base.calm(a, b, c, d, e, f, acked) && (!blocks.recorded() || openCells(blocks, a, b, c, d, e, f,
                        true));
            }

            @Override
            public boolean plainFloor(double x, double y, double z, long acked) {
                // As BukkitMotionView: the block the friction is read from is not ice, packed ice or slime.
                return base.plainFloor(x, y, z, acked) && (!blocks.recorded() || !slippery(blocks.state(
                        (int) Math.floor(x), (int) Math.floor(y) - 1, (int) Math.floor(z))));
            }

            @Override
            public boolean alone(double a, double b, double c, double d, double e, double f) {
                return base.alone(a, b, c, d, e, f);
            }

            @Override
            public boolean stuck(double x, double y, double z, long acked) {
                return base.stuck(x, y, z, acked);
            }

            @Override
            public boolean unsupported(double a, double b, double c, double d, double e, double f, long acked) {
                return base.unsupported(a, b, c, d, e, f, acked);
            }

            @Override
            public boolean solidFloor(double a, double b, double c, double d, double feetY, long acked) {
                return blocks.recorded() && fullFloor(blocks, a, b, c, d, feetY);
            }
        };
    }

    /** Ice, packed ice or slime: a friction other than the plain 0.6 (a cell the trace did not record is air). */
    private static boolean slippery(int state) {
        if (state == BlockStates.UNKNOWN) {
            return false;
        }
        int id = state >>> 4;
        return id == 79 || id == 174 || id == 165;
    }

    /** Every recorded cell of the layer under the feet in the area is a full cube (a trace without blocks: false). */
    private static boolean fullFloor(TraceWorld w, double minX, double minZ, double maxX, double maxZ, double feetY) {
        if (!inWorld(minX, minZ, maxX, maxZ) || !((maxX - minX + 1.0D) * (maxZ - minZ + 1.0D) <= 512.0D)) {
            return false;
        }
        int y = (int) Math.floor(feetY - 0.001D);
        for (int x = (int) Math.floor(minX); x <= (int) Math.floor(maxX); x++) {
            for (int z = (int) Math.floor(minZ); z <= (int) Math.floor(maxZ); z++) {
                int s = w.state(x, y, z);
                if (s == BlockStates.UNKNOWN || !BlockShapes.fullCube(s >>> 4)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** As the plugin's {@code loaded(x, z)}: no chunk exists past the world border, so nothing there is judged. */
    private static boolean inWorld(double minX, double minZ, double maxX, double maxZ) {
        return minX > -3.0E7D && minZ > -3.0E7D && maxX < 3.0E7D && maxZ < 3.0E7D;
    }

    /**
     * True unless a recorded cell in the box holds a block with a collision box or one that changes the motion
     * (liquids, cobweb, vines), or for {@code calm} one that pushes or changes the motion behind the move's back
     * (liquids, pistons, soul sand, cobweb, as the plugin's {@code PUSHING}); cells the trace did not record count as
     * air, as in the traces without blocks.
     */
    private static boolean openCells(TraceWorld w, double minX, double minY, double minZ, double maxX, double maxY,
                                     double maxZ, boolean calm) {
        // As the plugin's BukkitMotionView (MAX_BLOCKS, world height): a box that large is not judged.
        if (!((maxX - minX + 1.0D) * (maxY - minY + 1.0D) * (maxZ - minZ + 1.0D) <= 512.0D) || minY < 0.0D
                || maxY >= 256.0D || !inWorld(minX, minZ, maxX, maxZ)) {
            return false;
        }
        for (int x = (int) Math.floor(minX); x <= (int) Math.floor(maxX); x++) {
            for (int z = (int) Math.floor(minZ); z <= (int) Math.floor(maxZ); z++) {
                if (!w.columnCertain(x, z)) {
                    return false; // on its way to the client, or not sent: what it stands in there is not known
                }
            }
            for (int y = (int) Math.floor(minY); y <= (int) Math.floor(maxY); y++) {
                for (int z = (int) Math.floor(minZ); z <= (int) Math.floor(maxZ); z++) {
                    int s = w.state(x, y, z);
                    if (s == BlockStates.UNKNOWN || s == 0) {
                        continue;
                    }
                    int id = s >>> 4;
                    if (calm ? (id >= 8 && id <= 11) || id == 29 || id == 33 || id == 34 || id == 36 || id == 88
                            || id == 30 : !BlockShapes.passable(id) || (id >= 8 && id <= 11) || id == 30 || id == 106) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static void check(String prefix, String file, String label, String expected, Supplier<CheckConfig> cfg)
            throws IOException {
        run(prefix, file, () -> resource(file), label, expected, cfg, null);
    }

    /** Hooks for {@link TraceSummaryTest}: every violation and packet, extra listeners, no corpus assertions. */
    interface Probe {
        void onViolation(com.rajozost.anticheat.core.check.Violation v);

        /** Sees each packet before the context does. */
        com.rajozost.anticheat.core.ConnectionEvents tap();

        void attach(PlayerContext ctx);

        void summary(String line);

        /**
         * The client's protocol. A 1.9+ client (ViaVersion) is wired as {@code CheckService.attach} wires one: its
         * combat without the edge interpretations and without mobs, and only the checks registered for it count
         * ({@link #registeredForVia}); the others still run, and their violations go to {@link #unregistered}.
         */
        default int protocol() {
            return Protocols.V1_8;
        }

        /** A violation of a check the plugin does not register for this client's version (not counted, not rated). */
        default void unregistered(com.rajozost.anticheat.core.check.Violation v) {
        }
    }

    /**
     * The checks {@code CheckService.attach} registers for a 1.9+ client (ViaVersion): its version branches
     * ({@code CheckService.VIA_FLAG_ONLY}) next to Reach, Hitbox, Misplace, Client and Crasher. Keep in step with that
     * method; what a class does not judge for the version (CriticalsC, InventoryWalkD from 1.13) it leaves out itself.
     */
    static boolean registeredForVia(CheckType t) {
        switch (t.family()) {
            case "Reach":
            case "Hitbox":
            case "Misplace":
            case "Timer":
            case "Client":
            case "Crasher":
            case "Prediction":
            case "GroundSpoof":
            case "Jump":
            case "Sprint":
            case "FastLadder":
            case "Phase":
            case "Speed":
            case "Fly":
            case "Step":
            case "NoSlow":
            case "Aim":
            case "AutoClicker":
            case "AutoBlock":
            case "KeepSprint":
            case "Criticals":
            case "Scaffold":
            case "Tower":
            case "FastPlace":
            case "FastBreak":
            case "AutoTool":
            case "Interact":
            case "Nuker":
            case "BadPackets":
            case "PacketOrder":
            case "InventoryWalk":
            case "ChestStealer":
            case "Refill":
            case "AutoPot":
            case "FastEat":
            case "FastBow":
            case "Regen":
            case "AntiFireball":
            case "Wall":
            case "Backtrack":
            case "FakeLag":
            case "Blink":
            case "TickBase":
            case "PingSpoof":
            case "KnockbackDelay":
            case "LagScore":
            case "KnockbackDisplace":
            case "HitSelect":
            case "Shift":
            case "AutoFish":
            case "HorseJump":
            case "AutoRespawn":
            case "CrystalAura":
            case "AnchorAura":
            case "AutoTotem":
                return true;
            default:
                return WTapChecks.judges(t) || VelocityChecks.judges(t) || VelocityHitChecks.judges(t)
                        || KillAuraChecks.judges(t) || PredictionChecks.judges(t);
        }
    }

    /** One trace through every replayable check, as the corpus runs it; with a probe, nothing is asserted. */
    static void run(String prefix, String file, IoSupplier source, String label, String expected,
                    Supplier<CheckConfig> serverCfg, Probe probe) throws IOException {
        // Adaptive strictness as the plugin runs it: every check reads the server config tightened per family by the
        // rating without that family (updated on each flag and once a second).
        AdaptiveStrictness adaptive = new AdaptiveStrictness(serverCfg, new StrictnessPolicy(STRICTNESS));
        Supplier<CheckConfig> cfg = adaptive::config;
        assertTrue(label.equals("legit") || label.equals("cheat") || label.equals("pending"), "label " + label);
        long[] firstFlagAt = {-1};
        long[] firstAlertAt = {-1};
        // The staff cheat rating as the plugin computes it (5 min half-life), fed every flag of every check.
        long halfLife = 300_000_000_000L;
        CheatRating rating = new CheatRating();
        int[] maxStep = new int[1];
        PlayerContext[] ctxHolder = new PlayerContext[1];
        long[] clock = new long[1];
        int[] peak = new int[1];
        double[] maxTrust = new double[1];
        double[] fastest = {1.0D, 1.0D};
        LagScoreChecks[] lagScoreHolder = new LagScoreChecks[1];
        boolean via = probe != null && Protocols.newerThan18(probe.protocol());
        ViolationSink rate = v -> {
            if (via && !registeredForVia(v.check)) {
                probe.unregistered(v);
                return;
            }
            if (probe != null) {
                probe.onViolation(v);
            }
            long now = clock[0];
            boolean timed = v.check == CheckType.TIMER_A || v.check == CheckType.TIMER_B;
            double speed = timed ? rating.timerSpeed(v.check, now) : 1.0D;
            fastest[0] = Math.max(fastest[0], v.check == CheckType.TIMER_A ? speed : 1.0D);
            fastest[1] = Math.min(fastest[1], v.check == CheckType.TIMER_B ? speed : 1.0D);
            double link = ctxHolder[0] == null ? 1.0D : LinkQuality.factor(v.check, ctxHolder[0].latency(), now);
            double trust = CheckProfile.flagTrust(v.check, Severity.of(v.check, v.magnitude, v.confirmed, speed),
                    v.confirmed, link);
            maxTrust[0] = Math.max(maxTrust[0], trust);
            peak[0] = Math.max(peak[0], rating.record(v.check, v.confirmed, trust, now, halfLife));
            if (v.check == CheckType.SHIFT_A && v.confirmed) {
                adaptive.shift(now);
            }
            adaptive.update(rating, now, halfLife);
            maxStep[0] = Math.max(maxStep[0], adaptive.maxStep());
            if (lagScoreHolder[0] != null && LagScoreChecks.counts(v.check)) {
                lagScoreHolder[0].onViolation(v);
            }
        };
        CombatChecks[] holder = new CombatChecks[1];
        int[] combatReports = new int[CheckType.values().length];
        CombatChecks checks = new CombatChecks(cfg, v -> {
            rate.onViolation(v);
            combatReports[v.check.ordinal()]++;
            if (firstAlertAt[0] < 0) {
                firstAlertAt[0] = holder[0].evaluatedAttacks();
            }
            if (firstFlagAt[0] < 0 && v.confirmed) {
                firstFlagAt[0] = holder[0].evaluatedAttacks();
            }
        });
        holder[0] = checks;
        TimerChecks timer = new TimerChecks(cfg, rate);
        KillAuraChecks killAura = new KillAuraChecks(cfg, rate);
        LagChecks lag = new LagChecks(cfg, rate);
        // Traces carry no blocks: judged as if in open air, which is stricter than the plugin.
        VelocityChecks velocity = new VelocityChecks(cfg, rate);
        AutoClickerChecks clicker = new AutoClickerChecks(cfg, rate);
        CriticalsChecks criticals = new CriticalsChecks(cfg, rate);
        MotionView openAir = (a, b, c, d, e, f, acked) -> true;
        KeepSprintChecks keepSprint = new KeepSprintChecks(cfg, rate);
        // 1.9+: sword blocks as a server with ViaVersion's default settings gives them.
        int swords = via ? SwordBlocking.SHIELD_PATCH | SwordBlocking.SWORD_ITEM : 0;
        NoSlowChecks noSlow = new NoSlowChecks(cfg, rate, swords);
        // The test server's floors are plain blocks (no ice or slime).
        MotionView plainOpenAir = new MotionView() {
            @Override
            public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                return true;
            }

            @Override
            public boolean plainFloor(double x, double y, double z, long acked) {
                return true;
            }
        };
        SpeedChecks speed = new SpeedChecks(cfg, rate);
        // SpeedA lets blocks only slow a move, so it replays without them; SpeedB judges only where the box is
        // certainly free of blocks, which traces cannot tell, so it is not replayed.
        MotionView calmNoBlocks = new MotionView() {
            @Override
            public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                return false;
            }

            @Override
            public boolean calm(double a, double b, double c, double d, double e, double f, long acked) {
                return true;
            }

            @Override
            public boolean plainFloor(double x, double y, double z, long acked) {
                return true;
            }
        };
        KnockbackDelayChecks knockbackDelay = new KnockbackDelayChecks(cfg, rate);
        KnockbackDisplaceChecks knockbackDisplace = new KnockbackDisplaceChecks(cfg, rate);
        FastBreakChecks fastBreak = new FastBreakChecks(cfg, rate);
        AutoToolChecks autoTool = new AutoToolChecks(cfg, rate);
        FastPlaceChecks fastPlace = new FastPlaceChecks(cfg, rate);
        ScaffoldChecks scaffold = new ScaffoldChecks(cfg, rate);
        // InteractA on traces with blocks only (as WallA); B counts every other player as cover, as WallB.
        InteractChecks interact = new InteractChecks(cfg, rate);
        // Open air on a plain floor, as for NoSlow; FlyB needs the blocks under the feet, so it never judges here.
        FlyChecks fly = new FlyChecks(cfg, rate);
        PingSpoofChecks pingSpoof = new PingSpoofChecks(cfg, rate);
        KnockbackOrderChecks knockbackOrder = new KnockbackOrderChecks(cfg, rate);
        BadPacketsChecks badPackets = new BadPacketsChecks(cfg, rate);
        HorseJumpChecks horseJump = new HorseJumpChecks(cfg, rate);
        AntiFireballChecks fireball = new AntiFireballChecks(cfg, rate);
        AutoRespawnChecks autoRespawn = new AutoRespawnChecks(cfg, rate);
        AutoFishChecks autoFish = new AutoFishChecks(cfg, rate);
        NukerChecks nuker = new NukerChecks(cfg, rate);
        PacketOrderChecks packetOrder = new PacketOrderChecks(cfg, rate);
        AutoBlockChecks autoBlock = new AutoBlockChecks(cfg, rate, swords);
        ChestStealerChecks stealer = new ChestStealerChecks(cfg, rate);
        AutoPotChecks autoPot = new AutoPotChecks(cfg, rate);
        RefillChecks refill = new RefillChecks(cfg, rate);
        FastEatChecks fastEat = new FastEatChecks(cfg, rate, timer);
        FastBowChecks fastBow = new FastBowChecks(cfg, rate, timer);
        RegenChecks regen = new RegenChecks(cfg, rate, timer);
        TowerChecks tower = new TowerChecks(cfg, rate);
        TickBaseChecks tickBase = new TickBaseChecks(cfg, rate);
        BacktrackWaitChecks backtrackWait = new BacktrackWaitChecks(cfg, rate);
        BacktrackStepChecks backtrackStep = new BacktrackStepChecks(cfg, rate);
        FlushChecks flush = new FlushChecks(cfg, rate);
        CrasherChecks crasher = new CrasherChecks(cfg, rate);
        WTapChecks wtap = new WTapChecks(cfg, rate);
        HitSelectChecks hitSelect = new HitSelectChecks(cfg, rate);
        VelocityHitChecks velocityHit = new VelocityHitChecks(cfg, rate);
        ShiftChecks shift = new ShiftChecks(cfg, rate);
        // The 1.21.2+ branches of JumpA, InventoryWalkC, SprintA and RefillA/B (keys read before ViaVersion); a trace
        // without keys gives them nothing.
        JumpChecks keyedJump = new JumpChecks(cfg, rate);
        InventoryWalkChecks keyedWalk = new InventoryWalkChecks(cfg, rate);
        ModernRefillChecks modernRefill = new ModernRefillChecks(cfg, rate);
        SprintChecks keyedSprint = new SprintChecks(cfg, rate);
        InventoryChecks inventory = new InventoryChecks(cfg, rate);
        BlockHitChecks blockHit = new BlockHitChecks(cfg, rate);
        // Traces carry no deaths, game modes or mobs: every other player counts as cover.
        EntityWallChecks entityWalls = new EntityWallChecks(cfg, rate);
        // WallA/WallC and the hit gate, on traces with blocks only (from 2026-11-17).
        WallChecks walls = new WallChecks(cfg, rate);
        long[] wallGate = new long[3]; // hits asked, refused through a wall, refused aimed through a wall
        int[] notOk = new int[1];
        int[] cancelled = new int[1];
        int[] laggedHits = new int[1];
        int[] stalledHits = new int[1];
        HitValidator validator = new HitValidator(cfg);
        boolean[] stateKnown = new boolean[1];
        try (InputStream in = new BufferedInputStream(source.open())) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctxHolder[0] = ctx;
            if (via) {
                // Other versions give mobs other boxes: their hits on mobs are not judged (CheckService.attach).
                ctx.setTrackMobs(false);
            }
            lagScoreHolder[0] = new LagScoreChecks(cfg, rate, ctx);
            ctx.addTickListener(lagScoreHolder[0]);
            if (probe != null) {
                probe.attach(ctx);
            }
            ctx.addTickListener((p, nanos) -> clock[0] = nanos);
            int[] strictTicks = new int[1];
            ctx.addTickListener((p, nanos) -> {
                if (++strictTicks[0] >= 20) {
                    strictTicks[0] = 0;
                    adaptive.update(rating, nanos, halfLife);
                }
            });
            ctx.addAttackListener((p, a) -> {
                // A trace started mid-session knows the attacker's position and look only once packets carried them.
                if (a.status != AttackResult.Status.OK
                        && !(a.status == AttackResult.Status.NO_ATTACKER_STATE && !stateKnown[0])) {
                    notOk[0]++;
                }
            });
            ctx.addTickListener((p, nanos) -> stateKnown[0] |= p.self().hasPosition() && p.self().hasLook());
            // Every listener list a check implements, as Session.register does in the plugin (CombatChecks releases
            // held reports on ticks, TimerChecks reads teleport answers).
            ctx.addListeners(checks);
            ctx.addAttackListener(validator);
            ctx.addListeners(timer);
            if (via) {
                ctx.addListeners(new CrystalAuraChecks(cfg, rate));
                ctx.addListeners(new AnchorAuraChecks(cfg, rate));
                ctx.addListeners(new AutoTotemChecks(cfg, rate));
                ctx.addListeners(new ClickPointChecks(cfg, rate));
            }
            ctx.addAttackListener(killAura);
            ctx.addTickListener(killAura);
            ctx.addFlagListener(killAura);
            ctx.addItemUseListener(killAura);
            ctx.addPlaceListener(killAura);
            ctx.addInteractListener(killAura);
            ctx.addDigListener(killAura);
            ctx.addAttackListener(lag);
            ctx.addTickListener(lag);
            ctx.addTransactionListener(lag);
            ctx.addKeepAliveListener(lag);
            ctx.addMotionListener(lag);
            // Traces with blocks (from 2026-11-17): the views also refuse boxes holding a recorded block that changes the
            // motion (water, a web, a wall), as the plugin's do; cells the trace did not record count as air.
            TraceWorld blocks = new TraceWorld();
            TraceBlockView wallView = new TraceBlockView(blocks);
            // Velocity and Fly also see the walls a trace without blocks shows and the flight it allows.
            TraceHints hints = new TraceHints();
            MotionView velocityView = hints.view(recorded(plainOpenAir, blocks), ctx, true);
            MotionView flyView = hints.view(recorded(plainOpenAir, blocks), ctx, true);
            // As the plugin's BukkitMotionView: no move is judged while the server lets the client fly.
            MotionView keepSprintView = hints.view(recorded(plainOpenAir, blocks), ctx, false);
            MotionView noSlowView = hints.view(recorded(plainOpenAir, blocks), ctx, false);
            MotionView speedView = hints.view(recorded(calmNoBlocks, blocks), ctx, false);
            int[] gateTargets = new int[64];
            int[] gateCount = new int[1];
            long[] wallMark = new long[1];
            ctx.addAttackListener(walls);
            ctx.addTickListener(walls);
            ctx.addAttackListener((p, a) -> {
                if (a.status == AttackResult.Status.OK && gateCount[0] < gateTargets.length) {
                    gateTargets[gateCount[0]++] = a.targetId;
                }
            });
            ctx.addTickListener((p, nanos) -> {
                wallView.at(nanos);
                if (!blocks.recorded()) {
                    if (p.self().hasPosition() && p.self().positionExact()) {
                        hints.position(p.self().x(), p.self().y(), p.self().z());
                    }
                    gateCount[0] = 0;
                    walls.clear();
                    interact.clear();
                    return;
                }
                // The server applies the tick's hits right after the network thread released them.
                for (int i = 0; i < gateCount[0]; i++) {
                    int v = walls.refuseHit(gateTargets[i], wallView, nanos, WallChecks.NEVER);
                    wallGate[0]++;
                    if (v == WallChecks.GATE_WALL) {
                        wallGate[1]++;
                    } else if (v == WallChecks.GATE_AIM) {
                        wallGate[2]++;
                    }
                }
                gateCount[0] = 0;
                walls.drain(wallView, nanos, WallChecks.NEVER, ++wallMark[0], wallMark[0]);
                interact.drain(wallView, nanos, InteractChecks.NEVER, wallMark[0], wallMark[0]);
            });
            // The chunk columns the client has, before any check of the tick reads a block.
            ctx.addTickListener((p, nanos) -> blocks.at(p.latency().ackedSequence()));
            // ScaffoldF/H and NukerB on traces that name their scan boxes (from 2026-12-22): the clicked or dug block's
            // state the client certainly had, as the plugin's BlockSync passes it on the main thread.
            WorldClicks clicks = new WorldClicks();
            ctx.addPlaceListener(clicks);
            ctx.addDigListener(clicks);
            ctx.addTickListener((p, nanos) -> {
                if (wallView.scans()) {
                    clicks.judge(p, wallView, scaffold, nuker);
                }
                clicks.n = 0;
            });
            ctx.addAttackListener(velocity);
            ctx.addTickListener(velocity);
            ctx.addMotionListener(velocity);
            ctx.addItemUseListener(velocity);
            ctx.addTickListener((p, nanos) -> velocity.drain(velocityView));
            ctx.addTickListener(clicker);
            ctx.addTickListener(criticals);
            ctx.addAttackListener(criticals);
            ctx.addTransactionListener(criticals);
            ctx.addAttackListener(keepSprint);
            ctx.addTickListener(keepSprint);
            ctx.addMotionListener(keepSprint);
            ctx.addFlagListener(keepSprint);
            ctx.addTickListener((p, nanos) -> keepSprint.drain(keepSprintView));
            ctx.addTickListener(noSlow);
            ctx.addMotionListener(noSlow);
            ctx.addItemUseListener(noSlow);
            ctx.addFlagListener(noSlow);
            ctx.addTickListener((p, nanos) -> noSlow.drain(noSlowView));
            ctx.addTickListener(speed);
            ctx.addMotionListener(speed);
            ctx.addTickListener((p, nanos) -> speed.drain(speedView));
            ctx.addMotionListener(knockbackDelay);
            ctx.addTransactionListener(knockbackDelay);
            ctx.addTickListener(knockbackDelay);
            ctx.addAttackListener(knockbackDisplace);
            ctx.addTickListener(knockbackDisplace);
            ctx.addDigListener(fastBreak);
            ctx.addTickListener(fastBreak);
            ctx.addFlagListener(autoTool);
            ctx.addDigListener(autoTool);
            ctx.addTickListener(autoTool);
            ctx.addMotionListener(fastBreak);
            ctx.addPlaceListener(fastPlace);
            ctx.addTickListener(fastPlace);
            ctx.addItemUseListener(fastPlace);
            ctx.addPlaceListener(scaffold);
            ctx.addTickListener(scaffold);
            if (via) {
                // The main thread's drain (WallService): the fuzzer's client never swims or crawls.
                ctx.addTickListener((p, nanos) -> scaffold.drain(ModernClientReplay.DRY));
            }
            ctx.addPlaceListener(interact);
            ctx.addDigListener(interact);
            ctx.addPacketFieldListener(interact);
            ctx.addTickListener(interact);
            ctx.addAttackListener(entityWalls);
            ctx.addTickListener(entityWalls);
            ctx.addTickListener(fly);
            ctx.addListeners(pingSpoof);
            ctx.addListeners(knockbackOrder);
            ctx.addTransactionListener(badPackets);
            ctx.addTickListener(badPackets);
            ctx.addFlagListener(badPackets);
            ctx.addItemUseListener(badPackets);
            ctx.addTeleportAnswerListener(badPackets);
            ctx.addVehicleListener(badPackets);
            ctx.addWindowListener(badPackets);
            ctx.addPacketFieldListener(badPackets);
            ctx.addVehicleListener(horseJump);
            ctx.addTickListener(horseJump);
            ctx.addTickListener(fireball);
            ctx.addHealthListener(autoRespawn);
            ctx.addDeathListener(autoRespawn);
            ctx.addTickListener(autoRespawn);
            ctx.addStatusListener(autoRespawn);
            ctx.addFishListener(autoFish);
            ctx.addTransactionListener(autoFish);
            ctx.addTickListener(autoFish);
            ctx.addItemUseListener(autoFish);
            ctx.addFlagListener(autoFish);
            ctx.addDigListener(nuker);
            ctx.addTickListener(nuker);
            ctx.addPacketFieldListener(nuker);
            ctx.addDigListener(packetOrder);
            ctx.addPlaceListener(packetOrder);
            ctx.addInteractListener(packetOrder);
            ctx.addFlagListener(packetOrder);
            ctx.addTickListener(packetOrder);
            ctx.addWindowListener(packetOrder);
            ctx.addFlagListener(autoBlock);
            ctx.addItemUseListener(autoBlock);
            ctx.addPlaceListener(autoBlock);
            ctx.addTickListener(autoBlock);
            ctx.addWindowListener(stealer);
            ctx.addTransactionListener(stealer);
            ctx.addTickListener(stealer);
            ctx.addPlaceListener(stealer);
            ctx.addFlagListener(autoPot);
            ctx.addPlaceListener(autoPot);
            ctx.addDigListener(autoPot);
            ctx.addTickListener(autoPot);
            ctx.addHealthListener(autoPot);
            ctx.addWindowListener(refill);
            ctx.addTickListener(refill);
            ctx.addItemUseListener(fastEat);
            ctx.addTickListener(fastEat);
            ctx.addItemUseListener(fastBow);
            ctx.addTickListener(fastBow);
            ctx.addFlagListener(fastBow);
            ctx.addHealthListener(regen);
            ctx.addTickListener(regen);
            ctx.addPlaceListener(tower);
            ctx.addTickListener(tower);
            ctx.addMotionListener(tower);
            ctx.addTransactionListener(tickBase);
            ctx.addTickListener(tickBase);
            ctx.addAttackListener(tickBase);
            ctx.addListeners(backtrackWait);
            ctx.addListeners(backtrackStep);
            ctx.addListeners(flush);
            ctx.addListeners(wtap);
            ctx.addFlagListener(hitSelect);
            ctx.addTickListener(hitSelect);
            ctx.addMotionListener(hitSelect);
            ctx.addItemUseListener(hitSelect);
            ctx.addAttackListener(velocityHit);
            ctx.addTickListener(velocityHit);
            ctx.addMotionListener(velocityHit);
            ctx.addItemUseListener(blockHit);
            ctx.addFlagListener(blockHit);
            ctx.addMotionListener(blockHit);
            ctx.addTransactionListener(blockHit);
            ctx.addTickListener(blockHit);
            ctx.addMotionListener(fly);
            ctx.addTickListener((p, nanos) -> fly.drain(flyView));
            ctx.addAttackListener(shift);
            ctx.addTickListener(shift);
            ctx.addListeners(keyedJump);
            ctx.addListeners(keyedWalk);
            ctx.addListeners(modernRefill);
            ctx.addListeners(keyedSprint);
            ctx.addTickListener((p, nanos) -> keyedSprint.drain(noSlowView));
            ctx.addTickListener(inventory);
            ConnectionEventsTee feed = new ConnectionEventsTee(ctx, new CrasherFeed(ctx, crasher) {
                @Override
                public void serverAbilities(long nanos, int flags, float flySpeed, float walkSpeed) {
                    super.serverAbilities(nanos, flags, flySpeed, walkSpeed);
                    hints.serverAbilities();
                }

                @Override
                public void clientAbilities(long nanos, int flags) {
                    super.clientAbilities(nanos, flags);
                    hints.clientAbilities(flags);
                }

                @Override
                public void traceBlock(long nanos, int x, int y, int z, int state) {
                    super.traceBlock(nanos, x, y, z, state);
                    TraceBlockView.block(blocks, wallView, nanos, x, y, z, state);
                }

                @Override
                public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
                    super.traceChunk(nanos, kind, chunkX, chunkZ);
                    blocks.chunk(kind, chunkX, chunkZ, ctx.latency().sentSequence());
                }

                @Override
                public void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
                    super.traceScan(nanos, reset, x0, y0, z0, x1, y1, z1);
                    TraceBlockView.scan(blocks, wallView, nanos, reset, x0, y0, z0, x1, y1, z1);
                }

                @Override
                public void serverFishSignal(long nanos, int kind, int hookId, int b, int c, int d) {
                    super.serverFishSignal(nanos, kind, hookId, b, c, d);
                    // FishBaitService calls baitSent right after this record; it judges the invisible variants only
                    // (silent = 0, move = 1).
                    if (kind == ConnectionEvents.FISH_BAIT) {
                        autoFish.baitSent(ctx, null, b == 0 || b == 1);
                    }
                }

                @Override
                public void clientAttack(long nanos, int entityId) {
                    super.clientAttack(nanos, entityId);
                    // Runs right after the context saw the attack: would the plugin have cancelled it?
                    if (ctx.lastAttackPointExcess() > 0) {
                        cancelled[0]++;
                    }
                    if (lag.laggedHit(ctx, nanos)) {
                        laggedHits[0]++;
                    }
                    if (ctx.answersStalled(nanos)) {
                        stalledHits[0]++;
                    }
                }
            });
            reader.replay(probe == null ? feed : new ConnectionEventsTee(probe.tap(), feed));
            // LatencyTracker itself ignores answers to transactions written before a mid-session trace began.
            if (probe == null) {
                assertEquals(0, ctx.latency().anomalyCount(), "transaction anomalies");
            }
        }
        StringBuilder summary = new StringBuilder(prefix + String.format("%-28s %-5s %4d attacks (%d not evaluated):",
                file, label, checks.evaluatedAttacks(), notOk[0]));
        for (CheckType t : CheckType.values()) {
            if (t == CheckType.VELOCITY_H) {
                summary.append(String.format(" %s %d/%d (%d of %d cut)", t.id(), velocity.failures(t),
                        velocity.violations(t), velocity.afterCuts(), velocity.afterJudged()));
            } else if (VelocityChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d", t.id(), velocity.failures(t), velocity.violations(t)));
            } else if (t.family().equals("Timer")) {
                summary.append(String.format(" %s %d/%d", t.id(), timer.failedTicks(t), timer.violations(t)));
            } else if (KillAuraChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d", t.id(), killAura.failures(t), killAura.violations(t)));
            } else if (LagChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d", t.id(), lag.failures(t), lag.violations(t)));
            } else if (t == CheckType.AUTOCLICKER_B) {
                summary.append(String.format(" %s %d/%d (lowest ratio %.2f)", t.id(), clicker.failures(t),
                        clicker.violations(t), clicker.minRhythmRatio()));
            } else if (t == CheckType.AUTOCLICKER_C) {
                summary.append(String.format(" %s %d/%d (max %d in 0.5 s)", t.id(), clicker.failures(t),
                        clicker.violations(t), clicker.maxBurstClicks()));
            } else if (t == CheckType.AUTOCLICKER_D) {
                summary.append(String.format(" %s %d/%d (max %d of 100 one-tick)", t.id(), clicker.failures(t),
                        clicker.violations(t), clicker.maxOneTickIntervals()));
            } else if (t == CheckType.AUTOCLICKER_E) {
                summary.append(String.format(" %s %d/%d (max %d tight in a row)", t.id(), clicker.failures(t),
                        clicker.violations(t), clicker.maxTightRun()));
            } else if (AutoClickerChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (max %.1f cps)", t.id(), clicker.failures(t),
                        clicker.violations(t), clicker.maxWindowCps()));
            } else if (CriticalsChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d", t.id(), criticals.failures(t), criticals.violations(t)));
            } else if (t == CheckType.KEEPSPRINT_B) {
                summary.append(String.format(" %s %d/%d (%d passed, min kept x%.2f)", t.id(), keepSprint.failures(t),
                        keepSprint.violations(t), keepSprint.passes(t), keepSprint.minKept()));
            } else if (KeepSprintChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d sprint hits, %d passed, echo %d/%d, max kept x%.2f)",
                        t.id(), keepSprint.failures(), keepSprint.violations(), keepSprint.sprintHits(),
                        keepSprint.passes(), keepSprint.echoPasses(), keepSprint.echoFailures(), keepSprint.maxKept()));
            } else if (NoSlowChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d uses, %d unknown, %d ticks, %d passed, max +%.3f, "
                                + "%d attacks while using)", t.id(), noSlow.failures(), noSlow.violations(),
                        noSlow.uses(), noSlow.unknownUses(), noSlow.usingTicks(), noSlow.passes(), noSlow.maxExcess(),
                        noSlow.attacksWhileUsing()));
            } else if (SpeedChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d judged, max %+.4f)", t.id(), speed.failures(t),
                        speed.violations(t), t == CheckType.SPEED_A ? speed.judged() : t == CheckType.SPEED_C ? speed.walked() : speed.directed(),
                        speed.maxSeen(t)));
            } else if (KnockbackDelayChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d knockbacks, %d held, %d held 15ms+, longest %.0fms)",
                        t.id(), knockbackDelay.failures(t), knockbackDelay.violations(t), knockbackDelay.judged(),
                        knockbackDelay.delayed(), knockbackDelay.slowed(), knockbackDelay.maxOnsetMs()));
            } else if (KnockbackDisplaceChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d hits, max flick %.1f, missed %.1f, added angles %d, step %.5f)",
                        t.id(), knockbackDisplace.failures(t), knockbackDisplace.violations(t),
                        knockbackDisplace.judged(), knockbackDisplace.maxFlick(), knockbackDisplace.maxMissedFlick(),
                        knockbackDisplace.addedAngles(), knockbackDisplace.mouseStep()));
            } else if (FastBreakChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d breaks, max x%.2f)", t.id(), fastBreak.failures(),
                        fastBreak.violations(), fastBreak.judged(), fastBreak.maxSpeed()));
            } else if (AutoToolChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d switched digs, longest same-tick streak %d, %d of 16 hits switched)",
                        t.id(), autoTool.failures(t), autoTool.violations(t), autoTool.judged(),
                        autoTool.longestStreak(), autoTool.mostSwaps()));
            } else if (FastPlaceChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d clicks, longest runs %d/%d/%d, %d same-tick)", t.id(),
                        fastPlace.failures(t), fastPlace.violations(t), fastPlace.judged(), fastPlace.longestRun(1),
                        fastPlace.longestRun(2), fastPlace.longestRun(3), fastPlace.sameTickClicks()));
            } else if (ScaffoldChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d clicks, %d turns)", t.id(), scaffold.failures(t),
                        scaffold.violations(t), scaffold.judged(), scaffold.turnsJudged()));
            } else if (InteractChecks.judges(t)) {
                if (t != CheckType.INTERACT_A) {
                    summary.append(String.format(" %s %d/%d (%d digs, %d with a player near)", t.id(),
                            interact.failures(t), interact.violations(t), interact.digsJudged(),
                            interact.playerJudged()));
                } else {
                    summary.append(String.format(" %s %d/%d (%d judged with blocks)", t.id(), interact.failures(t),
                            interact.violations(t), interact.wallJudged()));
                }
            } else if (t == CheckType.PINGSPOOF_G) {
                summary.append(String.format(Locale.ROOT, " %s %d/%d (%d windows, largest gap %.1f ms)", t.id(),
                        pingSpoof.failures(t), pingSpoof.violations(t), pingSpoof.gapJudged(),
                        pingSpoof.gapJudged() == 0 ? 0.0D : pingSpoof.maxGapNanos() / 1e6));
            } else if (KnockbackOrderChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d knockbacks read, %d ahead of the answer)", t.id(),
                        knockbackOrder.failures(), knockbackOrder.violations(), knockbackOrder.judged(),
                        knockbackOrder.ahead()));
            } else if (PingSpoofChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d keep-alives)", t.id(), pingSpoof.failures(t),
                        pingSpoof.violations(t), pingSpoof.judged()));
            } else if (ShiftChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (max %d shifted, %s)", t.id(), shift.check().failures(),
                        shift.check().violations(), shift.maxGroups(), shift.summary()));
            } else if (LagScoreChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (max %.2f)", t.id(), lagScoreHolder[0].failures(),
                        lagScoreHolder[0].violations(), lagScoreHolder[0].maxScore()));
            } else if (BadPacketsChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d answers, max unanswered %.0fms)", t.id(),
                        badPackets.failures(t), badPackets.violations(t), badPackets.judged(),
                        badPackets.maxExcessNanos() / 1e6));
            } else if (AutoRespawnChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d respawns, fewest %d ticks)", t.id(), autoRespawn.failures(),
                        autoRespawn.violations(), autoRespawn.judged(), autoRespawn.fewestTicks()));
            } else if (AntiFireballChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d fireball hits)", t.id(), fireball.failures(t),
                        fireball.violations(t), fireball.judged()));
            } else if (HorseJumpChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d horse jumps)", t.id(), horseJump.failures(),
                        horseJump.violations(), horseJump.judged()));
            } else if (BlockHitChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d episodes)", t.id(), blockHit.failures(),
                        blockHit.violations(), blockHit.episodes()));
            } else if (HitSelectChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d landed hits, best %d, %d first hits)", t.id(),
                        hitSelect.failures(t), hitSelect.violations(t), hitSelect.samples(), hitSelect.bestOnTime(),
                        hitSelect.engagements()));
            } else if (VelocityHitChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d knockbacks in fights, %d hit in the tick, lowest 10^%.1f)",
                        t.id(), velocityHit.failures(), velocityHit.violations(), velocityHit.samples(),
                        velocityHit.knockbackHits(), velocityHit.lowestLog()));
            } else if (t == CheckType.WTAP_D || t == CheckType.WTAP_E) {
                summary.append(String.format(" %s %d/%d (%d resets after hits on players, best %d %s)", t.id(),
                        wtap.failures(t), wtap.violations(t), wtap.lockJudged(),
                        t == CheckType.WTAP_D ? wtap.bestLocked() : wtap.bestDelayRun(),
                        t == CheckType.WTAP_D ? "locked of 20" : "in a row at one delay"));
            } else if (WTapChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d resets)", t.id(), wtap.failures(t), wtap.violations(t),
                        wtap.judged()));
            } else if (t == CheckType.AUTOFISH_B) {
                // No trace holds a bait.
            } else if (AutoFishChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d reel-ins)", t.id(), autoFish.failures(),
                        autoFish.violations(), autoFish.judged()));
            } else if (NukerChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d dig ticks, %d aborts/finishes)", t.id(),
                        nuker.failures(t), nuker.violations(t), nuker.judgedTicks(), nuker.wrongJudged()));
            } else if (PacketOrderChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d ticks)", t.id(), packetOrder.failures(t),
                        packetOrder.violations(t), t == CheckType.PACKETORDER_A ? packetOrder.judgedTargetTicks()
                                : t == CheckType.PACKETORDER_D ? packetOrder.judgedOrderTicks()
                                : t == CheckType.PACKETORDER_E ? packetOrder.judgedClickTicks()
                                : packetOrder.judgedDigTicks()));
            } else if (AutoBlockChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d)", t.id(), autoBlock.failures(t),
                        autoBlock.violations(t), t == CheckType.AUTOBLOCK_A ? autoBlock.judgedClicks()
                                : autoBlock.judgedTicks()));
            } else if (ChestStealerChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d windows, %d click ticks)", t.id(), stealer.failures(t),
                        stealer.violations(t), stealer.windowsJudged(), stealer.burstTicksJudged()));
            } else if (AutoPotChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d ticks, %d uses)", t.id(), autoPot.failures(t),
                        autoPot.violations(t), autoPot.ticksJudged(), autoPot.usesJudged()));
            } else if (RefillChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d clicks, %d opens)", t.id(), refill.failures(t),
                        refill.violations(t), refill.clicksJudged(), refill.opensJudged()));
            } else if (FastEatChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d eats)", t.id(), fastEat.failures(), fastEat.violations(),
                        fastEat.judged()));
            } else if (FastBowChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d shots, %d judged releases)", t.id(), fastBow.failures(t),
                        fastBow.violations(t), fastBow.judged(), fastBow.releasesJudged()));
            } else if (CrasherChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d packets, %d clicks)", t.id(), crasher.failures(t),
                        crasher.violations(t), crasher.packets(), crasher.clicksJudged()));
            } else if (BacktrackWaitChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d pairs, max t %.1f; %d of %d answers after moves late, evidence"
                        + " %d)", t.id(), backtrackWait.failures(), backtrackWait.violations(), backtrackWait.pairs(),
                        backtrackWait.maxZ(), backtrackWait.splitLate(), backtrackWait.splitJudged(),
                        backtrackWait.splitEvidence()));
            } else if (BacktrackStepChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d of %d fights stepped)", t.id(), backtrackStep.failures(),
                        backtrackStep.violations(), backtrackStep.steppedFights(), backtrackStep.judgedFights()));
            } else if (FlushChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d of %d stalls ended by an attack)", t.id(), flush.failures(),
                        flush.violations(), flush.hits(), flush.judged()));
            } else if (InventoryChecks.judges(t)) {
                boolean turn = t == CheckType.INVENTORY_WALK_B;
                summary.append(String.format(" %s %d/%d (%d turn ticks)", t.id(),
                        turn ? inventory.failuresB() : inventory.failures(),
                        turn ? inventory.violationsB() : inventory.violations(), inventory.turnTicksJudged()));
            } else if (TickBaseChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d pauses)", t.id(), tickBase.failures(t), tickBase.violations(t),
                        tickBase.episodes()));
            } else if (TowerChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d placements)", t.id(), tower.failures(), tower.violations(),
                        tower.placementsJudged()));
            } else if (RegenChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d heals)", t.id(), regen.failures(), regen.violations(),
                        regen.judged()));
            } else if (FlyChecks.judgesStep(t)) {
                summary.append(String.format(" %s %d/%d (%d ground moves, %+.4f..%+.4f)", t.id(),
                        fly.stepFailures(t), fly.stepViolations(t), fly.stepJudged(), fly.minStep(), fly.maxStep()));
            } else if (FlyChecks.judges(t)) {
                summary.append(String.format(" %s %d/%d (%d judged, max miss %.4f)", t.id(), fly.failures(t),
                        fly.violations(t), fly.judged(), fly.maxMiss()));
            } else if (t == CheckType.WALL_B) {
                summary.append(String.format(" %s %d/%d (%d judged, %d eye in a player)", t.id(),
                        entityWalls.failures(), entityWalls.violations(), entityWalls.judged(), entityWalls.eyeInside()));
            } else if (t == CheckType.WALL_E) {
                summary.append(String.format(" %s %d/%d (%d judged)", t.id(), entityWalls.aimedFailures(),
                        entityWalls.aimedViolations(), entityWalls.aimedJudged()));
            } else if (t != CheckType.WALL_A && t != CheckType.WALL_D // in the walls summary below
                    && t != CheckType.KILLAURA_K && t != CheckType.KILLAURA_L) { // K/L: no trace holds a bait or clone
                summary.append(String.format(" %s %d/%d", t.id(), checks.failedAttacks(t), checks.violations(t)));
            }
        }
        summary.append(String.format("; walls (blocks recorded): %d judged, %d failed WallA; %d aimed, %d failed "
                        + "WallC; %d through shapes judged, %d failed WallD; wall gate %d hits, refused wall %d, aim %d",
                walls.judged(), walls.failures(), walls.beamJudged(), walls.beamFailures(), walls.shapeJudged(),
                walls.shapeFailures(), wallGate[0], wallGate[1], wallGate[2]));
        summary.append("; cancelled at arrival ").append(cancelled[0]).append(", lagged hits ").append(laggedHits[0])
                .append(", stalled hits ").append(stalledHits[0]);
        summary.append(", validated hits refused reach ").append(validator.refusedReach()).append(" hitbox ")
                .append(validator.refusedHitbox()).append(" backtrack ").append(validator.refusedBacktrack());
        summary.append(firstAlertAt[0] < 0 ? "; no alert" : "; first alert at attack " + firstAlertAt[0]
                + ", first confirmed at attack " + firstFlagAt[0]);
        summary.append(String.format("; rating peak %d%%, end %d%% (%s), most trusted flag %.0f%%, timer speed "
                        + "%.2fx..%.2fx", peak[0], rating.percent(clock[0], halfLife), rating.breakdown(clock[0], halfLife),
                maxTrust[0] * 100.0D, fastest[1], fastest[0]));
        summary.append("; strictness step max ").append(maxStep[0]).append('/').append(AdaptiveStrictness.STEPS);
        summary.append("; shift streams ").append(shift.summary());
        if (probe != null) {
            probe.summary(summary.toString());
            return;
        }
        System.out.println(summary);

        assertEquals(0, notOk[0], "every attack in the corpus should be evaluable");
        // No trace in the corpus used criticals. CriticalsA/B are exact, so they may not fail any trace; CriticalsC is
        // strict (4 %) and may fail lag cheats that also stretch falls (Drip LagRange, Vape FakeLag Dynamic), and
        // CriticalsD lag cheats that hold packets more often in the air than on the ground (Vape FakeLag).
        assertEquals(0, criticals.failures(CheckType.CRITICALS_A), "CriticalsA failed a trace without criticals");
        assertEquals(0, criticals.failures(CheckType.CRITICALS_B), "CriticalsB failed a trace without criticals");
        // No trace in the corpus used fly, and FlyA is exact (gravity to rounding).
        assertEquals(0, fly.failures(CheckType.FLY_A), "FlyA failed a trace without fly");
        // No trace used Step; a ground-to-ground move cannot rise over 0.6 or sink faster than 0.0784.
        assertEquals(0, fly.stepFailures(CheckType.STEP_A), "StepA failed a trace without step");
        assertEquals(0, fly.stepFailures(CheckType.STEP_B), "StepB failed a trace without step");
        // No trace used ping spoof, and the keep-alive order is exact (TCP order, no timing).
        assertEquals(0, pingSpoof.failures(CheckType.PINGSPOOF_A), "PingSpoofA failed a trace without ping spoof");
        assertEquals(0, pingSpoof.failures(CheckType.PINGSPOOF_B), "PingSpoofB failed a trace without ping spoof");
        assertEquals(0, pingSpoof.failures(CheckType.PINGSPOOF_E), "PingSpoofE failed a trace");
        assertEquals(0, pingSpoof.failures(CheckType.PINGSPOOF_F), "PingSpoofF failed a trace");
        assertEquals(0, knockbackOrder.failures(), "PingSpoofH failed a trace");
        // Fastest transaction vs fastest keep-alive: at most 8.7 ms apart on every trace, cheats included.
        assertEquals(0, pingSpoof.failures(CheckType.PINGSPOOF_G), "PingSpoofG failed a trace");
        // No trace used FastPlace or Scaffold; FastPlaceB is exact (one pick per tick).
        assertEquals(0, fastPlace.failures(CheckType.FASTPLACE_A), "FastPlaceA failed a trace without FastPlace");
        assertEquals(0, fastPlace.failures(CheckType.FASTPLACE_B), "FastPlaceB failed a trace without Scaffold");
        assertEquals(0, fastPlace.failures(CheckType.FASTPLACE_C), "FastPlaceC failed a trace without FastPlace");
        // No trace dug or clicked blocks it could not pick (no Nuker, ghost hand or freecam).
        for (CheckType t : new CheckType[]{CheckType.INTERACT_A, CheckType.INTERACT_B, CheckType.INTERACT_C,
                CheckType.INTERACT_D, CheckType.INTERACT_E}) {
            assertEquals(0, interact.failures(t), t.id() + " failed a trace without Nuker or ghost hand");
        }
        // No trace dropped or made up transaction answers, and the order is exact.
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_A), "BadPacketsA failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_J), "BadPacketsJ failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_L), "BadPacketsL failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_M), "BadPacketsM failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_N), "BadPacketsN failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_O), "BadPacketsO failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_P), "BadPacketsP failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_Q), "BadPacketsQ failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_R), "BadPacketsR failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_S), "BadPacketsS failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_T), "BadPacketsT failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_U), "BadPacketsU failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_X), "BadPacketsX failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_Y), "BadPacketsY failed a trace");
        if (!label.equals("cheat")) {
            assertEquals(0, fireball.failures(CheckType.ANTIFIREBALL_A), "AntiFireballA failed a trace without a cheat");
            assertEquals(0, fireball.failures(CheckType.ANTIFIREBALL_B), "AntiFireballB failed a trace without a cheat");
        }
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_V), "BadPacketsV failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_W), "BadPacketsW failed a trace");
        if (!label.equals("cheat")) {
            assertEquals(0, badPackets.failures(CheckType.BADPACKETS_K), "BadPacketsK failed a trace without a cheat");
        }
        assertEquals(0, horseJump.failures(), "HorseJumpA failed a trace");
        assertEquals(0, autoRespawn.failures(), "AutoRespawnA failed a trace");
        // Exact client rules no corpus trace breaks (no AutoBlock, Freecam or packet-repeating cheat recorded).
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_C), "BadPacketsC failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_D), "BadPacketsD failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_E), "BadPacketsE failed a trace");
        assertEquals(0, killAura.failures(CheckType.KILLAURA_E), "KillAuraE failed a trace");
        assertEquals(0, killAura.failures(CheckType.KILLAURA_J), "KillAuraJ failed a trace");
        // No trace attacked 3 different players within 10 ticks (closest: 3 targets in 37 ticks).
        assertEquals(0, killAura.failures(CheckType.KILLAURA_M), "KillAuraM failed a trace");
        // No trace has a smoothed switch aura; legit switches (and every other) pass.
        assertEquals(0, killAura.failures(CheckType.KILLAURA_N), "KillAuraN failed a trace");
        // No trace turns once per tick in fights (longest run on one frame between attacks 22; limit 300).
        assertEquals(0, killAura.failures(CheckType.AIM_L), "AimL failed a trace");
        // No trace closes the angle to the target without a hand's momentum (largest score -0.20; limit 0.15).
        assertEquals(0, killAura.failures(CheckType.AIM_M), "AimM failed a trace");
        assertEquals(0, killAura.failures(CheckType.AIM_N), "AimN failed a trace");
        // No trace has a yaw-only aim assist (most tracking ticks in one frozen-pitch run 6; limit 12).
        assertTrue(killAura.longestFrozenPitchRun() <= 6, "frozen pitch run of " + killAura.longestFrozenPitchRun());
        if (label.equals("legit")) {
            // Legit aim error spread over 20 hits is at least 1.45 degrees (limit 1.0).
            assertEquals(0, killAura.failures(CheckType.AIM_I), "AimI failed a legit trace");
        }
        if (!expected.contains("KillAuraF")) {
            // Human aim (every trace without a rotating aura) never snaps onto a player's centre in one tick.
            assertEquals(0, killAura.failures(CheckType.KILLAURA_F), "KillAuraF failed a trace without a snapping aura");
        }
        assertEquals(0, autoFish.failures(), "AutoFishA failed a trace");
        assertEquals(0, autoFish.baitFailures(), "AutoFishB failed a trace");
        assertEquals(0, nuker.failures(), "NukerA failed a trace");
        assertEquals(0, nuker.failures(CheckType.NUKER_C), "NukerC failed a trace");
        assertEquals(0, packetOrder.failures(CheckType.PACKETORDER_A), "PacketOrderA failed a trace");
        assertEquals(0, packetOrder.failures(CheckType.PACKETORDER_B), "PacketOrderB failed a trace");
        assertEquals(0, packetOrder.failures(CheckType.PACKETORDER_D), "PacketOrderD failed a trace");
        assertEquals(0, packetOrder.failures(CheckType.PACKETORDER_E), "PacketOrderE failed a trace");
        assertEquals(0, autoBlock.failures(CheckType.AUTOBLOCK_A), "AutoBlockA failed a trace");
        assertEquals(0, autoBlock.failures(CheckType.AUTOBLOCK_B), "AutoBlockB failed a trace");
        assertEquals(0, stealer.failures(CheckType.CHESTSTEALER_A), "ChestStealerA failed a trace");
        assertEquals(0, stealer.failures(CheckType.CHESTSTEALER_B), "ChestStealerB failed a trace");
        assertEquals(0, autoPot.failures(CheckType.AUTOPOT_A), "AutoPotA failed a trace");
        assertEquals(0, autoPot.failures(CheckType.AUTOPOT_B), "AutoPotB failed a trace");
        assertEquals(0, autoPot.failures(CheckType.AUTOPOT_C), "AutoPotC failed a trace");
        assertEquals(0, fastBow.failures(CheckType.FASTBOW_B), "FastBowB failed a trace");
        assertEquals(0, refill.failures(CheckType.REFILL_A), "RefillA failed a trace");
        if (!label.equals("cheat")) {
            // The live india cheater shift-clicks consecutive slots 50 ms after opening (refill-like), unconfirmed.
            assertEquals(0, refill.failures(CheckType.REFILL_B), "RefillB failed a trace without a cheat client");
        }
        assertEquals(0, tower.failures(), "TowerA failed a trace");
        assertEquals(0, tickBase.failures(CheckType.TICKBASE_A), "TickBaseA failed a trace");
        assertEquals(0, tickBase.failures(CheckType.TICKBASE_B), "TickBaseB failed a trace");
        if (label.equals("legit")) {
            assertEquals(0, backtrackWait.failures(), "BacktrackF failed a legit trace");
            assertEquals(0, backtrackStep.failures(), "BacktrackG failed a legit trace");
            assertEquals(0, flush.failures(), "FakeLagD failed a legit trace");
        }
        // No trace released an item it was not using, aimed silently, or crashed (exact or far beyond any client).
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_I), "BadPacketsI failed a trace");
        assertEquals(0, killAura.failures(CheckType.KILLAURA_G), "KillAuraG failed a trace");
        if (label.equals("legit")) {
            // Pending traces hold cheats too (Vape AimAssist, which KillAuraI fails).
            assertEquals(0, killAura.failures(CheckType.KILLAURA_I), "KillAuraI failed a legit trace");
        }
        for (CheckType t : new CheckType[]{CheckType.CRASHER_A, CheckType.CRASHER_B, CheckType.CRASHER_C,
                CheckType.CRASHER_D, CheckType.CRASHER_E, CheckType.CRASHER_F}) {
            assertEquals(0, crasher.failures(t), t.id() + " failed a trace");
        }
        if (!expected.contains("Timer")) {
            assertEquals(0, fastEat.failures(), "FastEatA failed a trace without timer");
            assertEquals(0, fastBow.failures(), "FastBowA failed a trace without timer");
            assertEquals(0, regen.failures(), "RegenA failed a trace without timer");
        }
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_F), "BadPacketsF failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_G), "BadPacketsG failed a trace");
        assertEquals(0, badPackets.failures(CheckType.BADPACKETS_H), "BadPacketsH failed a trace");
        if (!expected.contains("Timer")) {
            assertEquals(0, timer.failedTicks(CheckType.TIMER_A), "TimerA failed a tick without timer");
            assertEquals(0, timer.failedTicks(CheckType.TIMER_B), "TimerB failed a tick without timer");
        }
        if (label.equals("legit")) {
            // Lag cheats (FakeLag holding ticks at an epoch start) may fail TimerC; legit play never.
            assertEquals(0, timer.failedTicks(CheckType.TIMER_C), "TimerC failed a legit trace");
        }
        assertTrue(cancelled[0] <= checks.failedAttacks(CheckType.REACH_B),
                "an attack cancelled at arrival must also fail ReachB");
        // The lag checks once more, after 40 s of walking alone first, as in a live session (see LagWarmup).
        LagChecks warm = new LagChecks(cfg, v -> { });
        BacktrackStepChecks warmStep = new BacktrackStepChecks(cfg, v -> { });
        try {
            LagWarmup.replay(() -> new BufferedInputStream(resource(file)), 40, ctx -> {
                ctx.addAttackListener(warm);
                ctx.addTickListener(warm);
                ctx.addTransactionListener(warm);
                ctx.addKeepAliveListener(warm);
                ctx.addMotionListener(warm);
                ctx.addListeners(warmStep);
            });
        } catch (Exception e) {
            throw new IOException(e);
        }
        if (label.equals("legit")) {
            for (CheckType t : CheckType.values()) {
                if (LagChecks.judges(t)) {
                    assertEquals(0, warm.failures(t), t.id() + " failed legit play after a calm start");
                }
            }
            assertEquals(0, warmStep.failures(), "BacktrackG failed legit play after a calm start");
        }
        if (label.equals("legit")) {
            assertTrue(peak[0] <= 20, "a legit player rated " + peak[0] + "%");
            assertEquals(0, maxStep[0], "adaptive strictness tightened a legit player's checks");
            assertEquals(0, cancelled[0], "a legit attack would have been cancelled");
            assertEquals(0, validator.refusedReach() + validator.refusedHitbox() + validator.refusedBacktrack()
                    + validator.refusedStalled(),
                    "server-side hit validation would have refused a legit attack");
            assertEquals(0, laggedHits[0], "a legit attack would have been cancelled as a lagged hit");
            assertEquals(0, stalledHits[0], "a legit attack would have been cancelled while its answers stalled");
            assertEquals(0, walls.failures() + walls.beamFailures(), "WallA/WallC failed a legit attack");
            assertEquals(0, walls.shapeFailures(), "WallD failed a legit attack");
            assertEquals(0, wallGate[1] + wallGate[2], "the wall gate would have refused a legit hit");
            for (CheckType t : CheckType.values()) {
                if (t.family().equals("Timer") || t == CheckType.WALL_A || t == CheckType.WALL_C
                        || t == CheckType.WALL_D || cheatFamily(expected, t)) {
                    continue;
                }
                if (mayFail(expected, t)) {
                    assertEquals(0, killAura.violations(t), t.id() + " confirmed a legit player");
                    continue;
                }
                long failed = CriticalsChecks.judges(t) ? criticals.failures(t)
                        : VelocityChecks.judges(t) ? velocity.failures(t)
                        : KillAuraChecks.judges(t) ? killAura.failures(t)
                        : LagChecks.judges(t) ? lag.failures(t)
                        : KeepSprintChecks.judges(t) ? keepSprint.failures(t)
                        : NoSlowChecks.judges(t) ? noSlow.failures()
                        : SpeedChecks.judges(t) ? speed.failures(t)
                        : KnockbackDelayChecks.judges(t) ? knockbackDelay.failures(t)
                        : KnockbackDisplaceChecks.judges(t) ? knockbackDisplace.failures(t)
                        : FastBreakChecks.judges(t) ? fastBreak.failures()
                        : AutoToolChecks.judges(t) ? autoTool.failures(t)
                        : FastPlaceChecks.judges(t) ? fastPlace.failures(t)
                        : ScaffoldChecks.judges(t) ? scaffold.failures(t)
                        : InteractChecks.judges(t) ? interact.failures(t)
                        : FlyChecks.judgesStep(t) ? fly.stepFailures(t)
                        : FlyChecks.judges(t) ? fly.failures(t)
                        : KnockbackOrderChecks.judges(t) ? knockbackOrder.failures()
                        : PingSpoofChecks.judges(t) ? pingSpoof.failures(t)
                        : LagScoreChecks.judges(t) ? lagScoreHolder[0].failures()
                        : BadPacketsChecks.judges(t) ? badPackets.failures(t)
                        : AntiFireballChecks.judges(t) ? fireball.failures(t)
                        : HorseJumpChecks.judges(t) ? horseJump.failures()
                        : AutoRespawnChecks.judges(t) ? autoRespawn.failures()
                        : t == CheckType.AUTOFISH_B ? autoFish.baitFailures()
                        : AutoFishChecks.judges(t) ? autoFish.failures()
                        : NukerChecks.judges(t) ? nuker.failures(t)
                        : PacketOrderChecks.judges(t) ? packetOrder.failures(t)
                        : AutoBlockChecks.judges(t) ? autoBlock.failures(t)
                        : ChestStealerChecks.judges(t) ? stealer.failures(t)
                        : AutoPotChecks.judges(t) ? autoPot.failures(t)
                        : RefillChecks.judges(t) ? refill.failures(t)
                        : FastEatChecks.judges(t) ? fastEat.failures()
                        : FastBowChecks.judges(t) ? fastBow.failures(t)
                        : RegenChecks.judges(t) ? regen.failures()
                        : TowerChecks.judges(t) ? tower.failures()
                        : BacktrackWaitChecks.judges(t) ? backtrackWait.failures()
                        : BacktrackStepChecks.judges(t) ? backtrackStep.failures()
                        : FlushChecks.judges(t) ? flush.failures()
                        : TickBaseChecks.judges(t) ? tickBase.failures(t)
                        : CrasherChecks.judges(t) ? crasher.failures(t)
                        : WTapChecks.judges(t) ? wtap.failures(t)
                        : HitSelectChecks.judges(t) ? hitSelect.failures(t)
                        : VelocityHitChecks.judges(t) ? velocityHit.failures()
                        : BlockHitChecks.judges(t) ? blockHit.failures()
                        : t == CheckType.WALL_B ? entityWalls.failures()
                        : AutoClickerChecks.judges(t) ? clicker.failures(t)
                        // A hit on a view one lost segment held back is a failure too, but adds up to no report.
                        : t == CheckType.BACKTRACK_E ? combatReports[t.ordinal()] : checks.failedAttacks(t);
                assertEquals(0, failed, t.id() + " failed legit play");
            }
        } else if (label.equals("cheat")) {
            for (String id : expected.split(",")) {
                if (id.startsWith("!")) {
                    // A Reach/Hitbox check the cheat must not be mistaken for (another explanation of the same hits).
                    CheckType t = CheckType.byId(id.substring(1));
                    assertNotNull(t, id);
                    assertEquals(0, checks.failedAttacks(t), t.id() + " failed, but the cheat is another one");
                    continue;
                }
                if (id.startsWith("-")) {
                    // A Reach/Hitbox/Misplace check that must not report the cheat: it may fail quietly while the
                    // family that explains the hits reports them (CombatAttribution).
                    CheckType t = CheckType.byId(id.substring(1));
                    assertNotNull(t, id);
                    assertEquals(0, combatReports[t.ordinal()], t.id() + " reported, but the cheat is another one");
                    continue;
                }
                CheckType t = CheckType.byId(id);
                assertNotNull(t, id);
                if (PredictionChecks.judges(t)) {
                    continue; // needs the trace's blocks: asserted in PredictionTraceTest
                }
                int raised = VelocityChecks.judges(t) ? velocity.violations(t)
                        : t.family().equals("Timer") ? timer.violations(t)
                        : KillAuraChecks.judges(t) ? killAura.violations(t)
                        : LagChecks.judges(t) ? Math.max(lag.violations(t), warm.violations(t))
                        : KeepSprintChecks.judges(t) ? keepSprint.violations(t)
                        : NoSlowChecks.judges(t) ? noSlow.violations()
                        : SpeedChecks.judges(t) ? speed.violations(t)
                        : KnockbackDelayChecks.judges(t) ? knockbackDelay.violations(t)
                        : KnockbackDisplaceChecks.judges(t) ? knockbackDisplace.violations(t)
                        : FastBreakChecks.judges(t) ? fastBreak.violations()
                        : AutoToolChecks.judges(t) ? autoTool.violations(t)
                        : FastPlaceChecks.judges(t) ? fastPlace.violations(t)
                        : ScaffoldChecks.judges(t) ? scaffold.violations(t)
                        : InteractChecks.judges(t) ? interact.violations(t)
                        : FlyChecks.judgesStep(t) ? fly.stepViolations(t)
                        : FlyChecks.judges(t) ? fly.violations(t)
                        : KnockbackOrderChecks.judges(t) ? knockbackOrder.violations()
                        : PingSpoofChecks.judges(t) ? pingSpoof.violations(t)
                        : LagScoreChecks.judges(t) ? lagScoreHolder[0].violations()
                        : BadPacketsChecks.judges(t) ? badPackets.violations(t)
                        : AntiFireballChecks.judges(t) ? fireball.violations(t)
                        : HorseJumpChecks.judges(t) ? horseJump.violations()
                        : AutoRespawnChecks.judges(t) ? autoRespawn.violations()
                        : t == CheckType.AUTOFISH_B ? autoFish.baitViolations()
                        : AutoFishChecks.judges(t) ? autoFish.violations()
                        : NukerChecks.judges(t) ? nuker.violations(t)
                        : PacketOrderChecks.judges(t) ? packetOrder.violations(t)
                        : AutoBlockChecks.judges(t) ? autoBlock.violations(t)
                        : ChestStealerChecks.judges(t) ? stealer.violations(t)
                        : AutoPotChecks.judges(t) ? autoPot.violations(t)
                        : RefillChecks.judges(t) ? refill.violations(t)
                        : FastEatChecks.judges(t) ? fastEat.violations()
                        : FastBowChecks.judges(t) ? fastBow.violations(t)
                        : RegenChecks.judges(t) ? regen.violations()
                        : TowerChecks.judges(t) ? tower.violations()
                        : BacktrackWaitChecks.judges(t) ? backtrackWait.violations()
                        : BacktrackStepChecks.judges(t) ? backtrackStep.violations()
                        : FlushChecks.judges(t) ? flush.violations()
                        : TickBaseChecks.judges(t) ? tickBase.violations(t)
                        : CrasherChecks.judges(t) ? crasher.violations(t)
                        : WTapChecks.judges(t) ? wtap.violations()
                        : HitSelectChecks.judges(t) ? hitSelect.violations(t)
                        : VelocityHitChecks.judges(t) ? velocityHit.violations()
                        : BlockHitChecks.judges(t) ? blockHit.violations()
                        : t == CheckType.WALL_B ? entityWalls.violations()
                        : t == CheckType.WALL_E ? entityWalls.aimedViolations()
                        : t == CheckType.WALL_A ? walls.violations()
                        : t == CheckType.WALL_C ? walls.beamViolations()
                        : t == CheckType.WALL_D ? walls.shapeViolations()
                        : AutoClickerChecks.judges(t) ? clicker.violations(t) : checks.violations(t);
                assertTrue(raised > 0, t.id() + " raised no violation");
            }
        }
    }

    /**
     * {@code ~Family} in a legit trace's expected column: recorded with that family's cheat on (an autoclicker in an
     * otherwise legit fight), so that family may fail it and every other family may not.
     */
    static boolean cheatFamily(String expected, CheckType t) {
        for (String id : expected.split(",")) {
            if (id.length() == t.family().length() + 1 && id.charAt(0) == '~' && id.endsWith(t.family())) {
                return true;
            }
        }
        return false;
    }

    /** {@code ?ID} in a legit trace's expected column: that check may fail it, but never confirm it. */
    private static boolean mayFail(String expected, CheckType t) {
        return Arrays.asList(expected.split(",")).contains("?" + t.id());
    }

    interface IoSupplier {
        InputStream open() throws IOException;
    }

    private static InputStream resource(String name) {
        InputStream in = CorpusTest.class.getResourceAsStream("/corpus/" + name);
        assertNotNull(in, name);
        return in;
    }

    /** The block clicks and digs of one tick, for ScaffoldF/H and NukerB. */
    static final class WorldClicks implements PlayerContext.PlaceListener, PlayerContext.DigListener {
        private static final int MAX = 8;
        final int[] x = new int[MAX];
        final int[] y = new int[MAX];
        final int[] z = new int[MAX];
        /** Click: {@code face << 24 | cursor}; dig: -1 START, -2 FINISH. */
        final int[] info = new int[MAX];
        int n;
        private int face = -1;
        private int dig = -1;

        @Override
        public void onBlockPlace(PlayerContext player, int face, long nanos) {
            this.face = face;
        }

        @Override
        public void onPlaceTarget(PlayerContext player, int bx, int by, int bz, int cx, int cy, int cz) {
            int f = face;
            face = -1;
            if (f >= 0 && f <= 5 && n < MAX) {
                add(bx, by, bz, f << 24 | (cx & 0xFF) << 16 | (cy & 0xFF) << 8 | (cz & 0xFF));
            }
        }

        @Override
        public void onDig(PlayerContext player, int action, long nanos) {
            dig = action == ConnectionEvents.DIG_START ? -1 : action == ConnectionEvents.DIG_FINISH ? -2 : 0;
        }

        @Override
        public void onDigTarget(PlayerContext player, int bx, int by, int bz, int blockId, int itemId,
                                int efficiency) {
            int d = dig;
            dig = 0;
            if (d < 0 && n < MAX) {
                add(bx, by, bz, d);
            }
        }

        private void add(int bx, int by, int bz, int i) {
            x[n] = bx;
            y[n] = by;
            z[n] = bz;
            info[n] = i;
            n++;
        }

        void judge(PlayerContext p, TraceBlockView view, ScaffoldChecks scaffold, NukerChecks nuker) {
            for (int i = 0; i < n; i++) {
                int state = view.certainState(x[i], y[i], z[i]);
                if (state < 0) {
                    continue;
                }
                if (info[i] >= 0) {
                    scaffold.clickedBlock(p, x[i], y[i], z[i], state, info[i]);
                } else {
                    nuker.dugBlock(p, x[i], y[i], z[i], state, info[i] == -2);
                }
            }
        }
    }
}
