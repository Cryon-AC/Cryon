package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.profile.CombatProfile;
import com.rajozost.anticheat.core.profile.OutcomeScore;
import com.rajozost.anticheat.core.profile.ProfileStore;
import com.rajozost.anticheat.core.profile.ProfileTotals;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** {@code /ac profile <player>}: the long-term combat profile, staff information only. */
final class ProfileCommand {

    /** Measured on the corpus (docs/checks/profile.md). */
    static final String CENTRE_NOTE = "(does not separate alone: legit 11-27 %, killaura-cheat-01 6 %; a target standing still"
            + " gives up to 99 %)";
    static final String REFLEX_NOTE = "(Aim (P)'s score over all fights: an aim assist raises it, compare it with the others)";
    static final String KNOCKBACK_NOTE = "(legit in our traces 60-73 %, standing still ~100 %; velocity cheats 1-28 %)";

    private final CheckService checks;
    private final SessionRegistry sessions;

    ProfileCommand(CheckService checks, SessionRegistry sessions) {
        this.checks = checks;
        this.sessions = sessions;
    }

    /**
     * {@code /ac profile <player>}: the long-term combat profile (all stored sessions plus the current one) and where
     * the player stands among the server's other players. Staff information, never a check.
     */
    void profile(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.WHITE + "/cryon profile <player>");
            return;
        }
        String query = args[1];
        Player online = Bukkit.getPlayerExact(query);
        Session live = online == null ? null : sessions.get(online.getUniqueId());
        ProfileTotals now = live == null ? null : SessionProfiles.snapshot(live);
        UUID self = sender instanceof Player ? ((Player) sender).getUniqueId() : null;
        checks.history().profile(query, online == null ? null : online.getUniqueId(), now, view -> {
            CommandSender to = self == null ? sender : Bukkit.getPlayer(self);
            if (to == null) {
                return;
            }
            if (view == null) {
                to.sendMessage(ChatColor.WHITE + "No combat profile for " + ChatColor.AQUA + query + ChatColor.WHITE
                        + ".");
                return;
            }
            for (String line : lines(view)) {
                to.sendMessage(line);
            }
        });
    }

    static List<String> lines(HistoryService.ProfileView view) {
        ProfileTotals t = view.totals;
        List<String> lines = new ArrayList<>();
        lines.add(ChatTheme.PREFIX + "Combat profile " + ChatColor.AQUA + t.name + ChatColor.WHITE + " (" + t.sessions
                + " sessions saved, " + t.hits + " hits)");
        if (t.hits == 0) {
            lines.add(ChatColor.WHITE + " No hits measured yet.");
        } else {
            StringBuilder b = new StringBuilder(ChatColor.WHITE + " Range:");
            double lower = 0.0D;
            for (int i = 0; i < CombatProfile.BUCKETS; i++) {
                String range = i < CombatProfile.REACH_EDGES.length
                        ? String.format(Locale.ROOT, "%.1f-%.1f", lower, CombatProfile.REACH_EDGES[i])
                        : String.format(Locale.ROOT, ">%.1f", lower);
                b.append(String.format(Locale.ROOT, " %s %.0f%%", range, 100.0D * t.reach[i] / t.hits));
                if (i < CombatProfile.REACH_EDGES.length) {
                    lower = CombatProfile.REACH_EDGES[i];
                }
            }
            lines.add(b.toString());
            lines.add(ChatColor.WHITE + String.format(Locale.ROOT, " Hits at 2.8+ blocks: %s%.1f%%%s%s", shareColor(view.far),
                    100.0D * t.farShare(), ChatColor.WHITE, rankText(view.far, "share of long hits")));
            lines.add(ChatColor.GRAY + " (legit in our traces: 6-25 %, 25 % at 200 ms ping; blatant reach/aura 40-70 %)");
        }
        if (t.combatClicks > 0) {
            lines.add(ChatColor.WHITE + String.format(Locale.ROOT, " Accuracy in combat: %s%.0f%%%s (%d hits / %d clicks)%s",
                    shareColor(view.accuracy), 100.0D * t.accuracy(), ChatColor.WHITE, t.combatAttacks,
                    t.combatClicks, rankText(view.accuracy, "accuracy")));
        }
        if (t.aimed() > 0) {
            StringBuilder b = new StringBuilder(ChatColor.WHITE + " Aim at hit (degrees from centre):");
            double lower = 0.0D;
            for (int i = 0; i < CombatProfile.AIM_BUCKETS; i++) {
                String range = i < CombatProfile.AIM_EDGES.length
                        ? String.format(Locale.ROOT, "%.0f-%.0f", lower, CombatProfile.AIM_EDGES[i])
                        : String.format(Locale.ROOT, ">%.0f", lower);
                b.append(String.format(Locale.ROOT, " %s %.0f%%", range, 100.0D * t.aim[i] / t.aimed()));
                if (i < CombatProfile.AIM_EDGES.length) {
                    lower = CombatProfile.AIM_EDGES[i];
                }
            }
            lines.add(b.toString());
            lines.add(ChatColor.WHITE + String.format(Locale.ROOT, " Hits under 1 degree from centre: %s%.1f%%%s%s", shareColor(view.centre),
                    100.0D * t.centreShare(), ChatColor.WHITE, rankText(view.centre, "share")));
            lines.add(ChatColor.GRAY + " " + CENTRE_NOTE);
        }
        if (t.reflexWindows > 0) {
            lines.add(ChatColor.WHITE + String.format(Locale.ROOT, " Aim faster than the eye: %s%.1f%s (%d windows)%s",
                    shareColor(view.reflexes), t.reflexMean(), ChatColor.WHITE, t.reflexWindows,
                    t.reflexWindows < ProfileStore.MIN_REFLEX_WINDOWS ? " (too few to compare)"
                            : rankText(view.reflexes, "score")));
            lines.add(ChatColor.GRAY + " " + REFLEX_NOTE);
        }
        if (t.suspicion != null) {
            lines.add(ChatColor.WHITE + String.format(Locale.ROOT, " Packets later in fights: %s%.1f%s points last session, "
                    + "%.1f from the ones before", ChatColor.AQUA, Math.max(0.0D, t.suspicion.last), ChatColor.WHITE,
                    t.suspicion.earlier));
            lines.add(ChatColor.GRAY + " (BacktrackJ logs from 9 together)");
        }
        if (t.combatTicks > 0) {
            lines.add(ChatColor.WHITE + String.format(Locale.ROOT, " Clicks in combat: %s%.1f CPS%s%s", shareColor(view.cps), t.combatCps(),
                    ChatColor.WHITE, rankText(view.cps, "CPS")));
            lines.add(ChatColor.GRAY + " (legit in our traces 9-12.5 CPS; autoclickers 14-24)");
        }
        if (t.knockbacks > 0) {
            int p = view.knockback.percentile();
            ChatColor c = p < 0 ? ChatColor.AQUA : p <= 1 ? ChatColor.RED : p <= 5 ? ChatColor.GOLD : ChatColor.AQUA;
            lines.add(ChatColor.WHITE + String.format(Locale.ROOT, " Knockback taken: %s%.0f%%%s of what was sent (%d knockbacks)%s", c,
                    100.0D * t.knockbackShare(), ChatColor.WHITE, t.knockbacks,
                    p < 0 ? " (too few to compare with)"
                            : String.format(Locale.ROOT, ", less than %d%% of %d players", 100 - p, view.knockback.players)));
            lines.add(ChatColor.GRAY + " " + KNOCKBACK_NOTE);
        }
        outcomeLines(lines, t, view.outcome);
        if (t.hits < ProfileStore.MIN_HITS) {
            lines.add(ChatColor.GRAY + " Under " + ProfileStore.MIN_HITS + " hits: the numbers are uncertain.");
        }
        lines.add(ChatColor.GRAY + " Staff only: a hint over many sessions, never proof.");
        return lines;
    }

    /** F7: what the fights gave (hit rate by distance, speed and angle) against the server. */
    private static void outcomeLines(List<String> lines, ProfileTotals t, OutcomeScore o) {
        long clicks = 0;
        for (long c : t.distanceClicks) {
            clicks += c;
        }
        if (clicks == 0) {
            return;
        }
        StringBuilder b = new StringBuilder(ChatColor.WHITE + " Hit rate by distance:");
        String[] range = {"<2.5", "2.5-3.2", "3.2+"};
        for (int i = 0; i < CombatProfile.DISTANCES; i++) {
            b.append(' ').append(range[i]).append(' ').append(percent(t.distanceRate(i)));
        }
        b.append(String.format(Locale.ROOT, ", slow/fast target %s/%s, within/beyond 10deg %s/%s", percent(t.speedRate(0)),
                percent(t.speedRate(1)), percent(t.angleRate(0)), percent(t.angleRate(1))));
        lines.add(b.toString());
        if (o == null) {
            return;
        }
        StringBuilder r = new StringBuilder(ChatColor.WHITE + " Outcome score: ");
        r.append(o.score < 0 ? ChatColor.AQUA + "-" : (o.score >= 95 ? ChatColor.RED : o.score >= 85 ? ChatColor.GOLD
                : ChatColor.AQUA) + String.valueOf(o.score) + "/100").append(ChatColor.WHITE)
                .append(o.band < 0 ? " vs all players:" : " vs players at the same ping:");
        for (int m = 0; m < OutcomeScore.METRICS; m++) {
            r.append(' ').append(OutcomeScore.NAMES[m]).append(' ')
                    .append(o.percentile[m] < 0 ? "-" : o.percentile[m] + "%");
        }
        lines.add(r.toString());
        lines.add(ChatColor.GRAY + " (percentile of each number among the others; a strong player is high in one,"
                + " a cheat that wins by its method in all. Not a reason to ban on its own.)");
    }

    private static String percent(double share) {
        return share != share ? "-" : String.format(Locale.ROOT, "%.0f%%", 100.0D * share);
    }

    private static ChatColor shareColor(ProfileStore.Rank rank) {
        int p = rank.percentile();
        return p >= 99 ? ChatColor.RED : p >= 95 ? ChatColor.GOLD : ChatColor.AQUA;
    }

    private static String rankText(ProfileStore.Rank rank, String what) {
        int p = rank.percentile();
        if (p < 0) {
            return " (too few other players to compare with)";
        }
        return String.format(Locale.ROOT, ", higher %s than %d%% of %d players", what, p, rank.players);
    }
}
