# Network setups and the lag checks (2026-12-19)

Which server setup keeps which lag check. Most lag checks read the game stream only and run everywhere. Four need
something the game stream cannot give: the player's own TCP connection (BlinkG, PingSpoofC, PingSpoofD) or a ping the
client answers outside the game (PingSpoofE, PingSpoofF).

| Setup | BlinkG | PingSpoofC | PingSpoofD | PingSpoofE | PingSpoofF |
|---|---|---|---|---|---|
| Direct connection, Linux | yes | yes (RTO bound, ~10 ms) | yes | yes | yes |
| TCPShield Sentry Tunnel (VXLAN), Linux | yes (expected, needs a live test) | yes | yes | yes | yes |
| Own BungeeCord/Velocity with Cryon-Proxy (Linux, epoll) | yes | yes (exact `tcpi_rtt`) | yes | no | no |
| Classic TCPShield (plugin or PROXY protocol), HAProxy, a host's DDoS proxy | no | no | no | no (TCPShield caches the server list) | yes |
| Classic TCPShield in front of BungeeCord/Velocity | no | no | no | no | no |
| Windows server | no | no | no | yes | yes |

Everywhere: BlinkA-F, FakeLagA-C, BacktrackA-G, PingSpoofA/B/G, LagScoreA.

## ViaVersion belongs on the server, not the proxy

Behind BungeeCord or Velocity, install ViaVersion (and ViaRewind for 1.7) on the 1.8.8 server. If Via runs only on the
proxy, the proxy translates every client to protocol 47 before the server sees it, and the version is known only
when the proxy names it (ViaVersion's `send-player-details` on Velocity, or Cryon-Proxy; up to 2 s after the
join, `docs/checks/client.md`). Until then a client's flags wait; then 1.7 gets 1.7.10's rules and 1.9+ is kicked by
`client-version.kick` or, with `kick: false`, judged by every check but KeepSprint from a second
later. If the proxy never names it, every client is judged as 1.8.9. With `bungeecord: true` in spigot.yml and no ViaVersion on the
server, the plugin logs a warning at startup.

## Why classic TCPShield cannot be made as good

Classic TCPShield is a reverse proxy: it terminates the player's TCP connection at its edge and opens its own to the
backend. The edge's kernel acknowledges every segment for the player, and the backend's socket belongs to the edge.

- **The proof is gone.** A lag module that holds the server's packets inside the client (Blink In, FakeLag, a constant
  Backtrack) looks, in the game stream, exactly like a network that delays them: the answers come late and the ticks
  keep flowing. The only difference is one layer down: the client's kernel has acknowledged the packets (cheat) or not
  (network). BlinkG reads that from the send queue, PingSpoofC/D from the kernel's round trip. Behind the edge both
  describe the edge, so `TcpQueueProbe` never reads them (game address ≠ socket address, "IP forwarding").
- **Nothing replaces it.** TCPShield passes the real IP (signed handshake or PROXY protocol v2) and nothing else: no
  per-player round trip, no API for it ([docs](https://docs.tcpshield.com/llms-full.txt)). The packet the 1.8.9 client
  answers on its network thread (keep-alive) is held by the same modules (Slinky, Drip, Vape
  FakeLag Dynamic hold keep-alives too, `backtrack-fakelag.md`), so the game layer has no reference that bypasses them.
  Probing the player's IP from the backend (ICMP) would reach the home router, not the PC: Wi-Fi power save alone adds
  100 ms+ that the router never sees, and hosts and ISPs treat it as scanning.
- **PingSpoofE goes blind.** TCPShield fetches the MOTD every second and answers the server list from that cache, so
  the backend never sees the player's server list ping.
- **PingSpoofF still works.** The login keep-alive goes through the edge to the client like any packet, before the
  client has a world, so lag modules do not hold it. It covers constant FakeLag from login, for 3 minutes.

## Why Sentry Tunnel keeps everything

TCPShield's Sentry Tunnel wraps every packet unchanged in VXLAN; "nothing is terminated or rewritten in between", the
source IP is preserved without headers, and return traffic from the public IP goes back through the tunnel. The
backend's own kernel holds the player's TCP connection, so `/proc/net/tcp` has a row with the player's real IP and port
(`TcpQueueProbe.keys` matches exactly that), its send queue empties when the player's PC acknowledges, and its RTO is
the round trip over the whole path. The tunnel adds the same delay to the kernel's and the game's round trip, so
PingSpoofC's difference is unchanged. No code change is needed; `PeerGuard` treats the players as direct once two of
them have been online from different public IPs.

Requirements (TCPShield's docs): a Linux backend (kernel 4.1+) with root, the setup script's `vxlan_<id>` interface
recreated at boot, UDP from TCPShield's tunnel range allowed in, and the game port allowed only on the tunnel interface.

## Both TCPShield products: the detour

Traffic goes through TCPShield's network either way, so every round trip includes the detour to its edge. The
Backtrack/FakeLag/Blink suite abstains above an 80 ms floor, so a long detour moves players out of judging sooner.
`/ac net` shows the game ping per player.

## How to check a server

- The console logs once per start when a player's socket is a TCP proxy with IP forwarding (`TcpQueueProbe.FORWARD_WARNING`).
- `/ac net` lists every player's path: "the kernel is measured" (direct or Sentry Tunnel), "IP forwarding (TCPShield/HAProxy
  in front): not measured" (classic TCPShield), and a red line with the number of such players.

## ViaVersion on the server or on the proxy (2026-12-20)

Both work, and 1.9-1.21.1 clients are followed by the same packets in both: the idle packets a proxy's ViaVersion writes
for skipped ticks are not counted as the client's (`docs/CLIENT-1.9.md`). With ViaVersion on this server, PacketEvents
knows each client's version at login. With ViaVersion on the proxy, this server only sees 1.8; the version then comes
from ViaVersion's player details (Velocity, `send-player-details: true`, the default) or from Cryon-Proxy's signed
answer (`blinkg-proxy.secret`), and a client's flags wait up to 2 s after it joins for it. The startup log line
`Client versions: ...` names the setup, and `Client versions: ViaVersion runs on the proxy (first: ...)` appears when
the first 1.9+ client is named by the proxy. Details in [`checks/client.md`](checks/client.md).
