package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** {@code /ac net}: what the lag checks can read about each connection. */
final class NetCommand {

    private final SessionRegistry sessions;
    private TcpQueueProbe tcpProbe;
    private StatusPingProbe statusProbe;

    NetCommand(SessionRegistry sessions) {
        this.sessions = sessions;
    }

    void setTcpProbe(TcpQueueProbe probe) {
        this.tcpProbe = probe;
    }

    /** {@code /ac net} also shows PingSpoofE's server-list ping. */
    void setStatusProbe(StatusPingProbe probe) {
        this.statusProbe = probe;
    }

    /**
     * {@code /ac net [player]}: whether BlinkG and PingSpoofC/D can read the kernel's TCP data for each player
     * (direct connection, proxy, host in front), and the network ping against the game ping.
     */
    void net(CommandSender sender, String[] args) {
        String p = ChatColor.WHITE.toString();
        TcpQueueProbe probe = tcpProbe;
        String mode = probe == null ? "not started" : probe.serverMode();
        sender.sendMessage(ChatTheme.PREFIX + "Network (BlinkG, PingSpoofC/D): " + p
                + (mode != null ? mode : "each player is assessed on its own"));
        if (probe != null && probe.forwarded() > 0) {
            sender.sendMessage(ChatColor.RED + " " + probe.forwarded() + " player(s) behind a TCP proxy with IP"
                    + " forwarding (classic TCPShield/HAProxy): it acknowledges TCP for them, so BlinkG and"
                    + " PingSpoofC/D/E cannot judge them. TCPShield Sentry Tunnel or a direct connection keeps them.");
        }
        StatusPingProbe status = statusProbe;
        sender.sendMessage(ChatTheme.PREFIX + "Server list ping (PingSpoofE): " + p
                + (status == null ? "not started" : status.describe()));
        if (probe != null && probe.sharedAddresses() > 0) {
            sender.sendMessage(p + " " + probe.sharedAddresses() + " IPs remembered as shared (proxy/host in front or"
                    + " household), stored as hashes in shared-addresses.txt");
        }
        List<Session> list = new ArrayList<>();
        if (args.length >= 2) {
            Player target = Bukkit.getPlayerExact(args[1]);
            Session one = target == null ? null : sessions.get(target.getUniqueId());
            if (one == null) {
                sender.sendMessage(ChatColor.RED + "No session for " + args[1]);
                return;
            }
            list.add(one);
        } else {
            list.addAll(sessions.all());
        }
        int shown = 0;
        for (Session session : list) {
            if (shown++ >= 20) {
                sender.sendMessage(p + " ... and " + (list.size() - 20) + " more: /cryon net <player>");
                break;
            }
            String path = probe == null ? "not started" : probe.describe(session);
            PingSpoofChecks ping = session.check(PingSpoofChecks.class);
            String rtt;
            if (ping != null && ping.kernelPing().samples() > 0) {
                rtt = String.format(Locale.ROOT, ", network ping %.0f ms, game ping %.0f ms above it",
                        ping.kernelPing().lastRttNanos() / 1e6, ping.kernelPing().lastExcessNanos() / 1e6);
            } else {
                rtt = "";
            }
            long statusRtt = session.context().statusRttNanos();
            String listPing = statusRtt > 0 ? String.format(Locale.ROOT, "; server list ping %.0f ms", statusRtt / 1e6)
                    : session.statusPath() != null && session.statusPath() != PeerGuard.Verdict.OWN ? "; server list ping not used: " + session.statusPath().text
                    : "; no server list ping before join";
            sender.sendMessage(ChatColor.AQUA + " " + session.context().name() + p + ": " + path + rtt + listPing);
        }
    }
}
