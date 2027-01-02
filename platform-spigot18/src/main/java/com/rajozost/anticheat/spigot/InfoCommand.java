package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.RuleGroups;
import com.rajozost.anticheat.core.punish.BanRules;
import com.rajozost.anticheat.core.punish.BanTracker;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.strictness.AdaptiveStrictness;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.vehicle.VehicleChecks;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.rating.LinkQuality;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/** {@code /ac info <player>}: every check's live numbers for one session, and the connection line. */
final class InfoCommand {

    private final CheckService checks;

    InfoCommand(CheckService checks) {
        this.checks = checks;
    }

    private String flagOnly(Session session) {
        return checks.punisher().stops(session) ? "" : " (flag only)";
    }

    /** {@code verbose}, {@code v} or {@code all} after the player name. */
    static boolean verbose(String arg) {
        return arg.equalsIgnoreCase("verbose") || arg.equalsIgnoreCase("v") || arg.equalsIgnoreCase("all");
    }

    /**
     * Main thread. The short view: client, ping, link, counters and VL; {@code verbose} adds every check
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
                ? version + " via ViaVersion on the proxy, every check but KeepSprint" + flagOnly(session)
                : session.fullChecks() ? version + " via ViaRewind, all checks"
                : version + ", via-translated, all checks" + flagOnly(session)
                + (ctx.skipsTicks() ? ", skips idle ticks" : "")
                + (ctx.keys().inputReported() ? ", keys read (" + ctx.keys().inputPackets()
                + " input packets; JumpA/B, VelocityE/I, InventoryWalkC"
                + " and RefillA/B judge them)" : ""))
                + "; version from " + session.versionSource() + ")");
        if (checks.watch().on()) {
            sender.sendMessage(ChatColor.YELLOW + " watch-only is on: Cryon does nothing to this player; what is refused or"
                    + " set back below only would have been");
        }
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
        sender.sendMessage(ChatColor.WHITE + " keep-alive RTT: " + ms(lat.keepAlives().lastRttNanos()) + " ms");
        sender.sendMessage(linkLine(lat));
        sender.sendMessage(ChatColor.WHITE + " client tick " + ctx.self().tick() + ", tracked players "
                + ctx.entities().size() + ", pending teleports " + ctx.pendingTeleports()
                + ", unanswered teleports " + ctx.unansweredTeleports()
                + ", attacks without swing " + ctx.clicks().attacksWithoutSwing()
                + ", game mode " + ctx.gameMode().latest()
                + ", impossible hits cancelled " + session.penalties.cancelledAttacks());
        HitHold hold = session.hitHold();
        boolean held = session.check(HitValidator.class) != null;
        sender.sendMessage(ChatColor.WHITE + " hit validation "
                + (!held ? "not for this client" : checks.settings().validateHits() ? "on" : "off")
                + ": hits passed " + (hold.passed + hold.passedAtOnce) + ", refused reach " + hold.refusedReach + ", hitbox "
                + hold.refusedHitbox + ", backtrack " + hold.refusedBacktrack + ", wall " + hold.refusedWall + ", aimed through a wall " + hold.refusedAim
                + ", no tick end " + hold.refusedOverflow + ", of backtrack over a second late " + hold.refusedStalled
                + ", passed without waiting " + hold.passedAtOnce);
        StringBuilder vl = new StringBuilder();
        for (CheckType type : RuleGroups.leads()) {
            int n = session.penalties.confirmed(type);
            if (n > 0) {
                int banVl = checks.rules().banRules().banVl(type);
                vl.append(vl.length() == 0 ? "" : ", ").append(Check.label(type)).append(' ').append(n);
                // A count that passed its limit without a ban looks like a fault: say why there was none.
                vl.append(banVl <= 0 ? " (never bans)" : !Punisher.mayBan(session.protocol(), type)
                        ? " (no ban for this client version)" : "/" + banVl);
            }
        }
        sender.sendMessage(ChatColor.WHITE + " punishment: VL this session (confirmed/ban-vl) "
                + (vl.length() == 0 ? "none" : vl) + "; hits cancelled after a confirmed combat check "
                + session.penalties.mitigatedAttacks() + ", by the CPS cap " + session.penalties.cpsCappedAttacks() + ", setbacks "
                + session.setback.sent() + " (" + session.setback.outcomes() + ")");
        BanRules rules = checks.rules().banRules();
        BanTracker tracker = checks.punisher().banTracker(ctx.uuid());
        StringBuilder ban = new StringBuilder(" auto-ban " + (checks.settings().autoBan() ? "on" : "off") + ", "
                + rules.mode.name().toLowerCase(Locale.ROOT));
        if (rules.mode == BanRules.Mode.ADVANCED) {
            ban.append(String.format(Locale.ROOT, ": score %.1f/%.0f", tracker == null ? 0.0D
                    : tracker.score(System.nanoTime(), rules), rules.banScore));
        } else if (tracker != null) {
            ban.append(rules.countFlags ? ": flags" : ": confirmed");
            for (CheckType type : RuleGroups.leads()) {
                int n = tracker.count(type);
                if (n > 0) {
                    ban.append(' ').append(Check.label(type)).append(' ').append(n).append('/').append(rules.banVl(type));
                }
            }
        }
        long[] steps = checks.settings().escalation();
        ban.append(steps.length == 0 ? "; ban " + checks.settings().banMinutes() + " min" : "; escalation "
                + java.util.Arrays.toString(steps) + " min");
        sender.sendMessage(ChatColor.WHITE + ban.toString());
        if (!verbose) {
            sender.sendMessage(ChatColor.GRAY + " /cryon info " + ctx.name() + " verbose" + ChatColor.WHITE
                    + " shows every check's counters.");
            return;
        }
        sender.sendMessage(ChatColor.WHITE + " timer mitigation " + (checks.settings().timerDrop() ? "on" : "off")
                + ": " + session.penalties.droppedTicks() + " movement packets dropped (ticks beyond real time)");
        AdaptiveStrictness adaptive = session.strictness();
        if (adaptive != null) {
            sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " Adaptive strictness: step %d/%d at most%s",
                    adaptive.maxStep(), AdaptiveStrictness.STEPS, adaptive.clean() ? " (clean history)" : ""));
        }
        rules(sender, session);
        blocksRead(sender, session);
    }

    /** One line per check: failures/flags of its rules and, where it is not empty, the buffer. */
    private static void rules(CommandSender sender, Session session) {
        Map<CheckType, double[]> numbers = new EnumMap<>(CheckType.class);
        session.eachRule(rule -> {
            double[] n = numbers.computeIfAbsent(rule.type, type -> new double[3]);
            n[0] += rule.failures();
            n[1] += rule.violations();
            n[2] = Math.max(n[2], rule.buffer());
        });
        sender.sendMessage(ChatColor.GRAY + " failures/flags (buffer) per rule:");
        for (Check check : Check.values()) {
            StringBuilder line = new StringBuilder();
            for (CheckType type : check.signs()) {
                double[] n = numbers.get(type);
                if (n != null) {
                    line.append(' ').append(Check.key(type)).append(' ').append((long) n[0]).append('/')
                            .append((long) n[1]);
                    if (n[2] > 0.0D) {
                        line.append(String.format(Locale.ROOT, " (%.2f)", n[2]));
                    }
                }
            }
            if (line.length() > 0) {
                sender.sendMessage(ChatColor.AQUA + " " + check.label() + ":" + ChatColor.WHITE + line);
            }
        }
    }

    /**
     * How much the checks that read the client's blocks judged: they judge nothing where the blocks are unknown, which
     * shows neither a flag nor an error (the live test reads this line).
     */
    private static void blocksRead(CommandSender sender, Session session) {
        InteractChecks interact = session.check(InteractChecks.class);
        PhaseChecks phase = session.check(PhaseChecks.class);
        PredictionChecks prediction = session.check(PredictionChecks.class);
        VehicleChecks vehicle = session.check(VehicleChecks.class);
        CombatChecks combat = session.check(CombatChecks.class);
        sender.sendMessage(ChatColor.WHITE + " hits judged " + (combat == null ? 0 : combat.evaluatedAttacks()));
        sender.sendMessage(ChatColor.WHITE + " judged against blocks: InteractA " + (interact == null ? 0
                : interact.wallJudged()) + ", PhaseA " + (phase == null ? 0 : phase.judged())
                + (vehicle == null ? "" : ", VehicleA " + vehicle.judged() + " (" + vehicle.ridden() + " ticks in a seat)")
                + ", PredictionA " + (prediction == null ? 0 : prediction.judged()) + " of "
                + session.context().self().tick() + " moves"
                + (prediction == null || prediction.ticksLost() == 0L ? ""
                : " (" + prediction.ticksLost() + " ticks lost while the server hung)"));
    }

    /** The connection: lagging now or unstable, round trip, jitter and recent spikes. */
    static String linkLine(LatencyTracker lat) {
        long now = System.nanoTime();
        LinkQuality.State state = LinkQuality.state(lat, now);
        ChatColor c = state == LinkQuality.State.STABLE ? ChatColor.GREEN : state == LinkQuality.State.LAGGING
                ? ChatColor.RED : ChatColor.YELLOW;
        return ChatColor.WHITE + " Connection: " + c + state.label + ChatColor.WHITE + ", ping " + ms(
                lat.smoothed().nanos()) + " ms ±" + ms(lat.smoothed().jitterNanos()) + " ms, lag spikes last 1-2 min "
                + String.format(Locale.ROOT, "%.1f", lat.smoothed().recentSpikes(now))
                + ChatColor.GRAY + " (flags from lag-sensitive checks weigh less on an unstable connection)";
    }

    static String ms(long nanos) {
        return nanos < 0 ? "-" : String.format(Locale.ROOT, "%.1f", nanos / 1_000_000.0);
    }
}
