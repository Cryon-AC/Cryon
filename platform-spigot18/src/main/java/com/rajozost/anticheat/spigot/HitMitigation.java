package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Which attacks never reach the server (network threads): impossible, held back, over the CPS cap, or a cheater's. */
final class HitMitigation {

    /** At most one CPS-cap chat message per player this often. */
    private static final long CPS_MESSAGE_NANOS = TimeUnit.SECONDS.toNanos(3L);
    private final JavaPlugin plugin;
    private final RuleSettings rules;
    private final ServerSettings settings;
    private final Punisher punisher;
    private final WatchOnly watch;

    HitMitigation(JavaPlugin plugin, RuleSettings rules, ServerSettings settings, Punisher punisher,
                  WatchOnly watch) {
        this.plugin = plugin;
        this.rules = rules;
        this.settings = settings;
        this.punisher = punisher;
        this.watch = watch;
    }

    /** Network thread: the checks see the attack, and the server only gets it if they do not refuse it. */
    void attack(Session session, int target, PacketReceiveEvent event, long now) {
        long overflow = session.context().droppedAttacks();
        session.sink().clientAttack(now, target);
        // Beyond the attacks one client tick is judged for (16): no check sees it, so the server never applies it.
        // Costs a vanilla client nothing: clicks it buffered over a freeze all go in one tick, at the same target,
        // inside its hurt resistance. (Never counted for a client that skips idle ticks, whose span is not one
        // tick: PlayerContext.droppedAttacks.)
        boolean unjudged = session.context().droppedAttacks() != overflow && punisher.stops(session);
        if (!unjudged && !shouldCancelAttack(session, now)) {
            // Held by HitHoldBridge until the tick's flying packet brings the verdict.
            session.markAttackToHold(session.context().attackSerial());
        } else if (watch.allows(WatchOnly.Act.HIT, session)) {
            // Still judged and reported by the checks; only the server never applies it.
            event.setCancelled(true);
            session.penalties.countCancelledAttack();
        }
    }

    /**
     * Right after {@code clientAttack}: true if the attack must be dropped because even the nearest
     * point of its target was beyond reach when it arrived, or because the client held it back (BlinkB's proof), or
     * because a client with a confirmed Backtrack/FakeLag is holding packets right now ({@link LagChecks#laggedHit}),
     * or because a combat check confirmed cheating in the last {@code mitigation.cancel-hits-ms} ({@link Punisher}).
     */
    private boolean shouldCancelAttack(Session session, long now) {
        if (settings.cpsCap() && overCpsCap(session, now)) {
            return true;
        }
        if (!punisher.stops(session)) {
            return false;
        }
        if (settings.cancelHits() && session.penalties.hitsCancelled(now)) {
            if (!watch.on()) {
                session.penalties.countMitigatedAttack();
            }
            return true;
        }
        LagChecks lag = session.check(LagChecks.class);
        if (settings.cancelLaggedHits() && lag != null && lag.laggedHit(session.context(), now)) {
            return true;
        }
        if (!settings.cancelImpossibleHits()) {
            return false;
        }
        if (lag != null && judges(session, CheckType.BLINK_B) && lag.heldHit(session.context(), now)) {
            return true;
        }
        if (lag != null && judges(session, CheckType.BLINK_G)
                && rules.punishments().mitigate(CheckType.BLINK_G) && lag.heldInbound(session.context(), now)) {
            // BlinkG proved that the client sits on the server's packets right now (Blink In): it aims at a world it
            // chose to stop updating. Off by default: BlinkG only flags until real traces have proven it.
            return true;
        }
        if (session.check(CombatChecks.class) == null || session.context().skipsTicks()) {
            // At arrival the targets of a client that skips idle ticks may be modelled ticks behind: such a hit is only
            // judged at its next flying packet, and the hits after a confirmed one are cancelled above.
            return false;
        }
        CheckSettings reachB = rules.config().get(CheckType.REACH_B);
        double excess = session.context().lastAttackPointExcess();
        return judges(session, CheckType.REACH_B) && excess > reachB.margin;
    }

    private boolean judges(Session session, CheckType rule) {
        return rules.config().get(rule).enabled && !session.exemptions.covers(rule);
    }

    /**
     * CPS cap: true if this attack is a click beyond {@link ServerSettings#cpsCapLimit()} in the last second of client time
     * ({@link AutoClickerChecks#clicksLastSecond}; 1.8.9 sends the swing before the attack, so the click is counted).
     * The player is told at most every {@link #CPS_MESSAGE_NANOS}. A rule of the server, so for every client.
     */
    private boolean overCpsCap(Session session, long now) {
        AutoClickerChecks clicker = session.check(AutoClickerChecks.class);
        if (clicker == null) {
            return false;
        }
        PlayerContext context = session.context();
        int limit = settings.cpsCapLimit();
        if (clicker.clicksLastSecond(context, Math.max(context.clicks().clicksThisTick(),
                context.clicks().attacksThisTick())) <= limit) {
            return false;
        }
        if (watch.on()) {
            return true; // counted there; the player is told nothing
        }
        session.penalties.countCpsCappedAttack();
        if (session.penalties.cpsMessageDue(now, CPS_MESSAGE_NANOS)) {
            UUID id = context.uuid();
            String message = ChatTheme.PREFIX + ChatColor.RED + "Your hits do not count above " + limit + " CPS"
                    + ChatColor.WHITE + " - click below " + limit + " CPS.";
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    Player p = Bukkit.getPlayer(id);
                    if (p != null) {
                        p.sendMessage(message);
                    }
                });
            }
        }
        return true;
    }
}
