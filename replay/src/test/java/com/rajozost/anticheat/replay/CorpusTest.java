package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.RuleSource;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.check.autotool.WeaponSwapChecks;
import com.rajozost.anticheat.core.check.autototem.AutoTotemChecks;
import com.rajozost.anticheat.core.check.interact.ClickPointChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.automine.AutoMineChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestPatternChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.cheststealer.ClosedWindowChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.refill.ArmourClickChecks;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.check.refill.RefillChecks;
import com.rajozost.anticheat.core.check.refill.RefillFillChecks;
import com.rajozost.anticheat.core.check.refill.RefillPaceChecks;
import com.rajozost.anticheat.core.check.refill.RefillPatternChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.lag.FlushChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackWaitChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockTimingChecks;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.antifireball.AntiFireballChecks;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.pingspoof.KnockbackOrderChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.scaffold.EdgeSneakChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.lag.lift.FightLiftChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.movement.MotionView;
import com.rajozost.anticheat.core.sight.LowPose;
import com.rajozost.anticheat.core.strictness.AdaptiveStrictness;
import com.rajozost.anticheat.core.strictness.StrictnessPolicy;
import com.rajozost.anticheat.core.strictness.StrictnessSettings;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.check.velocity.JumpResetChecks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwordBlocking;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.HitGate;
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
import com.rajozost.anticheat.core.version.SwimPose;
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
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Replays every real trace in {@code corpus/corpus.tsv} through the core and the default checks. Legit traces must
 * not fail a single attack in any check (any failure is a model bug, never a threshold to raise); cheat traces must
 * raise violations in their expected checks, and fail no attack at all in a Reach/Hitbox check listed as {@code !ID}
 * (the hits must not be blamed on the wrong cheat). A legit trace listing {@code ~Family} was recorded with that
 * family's cheat on (an autoclicker in a legit fight): that family may fail it, every other may not; a cheat trace
 * listing it had no other cheat on, so no other family may confirm it. One listing
 * {@code ?Family} is of no use for that family: nobody knows whether its cheat was on. One listing
 * {@code ?ID} is unclear for that check: it may fail the trace, but not confirm it. Only the timer traces used a
 * timer, so no other trace may fail a timer check. WallA and WallC (and the hit gate of server-side hit validation) replay only traces with blocks (from
 * 2026-11-17, {@link TraceBlockView}): legit ones may not fail or refuse a single attack. WallB
 * is replayed with every other player counting as cover (traces carry no deaths, game modes or mobs). Traces labelled
 * {@code pending} use a cheat no check can judge here (FakeLag with a constant delay looks like real ping; KeepSprint
 * and Velocity are PredictionA's, which judges nothing in a trace without blocks): they must replay cleanly and may not
 * fail a timer check, but other failures are allowed as the cheat may explain them.
 */
class CorpusTest {

    /** Adaptive strictness as shipped; {@code -Dadaptive.off=true} replays without it (research). */
    /**
     * Rules no corpus trace fails, whatever its label: exact client rules, and cheats nobody recorded (Nuker, Scaffold,
     * AutoBlock, crashers, ...). CriticalsC and D are not among them: lag cheats fail them too.
     */
    private static final Set<CheckType> NEVER = EnumSet.of(CheckType.PINGSPOOF_A, CheckType.PINGSPOOF_B, CheckType.PINGSPOOF_E, CheckType.PINGSPOOF_F,
            CheckType.PINGSPOOF_G, CheckType.PINGSPOOF_H, CheckType.FASTPLACE_A, CheckType.FASTPLACE_B,
            CheckType.FASTPLACE_C, CheckType.INTERACT_A, CheckType.INTERACT_B, CheckType.INTERACT_C,
            CheckType.INTERACT_D, CheckType.INTERACT_E, CheckType.BADPACKETS_A, CheckType.BADPACKETS_C,
            CheckType.BADPACKETS_D, CheckType.BADPACKETS_E, CheckType.BADPACKETS_F, CheckType.BADPACKETS_G,
            CheckType.BADPACKETS_H, CheckType.BADPACKETS_I, CheckType.BADPACKETS_J, CheckType.BADPACKETS_L,
            CheckType.BADPACKETS_M, CheckType.BADPACKETS_N, CheckType.BADPACKETS_O, CheckType.BADPACKETS_P,
            CheckType.BADPACKETS_Q, CheckType.BADPACKETS_R, CheckType.BADPACKETS_S, CheckType.BADPACKETS_T,
            CheckType.BADPACKETS_U, CheckType.BADPACKETS_V, CheckType.BADPACKETS_W, CheckType.BADPACKETS_X,
            CheckType.BADPACKETS_Y, CheckType.BADPACKETS_Z, CheckType.HORSEJUMP_A, CheckType.AUTOBLOCK_C, CheckType.KILLAURA_G,
            CheckType.AUTOBLOCK_D, CheckType.KILLAURA_M, CheckType.AIM_M, CheckType.AUTOFISH_A, CheckType.AUTOFISH_B,
            CheckType.NUKER_A, CheckType.NUKER_C, CheckType.PACKETORDER_A, CheckType.PACKETORDER_B,
            CheckType.PACKETORDER_D, CheckType.PACKETORDER_E, CheckType.AUTOBLOCK_A, CheckType.AUTOBLOCK_B,
            CheckType.BLOCKHIT_B,
            CheckType.CHESTSTEALER_A, CheckType.CHESTSTEALER_B, CheckType.AUTOPOT_B,
            CheckType.AUTOPOT_C, CheckType.FASTBOW_B, CheckType.REFILL_A, CheckType.TICKBASE_A,
            CheckType.TICKBASE_B, CheckType.CRASHER_A, CheckType.CRASHER_B, CheckType.CRASHER_C, CheckType.CRASHER_D,
            CheckType.CRASHER_E, CheckType.CRASHER_F);
    /** A recorded cheat client did these by the way: one refills 50 ms after opening. */
    private static final Set<CheckType> NEVER_WITHOUT_CHEAT = EnumSet.of(CheckType.ANTIFIREBALL_A,
            CheckType.ANTIFIREBALL_B, CheckType.BADPACKETS_K, CheckType.REFILL_B);
    /** Pending traces hold cheats too (an AimAssist, which TriggerBotA fails). */
    private static final Set<CheckType> NEVER_LEGIT = EnumSet.of(CheckType.BACKTRACK_F, CheckType.BACKTRACK_I,
            CheckType.FAKELAG_D, CheckType.HITSELECT_C, CheckType.TRIGGERBOT_A);

    static final StrictnessSettings STRICTNESS = Boolean.getBoolean("adaptive.off") ? StrictnessSettings.OFF
            : StrictnessSettings.DEFAULTS;

    @TestFactory
    List<DynamicTest> corpus() throws IOException {
        CheckConfig defaults = switchedOff(CheckConfig.defaults());
        return corpus("", () -> defaults);
    }

    /** Without the checks {@code -Dchecks.off} names: what the others see alone. */
    static CheckConfig switchedOff(CheckConfig c) {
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
        CheckConfig claude = switchedOff(ClaudeConfig.checks());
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

    /** {@code base}, except that a box holding a recorded block that changes the motion is not clear. */
    static MotionView recorded(MotionView base, TraceWorld blocks) {
        return new MotionView() {
            @Override
            public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                return base.clear(a, b, c, d, e, f, acked) && (!blocks.recorded() || openCells(blocks, a, b, c, d, e, f));
            }
        };
    }

    /** As the plugin's {@code loaded(x, z)}: no chunk exists past the world border, so nothing there is judged. */
    private static boolean inWorld(double minX, double minZ, double maxX, double maxZ) {
        return minX > -3.0E7D && minZ > -3.0E7D && maxX < 3.0E7D && maxZ < 3.0E7D;
    }

    /**
     * True unless a recorded cell in the box holds a block with a collision box or one that changes the motion
     * (liquids, cobweb, vines); cells the trace did not record count as air, as in the traces without blocks.
     */
    private static boolean openCells(TraceWorld w, double minX, double minY, double minZ, double maxX, double maxY,
                                     double maxZ) {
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
                    if (!BlockShapes.passable(id) || (id >= 8 && id <= 11) || id == 30 || id == 106) {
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

        /** Attacks the plugin would have refused. */
        default void refusedHits(int atArrival, int lagged, int held, long walls) {
        }

        /**
         * The client's protocol. A 1.9+ client (ViaVersion) is wired as {@code CheckRegistry.attach} wires one: its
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
     * The checks {@code CheckRegistry.attach} registers for a 1.9+ client (ViaVersion): its version branches
     * next to Reach, Hitbox, Misplace, Client and Crasher. Keep in step with that method; what a class does not judge
     * for the version (CriticalsC, InventoryWalkD from 1.13) it leaves out itself.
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
            case "Phase":
            case "Aim":
            case "AutoClicker":
            case "AutoBlock":
            case "Criticals":
            case "Scaffold":
            case "FastPlace":
            case "FastBreak":
            case "AutoTool":
            case "Interact":
            case "Nuker":
            case "AutoMine":
            case "XRay":
            case "BadPackets":
            case "PacketOrder":
            case "InventoryWalk":
            case "ChestStealer":
            case "Refill":
            case "AutoPot":
            case "FastBow":
            case "AntiFireball":
            case "Wall":
            case "Backtrack":
            case "FakeLag":
            case "Blink":
            case "TickBase":
            case "PingSpoof":
            case "KnockbackDelay":
            case "KnockbackDisplace":
            case "HitSelect":
            case "AutoFish":
            case "HorseJump":
            case "CrystalAura":
            case "AnchorAura":
            case "AutoTotem":
                return true;
            default:
                return WTapChecks.judges(t) || JumpResetChecks.judges(t) || VelocityHitChecks.judges(t)
                        || t.family().equals("KillAura") || t.family().equals("TriggerBot")
                        || t.family().equals("Aim") || PredictionChecks.judges(t);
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
        // The cheat rating as the plugin computes it (5 min half-life), fed every flag of every check.
        long halfLife = 300_000_000_000L;
        CheatRating rating = new CheatRating();
        int[] maxStep = new int[1];
        PlayerContext[] ctxHolder = new PlayerContext[1];
        long[] clock = new long[1];
        int[] peak = new int[1];
        double[] maxTrust = new double[1];
        double[] fastest = {1.0D, 1.0D};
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
            adaptive.update(rating, now, halfLife);
            maxStep[0] = Math.max(maxStep[0], adaptive.maxStep());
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
        JumpResetChecks velocity = new JumpResetChecks(cfg, rate);
        AutoClickerChecks clicker = new AutoClickerChecks(cfg, rate);
        CriticalsChecks criticals = new CriticalsChecks(cfg, rate);
        // 1.9+: sword blocks as a server with ViaVersion's default settings gives them.
        int swords = via ? SwordBlocking.SHIELD_PATCH | SwordBlocking.SWORD_ITEM : 0;
        // Traces without blocks: judged as if in open air, stricter than the plugin, on plain blocks (no ice or slime).
        MotionView plainOpenAir = new MotionView() {
            @Override
            public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                return true;
            }
        };
        KnockbackDelayChecks knockbackDelay = new KnockbackDelayChecks(cfg, rate);
        KnockbackDisplaceChecks knockbackDisplace = new KnockbackDisplaceChecks(cfg, rate);
        FastBreakChecks fastBreak = new FastBreakChecks(cfg, rate);
        AutoToolChecks autoTool = new AutoToolChecks(cfg, rate);
        FastPlaceChecks fastPlace = new FastPlaceChecks(cfg, rate);
        ScaffoldChecks scaffold = new ScaffoldChecks(cfg, rate);
        EdgeSneakChecks edgeSneak = new EdgeSneakChecks(cfg, rate);
        // InteractA on traces with blocks only (as WallA); B counts every other player as cover, as WallB.
        InteractChecks interact = new InteractChecks(cfg, rate);
        PingSpoofChecks pingSpoof = new PingSpoofChecks(cfg, rate);
        KnockbackOrderChecks knockbackOrder = new KnockbackOrderChecks(cfg, rate);
        BadPacketsChecks badPackets = new BadPacketsChecks(cfg, rate);
        HorseJumpChecks horseJump = new HorseJumpChecks(cfg, rate);
        AntiFireballChecks fireball = new AntiFireballChecks(cfg, rate);
        AutoFishChecks autoFish = new AutoFishChecks(cfg, rate);
        NukerChecks nuker = new NukerChecks(cfg, rate);
        AutoMineChecks autoMine = new AutoMineChecks(cfg, rate);
        PacketOrderChecks packetOrder = new PacketOrderChecks(cfg, rate);
        AutoBlockChecks autoBlock = new AutoBlockChecks(cfg, rate, swords);
        ChestStealerChecks stealer = new ChestStealerChecks(cfg, rate);
        ChestPatternChecks chestPattern = new ChestPatternChecks(cfg, rate);
        ClosedWindowChecks closedWindow = new ClosedWindowChecks(cfg, rate);
        AutoPotChecks autoPot = new AutoPotChecks(cfg, rate);
        RefillChecks refill = new RefillChecks(cfg, rate);
        RefillPaceChecks refillPace = new RefillPaceChecks(cfg, rate);
        RefillPatternChecks refillPattern = new RefillPatternChecks(cfg, rate);
        RefillFillChecks refillFill = new RefillFillChecks(cfg, rate);
        ArmourClickChecks armourClicks = new ArmourClickChecks(cfg, rate);
        FastBowChecks fastBow = new FastBowChecks(cfg, rate);
        TickBaseChecks tickBase = new TickBaseChecks(cfg, rate);
        BacktrackWaitChecks backtrackWait = new BacktrackWaitChecks(cfg, rate);
        FightLiftChecks fightLift = new FightLiftChecks(cfg, rate);
        FlushChecks flush = new FlushChecks(cfg, rate);
        CrasherChecks crasher = new CrasherChecks(cfg, rate);
        WTapChecks wtap = new WTapChecks(cfg, rate);
        HitSelectChecks hitSelect = new HitSelectChecks(cfg, rate);
        VelocityHitChecks velocityHit = new VelocityHitChecks(cfg, rate);
        // The 1.21.2+ branches of JumpA, InventoryWalkC and RefillA/B (keys read before ViaVersion); a trace
        // without keys gives them nothing.
        JumpChecks keyedJump = new JumpChecks(cfg, rate);
        InventoryWalkChecks keyedWalk = new InventoryWalkChecks(cfg, rate);
        ModernRefillChecks modernRefill = new ModernRefillChecks(cfg, rate);
        InventoryChecks inventory = new InventoryChecks(cfg, rate);
        BlockHitChecks blockHit = new BlockHitChecks(cfg, rate);
        BlockTimingChecks blockTiming = new BlockTimingChecks(cfg, rate);
        // Traces carry no deaths, game modes or mobs: every other player counts as cover.
        EntityWallChecks entityWalls = new EntityWallChecks(cfg, rate);
        // WallA/WallC and the hit gate, on traces with blocks only (from 2026-11-17).
        WallChecks walls = new WallChecks(cfg, rate);
        long[] wallGate = new long[3]; // hits asked, refused through a wall, refused aimed through a wall
        int[] notOk = new int[1];
        int[] cancelled = new int[1];
        int[] laggedHits = new int[1];
        int[] stalledHits = new int[1];
        int[] heldHits = new int[1];
        HitValidator validator = new HitValidator(cfg);
        boolean[] stateKnown = new boolean[1];
        try (InputStream in = new BufferedInputStream(source.open())) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctxHolder[0] = ctx;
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
                ctx.addListeners(new WeaponSwapChecks(cfg, rate));
                ctx.addListeners(new ClickPointChecks(cfg, rate));
            }
            ctx.addListeners(killAura);
            ctx.addListeners(lag);
            // Traces with blocks (from 2026-11-17): the views also refuse boxes holding a recorded block that changes the
            // motion (water, a web, a wall), as the plugin's do; cells the trace did not record count as air.
            TraceWorld blocks = new TraceWorld();
            TraceBlockView wallView = new TraceBlockView(blocks);
            TraceHints hints = new TraceHints();
            // As the plugin's BukkitMotionView: no move is judged while the server lets the client fly.
            MotionView sprintView = hints.view(recorded(plainOpenAir, blocks), ctx, false);
            int[] gateTargets = new int[64];
            int[] gateCount = new int[1];
            long[] wallMark = new long[1];
            ctx.addListeners(walls);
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
                    if (v == HitGate.WALL) {
                        wallGate[1]++;
                    } else if (v == HitGate.AIM) {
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
            ctx.addListeners(clicks);
            ctx.addTickListener((p, nanos) -> {
                if (wallView.scans()) {
                    clicks.judge(p, wallView, scaffold, nuker);
                }
                clicks.n = 0;
            });
            ctx.addListeners(velocity);
            ctx.addListeners(clicker);
            ctx.addListeners(criticals);
            ctx.addListeners(knockbackDelay);
            ctx.addListeners(knockbackDisplace);
            ctx.addListeners(fastBreak);
            ctx.addListeners(autoTool);
            ctx.addListeners(fastPlace);
            ctx.addListeners(scaffold);
            ctx.addListeners(edgeSneak);
            if (via) {
                // The main thread's drain (WallService); a trace without blocks was recorded on open, dry ground.
                MotionView room = new MotionView() {
                    @Override
                    public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                                         long ackedSequence) {
                        return true;
                    }

                    @Override
                    public int lowestPose(double x, double y, double z, boolean maySwim, double slack,
                                          long ackedSequence) {
                        return blocks.recorded() ? LowPose.lowest(wallView, x, y, z, maySwim, slack, ackedSequence)
                                : SwimPose.OWN;
                    }
                };
                ctx.addTickListener((p, nanos) -> {
                    scaffold.drain(room);
                    entityWalls.drain(room::lowestPose);
                });
            }
            ctx.addListeners(interact);
            ctx.addListeners(entityWalls);
            ctx.addListeners(pingSpoof);
            ctx.addListeners(knockbackOrder);
            ctx.addListeners(badPackets);
            ctx.addListeners(horseJump);
            ctx.addListeners(fireball);
            ctx.addListeners(autoFish);
            ctx.addListeners(nuker);
            ctx.addListeners(autoMine);
            ctx.addListeners(packetOrder);
            ctx.addListeners(autoBlock);
            ctx.addListeners(stealer);
            ctx.addListeners(chestPattern);
            ctx.addListeners(closedWindow);
            ctx.addListeners(autoPot);
            ctx.addListeners(refill);
            ctx.addListeners(refillPace);
            ctx.addListeners(refillPattern);
            ctx.addListeners(refillFill);
            ctx.addListeners(armourClicks);
            ctx.addListeners(fastBow);
            ctx.addListeners(tickBase);
            ctx.addListeners(backtrackWait);
            ctx.addListeners(fightLift);
            ctx.addListeners(flush);
            ctx.addListeners(wtap);
            ctx.addListeners(hitSelect);
            ctx.addListeners(velocityHit);
            ctx.addListeners(blockHit);
            ctx.addListeners(blockTiming);
            ctx.addListeners(keyedJump);
            ctx.addListeners(keyedWalk);
            ctx.addListeners(modernRefill);
            ctx.addListeners(inventory);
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
                public void serverBlockBait(long nanos, int action, int x, int y, int z, int state) {
                    super.serverBlockBait(nanos, action, x, y, z, state);
                    // The plugin's BlockSync sees the block change on its way out (OutboundBridge).
                    TraceBlockView.block(blocks, wallView, nanos, x, y, z, state);
                }

                @Override
                public void serverFishSignal(long nanos, int kind, int hookId, int b, int c, int d) {
                    super.serverFishSignal(nanos, kind, hookId, b, c, d);
                    // FishBaitService calls baitSent right after this record; it judges the invisible variants only
                    // (silent = 0, move = 1, flag = 7).
                    if (kind == ConnectionEvents.FISH_BAIT) {
                        autoFish.baitSent(ctx, null, b == 0 || b == 1 || b == 7);
                    }
                }

                @Override
                public void clientAttack(long nanos, int entityId) {
                    super.clientAttack(nanos, entityId);
                    // Runs right after the context saw the attack: would the plugin have cancelled it?
                    if (ctx.lastAttackPointExcess() > 0 && !ctx.skipsTicks()) {
                        cancelled[0]++;
                    }
                    if (lag.laggedHit(ctx, nanos)) {
                        laggedHits[0]++;
                    }
                    if (lag.heldHit(ctx, nanos)) {
                        heldHits[0]++;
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
        // Every rule's failures and flags.
        long[] failed = new long[CheckType.values().length];
        int[] raised = new int[failed.length];
        for (RuleSource check : new RuleSource[]{
                checks, timer, killAura, lag, velocity, clicker, criticals, knockbackDelay,
                knockbackDisplace, fastBreak, autoTool, fastPlace, scaffold, edgeSneak, interact, pingSpoof,
                knockbackOrder, badPackets, horseJump, fireball, autoFish, nuker, autoMine, packetOrder,
                autoBlock, stealer, chestPattern, closedWindow, autoPot, refill, refillPace, refillPattern, refillFill, armourClicks, fastBow, tickBase, backtrackWait,
                fightLift, flush, crasher, wtap, hitSelect, velocityHit, keyedJump, keyedWalk,
                modernRefill, inventory, blockHit, blockTiming, entityWalls, walls}) {
            check.rules(rule -> {
                failed[rule.type.ordinal()] += rule.failures();
                raised[rule.type.ordinal()] += rule.violations();
            });
        }
        for (CheckType t : CheckType.values()) {
            if (failed[t.ordinal()] > 0) {
                summary.append(String.format(" %s %d/%d", t.id(), failed[t.ordinal()], raised[t.ordinal()]));
            }
        }
        summary.append(String.format("; blocks recorded: %d judged WallA, %d WallD; wall gate %d hits, refused wall %d, aim %d",
                walls.judged(CheckType.WALL_A), walls.judged(CheckType.WALL_D), wallGate[0], wallGate[1], wallGate[2]));
        summary.append("; cancelled at arrival ").append(cancelled[0]).append(", lagged hits ").append(laggedHits[0])
                .append(", stalled hits ").append(stalledHits[0]).append(", held hits ").append(heldHits[0]);
        summary.append(", validated hits refused reach ").append(validator.refusedReach()).append(" hitbox ")
                .append(validator.refusedHitbox()).append(" backtrack ").append(validator.refusedBacktrack());
        summary.append(firstAlertAt[0] < 0 ? "; no alert" : "; first alert at attack " + firstAlertAt[0]
                + ", first confirmed at attack " + firstFlagAt[0]);
        summary.append(String.format("; rating peak %d%%, most trusted flag %.0f%%, timer speed "
                        + "%.2fx..%.2fx", peak[0],
                maxTrust[0] * 100.0D, fastest[1], fastest[0]));
        summary.append("; strictness step max ").append(maxStep[0]).append('/').append(AdaptiveStrictness.STEPS);
        if (probe != null) {
            probe.refusedHits(cancelled[0], laggedHits[0], heldHits[0], wallGate[1] + wallGate[2]);
            probe.summary(summary.toString());
            return;
        }
        System.out.println(summary);

        assertEquals(0, notOk[0], "every attack in the corpus should be evaluable");
        assertTrue(killAura.longestFrozenPitchRun() <= 6, "frozen pitch run of " + killAura.longestFrozenPitchRun());
        for (CheckType t : CheckType.values()) {
            boolean never = NEVER.contains(t) || !label.equals("cheat") && NEVER_WITHOUT_CHEAT.contains(t)
                    || label.equals("legit") && NEVER_LEGIT.contains(t);
            if (never) {
                assertEquals(0, failed[t.ordinal()], t.id() + " failed a trace");
            }
        }
        if (!expected.contains("Timer")) {
            assertEquals(0, failed[CheckType.TIMER_A.ordinal()], "TimerA failed a tick without timer");
            assertEquals(0, failed[CheckType.TIMER_B.ordinal()], "TimerB failed a tick without timer");
        }
        assertTrue(cancelled[0] <= checks.failures(CheckType.REACH_B),
                "an attack cancelled at arrival must also fail ReachB");
        // The lag checks once more, after 40 s of walking alone first, as in a live session (see LagWarmup).
        LagChecks warm = new LagChecks(cfg, v -> { });
        FightLiftChecks warmLift = new FightLiftChecks(cfg, v -> { });
        try {
            LagWarmup.replay(() -> new BufferedInputStream(resource(file)), 40, ctx -> {
                ctx.addListeners(warm);
                ctx.addListeners(warmLift);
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
            assertEquals(0, warmLift.failures(), "BacktrackI or FakeLagE failed legit play after a calm start");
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
            assertEquals(0, wallGate[1] + wallGate[2], "the wall gate would have refused a legit hit");
            for (CheckType t : CheckType.values()) {
                if (t.family().equals("Timer") || cheatFamily(expected, t) || unknownFamily(expected, t)) {
                    continue;
                }
                if (mayFail(expected, t)) {
                    assertEquals(0, raised[t.ordinal()], t.id() + " confirmed a legit player");
                    continue;
                }
                // A hit on a view one lost segment held back is a failure too, but adds up to no report.
                assertEquals(0, t == CheckType.BACKTRACK_E ? combatReports[t.ordinal()] : failed[t.ordinal()],
                        t.id() + " failed legit play");
            }
        } else if (label.equals("cheat")) {
            for (String id : expected.split(",")) {
                if (id.startsWith("!")) {
                    // A Reach/Hitbox check the cheat must not be mistaken for (another explanation of the same hits).
                    CheckType t = CheckType.byId(id.substring(1));
                    assertNotNull(t, id);
                    assertEquals(0, checks.failures(t), t.id() + " failed, but the cheat is another one");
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
                if (id.startsWith("~")) {
                    continue; // below: no other family may confirm it
                }
                CheckType t = CheckType.byId(id);
                assertNotNull(t, id);
                if (PredictionChecks.judges(t)) {
                    continue; // needs the trace's blocks: asserted in PredictionTraceTest
                }
                int flags = raised[t.ordinal()] + (LagChecks.judges(t) ? warm.violations(t) : 0);
                assertTrue(flags > 0, t.id() + " raised no violation");
            }
            for (CheckType t : CheckType.values()) {
                if (!cheatFor(label, expected, t)) {
                    assertEquals(0, raised[t.ordinal()], t.id() + " confirmed a player whose only cheat is another");
                }
            }
        }
    }

    /**
     * Whether a flag of this check is right on the trace: any on a cheat trace, unless it lists {@code ~Family} (that
     * family's cheat was the only one on), and on another one only of a listed family.
     */
    static boolean cheatFor(String label, String expected, CheckType t) {
        return label.equals("cheat") && expected.indexOf('~') < 0 || cheatFamily(expected, t);
    }

    /**
     * {@code ~Family} in the expected column: recorded with that family's cheat on and no other (an autoclicker in an
     * otherwise legit fight, an aim assist alone), so that family may fail it and every other family may not.
     */
    static boolean cheatFamily(String expected, CheckType t) {
        return lists(expected, '~', t.family());
    }

    /**
     * {@code ?Family} in a legit or pending trace's expected column: nobody knows whether that family's cheat was on, so
     * its flags there are neither false flags nor detections.
     */
    static boolean unknownFamily(String expected, CheckType t) {
        return lists(expected, '?', t.family());
    }

    private static boolean lists(String expected, char mark, String family) {
        for (String id : expected.split(",")) {
            if (id.length() == family.length() + 1 && id.charAt(0) == mark && id.endsWith(family)) {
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
