package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.killaura.GuardCloneChecks;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.punish.BanRules;
import com.rajozost.anticheat.core.punish.BanTracker;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.anchoraura.AnchorAuraChecks;
import com.rajozost.anticheat.core.check.killaura.AuraBaitChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.check.autototem.AutoTotemChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.check.refill.RefillChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.fasteat.FastEatChecks;
import com.rajozost.anticheat.core.check.regen.RegenChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import com.rajozost.anticheat.core.check.antifireball.AntiFireballChecks;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.vehicle.VehicleChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.sprint.SprintChecks;
import com.rajozost.anticheat.core.check.autorespawn.AutoRespawnChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackStepChecks;
import com.rajozost.anticheat.core.check.lag.FlushChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackWaitChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.shift.ShiftChecks;
import com.rajozost.anticheat.core.strictness.AdaptiveStrictness;
import com.rajozost.anticheat.core.check.lagscore.LagScoreChecks;
import com.rajozost.anticheat.core.check.pingspoof.KnockbackOrderChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.interact.ClickPointChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalAuraChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.rating.CheatRating;
import com.rajozost.anticheat.core.rating.LinkQuality;
import com.rajozost.anticheat.core.version.Protocols;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import java.util.Locale;
import java.util.UUID;

/** {@code /ac info <player>}: every check's live numbers for one session, and the rating and connection lines. */
final class InfoCommand {

    private final CheckService checks;

    InfoCommand(CheckService checks) {
        this.checks = checks;
    }


    /** What judges a 1.9+ client (version branches, {@code Session.fullChecks()} false). */
    private static final String VIA_CHECKS = "every check family (flag only)";

    /** {@code verbose}, {@code v} or {@code all} after the player name. */
    static boolean verbose(String arg) {
        return arg.equalsIgnoreCase("verbose") || arg.equalsIgnoreCase("v") || arg.equalsIgnoreCase("all");
    }

    /**
     * Main thread. The short view: client, ping, rating, link, counters and VL; {@code verbose} adds every check
     * family's counters below it.
     */
    void show(CommandSender sender, Session session, boolean verbose) {
        // Read-only snapshot from the main thread; values are primitives written by the network thread.
        PlayerContext ctx = session.context();
        LatencyTracker lat = ctx.latency();
        String version = session.versionName() == null ? "protocol " + session.protocol() : session.versionName();
        sender.sendMessage(ChatColor.AQUA + ctx.name() + ChatColor.WHITE + " (client "
                + (session.versionPending() ? "1.8.x, waiting for the proxy to name the version"
                : session.nativeClient() ? "1.8.x" : session.versionMisjudged()
                ? version + " via ViaVersion on the proxy, every check family but KeepSprint"
                        + " (flag only)"
                : session.fullChecks() ? version + " via ViaRewind, all checks"
                : version + ", via-translated, " + VIA_CHECKS
                + (ctx.skipsTicks() ? ", skips idle ticks" : "")
                + (ctx.inputReported() ? ", keys read (" + ctx.inputPackets() + " input packets; JumpA, InventoryWalkC,"
                + " SprintA and RefillA/B judge them)" : ""))
                + "; version from " + session.versionSource() + ")");
        ClientChecks client = session.check(ClientChecks.class);
        if (client != null) {
            // The client's own word (brand, Forge mods, channels): evidence, not proof.
            StringBuilder c = new StringBuilder(" client: " + client.summary() + ";");
            for (CheckType type : CheckType.values()) {
                if (ClientChecks.judges(type)) {
                    c.append(String.format(Locale.ROOT, " %s %d", type.id(), client.failures(type)));
                }
            }
            sender.sendMessage(ChatColor.WHITE + c.toString());
        }
        sender.sendMessage(ChatColor.WHITE + " transaction RTT: " + ms(lat.lastRttNanos()) + " ms, median "
                + ms(lat.medianRttNanos()) + " ms, pending " + lat.pendingCount()
                + ", anomalies " + lat.anomalyCount());
        sender.sendMessage(ChatColor.WHITE + " keep-alive RTT: " + ms(lat.lastKeepAliveRttNanos()) + " ms");
        sender.sendMessage(ratingLine(ctx.uuid()));
        sender.sendMessage(linkLine(lat));
        sender.sendMessage(ChatColor.WHITE + " client tick " + ctx.self().tick() + ", tracked players "
                + ctx.entities().size() + ", pending teleports " + ctx.pendingTeleports()
                + ", unanswered teleports " + ctx.unansweredTeleports()
                + ", attacks without swing " + ctx.attacksWithoutSwing()
                + ", game mode " + ctx.gameMode().latest()
                + ", impossible hits cancelled " + session.cancelledAttacks());
        HitHold hold = session.hitHold();
        sender.sendMessage(ChatColor.WHITE + " hit validation " + (checks.validateHits() ? "on" : "off")
                + ": hits passed " + hold.passed + ", refused reach " + hold.refusedReach + ", hitbox "
                + hold.refusedHitbox + ", backtrack " + hold.refusedBacktrack + ", wall " + hold.refusedWall + ", aimed through a wall " + hold.refusedAim
                + ", no tick end " + hold.refusedOverflow);
        StringBuilder vl = new StringBuilder();
        for (CheckType type : CheckType.values()) {
            int n = session.confirmed(type);
            if (n > 0) {
                vl.append(vl.length() == 0 ? "" : ", ").append(type.id()).append(' ').append(n).append('/')
                        .append(checks.banRules().banVl(type));
            }
        }
        sender.sendMessage(ChatColor.WHITE + " punishment: VL this session (confirmed/ban-vl) "
                + (vl.length() == 0 ? "none" : vl) + "; hits cancelled after a confirmed combat check "
                + session.mitigatedAttacks() + ", by the CPS cap " + session.cpsCappedAttacks() + ", setbacks "
                + session.setbacks() + " (" + session.setbackOutcomes() + ")");
        BanRules rules = checks.banRules();
        BanTracker tracker = checks.banTracker(ctx.uuid());
        StringBuilder ban = new StringBuilder(" auto-ban " + (checks.autoBan() ? "on" : "off") + ", "
                + rules.mode.name().toLowerCase(Locale.ROOT));
        if (rules.mode == BanRules.Mode.ADVANCED) {
            ban.append(String.format(Locale.ROOT, ": score %.1f/%.0f", tracker == null ? 0.0D
                    : tracker.score(System.nanoTime(), rules), rules.banScore));
        } else if (tracker != null) {
            ban.append(rules.countFlags ? ": flags" : ": confirmed");
            for (CheckType type : CheckType.values()) {
                int n = tracker.count(type);
                if (n > 0) {
                    ban.append(' ').append(type.id()).append(' ').append(n).append('/').append(rules.banVl(type));
                }
            }
        }
        long[] steps = checks.escalation();
        ban.append(steps.length == 0 ? "; ban " + checks.banMinutes() + " min" : "; escalation "
                + java.util.Arrays.toString(steps) + " min");
        sender.sendMessage(ChatColor.WHITE + ban.toString());
        if (!verbose) {
            sender.sendMessage(ChatColor.GRAY + " /ac info " + ctx.name() + " verbose" + ChatColor.WHITE
                    + " shows every check's counters.");
            return;
        }
        JumpChecks keyedJump = session.check(JumpChecks.class);
        if (keyedJump != null && ctx.inputReported()) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " Jump (keys) %d jumps proven, %d early with "
                            + "the key held; JumpA %d failed / %d flags (buffer %.2f)", keyedJump.jumps(),
                    keyedJump.earlyJumps(), keyedJump.failures(), keyedJump.violations(), keyedJump.buffer()));
        }
        InventoryWalkChecks keyedWalk = session.check(InventoryWalkChecks.class);
        if (keyedWalk != null && ctx.inputReported()) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " InventoryWalk (keys) %d ticks with a proven "
                            + "window, %d with keys down; InventoryWalkC %d failed / %d flags (buffer %.2f)",
                    keyedWalk.judged(), keyedWalk.keyTicks(), keyedWalk.failures(), keyedWalk.violations(),
                    keyedWalk.buffer()));
        }
        SprintChecks keyedSprint = session.check(SprintChecks.class);
        if (keyedSprint != null && ctx.inputReported()) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " Sprint (keys) %d sprinting ticks judged, %d "
                            + "without forward out of water, %d hungry; SprintA %d failed / %d flags (buffer %.2f)",
                    keyedSprint.judged(), keyedSprint.omniTicks(), keyedSprint.hungryTicks(), keyedSprint.failures(),
                    keyedSprint.violations(), keyedSprint.buffer()));
        }
        ModernRefillChecks modernRefill = session.check(ModernRefillChecks.class);
        if (modernRefill != null && !Protocols.announcesInventory(ctx.protocol())) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " Refill (1.12+) %d inventories judged; "
                            + "RefillA %d failed / %d flags (buffer %.2f), RefillB %d failed / %d flags (buffer %.2f)",
                    modernRefill.opensJudged(), modernRefill.failures(CheckType.REFILL_A),
                    modernRefill.violations(CheckType.REFILL_A), modernRefill.buffer(CheckType.REFILL_A),
                    modernRefill.failures(CheckType.REFILL_B), modernRefill.violations(CheckType.REFILL_B),
                    modernRefill.buffer(CheckType.REFILL_B)));
        }
        CombatChecks combat = session.check(CombatChecks.class);
        if (combat == null) {
            sender.sendMessage(ChatColor.WHITE + " combat checks: not running");
            return;
        }
        StringBuilder line = new StringBuilder(" " + combat.evaluatedAttacks() + " attacks checked:");
        for (CheckType type : CheckType.values()) {
            if (type.family().equals("Timer") || KillAuraChecks.judges(type) || LagChecks.judges(type)
                    || AuraBaitChecks.judges(type)
                    || AutoClickerChecks.judges(type) || InventoryChecks.judges(type)
                    || KeepSprintChecks.judges(type) || NoSlowChecks.judges(type) || KnockbackDelayChecks.judges(type)
                    || KnockbackDisplaceChecks.judges(type) || FastBreakChecks.judges(type)
                    || CriticalsChecks.judges(type) || SpeedChecks.judges(type)
                    || FlyChecks.judges(type) || FlyChecks.judgesStep(type) || PingSpoofChecks.judges(type) || KnockbackOrderChecks.judges(type)
                    || LagScoreChecks.judges(type) || ShiftChecks.judges(type) || BadPacketsChecks.judges(type) || FastPlaceChecks.judges(type)
                    || ScaffoldChecks.judges(type) || PhaseChecks.judges(type) || AutoFishChecks.judges(type)
                    || WTapChecks.judges(type) || BlockHitChecks.judges(type) || HitSelectChecks.judges(type) || PredictionChecks.judges(type)
                    || InteractChecks.judges(type) || ClientChecks.judges(type) || NukerChecks.judges(type) || PacketOrderChecks.judges(type) || AutoBlockChecks.judges(type)
                    || ChestStealerChecks.judges(type) || AutoPotChecks.judges(type) || RefillChecks.judges(type)
                    || FastEatChecks.judges(type) || FastBowChecks.judges(type)
                    || RegenChecks.judges(type) || TowerChecks.judges(type) || TickBaseChecks.judges(type) || BacktrackWaitChecks.judges(type) || BacktrackStepChecks.judges(type) || FlushChecks.judges(type)
                    || AntiFireballChecks.judges(type) || VehicleChecks.judges(type)
                    || HorseJumpChecks.judges(type) || AutoToolChecks.judges(type)
                    || CrystalAuraChecks.judges(type) || AnchorAuraChecks.judges(type)
                    || AutoTotemChecks.judges(type) || ClickPointChecks.judges(type)
                    || AutoRespawnChecks.judges(type)
                    || CrasherChecks.judges(type)) {
                continue;
            }
            line.append(String.format(Locale.ROOT, " %s %d failed / %d flags (buffer %.2f);", type.id(),
                    combat.failedAttacks(type), combat.violations(type), combat.buffer(type)));
        }
        line.append(" ").append(combat.judgedRightClicks()).append(" right clicks checked (ReachC)");
        line.append(", ").append(combat.judgedHitPoints()).append(" block-hit points (MisplaceA, HitboxD, ReachD)");
        sender.sendMessage(ChatColor.WHITE + line.toString());
        TimerChecks timer = session.check(TimerChecks.class);
        if (timer != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT,
                    " %d ticks checked: TimerA %d failed / %d flags (buffer %.2f); TimerB %d failed / %d flags"
                            + " (buffer %.2f); TimerC %d failed / %d flags (buffer %.2f, lead %.0fms, max %.0fms)",
                    timer.evaluatedTicks(),
                    timer.failedTicks(CheckType.TIMER_A), timer.violations(CheckType.TIMER_A),
                    timer.buffer(CheckType.TIMER_A), timer.failedTicks(CheckType.TIMER_B),
                    timer.violations(CheckType.TIMER_B), timer.buffer(CheckType.TIMER_B),
                    timer.failedTicks(CheckType.TIMER_C), timer.violations(CheckType.TIMER_C),
                    timer.buffer(CheckType.TIMER_C), timer.skewLeadNanos() / 1e6,
                    Math.max(0L, timer.maxSkewLeadNanos()) / 1e6));
            sender.sendMessage(ChatColor.WHITE + " timer mitigation " + (checks.timerDrop() ? "on" : "off")
                    + ": " + session.droppedTicks() + " movement packets dropped (ticks beyond real time)");
        }
        KillAuraChecks aura = session.check(KillAuraChecks.class);
        if (aura != null) {
            StringBuilder b = new StringBuilder(" KillAura:");
            for (CheckType type : CheckType.values()) {
                if (KillAuraChecks.judges(type)) {
                    b.append(String.format(Locale.ROOT, " %s %d judged, %d failed / %d flags (buffer %.2f);", type.id(),
                            aura.judged(type), aura.failures(type), aura.violations(type), aura.buffer(type)));
                }
            }
            double step = aura.mouseStep();
            b.append(step > 0 ? String.format(Locale.ROOT, " mouse step %.5f deg", step) : " mouse step not learned yet");
            b.append("; ").append(aura.floatProfile(session.protocol()));
            AuraBaitChecks bait = session.check(AuraBaitChecks.class);
            if (bait != null) {
                b.append(String.format(Locale.ROOT, "; KillAuraK %d baits shown, %d hits, %d failed (%d behind, %d snap) / %d flags"
                        + " (buffer %.2f)", bait.baits(), bait.hits(), bait.failures(), bait.behindFailures(),
                        bait.snapFailures(), bait.violations(), bait.buffer()));
            }
            com.rajozost.anticheat.core.check.killaura.GuardCloneChecks clone = session.check(GuardCloneChecks.class);
            if (clone != null) {
                b.append(String.format(Locale.ROOT, "; KillAuraL %d clones, %d hits, %d judged (%d open, %d aimed through the"
                        + " guard, %d with no look ray on it), %d failed (%d with WallB, %d Wall gaps) / %d flags (buffer %.2f), %d clones untouched"
                        + " while WallB failed%s",
                        clone.clones(), clone.hits(), clone.judged(), clone.openHits(), clone.aimedThrough(),
                        clone.missedHits(), clone.failures(),
                        clone.wallConfirmed(), clone.wallGaps(), clone.violations(), clone.buffer(),
                        clone.wallWithoutHit(), clone.active() ? ", clone shown now" : ""));
            }
            sender.sendMessage(ChatColor.WHITE + b.toString());
        }
        LagChecks lag = session.check(LagChecks.class);
        if (lag != null) {
            StringBuilder b = new StringBuilder(" Lag:");
            for (CheckType type : CheckType.values()) {
                if (LagChecks.judges(type)) {
                    b.append(String.format(Locale.ROOT, " %s %d combat holds, %d failed / %d flags (buffer %.2f);", type.id(),
                            lag.combatHolds(type), lag.failures(type), lag.violations(type), lag.buffer(type)));
                }
            }
            sender.sendMessage(ChatColor.WHITE + b.toString());
        }
        AutoClickerChecks clicker = session.check(AutoClickerChecks.class);
        if (clicker != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT,
                    " %d clicks: max %d in 1 s, max %.1f/s over 5 s; AutoClickerA %d failed / %d flags (buffer %.2f);"
                            + " AutoClickerB lowest ratio %.2f, %d failed / %d flags (buffer %.2f);"
                            + " AutoClickerC max %d in 0.5 s, %d failed / %d flags;"
                            + " AutoClickerD most 1-tick gaps %d of 100, %d failed / %d flags (buffer %.2f);"
                            + " AutoClickerE most tight in a row %d, %d failed / %d flags (buffer %.2f);"
                            + " AutoClickerF %d of %d fast windows near-tight (+%d of %d earlier), %d failed / %d flags"
                            + " (buffer %.2f); AutoClickerG most steady in a row %d, %d failed / %d flags;"
                            + " AutoClickerH most equal-bound blocks in a row %d, %d failed / %d flags;"
                            + " AutoClickerI longest run of clicks in every tick %d, %d failed / %d flags;"
                            + " AutoClickerJ most shelf-and-cliff judgements in a row %d (shelf %d ticks), %d failed"
                            + " / %d flags",
                    clicker.clicks(), clicker.maxSecondClicks(), clicker.maxWindowCps(),
                    clicker.failures(CheckType.AUTOCLICKER_A), clicker.violations(CheckType.AUTOCLICKER_A),
                    clicker.buffer(CheckType.AUTOCLICKER_A), clicker.minRhythmRatio(),
                    clicker.failures(CheckType.AUTOCLICKER_B), clicker.violations(CheckType.AUTOCLICKER_B),
                    clicker.buffer(CheckType.AUTOCLICKER_B), clicker.maxBurstClicks(),
                    clicker.failures(CheckType.AUTOCLICKER_C), clicker.violations(CheckType.AUTOCLICKER_C),
                    clicker.maxOneTickIntervals(), clicker.failures(CheckType.AUTOCLICKER_D),
                    clicker.violations(CheckType.AUTOCLICKER_D), clicker.buffer(CheckType.AUTOCLICKER_D),
                    clicker.maxTightRun(), clicker.failures(CheckType.AUTOCLICKER_E),
                    clicker.violations(CheckType.AUTOCLICKER_E), clicker.buffer(CheckType.AUTOCLICKER_E),
                    clicker.nearTightWindows(), clicker.fastWindows(), session.priorNearTightClickWindows(),
                    session.priorFastClickWindows(), clicker.failures(CheckType.AUTOCLICKER_F),
                    clicker.violations(CheckType.AUTOCLICKER_F), clicker.buffer(CheckType.AUTOCLICKER_F),
                    clicker.maxSteadyRun(), clicker.failures(CheckType.AUTOCLICKER_G),
                    clicker.violations(CheckType.AUTOCLICKER_G), clicker.maxBoundRun(),
                    clicker.failures(CheckType.AUTOCLICKER_H), clicker.violations(CheckType.AUTOCLICKER_H),
                    clicker.maxHeldRun() + 1, clicker.failures(CheckType.AUTOCLICKER_I),
                    clicker.violations(CheckType.AUTOCLICKER_I), clicker.maxShelfRun(), clicker.lastShelfTick(),
                    clicker.failures(CheckType.AUTOCLICKER_J), clicker.violations(CheckType.AUTOCLICKER_J)));
        }
        InventoryChecks inventory = session.check(InventoryChecks.class);
        if (inventory != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " InventoryWalkA %d windows, most walking ticks %d, %d "
                            + "failed / %d flags (buffer %.2f)", inventory.windowsJudged(), inventory.maxWalkingTicks(),
                    inventory.failures(), inventory.violations(), inventory.buffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " InventoryWalkB %d ticks with a window open, %d "
                            + "failed / %d flags (buffer %.2f)", inventory.turnTicksJudged(), inventory.failuresB(),
                    inventory.violationsB(), inventory.bufferB()));
            sender.sendMessage(ChatColor.WHITE + String.format(" InventoryWalkD %d clicks/closes judged, %d failed / %d "
                            + "flags (buffer %.2f)", inventory.sprintClicksJudged(), inventory.failuresD(),
                    inventory.violationsD(), inventory.bufferD()));
        }
        CriticalsChecks criticals = session.check(CriticalsChecks.class);
        if (criticals != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " CriticalsA %d failed / %d flags (buffer %.2f), %d out of "
                            + "combat; CriticalsB %d failed / %d flags (buffer %.2f), %d out of combat; CriticalsC %d combat "
                            + "jumps, air %.2f / ground %.2f, %d failed / %d flags (buffer %.2f); CriticalsD %d failed / "
                            + "%d flags (buffer %.2f)",
                    criticals.failures(CheckType.CRITICALS_A), criticals.violations(CheckType.CRITICALS_A),
                    criticals.buffer(CheckType.CRITICALS_A), criticals.unattached(CheckType.CRITICALS_A),
                    criticals.failures(CheckType.CRITICALS_B), criticals.violations(CheckType.CRITICALS_B),
                    criticals.buffer(CheckType.CRITICALS_B), criticals.unattached(CheckType.CRITICALS_B),
                    criticals.airPhases(), criticals.airMedian(), criticals.groundMedian(),
                    criticals.failures(CheckType.CRITICALS_C), criticals.violations(CheckType.CRITICALS_C),
                    criticals.buffer(CheckType.CRITICALS_C), criticals.failures(CheckType.CRITICALS_D),
                    criticals.violations(CheckType.CRITICALS_D), criticals.buffer(CheckType.CRITICALS_D)));
        }
        KeepSprintChecks keepSprint = session.check(KeepSprintChecks.class);
        if (keepSprint != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " KeepSprintA %d sprint hits, %d judged (%d passed), "
                            + "%d failed / %d flags (buffer %.2f), most kept x%.2f; after a flag echo %d slowed, %d kept",
                    keepSprint.sprintHits(), keepSprint.judged(), keepSprint.passes(), keepSprint.failures(),
                    keepSprint.violations(), keepSprint.buffer(), keepSprint.maxKept(), keepSprint.echoPasses(),
                    keepSprint.echoFailures()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " KeepSprintA not judged: %d next to blocks or with flight "
                    + "allowed, %d on ice/slime or an unsettled floor", keepSprint.blockedHits(), keepSprint.floorHits()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " KeepSprintB %d judged (%d passed), %d failed / %d flags "
                            + "(buffer %.2f), least kept x%.2f", keepSprint.judged(CheckType.KEEPSPRINT_B),
                    keepSprint.passes(CheckType.KEEPSPRINT_B), keepSprint.failures(CheckType.KEEPSPRINT_B),
                    keepSprint.violations(CheckType.KEEPSPRINT_B), keepSprint.buffer(CheckType.KEEPSPRINT_B),
                    keepSprint.minKept()));
        }
        NoSlowChecks noSlow = session.check(NoSlowChecks.class);
        if (noSlow != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " NoSlowA %d item uses (%d ticks in use), %d judged (%d "
                            + "passed), %d failed / %d flags (buffer %.2f), most +%.3f; %d unknown, %d raced, %d slot "
                            + "switches, %d at an edge; while using: %d attacks, %d new uses, %d sprint starts",
                    noSlow.uses(), noSlow.usingTicks(), noSlow.judged(), noSlow.passes(), noSlow.failures(),
                    noSlow.violations(), noSlow.buffer(), noSlow.maxExcess(), noSlow.unknownUses(), noSlow.racedUses(),
                    noSlow.switchedTicks(), noSlow.edgeTicks(),
                    noSlow.attacksWhileUsing(), noSlow.reusesWhileUsing(), noSlow.sprintsWhileUsing()));
        }
        SpeedChecks speed = session.check(SpeedChecks.class);
        if (speed != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " SpeedA %d ticks judged (%d passed), %d failed / %d "
                            + "flags (buffer %.2f), most +%.4f; SpeedB %d directions judged, %d failed / %d flags "
                            + "(buffer %.2f), most +%.4f", speed.judged(), speed.passes(CheckType.SPEED_A),
                    speed.failures(CheckType.SPEED_A), speed.violations(CheckType.SPEED_A),
                    speed.buffer(CheckType.SPEED_A), speed.maxExcess(CheckType.SPEED_A), speed.directed(),
                    speed.failures(CheckType.SPEED_B), speed.violations(CheckType.SPEED_B),
                    speed.buffer(CheckType.SPEED_B), speed.maxExcess(CheckType.SPEED_B)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " SpeedC %d ticks without sprint judged, %d failed / %d "
                    + "flags (buffer %.2f)", speed.walked(), speed.failures(CheckType.SPEED_C),
                    speed.violations(CheckType.SPEED_C), speed.buffer(CheckType.SPEED_C)));
        }
        VelocityChecks velocity = session.check(VelocityChecks.class);
        if (velocity != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " VelocityE %d exact jump resets, %d jumps 1-3 ticks early;"
                            + " %d failed / %d flags (buffer %.2f)", velocity.jumpResets(), velocity.earlyJumps(),
                    velocity.failures(CheckType.VELOCITY_E), velocity.violations(CheckType.VELOCITY_E),
                    velocity.buffer(CheckType.VELOCITY_E)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " VelocityF %d knockbacks judged exactly, %d cut beyond the"
                            + " keys; %d failed / %d flags (buffer %.2f)", velocity.cutJudged(), velocity.cuts(),
                    velocity.failures(CheckType.VELOCITY_F), velocity.violations(CheckType.VELOCITY_F),
                    velocity.buffer(CheckType.VELOCITY_F)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " VelocityH %d knockbacks followed exactly in the air, %d"
                            + " shaved; %d failed / %d flags (buffer %.2f)", velocity.afterJudged(), velocity.afterCuts(),
                    velocity.failures(CheckType.VELOCITY_H), velocity.violations(CheckType.VELOCITY_H),
                    velocity.buffer(CheckType.VELOCITY_H)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " VelocityI %d ground ticks in the window, lowest chance "
                            + "10^%.1f; %d failed / %d flags (buffer %.2f)", velocity.jumpTimingTicks(),
                    velocity.jumpTimingLowestLog(), velocity.failures(CheckType.VELOCITY_I),
                    velocity.violations(CheckType.VELOCITY_I), velocity.buffer(CheckType.VELOCITY_I)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " VelocityJ %d air ticks after knockback followed in height,"
                            + " %d first air ticks after the ground; %d failed / %d flags (buffer %.2f)",
                    velocity.verticalJudged(), velocity.groundAfterJudged(), velocity.failures(CheckType.VELOCITY_J),
                    velocity.violations(CheckType.VELOCITY_J), velocity.buffer(CheckType.VELOCITY_J)));
        }
        VelocityHitChecks velocityHit = session.check(VelocityHitChecks.class);
        if (velocityHit != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " VelocityG %d knockbacks in fights, %d with a hit in the"
                            + " knockback tick (%d hits in the %d ticks around them); lowest chance 10^%.1f; %d failed /"
                            + " %d flags (buffer %.2f)", velocityHit.samples(), velocityHit.knockbackHits(),
                    velocityHit.baseHits(), velocityHit.samples() * VelocityHitChecks.BASE_TICKS,
                    velocityHit.lowestLog(), velocityHit.failures(), velocityHit.violations(), velocityHit.buffer()));
        }
        KnockbackDelayChecks knockbackDelay = session.check(KnockbackDelayChecks.class);
        if (knockbackDelay != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " KnockbackDelayA %d knockbacks judged, %d held (longest "
                            + "%.0f ms), connection otherwise %.1f%%; %d failed / %d flags (buffer %.2f)",
                    knockbackDelay.judged(), knockbackDelay.delayed(), knockbackDelay.maxOnsetMs(),
                    100.0D * knockbackDelay.baselineShare(), knockbackDelay.failures(), knockbackDelay.violations(),
                    knockbackDelay.buffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " KnockbackDelayB %d held 15+ ms; %d failed / %d flags "
                            + "(buffer %.2f)", knockbackDelay.slowed(),
                    knockbackDelay.failures(CheckType.KNOCKBACK_DELAY_B),
                    knockbackDelay.violations(CheckType.KNOCKBACK_DELAY_B),
                    knockbackDelay.buffer(CheckType.KNOCKBACK_DELAY_B)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " KnockbackDelayC %d of the last 100 held, lowest chance "
                            + "10^%.1f; %d failed / %d flags (buffer %.2f)", knockbackDelay.longHeld(),
                    knockbackDelay.lowestLongLog(), knockbackDelay.failures(CheckType.KNOCKBACK_DELAY_C),
                    knockbackDelay.violations(CheckType.KNOCKBACK_DELAY_C),
                    knockbackDelay.buffer(CheckType.KNOCKBACK_DELAY_C)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " KnockbackDelayD %d knockbacks judged, %d of the last "
                            + "100 with ticks 20+ ms late (latest %.0f ms), connection otherwise %.1f%% of %.0f windows, "
                            + "lowest chance 10^%.1f; %d failed / %d flags (buffer %.2f)", knockbackDelay.lateJudged(),
                    knockbackDelay.lateHeld(), knockbackDelay.maxLateMs(), 100.0D * knockbackDelay.lateBaseline(),
                    knockbackDelay.lateRefs(), knockbackDelay.lowestLateLog(),
                    knockbackDelay.failures(CheckType.KNOCKBACK_DELAY_D),
                    knockbackDelay.violations(CheckType.KNOCKBACK_DELAY_D),
                    knockbackDelay.buffer(CheckType.KNOCKBACK_DELAY_D)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " KnockbackDelayE %d of the last 100 held with ticks "
                            + "stopped, lowest chance 10^%.1f; %d failed / %d flags (buffer %.2f)",
                    knockbackDelay.frozenHeld(), knockbackDelay.lowestFrozenLog(),
                    knockbackDelay.failures(CheckType.KNOCKBACK_DELAY_E),
                    knockbackDelay.violations(CheckType.KNOCKBACK_DELAY_E),
                    knockbackDelay.buffer(CheckType.KNOCKBACK_DELAY_E)));
        }
        KnockbackDisplaceChecks knockbackDisplace = session.check(KnockbackDisplaceChecks.class);
        if (knockbackDisplace != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " KnockbackDisplaceA %d hits judged, largest returned "
                            + "flick %.1f deg (%.1f deg with the flicked ray missing); %d failed / %d flags (buffer %.2f)",
                    knockbackDisplace.judged(), knockbackDisplace.maxFlick(), knockbackDisplace.maxMissedFlick(),
                    knockbackDisplace.failures(), knockbackDisplace.violations(), knockbackDisplace.buffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " KnockbackDisplaceB (turned yaw held before the hit) %d "
                            + "failed / %d flags (buffer %.2f)",
                    knockbackDisplace.failures(CheckType.KNOCKBACK_DISPLACE_B),
                    knockbackDisplace.violations(CheckType.KNOCKBACK_DISPLACE_B),
                    knockbackDisplace.buffer(CheckType.KNOCKBACK_DISPLACE_B)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " KnockbackDisplaceC (flick not whole mouse steps of "
                            + "%.5f deg) %d added angles, %d failed / %d flags (buffer %.2f)",
                    knockbackDisplace.mouseStep(), knockbackDisplace.addedAngles(),
                    knockbackDisplace.failures(CheckType.KNOCKBACK_DISPLACE_C),
                    knockbackDisplace.violations(CheckType.KNOCKBACK_DISPLACE_C),
                    knockbackDisplace.buffer(CheckType.KNOCKBACK_DISPLACE_C)));
        }
        FastBreakChecks fastBreak = session.check(FastBreakChecks.class);
        if (fastBreak != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " FastBreakA %d breaks timed, fastest failed x%.2f; "
                            + "%d failed / %d flags (buffer %.2f)", fastBreak.judged(), fastBreak.maxSpeed(),
                    fastBreak.failures(), fastBreak.violations(), fastBreak.buffer()));
        }
        CrystalAuraChecks crystals = session.check(CrystalAuraChecks.class);
        if (crystals != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " CrystalAuraA %d hits and %d places after a sight"
                            + " judged, %d followed it, %d did not; evidence %.1f of 13.8; %d failed / %d flags (buffer"
                            + " %.2f)", crystals.judged(true), crystals.judged(false),
                    crystals.followed(true) + crystals.followed(false),
                    crystals.against(true) + crystals.against(false), crystals.evidence(), crystals.failures(),
                    crystals.violations(), crystals.buffer()));
        }
        AnchorAuraChecks anchors = session.check(AnchorAuraChecks.class);
        if (anchors != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " AnchorAuraA %d anchors judged, evidence %.1f of"
                            + " 13.8; %d failed / %d flags (buffer %.2f)", anchors.judged(), anchors.evidence(),
                    anchors.failures(), anchors.violations(), anchors.buffer()));
        }
        AutoTotemChecks totems = session.check(AutoTotemChecks.class);
        if (totems != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " AutoTotemA %d refills after a pop judged,"
                            + " evidence %.1f of 13.8; %d failed / %d flags (buffer %.2f)", totems.judged(),
                    totems.evidence(), totems.failures(), totems.violations(), totems.buffer()));
        }
        AutoToolChecks autoTool = session.check(AutoToolChecks.class);
        if (autoTool != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " AutoToolA %d switched digs judged, longest same-tick "
                            + "streak %d; %d failed / %d flags (buffer %.2f). AutoToolB %d hits, at most %d of %d in a "
                            + "switch's tick; %d failed / %d flags (buffer %.2f)", autoTool.judged(),
                    autoTool.longestStreak(), autoTool.failures(), autoTool.violations(), autoTool.buffer(),
                    autoTool.hits(), autoTool.mostSwaps(), AutoToolChecks.HIT_WINDOW,
                    autoTool.failures(CheckType.AUTOTOOL_B), autoTool.violations(CheckType.AUTOTOOL_B),
                    autoTool.buffer(CheckType.AUTOTOOL_B)));
        }
        FastPlaceChecks fastPlace = session.check(FastPlaceChecks.class);
        if (fastPlace != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " FastPlaceA %d clicks, longest runs 1/2/3 ticks "
                            + "%d/%d/%d; %d failed / %d flags (buffer %.2f). FastPlaceC %d failed / %d flags "
                            + "(buffer %.2f). FastPlaceB %d clicks in a tick with another, %d failed / %d flags "
                            + "(buffer %.2f)", fastPlace.judged(), fastPlace.longestRun(1), fastPlace.longestRun(2),
                    fastPlace.longestRun(3), fastPlace.failures(CheckType.FASTPLACE_A),
                    fastPlace.violations(CheckType.FASTPLACE_A), fastPlace.buffer(CheckType.FASTPLACE_A),
                    fastPlace.failures(CheckType.FASTPLACE_C), fastPlace.violations(CheckType.FASTPLACE_C),
                    fastPlace.buffer(CheckType.FASTPLACE_C), fastPlace.sameTickClicks(),
                    fastPlace.failures(CheckType.FASTPLACE_B), fastPlace.violations(CheckType.FASTPLACE_B),
                    fastPlace.buffer(CheckType.FASTPLACE_B)));
        }
        ScaffoldChecks scaffold = session.check(ScaffoldChecks.class);
        if (scaffold != null) {
            StringBuilder clicks = new StringBuilder(" " + scaffold.judged() + " block clicks checked ("
                    + scaffold.snapsJudged() + " with calm looks around, " + scaffold.anchorsJudged()
                    + " with moved aim, " + scaffold.clicksJudged() + " with the block known on the client, "
                    + scaffold.facesJudged() + " on a full cube judged for their hit point, "
                    + scaffold.turnsJudged() + " turns compared, " + scaffold.returnsJudged()
                    + " clicks checked for an exact look back):");
            for (CheckType type : CheckType.values()) {
                if (ScaffoldChecks.judges(type)) {
                    clicks.append(String.format(Locale.ROOT, " %s %d failed / %d flags (buffer %.2f);", type.id(),
                            scaffold.failures(type), scaffold.violations(type), scaffold.buffer(type)));
                }
            }
            sender.sendMessage(ChatColor.WHITE + clicks.toString());
        }
        ClickPointChecks clicks = session.check(ClickPointChecks.class);
        if (clicks != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " InteractF: %d clicks on blocks judged,"
                    + " buffer %.2f", clicks.judged(), clicks.buffer()));
        }
        InteractChecks interact = session.check(InteractChecks.class);
        if (interact != null) {
            StringBuilder uses = new StringBuilder(String.format(Locale.ROOT, " Interact: %d against blocks, %d with a player near, "
                    + "%d digs:", interact.wallJudged(), interact.playerJudged(), interact.digsJudged()));
            for (CheckType type : CheckType.values()) {
                if (InteractChecks.judges(type)) {
                    uses.append(String.format(Locale.ROOT, " %s %d failed / %d flags (buffer %.2f);", type.id(),
                            interact.failures(type), interact.violations(type), interact.buffer(type)));
                }
            }
            sender.sendMessage(ChatColor.WHITE + uses.toString());
        }
        FlyChecks fly = session.check(FlyChecks.class);
        if (fly != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " FlyA %d air ticks passed, largest miss in clear space "
                            + "%.4f; %d failed / %d flags (buffer %.2f). FlyB %d failed / %d flags (buffer %.2f)",
                    fly.passes(), fly.maxMiss(), fly.failures(CheckType.FLY_A), fly.violations(CheckType.FLY_A),
                    fly.buffer(CheckType.FLY_A), fly.failures(CheckType.FLY_B), fly.violations(CheckType.FLY_B),
                    fly.buffer(CheckType.FLY_B)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " StepA/B %d ground moves, range %+.4f..%+.4f; StepA %d "
                            + "failed / %d flags (buffer %.2f). StepB %d failed / %d flags (buffer %.2f)",
                    fly.stepJudged(), fly.minStep(), fly.maxStep(), fly.stepFailures(CheckType.STEP_A),
                    fly.stepViolations(CheckType.STEP_A), fly.stepBuffer(CheckType.STEP_A),
                    fly.stepFailures(CheckType.STEP_B), fly.stepViolations(CheckType.STEP_B),
                    fly.stepBuffer(CheckType.STEP_B)));
        }
        PhaseChecks phase = session.check(PhaseChecks.class);
        if (phase != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " Phase %d moves checked, deepest into a block %.4f; "
                            + "PhaseA %d failed / %d flags (buffer %.2f). PhaseB %d failed / %d flags (buffer %.2f)",
                    phase.judged(), phase.maxDepth(), phase.failures(CheckType.PHASE_A),
                    phase.violations(CheckType.PHASE_A), phase.buffer(CheckType.PHASE_A),
                    phase.failures(CheckType.PHASE_B), phase.violations(CheckType.PHASE_B),
                    phase.buffer(CheckType.PHASE_B)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " PhaseC %d failed / %d flags (buffer %.2f). PhaseD %d "
                            + "failed / %d flags (buffer %.2f)", phase.failures(CheckType.PHASE_C),
                    phase.violations(CheckType.PHASE_C), phase.buffer(CheckType.PHASE_C),
                    phase.failures(CheckType.PHASE_D), phase.violations(CheckType.PHASE_D),
                    phase.buffer(CheckType.PHASE_D)));
        }
        PredictionChecks prediction = session.check(PredictionChecks.class);
        if (prediction != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " Prediction %d ticks judged (%d strict), largest legit "
                            + "offset %.6f, %.1f simulations per tick (max %d)%s; PredictionA %d failed / %d flags (buffer %.2f, "
                            + "largest offset %.4f), %d setback targets (%d along a knockback)", prediction.judged(),
                    prediction.strict(), prediction.maxPassed(),
                    prediction.simulationsPerTick(), prediction.maxSimulations(),
                    prediction.trig() == 0 ? "" : prediction.trig() == 1 ? ", Fast Math" : ", new Fast Math",
                    prediction.failures(), prediction.violations(), prediction.buffer(), prediction.maxOffset(),
                    prediction.setbackTargets(), prediction.projectedTargets()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " Jump %d jumps proven, %d within 3 ticks, %d waited, longest run %d; "
                            + "JumpA %d failed / %d flags (buffer %.2f)", prediction.groundJumps(),
                    prediction.shortJumps(), prediction.waitedJumps(), prediction.longestJumpStreak(),
                    prediction.jumpFailures(), prediction.jumpViolations(), prediction.jumpBuffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " FastLadderA %d climbing ticks judged, highest legit rise "
                            + "%.4f; %d failed / %d flags", prediction.ladderJudged(), prediction.ladderMaxPassed(),
                    prediction.ladderFailures(), prediction.ladderViolations()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " SprintA %d failed / %d flags (buffer %.2f)",
                    prediction.sprintFailures(), prediction.sprintViolations(), prediction.sprintBuffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " SprintB %d failed / %d flags (buffer %.2f)",
                    prediction.sprintBFailures(), prediction.sprintBViolations(), prediction.sprintBBuffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " SprintC %d failed / %d flags (buffer %.2f)",
                    prediction.sprintCFailures(), prediction.sprintCViolations(), prediction.sprintCBuffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " WTapC %d sprint stops judged, %d without a reason / %d "
                            + "flags (buffer %.2f) (NoStop sprint reset)", prediction.stopsJudged(),
                    prediction.stopFailures(), prediction.stopViolations(), prediction.stopBuffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " NoSlowB %d ticks in use judged, %d failed / %d flags "
                            + "(buffer %.2f), most %.4f", prediction.noSlowJudged(), prediction.noSlowFailures(),
                    prediction.noSlowViolations(), prediction.noSlowBuffer(), prediction.noSlowMax()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " InventoryWalkC %d ticks with a window open judged, %d "
                            + "failed / %d flags (buffer %.2f)", prediction.invWalkJudged(),
                    prediction.invWalkFailures(), prediction.invWalkViolations(), prediction.invWalkBuffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " KillAuraH %d of %d key changes fit Movement fix (most"
                            + " %d of 16 in a row); %d failed / %d flags (buffer %.2f)", prediction.moveFix().fits(),
                    prediction.moveFix().changes(), prediction.moveFix().maxWindow(), prediction.moveFixFailures(),
                    prediction.moveFixViolations(), prediction.moveFixBuffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " GroundSpoof %d ticks judged; GroundSpoofA %d failed / "
                            + "%d flags (buffer %.2f); GroundSpoofB %d failed / %d flags (buffer %.2f)",
                    prediction.groundJudged(), prediction.groundFailures(CheckType.GROUNDSPOOF_A),
                    prediction.groundViolations(CheckType.GROUNDSPOOF_A), prediction.groundBuffer(CheckType.GROUNDSPOOF_A),
                    prediction.groundFailures(CheckType.GROUNDSPOOF_B),
                    prediction.groundViolations(CheckType.GROUNDSPOOF_B), prediction.groundBuffer(CheckType.GROUNDSPOOF_B)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " CriticalsE %d hops, %d with a height no input makes, "
                            + "%d critical hits; %d failed / %d flags (buffer %.2f)", prediction.criticalsHop().hops(),
                    prediction.criticalsHop().missedHops(), prediction.criticalsHop().criticals(),
                    prediction.criticalsHop().failures(), prediction.criticalsHop().violations(),
                    prediction.criticalsHop().buffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " VelocityD %d knockbacks judged by the engine, %d failed / %d"
                            + " flags (buffer %.2f)", prediction.knockbackJudged(), prediction.knockbackFailures(),
                    prediction.knockbackViolations(), prediction.knockbackBuffer()));
        }
        LagScoreChecks lagScore = session.check(LagScoreChecks.class);
        if (lagScore != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " LagScoreA %d failed / %d flags, highest score of 2+ lag"
                    + " checks %.2f (fails over 1)", lagScore.failures(), lagScore.violations(), lagScore.maxScore()));
        }
        ShiftChecks shift = session.check(ShiftChecks.class);
        if (shift != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " ShiftA %d failed / %d flags, most measurements shifted"
                    + " at once %d (fails at 2). Samples, learned level, highest CUSUM: %s", shift.check().failures(),
                    shift.check().violations(), shift.maxGroups(), shift.summary()));
        }
        AdaptiveStrictness adaptive = session.strictness();
        if (adaptive != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " Adaptive strictness: step %d/%d at most (rating %.0f%%,"
                    + " history %.0f%%%s)", adaptive.maxStep(), AdaptiveStrictness.STEPS, adaptive.rating() * 100.0D,
                    adaptive.prior() * 100.0D, adaptive.clean() ? ", clean history" : ""));
        }
        PingSpoofChecks pingSpoof = session.check(PingSpoofChecks.class);
        if (pingSpoof != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " PingSpoofA %d keep-alives in order, %d failed / %d flags"
                            + " (buffer %.2f). PingSpoofB %d failed / %d flags (buffer %.2f)", pingSpoof.judged(),
                    pingSpoof.failures(CheckType.PINGSPOOF_A), pingSpoof.violations(CheckType.PINGSPOOF_A),
                    pingSpoof.buffer(CheckType.PINGSPOOF_A), pingSpoof.failures(CheckType.PINGSPOOF_B),
                    pingSpoof.violations(CheckType.PINGSPOOF_B), pingSpoof.buffer(CheckType.PINGSPOOF_B)));
            if (pingSpoof.kernelSamples() > 0) {
                sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " PingSpoofC %d samples, network ping %.0f ms, game"
                                + " ping over it %.0f ms now / %.0f ms max, %d failed / %d flags (buffer %.2f)",
                        pingSpoof.kernelSamples(), pingSpoof.lastKernelRttNanos() / 1e6,
                        pingSpoof.lastExcessNanos() / 1e6, pingSpoof.maxExcessNanos() / 1e6,
                        pingSpoof.failures(CheckType.PINGSPOOF_C), pingSpoof.violations(CheckType.PINGSPOOF_C),
                        pingSpoof.buffer(CheckType.PINGSPOOF_C)));
            } else {
                sender.sendMessage(ChatColor.WHITE + " PingSpoofC no kernel samples (needs Linux, or Cryon-Proxy behind a proxy)");
            }
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " PingSpoofD %d transactions with a kernel proof, longest"
                            + " hold %.0f ms, %d failed / %d flags (buffer %.2f)", pingSpoof.holdJudged(),
                    pingSpoof.holdJudged() > 0 ? pingSpoof.maxHoldNanos() / 1e6 : 0.0D,
                    pingSpoof.failures(CheckType.PINGSPOOF_D), pingSpoof.violations(CheckType.PINGSPOOF_D),
                    pingSpoof.buffer(CheckType.PINGSPOOF_D)));
            if (session.context().statusRttNanos() > 0) {
                sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " PingSpoofE server-list ping %.0f ms, fastest game"
                                + " answer over it %s after %d s, %d failed / %d flags (buffer %.2f)",
                        session.context().statusRttNanos() / 1e6, pingSpoof.statusJudgedSeconds() > 0
                                ? String.format(Locale.ROOT, "%.0f ms", pingSpoof.statusExcessNanos() / 1e6) : "-",
                        pingSpoof.statusJudgedSeconds(), pingSpoof.failures(CheckType.PINGSPOOF_E),
                        pingSpoof.violations(CheckType.PINGSPOOF_E), pingSpoof.buffer(CheckType.PINGSPOOF_E)));
            } else {
                sender.sendMessage(ChatColor.WHITE + " PingSpoofE no server-list ping before the join (direct connect,"
                        + " or behind BungeeCord)");
            }
            if (session.context().joinRttNanos() > 0) {
                sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " PingSpoofF ping at login %.0f ms, fastest game"
                                + " answer over it %s after %d s, %d failed / %d flags (buffer %.2f)",
                        session.context().joinRttNanos() / 1e6, pingSpoof.joinJudgedSeconds() > 0
                                ? String.format(Locale.ROOT, "%.0f ms", pingSpoof.joinExcessNanos() / 1e6) : "-",
                        pingSpoof.joinJudgedSeconds(), pingSpoof.failures(CheckType.PINGSPOOF_F),
                        pingSpoof.violations(CheckType.PINGSPOOF_F), pingSpoof.buffer(CheckType.PINGSPOOF_F)));
            } else {
                sender.sendMessage(ChatColor.WHITE + " PingSpoofF no ping at login (behind BungeeCord, not a 1.8.9"
                        + " client, or its address is not its own)");
            }
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " PingSpoofG fastest transaction minus fastest keep-alive"
                            + " (30 s) %s, max %s, skipped frames in %d of %d overtakes, %d judged, %d failed / %d flags"
                            + " (buffer %.2f)",
                    pingSpoof.gapJudged() > 0 ? String.format(Locale.ROOT, "%.1f ms", pingSpoof.lastGapNanos() / 1e6) : "-",
                    pingSpoof.gapJudged() > 0 ? String.format(Locale.ROOT, "%.1f ms", pingSpoof.maxGapNanos() / 1e6) : "-",
                    pingSpoof.lastSkips(), pingSpoof.lastOvertakes(),
                    pingSpoof.gapJudged(), pingSpoof.failures(CheckType.PINGSPOOF_G),
                    pingSpoof.violations(CheckType.PINGSPOOF_G), pingSpoof.buffer(CheckType.PINGSPOOF_G)));
        }
        KnockbackOrderChecks knockbackOrder = session.check(KnockbackOrderChecks.class);
        if (knockbackOrder != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " PingSpoofH %d knockbacks read, %d after their answer, %d"
                            + " ahead of it, %d failed / %d flags (buffer %.2f)", knockbackOrder.judged(),
                    knockbackOrder.inOrder(), knockbackOrder.ahead(), knockbackOrder.failures(),
                    knockbackOrder.violations(), knockbackOrder.buffer()));
        }
        BadPacketsChecks badPackets = session.check(BadPacketsChecks.class);
        if (badPackets != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsA %d transaction answers in order, %d failed /"
                            + " %d flags (buffer %.2f). BadPacketsB %d failed / %d flags (buffer %.2f)",
                    badPackets.judged(), badPackets.failures(CheckType.BADPACKETS_A),
                    badPackets.violations(CheckType.BADPACKETS_A), badPackets.buffer(CheckType.BADPACKETS_A),
                    badPackets.failures(CheckType.BADPACKETS_B), badPackets.violations(CheckType.BADPACKETS_B),
                    badPackets.buffer(CheckType.BADPACKETS_B)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPackets %d ticks and %d slot changes judged:"
                            + " C %d failed / %d flags, D %d / %d, E %d / %d, F %d / %d",
                    badPackets.judgedTicks(), badPackets.judgedSlots(),
                    badPackets.failures(CheckType.BADPACKETS_C), badPackets.violations(CheckType.BADPACKETS_C),
                    badPackets.failures(CheckType.BADPACKETS_D), badPackets.violations(CheckType.BADPACKETS_D),
                    badPackets.failures(CheckType.BADPACKETS_E), badPackets.violations(CheckType.BADPACKETS_E),
                    badPackets.failures(CheckType.BADPACKETS_F), badPackets.violations(CheckType.BADPACKETS_F)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsG %d blocking ticks judged, %d failed / %d"
                            + " flags. BadPacketsH %d world actions with a window open, %d failed / %d flags",
                    badPackets.judgedBlockTicks(), badPackets.failures(CheckType.BADPACKETS_G),
                    badPackets.violations(CheckType.BADPACKETS_G), badPackets.judgedWindowActions(),
                    badPackets.failures(CheckType.BADPACKETS_H), badPackets.violations(CheckType.BADPACKETS_H)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsI %d item releases judged, %d failed / %d flags",
                    badPackets.judgedReleases(), badPackets.failures(CheckType.BADPACKETS_I),
                    badPackets.violations(CheckType.BADPACKETS_I)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsJ %d teleport answers judged, %d failed / %d flags",
                    badPackets.judgedTeleports(), badPackets.failures(CheckType.BADPACKETS_J),
                    badPackets.violations(CheckType.BADPACKETS_J)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsK %d actions after the movement packet, %d failed"
                            + " / %d flags", badPackets.postTicks(), badPackets.failures(CheckType.BADPACKETS_K),
                    badPackets.violations(CheckType.BADPACKETS_K)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsL %d positions judged, %d failed / %d flags",
                    badPackets.judgedPositions(), badPackets.failures(CheckType.BADPACKETS_L),
                    badPackets.violations(CheckType.BADPACKETS_L)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsM %d teleports ignored, %d failed / %d flags",
                    session.context().unansweredTeleports(), badPackets.failures(CheckType.BADPACKETS_M),
                    badPackets.violations(CheckType.BADPACKETS_M)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsN actions while dead: %d failed / %d flags",
                    badPackets.failures(CheckType.BADPACKETS_N), badPackets.violations(CheckType.BADPACKETS_N)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsO abilities without flight: %d failed / %d flags",
                    badPackets.failures(CheckType.BADPACKETS_O), badPackets.violations(CheckType.BADPACKETS_O)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsP %d steering packets, %d failed / %d flags",
                    badPackets.judgedSteers(), badPackets.failures(CheckType.BADPACKETS_P),
                    badPackets.violations(CheckType.BADPACKETS_P)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsQ %d canaries, %d other answers, %d failed / %d flags",
                    session.context().canariesSent(), session.context().foreignAnswers(),
                    badPackets.failures(CheckType.BADPACKETS_Q), badPackets.violations(CheckType.BADPACKETS_Q)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsR %d riding packets, %d failed / %d flags",
                    badPackets.judgedRidingPackets(), badPackets.failures(CheckType.BADPACKETS_R),
                    badPackets.violations(CheckType.BADPACKETS_R)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsS %d window clicks, %d failed / %d flags",
                    badPackets.judgedClicks(), badPackets.failures(CheckType.BADPACKETS_S),
                    badPackets.violations(CheckType.BADPACKETS_S)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsT %d C07/C08/C0B, %d failed / %d flags",
                    badPackets.judgedFields(), badPackets.failures(CheckType.BADPACKETS_T),
                    badPackets.violations(CheckType.BADPACKETS_T)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsU hits on removed players: %d failed / %d flags",
                    badPackets.failures(CheckType.BADPACKETS_U), badPackets.violations(CheckType.BADPACKETS_U)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsV %d yaw turns, %d failed / %d flags",
                    badPackets.judgedTurns(), badPackets.failures(CheckType.BADPACKETS_V),
                    badPackets.violations(CheckType.BADPACKETS_V)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsW %d spectates, %d failed / %d flags",
                    badPackets.judgedSpectates(), badPackets.failures(CheckType.BADPACKETS_W),
                    badPackets.violations(CheckType.BADPACKETS_W)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsX digs stopped unstarted: %d failed / %d flags",
                    badPackets.failures(CheckType.BADPACKETS_X), badPackets.violations(CheckType.BADPACKETS_X)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BadPacketsY longest answered silence %d ms: %d failed / %d flags",
                    badPackets.longestSilenceMs(), badPackets.failures(CheckType.BADPACKETS_Y),
                    badPackets.violations(CheckType.BADPACKETS_Y)));
        }
        WTapChecks wtap = session.check(WTapChecks.class);
        if (wtap != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " WTapA %d sprint resets after hits, %d fast of the last 16"
                    + " (%d left to the server's echo, %d to skipped ticks), %d failed / %d flags (buffer %.2f)", wtap.judged(),
                    wtap.fastInWindow(), wtap.echoExcused(), wtap.gapExcused(), wtap.failures(), wtap.violations(), wtap.buffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " WTapB %d sprint actions judged, %d repeated / %d flags"
                    + " (NoStop)", wtap.judgedActions(), wtap.noStopFailures(), wtap.noStopViolations()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " WTapD/E %d resets after hits on players, best %d locked of"
                    + " 20, %d in a row at one delay, D %d failed / %d flags, E %d failed / %d flags", wtap.lockJudged(),
                    wtap.bestLocked(), wtap.bestDelayRun(), wtap.failures(CheckType.WTAP_D),
                    wtap.violations(CheckType.WTAP_D), wtap.failures(CheckType.WTAP_E),
                    wtap.violations(CheckType.WTAP_E)));
        }
        BlockHitChecks blockHit = session.check(BlockHitChecks.class);
        if (blockHit != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BlockHitA %d held blocks through hits, %d failed / %d flags"
                    + " (buffer %.2f)", blockHit.episodes(), blockHit.failures(), blockHit.violations(),
                    blockHit.buffer()));
        }
        HitSelectChecks hitSelect = session.check(HitSelectChecks.class);
        if (hitSelect != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " HitSelectA %d landed hits judged, best %d on time of 20 without"
                    + " an early click, %d failed / %d flags (buffer %.2f)", hitSelect.samples(), hitSelect.bestOnTime(),
                    hitSelect.failures(), hitSelect.violations(), hitSelect.buffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " HitSelectB %d waits for the first hit, %d failed / %d flags",
                    hitSelect.engagements(), hitSelect.failures(CheckType.HITSELECT_B),
                    hitSelect.violations(CheckType.HITSELECT_B)));
        }
        AutoFishChecks autoFish = session.check(AutoFishChecks.class);
        if (autoFish != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " AutoFishA %d reel-ins after a bite, %d failed / %d flags"
                    + " (buffer %.2f)", autoFish.judged(), autoFish.failures(), autoFish.violations(), autoFish.buffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " AutoFishB %d baits sent, %d judged, %d taken / %d flags"
                    + " (buffer %.2f)", autoFish.baits(), autoFish.baitsJudged(), autoFish.baitFailures(),
                    autoFish.baitViolations(), autoFish.baitBuffer()));
        }
        NukerChecks nuker = session.check(NukerChecks.class);
        if (nuker != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " NukerA %d ticks with digs, %d failed / %d flags"
                    + " (buffer %.2f); NukerB %d digs with the block known on the client, %d failed / %d flags;"
                    + " NukerC %d aborts/finishes, %d failed / %d flags", nuker.judgedTicks(), nuker.failures(),
                    nuker.violations(), nuker.buffer(), nuker.airJudged(), nuker.failures(CheckType.NUKER_B),
                    nuker.violations(CheckType.NUKER_B), nuker.wrongJudged(), nuker.failures(CheckType.NUKER_C),
                    nuker.violations(CheckType.NUKER_C)));
        }
        PacketOrderChecks order = session.check(PacketOrderChecks.class);
        if (order != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " PacketOrderA %d ticks with clicks, %d failed / %d flags;"
                    + " PacketOrderB %d ticks with digs, %d failed / %d flags; PacketOrderC %d ticks with slot changes,"
                    + " %d failed / %d flags", order.judgedTargetTicks(),
                    order.failures(CheckType.PACKETORDER_A), order.violations(CheckType.PACKETORDER_A),
                    order.judgedDigTicks(), order.failures(CheckType.PACKETORDER_B),
                    order.violations(CheckType.PACKETORDER_B), order.judgedSlotTicks(),
                    order.failures(CheckType.PACKETORDER_C), order.violations(CheckType.PACKETORDER_C)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " PacketOrderD %d ticks with an inventory"
                    + " open or a drop, %d failed / %d flags; PacketOrderE %d ticks with several window clicks,"
                    + " %d failed / %d flags", order.judgedOrderTicks(),
                    order.failures(CheckType.PACKETORDER_D), order.violations(CheckType.PACKETORDER_D),
                    order.judgedClickTicks(), order.failures(CheckType.PACKETORDER_E),
                    order.violations(CheckType.PACKETORDER_E)));
        }
        AutoBlockChecks autoBlock = session.check(AutoBlockChecks.class);
        if (autoBlock != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " AutoBlockA %d block clicks, %d failed / %d flags;"
                    + " AutoBlockB %d release ticks, %d failed / %d flags", autoBlock.judgedClicks(),
                    autoBlock.failures(CheckType.AUTOBLOCK_A), autoBlock.violations(CheckType.AUTOBLOCK_A),
                    autoBlock.judgedTicks(), autoBlock.failures(CheckType.AUTOBLOCK_B),
                    autoBlock.violations(CheckType.AUTOBLOCK_B)));
        }
        ChestStealerChecks stealer = session.check(ChestStealerChecks.class);
        if (stealer != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " ChestStealerA %d windows, %d failed / %d flags;"
                    + " ChestStealerB %d click ticks, %d failed / %d flags; ChestStealerC %d windows, %d failed / %d flags",
                    stealer.windowsJudged(),
                    stealer.failures(CheckType.CHESTSTEALER_A), stealer.violations(CheckType.CHESTSTEALER_A),
                    stealer.burstTicksJudged(), stealer.failures(CheckType.CHESTSTEALER_B),
                    stealer.violations(CheckType.CHESTSTEALER_B), stealer.rateWindowsJudged(),
                    stealer.failures(CheckType.CHESTSTEALER_C), stealer.violations(CheckType.CHESTSTEALER_C)));
        }
        CrasherChecks crasher = session.check(CrasherChecks.class);
        if (crasher != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " Crasher %d packets, %d window clicks, %d payloads judged:"
                    + " A %d failed / %d flags, B %d / %d, C %d / %d, D %d / %d; %d chat/commands/tab: E %d / %d;"
                    + " %d creative/tab-text: F %d / %d",
                    crasher.packets(), crasher.clicksJudged(), crasher.payloadsJudged(),
                    crasher.failures(CheckType.CRASHER_A), crasher.violations(CheckType.CRASHER_A),
                    crasher.failures(CheckType.CRASHER_B), crasher.violations(CheckType.CRASHER_B),
                    crasher.failures(CheckType.CRASHER_C), crasher.violations(CheckType.CRASHER_C),
                    crasher.failures(CheckType.CRASHER_D), crasher.violations(CheckType.CRASHER_D),
                    crasher.chatsJudged(), crasher.failures(CheckType.CRASHER_E),
                    crasher.violations(CheckType.CRASHER_E), crasher.screenJudged(),
                    crasher.failures(CheckType.CRASHER_F), crasher.violations(CheckType.CRASHER_F)));
        }
        AutoPotChecks autoPot = session.check(AutoPotChecks.class);
        if (autoPot != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " AutoPotA %d ticks, %d failed / %d flags;"
                    + " AutoPotB %d uses, %d failed / %d flags (buffer %.2f)", autoPot.ticksJudged(),
                    autoPot.failures(CheckType.AUTOPOT_A), autoPot.violations(CheckType.AUTOPOT_A),
                    autoPot.usesJudged(), autoPot.failures(CheckType.AUTOPOT_B),
                    autoPot.violations(CheckType.AUTOPOT_B), autoPot.buffer(CheckType.AUTOPOT_B)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " AutoPotC %d heals after a hit this session, %d within"
                    + " %d ticks, %d failed / %d flags (buffer %.2f)", autoPot.heals(), autoPot.reflexHeals(),
                    2, autoPot.failures(CheckType.AUTOPOT_C), autoPot.violations(CheckType.AUTOPOT_C),
                    autoPot.buffer(CheckType.AUTOPOT_C)));
        }
        RefillChecks refill = session.check(RefillChecks.class);
        if (refill != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " RefillA %d inventory clicks, %d failed / %d flags;"
                    + " RefillB %d opens, %d failed / %d flags (buffer %.2f)", refill.clicksJudged(),
                    refill.failures(CheckType.REFILL_A), refill.violations(CheckType.REFILL_A),
                    refill.opensJudged(), refill.failures(CheckType.REFILL_B),
                    refill.violations(CheckType.REFILL_B), refill.buffer(CheckType.REFILL_B)));
        }
        FastEatChecks fastEat = session.check(FastEatChecks.class);
        FastBowChecks fastBow = session.check(FastBowChecks.class);
        RegenChecks regen = session.check(RegenChecks.class);
        if (fastEat != null && fastBow != null && regen != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " FastEatA %d eats, %d failed / %d flags; FastBowA %d"
                    + " shots, %d failed / %d flags; RegenA %d heals, %d failed / %d flags", fastEat.judged(),
                    fastEat.failures(), fastEat.violations(), fastBow.judged(), fastBow.failures(),
                    fastBow.violations(), regen.judged(), regen.failures(), regen.violations()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " FastBowB %d releases, %d failed / %d flags (buffer %.2f)",
                    fastBow.releasesJudged(), fastBow.failures(CheckType.FASTBOW_B),
                    fastBow.violations(CheckType.FASTBOW_B), fastBow.buffer(CheckType.FASTBOW_B)));
        }
        TowerChecks tower = session.check(TowerChecks.class);
        if (tower != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " TowerA %d tower placements, %d failed / %d flags"
                    + " (buffer %.2f)", tower.placementsJudged(), tower.failures(), tower.violations(), tower.buffer()));
        }
        AntiFireballChecks fireball = session.check(AntiFireballChecks.class);
        if (fireball != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " AntiFireballA %d fireball hits judged, %d"
                    + " failed / %d flags, AntiFireballB %d hits on small fireballs or skulls / %d flags",
                    fireball.judged(), fireball.failures(CheckType.ANTIFIREBALL_A),
                    fireball.violations(CheckType.ANTIFIREBALL_A), fireball.failures(CheckType.ANTIFIREBALL_B),
                    fireball.violations(CheckType.ANTIFIREBALL_B)));
        }
        HorseJumpChecks horseJump = session.check(HorseJumpChecks.class);
        if (horseJump != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " HorseJumpA %d horse jumps judged, %d failed / %d flags"
                    + " (buffer %.2f)", horseJump.judged(), horseJump.failures(), horseJump.violations(), horseJump.buffer()));
        }
        VehicleChecks vehicle = session.check(VehicleChecks.class);
        if (vehicle != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " Vehicle %d moves judged (%d in free air):"
                    + " A %d failed / %d flags, B %d / %d, C %d / %d", vehicle.judged(), vehicle.judgedAir(),
                    vehicle.failures(CheckType.VEHICLE_A), vehicle.violations(CheckType.VEHICLE_A),
                    vehicle.failures(CheckType.VEHICLE_B), vehicle.violations(CheckType.VEHICLE_B),
                    vehicle.failures(CheckType.VEHICLE_C), vehicle.violations(CheckType.VEHICLE_C)));
        }
        AutoRespawnChecks autoRespawn = session.check(AutoRespawnChecks.class);
        if (autoRespawn != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " AutoRespawnA %d respawns judged (fewest %d ticks dead),"
                    + " %d failed / %d flags", autoRespawn.judged(), autoRespawn.fewestTicks(), autoRespawn.failures(),
                    autoRespawn.violations()));
        }
        BacktrackWaitChecks backtrackWait = session.check(BacktrackWaitChecks.class);
        if (backtrackWait != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BacktrackF %d pairs (t %.1f), %d of %d answers after"
                    + " moves late, %d failed / %d flags (buffer %.2f)", backtrackWait.pairs(), backtrackWait.lastZ(),
                    backtrackWait.splitLate(), backtrackWait.splitJudged(), backtrackWait.failures(),
                    backtrackWait.violations(), backtrackWait.buffer()));
        }
        BacktrackStepChecks backtrackStep = session.check(BacktrackStepChecks.class);
        if (backtrackStep != null) {
            long last = backtrackStep.lastStepNanos();
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " BacktrackG %d fights judged, %d stepped (last %s),"
                    + " %d failed / %d flags", backtrackStep.judgedFights(), backtrackStep.steppedFights(),
                    last == Long.MIN_VALUE ? "-" : String.format(Locale.ROOT, "%+.0fms", last / 1e6), backtrackStep.failures(),
                    backtrackStep.violations()));
        }
        FlushChecks flush = session.check(FlushChecks.class);
        if (flush != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " FakeLagD %d of %d stalls ended by an own attack,"
                    + " %d failed / %d flags", flush.hits(), flush.judged(), flush.failures(), flush.violations()));
        }
        TickBaseChecks tickBase = session.check(TickBaseChecks.class);
        if (tickBase != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " TickBaseA %d proven tick pauses, %d failed / %d flags"
                    + " (buffer %.2f)", tickBase.episodes(), tickBase.failures(CheckType.TICKBASE_A),
                    tickBase.violations(CheckType.TICKBASE_A), tickBase.buffer(CheckType.TICKBASE_A)));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " TickBaseB (short pause) %d failed / %d flags"
                    + " (buffer %.2f)", tickBase.failures(CheckType.TICKBASE_B),
                    tickBase.violations(CheckType.TICKBASE_B), tickBase.buffer(CheckType.TICKBASE_B)));
        }
        WallChecks walls = session.check(WallChecks.class);
        if (walls != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " WallA %d judged, %d failed / %d flags (buffer %.2f)",
                    walls.judged(), walls.failures(), walls.violations(), walls.buffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " WallC %d judged, %d failed / %d flags (buffer %.2f)",
                    walls.beamJudged(), walls.beamFailures(), walls.beamViolations(), walls.beamBuffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " WallD %d judged, %d failed / %d flags (buffer %.2f)",
                    walls.shapeJudged(), walls.shapeFailures(), walls.shapeViolations(), walls.shapeBuffer()));
        }
        EntityWallChecks entityWalls = session.check(EntityWallChecks.class);
        if (entityWalls != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " WallB %d judged (%d with the eye in a player), "
                            + "%d failed / %d flags (buffer %.2f)", entityWalls.judged(), entityWalls.eyeInside(),
                    entityWalls.failures(), entityWalls.violations(), entityWalls.buffer()));
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " WallE %d judged, %d failed / %d flags (buffer %.2f)",
                    entityWalls.aimedJudged(), entityWalls.aimedFailures(), entityWalls.aimedViolations(),
                    entityWalls.aimedBuffer()));
        }
    }


    /** The live cheat rating: percent, verdict and the families behind it. Any thread. */
    String ratingLine(UUID player) {
        CheatRating r = checks.cheatRating(player);
        long now = System.nanoTime();
        long halfLife = checks.ratingHalfLifeNanos();
        int p = r == null ? 0 : r.percent(now, halfLife);
        String reasons = r == null ? "" : r.breakdown(now, halfLife);
        return ChatColor.WHITE + " Cheat rating now: " + CheckService.ratingColor(p) + p + "% " + ChatColor.WHITE + "("
                + CheatRating.verdict(p) + ")" + (reasons.isEmpty() ? "" : ": " + ChatColor.AQUA + reasons)
                + (r == null || r.peak() <= p ? "" : ChatColor.GRAY + ", peak " + r.peak() + "%");
    }


    /** The connection as the rating sees it: lagging now or unstable, round trip, jitter and recent spikes. */
    static String linkLine(LatencyTracker lat) {
        long now = System.nanoTime();
        LinkQuality.State state = LinkQuality.state(lat, now);
        ChatColor c = state == LinkQuality.State.STABLE ? ChatColor.GREEN : state == LinkQuality.State.LAGGING
                ? ChatColor.RED : ChatColor.YELLOW;
        return ChatColor.WHITE + " Connection: " + c + state.label + ChatColor.WHITE + ", ping " + ms(
                lat.smoothedRttNanos()) + " ms ±" + ms(lat.jitterNanos()) + " ms, lag spikes last 1-2 min "
                + String.format(Locale.ROOT, "%.1f", lat.recentSpikes(now))
                + ChatColor.GRAY + " (flags from lag-sensitive checks weigh less on an unstable connection)";
    }


    static String ms(long nanos) {
        return nanos < 0 ? "-" : String.format(Locale.ROOT, "%.1f", nanos / 1_000_000.0);
    }
}
