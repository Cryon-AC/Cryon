# Network setups and the lag checks (2026-12-26)

Which server setup keeps which lag check. Most lag checks read the game stream only and run everywhere. Some need something
the game stream cannot give: the player's own TCP connection (BacktrackH, BlinkG, BlinkH, PingSpoofC, PingSpoofD) or a ping
the client answers outside the game (PingSpoofE, PingSpoofF).

| Setup | BacktrackH, BlinkG, BlinkH | PingSpoofC | PingSpoofD | PingSpoofE | PingSpoofF |
|---|---|---|---|---|---|
| Direct connection, Linux | yes | yes (RTO bound, ~10 ms) | yes | yes | yes |
| TCPShield Sentry Tunnel (VXLAN), Linux | yes (expected) | yes | yes | yes | yes |
| Classic TCPShield (plugin or PROXY protocol), HAProxy, a host's DDoS proxy | no | no | no | no (TCPShield caches the server list) | yes |
| BungeeCord/Velocity, with or without TCPShield | no | no | no | no | no |
| Windows server | no | no | no | yes | yes |

On a direct line behind a machine that ends TCP near the player (a gaming VPN), BlinkG, BlinkH, PingSpoofC and PingSpoofD do
not judge (`checks/pingspoof.md`, "A machine in between"); PingSpoofE and PingSpoofF do.

Everywhere: BlinkB/D-F, FakeLagA/C, BacktrackA-F/I, FakeLagD/E, PingSpoofA/B/G. Behind classic TCPShield and HAProxy on Linux they judge
the player's own part of the route (see "The detour" below); elsewhere the whole ping.

## ViaVersion belongs on the server, not the proxy

Behind BungeeCord or Velocity, install ViaVersion (and ViaRewind for 1.7) on the 1.8.8 server. If Via runs only on the
proxy, the proxy translates every client to protocol 47 before the server sees it, and the version is known only
when the proxy names it (ViaVersion's `send-player-details` on Velocity; up to 2 s after the
join, `docs/checks/client.md`). Until then a client's flags wait; then 1.7 gets 1.7.10's rules and 1.9+ is judged
by every check but KeepSprint from a second later (or kicked, with `client-version.kick: true`). If the proxy never names it, every client is judged as 1.8.9. With `bungeecord: true` in spigot.yml and no ViaVersion on the
server, the plugin logs a warning at startup.

## Bedrock players (Geyser)

Geyser joins a Bedrock player as a Java client and makes up its packets. The game behind them moves, reaches and clicks
by other rules, so Cryon leaves these players alone: no check, no setback, no held hit, no ping of its own
(`BedrockPlayers`). What they do to Java players, and the other way round, is judged on the Java player's side as always.
`/cryon info <player>` says so, and the console says at startup who tells them apart:

| Setup | Who is known |
|---|---|
| Floodgate on this server | Every Bedrock player who is online, linked accounts too (the owner's Java client is judged as any other). Behind a proxy with `send-floodgate-data: true` and the proxy's `key.pem`. |
| Geyser on this server without Floodgate | Every one it joined. |
| Geyser and Floodgate only on the proxy | Those with Floodgate's own UUID (`00000000-0000-0000-...`). One with a linked Java account looks like a Java player: install Floodgate here too. |

What a client says of itself is no sign: a Java client can send Geyser's brand, and is judged all the same.

## What classic TCPShield takes away

Classic TCPShield is a reverse proxy: it terminates the player's TCP connection at its edge and opens its own to the
backend. The edge's kernel acknowledges every segment for the player, and the backend's socket belongs to the edge.

- **The proof is gone.** A lag module that holds the server's packets inside the client (Blink In, FakeLag, a constant
  Backtrack) looks, in the game stream, exactly like a network that delays them: the answers come late and the ticks
  keep flowing. The only difference is one layer down: the client's kernel has acknowledged the packets (cheat) or not
  (network). BacktrackH, BlinkG and BlinkH read that from the send queue, PingSpoofC/D from the kernel's round trip. Behind the edge both
  describe the edge, so they never count as the player's (`NetRoute`, game address ≠ socket address). In the test network a
  hold in the client and a line that stalls gave the server's own socket the same picture: acknowledged after 57 and 61 ms
  (medians), against 87 and 196 ms without a proxy.
- **Nothing replaces it.** TCPShield passes the real IP (signed handshake or PROXY protocol v2) and nothing else: no
  per-player round trip, no API for it ([docs](https://docs.tcpshield.com/llms-full.txt)). The packet the 1.8.9 client
  answers on its network thread (keep-alive) is held by the same modules (some
  FakeLags hold keep-alives too, `backtrack-fakelag.md`), so the game layer has no reference that bypasses them.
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
(`TcpTable` matches exactly that), its send queue empties when the player's PC acknowledges, and its RTO is
the round trip over the whole path. The tunnel adds the same delay to the kernel's and the game's round trip, so
PingSpoofC's difference is unchanged. No code change is needed; `PeerGuard` treats the players as direct once two of
them have been online from different public IPs.

Requirements (TCPShield's docs): a Linux backend (kernel 4.1+) with root, the setup script's `vxlan_<id>` interface
recreated at boot, UDP from TCPShield's tunnel range allowed in, and the game port allowed only on the tunnel interface.

## The detour behind a proxy that ends TCP (2026-12-26)

Traffic goes through TCPShield's network either way, so every round trip includes the detour to its edge. Two things were
wrong about that behind classic TCPShield, HAProxy or a proxy like them:

- **The 80 ms limit.** Backtrack, FakeLag and Blink judge little or nothing on a line above 80 ms, because lost packets and
  jitter there look like a hold. But a packet lost between the player and the edge is sent again by the edge, or to it. It
  costs a round trip of the player's own part of the route, however far away the server is. A player 30 ms from an edge
  that is 110 ms from the server has a good line, and was not judged. BlinkG has its own limit, and only judges players
  whose own connection the server sees (`checks/backtrack-fakelag.md`).
- **The cost of a lost packet.** BacktrackA excuses a row of equal holds that a resend explains, and expected the resend to
  take the whole route. Behind a proxy it is shorter: on a simulated line of 8 ms to the edge and 68 ms from there, 2 %
  loss and one packet per tick, 41 of 240 honest players in a two-minute fight were confirmed.

So the checks now read the player's own part (`latency/ProxyLeg`): the ping less the way to the proxy. The server's own
kernel knows that way, because the socket ends there: its RTO column bounds the round trip (`KernelRto`). In a test network
of real Linux TCP connections with a proxy in the middle the bound was at most 10 ms too high in the first two seconds.
Later it can be 40 ms too high, when the proxy's acknowledgements wait for a packet to go with, so the lowest one of the
connection counts. What is not certain goes to the player: the shortest possible part decides what a lost packet explains,
the longest one the 80 ms limit and Blink's lengths.

| Simulated, ping 85-200 ms, 10-80 ms of it the player's own; two-minute fights | Confirmed before | Now | The same players without the detour |
|---|---|---|---|
| FakeLag 200 / 300 ms, of 48 | 0 / 0 | 29 / 36 | 36 / 47 |
| Backtrack from hit to hit, 60 / 100 / 200 ms, of 48 | 0 / 0 / 1 | 13 / 32 / 38 | 22 / 41 / 48 |
| Backtrack while it pays, 60 / 100 / 200 ms, of 48 | 21 / 23 / 24 | 35 / 35 / 35 | 41 / 41 / 38 |
| Blink 250 / 350 / 600 ms, of 48 | 0 / 0 / 35 | 37 / 37 / 48 | 48 / 47 / 48 |
| Honest: 0.5-4 % loss / Wi-Fi stalls, of 400 each | 0 / 0 | 1 / 1 | 0 / 1 |
| Honest: a stream that fills the line, of 400 | 0 | 5 | 3 |

BacktrackE and hit validation gave every line above 80 ms a wider window for old positions, and took the detour for such a
line. Their window follows the player's own part now, and so does the silence an uplink burst may explain
(`UplinkClock`):

| Simulated, ping 100-220 ms, 10-70 ms of it the player's own, about 74,000 hits each | Hits refused before | Now | Without the detour |
|---|---|---|---|
| Backtrack 100 / 150 / 200 / 300 ms | 0.7 / 12 / 35 / 53 % | 8 / 35 / 49 / 55 % | 15 / 40 / 50 / 55 % |
| Backtrack while it pays, 150 / 250 ms | 4 / 25 % | 15 / 28 % | 19 / 27 % |
| Honest: 0.5-4 % loss | 2 hits | 3 hits | 4 hits |
| Honest: Wi-Fi stalls / jitter / a stream / long frames | 0 | 0 | 0 / 0 / 2 / 0 hits |

An honest player behind the proxy is judged like the same player without it, no better and no worse. The remaining cost of
the detour: up to 24 ms of it still count as the player's, so the limit is about 60 ms to the edge instead of 80.

**How the proxy is found** (`NetRoute`, every 5 s, on every system):

| Seen | Route | Way to the proxy |
|---|---|---|
| The game address differs from the socket's | TCPShield, HAProxy or another proxy with IP forwarding | measured on Linux |
| The kernel has no connection from the player's address | a proxy with PROXY protocol that changes the channel's address | not known |
| `bungeecord: true` | BungeeCord/Velocity | not known: another proxy may stand in front of it |
| A private address, or one with many accounts (`PeerGuard`) | perhaps a proxy | not known |
| An address with two to four accounts | direct once the connection shows it (`OwnMachine`), else perhaps a proxy | not known |

With a proxy whose distance is not known, a lost packet may cost anything up to the whole ping: BacktrackA excuses all of
that, and the 80 ms limit counts the whole ping as before.

**TCPShield in front of BungeeCord/Velocity.** This server only has the connection to the BungeeCord. Which of the
BungeeCord's connections to TCPShield is whose cannot be told from here, also when both run on one machine, so the detour
stays part of the ping there.

## How to check a server

- `/cryon net` lists every player's route. Behind classic TCPShield: "behind TCPShield, HAProxy or another proxy with IP
  forwarding, proxy at most 50 ms away, the player's own part 35-59 ms of 85". A direct connection or Sentry Tunnel shows
  "direct".
- The console logs once per start when a player comes through a proxy with IP forwarding.

## ViaVersion on the server or on the proxy (2026-12-20)

Both work, and 1.9-1.21.1 clients are followed by the same packets in both: the idle packets a proxy's ViaVersion writes
for skipped ticks are not counted as the client's (`docs/CLIENT-1.9.md`). With ViaVersion on this server, PacketEvents
knows each client's version at login. With ViaVersion on the proxy, this server only sees 1.8; the version then comes
from ViaVersion's player details (Velocity, `send-player-details: true`, the default), and a client's flags wait up to 2 s after it joins for it. The startup log line
`Client versions: ...` names the setup, and `Client versions: ViaVersion runs on the proxy (first: ...)` appears when
the first 1.9+ client is named by the proxy. On a modern server it is the same for every client of another release than
the server's. Details in [`checks/client.md`](checks/client.md).
