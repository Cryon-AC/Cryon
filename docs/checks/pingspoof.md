# PingSpoof (A-H)

Code: `core/.../check/pingspoof/PingSpoofChecks` (`PlayerContext.KeepAliveListener`). Native 1.8.x clients only. New
checks: alerts and `violations.log` only, nothing is punished.

| Check | Fails | Targets |
|---|---|---|
| PingSpoofA | a keep-alive answered after a transaction the server wrote after that keep-alive, or not answered at all while 40 such transactions were | Ping spoof (keep-alive answers held back, so the server and tab list show a higher ping), and any cheat that holds keep-alives apart from the rest of the stream |
| PingSpoofB | a keep-alive answer whose id the server never sent, or already got an answer for | Made-up or repeated keep-alive answers (ping spoof that answers ahead, broken packet-cancel modules) |

## Model

Keep-alives and the anti-cheat's transactions (one per server tick) travel in the same TCP stream, so the client reads
them in the order they were written. The 1.8.9 client answers a keep-alive on its network thread the moment it reads
it (`NetHandlerPlayClient.handleKeepAlive` sends `C00` directly), while a transaction is queued to the game thread and
answered in a later frame. A client that handles both in its game thread still handles them in the order they came.
So no transaction written after a keep-alive can be answered before it. `LatencyTracker` records, for every pending
keep-alive, the last transaction written before it; when the keep-alive is answered, any later transaction already
answered is a failure. There is no timing in the rule, so jitter, packet loss and high ping cannot fail it: they delay
both answers alike and TCP keeps the order.

A ping-spoof module that holds keep-alive answers for more than about one server tick (the gap to the next
transaction) fails on every keep-alive. A module that holds the whole stream (FakeLag, Blink) keeps the order and does
not fail here; that is the lag checks' job.

A keep-alive that is never answered fails too (2026-12-22): once 40 transactions written after it are answered, it is not
coming. The 1.8 server does not kick for it. Each keep-alive counts once, with full weight. Exempt: one that was still
unanswered when the next was written, because an old BungeeCord remembers only the last id and drops the first answer.
Simulator: `sim-disabler-keepalive-drop`; legit patterns and traces 0.

PingSpoofB only judges once one keep-alive was matched (earlier ones may have been written before tracking began, e.g.
a trace started mid-session) and while no pending keep-alive was ever dropped (64 unanswered).

Several big anticheats list ping-spoof checks built on keep-alives versus transactions; this is our own implementation
of the order rule, no code copied.

## Buffer and cost

A PingSpoofA failure adds `1 + min(1, ahead / 20)` (`ahead` = later transactions answered first), a PingSpoofB failure
adds 2, an answer in order removes `decay`. Defaults: threshold 2.5, decay 0.05, margin unused. So the second failure is
confirmed.

Cost: one array slot per pending keep-alive (64 longs more per player) and O(1) work per keep-alive answer (one every
few seconds); nothing is allocated unless a failure is reported.

## Measured (2026-10-29)

All 224 traces in `/mnt/project-files/traces` and the corpus (legit, Clumsy lag 75-340 ms and drop, the 25-minute
200 ms trace, Backtrack, FakeLag, LagRange, Blink, Knockback Delay, timer cheats): **9,659 keep-alive answers, 0
failures** in PingSpoofA and PingSpoofB. `CorpusTest` asserts 0 failures on every corpus trace.

Synthetic (`PingSpoofChecksTest`): a keep-alive held 200 ms behind two later transactions fails every time and is
confirmed from the second; made-up and repeated ids fail PingSpoofB.

## Known false positives and gaps

- None measured. In theory: a modified client that answers keep-alives later than transactions on purpose, or a proxy
  that reorders one connection (no known one does).
- No ping-spoof cheat trace yet. Wanted: Vape/Drip/Slinky "Ping Spoof" (or similar) at a few delays.
- A spoof that holds keep-alives for less than one server tick is not seen (and changes the shown ping by < 50 ms).

## PingSpoofC: game ping above network ping (2026-11-19)

**Hole it closes.** A client that holds packets for a constant time from login on (Drip FakeLag Static 200, Vape
FakeLag Latency 300, a constant Backtrack, a ping spoof that delays everything) looks exactly like a player with that
much more ping: one-way delay cannot be measured, and every check judging holds works against the floor
(`backtrack-fakelag.md`, "Constant delay is ping").

**The proof.** The client's operating system acknowledges every TCP segment the moment it arrives, whatever the game
does with the data afterwards, so the kernel's round trip on the socket that talks to the client (`tcpi_rtt`) is the
network's own ping. The game's round trip (transaction written to answer read) is that, plus the proxy-backend hop,
plus at most one client frame (1.8.9 handles received packets at the start of every frame). A delay added inside the
client, in either direction, shows only in the game's round trip.

**Where it is read.** Spigot 1.8.8's Netty has no `TCP_INFO`, and behind BungeeCord the backend's peer is the proxy, so
Cryon-Proxy reads it: once a second the backend sends `ac189:probe` type 3 on the player's connection
(`ProxyQueueProbe`), the proxy reads `tcpInfo().rtt()` of its epoll channels to the client and to that backend
(`TcpRtt`, by reflection through BungeeCord's `getCh().getHandle()` / Velocity's `getConnection().getChannel()`), and
answers at once, HMAC-signed like BlinkG (`ProbeProtocol.rttReply`, 35 bytes). Unknown (NIO/io_uring transport, a
peer that is not the client: HAProxy/TCPShield in front) is answered as `unknown` and never judged.

**The rule.** Each sample: `excess = fastest of the last 64 transaction round trips (~3 s) - client kernel rtt -
backend kernel rtt`. A sample with excess over `margin` (40 ms) extends a run; under it, the run restarts and the
buffer loses `decay`. A run of 20 samples (20 s) fails, then every 10 more; weight 1-2 (2 at 140 ms excess), threshold
2.5, so a constant 200 ms FakeLag is confirmed after ~30 s. Not judged while a transaction is stalled.

**Why legit cannot fail it.** Delayed ACKs (Linux up to 40 ms, Windows up to 200 ms) and network queues raise the kernel
value, never lower it; the game value is a minimum over ~60 answers, so frame waits and spikes vanish. The proxy-backend
hop is subtracted.

**Known false-positive risks.** Anything that acknowledges TCP for the client: a TCP-terminating VPN/"gaming
accelerator" or a satellite performance proxy between player and server (ExitLag-like services, if they terminate TCP;
not verified). Then the kernel times the accelerator. A client stuck under ~10 fps for 20 s (frame wait over 40 ms in
every answer) could come close. Alerts only, ban-vl 0, until a live test.

**Measured.** Traces carry no kernel samples, so only unit tests (`PingSpoofChecksTest`: constant 200 ms hold fails
and confirms; 250 ms real ping, delayed ACKs, 30 fps and a 15 s hold pass; `TcpRttTest`, `ProbeProtocolTest`). Needs a
live test behind the proxy: 2 min legit (also on wifi), then Drip FakeLag Static 200 and Vape FakeLag Latency 300.
## PingSpoofC without a proxy (2026-11-22)

A standalone Linux server (no BungeeCord) now reads an upper bound for the kernel's ping to the client itself, without
native code and without `ss`: the `rto` column of `/proc/net/tcp`. Linux sets `RTO = srtt + rttvar`, and
`tcp_rtt_estimator` never lets `rttvar` fall below `tcp_rto_min` (200 ms; `tcp_rto_min_us` is read if the kernel has it,
6.11+). The column is in 10 ms units, rounded down. So `srtt < (rto + 1) * 10 ms - 200 ms` (`KernelRto`). The bound is
at most ~10 ms above the real ping when the connection is calm. Jitter, retransmission and a new socket only make it
bigger, and that can only hide a cheat, never give a false alarm.

Same rule as before (`kernelRtt`, backend hop 0). `TcpQueueProbe` (which BlinkG already uses) decides which players have
their own socket: not loopback, the same IP as the player's game address (not TCPShield/HAProxy with IP forwarding in
front) and not two players on one IP. One read of the table per second, only while such players are online.

**Risk:** a route with `rto_min` under 200 ms (`ip route ... rto_min`) would underestimate ping. If a client socket
shows an RTO below the minimum, PingSpoofC gives up until restart with a warning in the log. If it is not seen (because
all players have high ping), the risk is still there, but such a route is rare on Minecraft hosts.

**Measured:** `KernelRtoTest` (the bound is never below srtt for 0.5-400 ms and at most +14 ms on a calm connection),
`PingSpoofChecksTest.standaloneBoundStillCatchesAConstantHold` (legit 20/80 ms passes, a constant 200 ms hold fails and
is confirmed). Missing: a live test on a standalone server (2 min legit, then Drip FakeLag Static 200).

## PingSpoofD: hold time per transaction (2026-11-22)

**Gap it closes.** PingSpoofC judges on the fastest transaction over ~3 s. A FakeLag that is only on in fights
(Vape/Drip "only while fighting", dynamic Backtrack) therefore slips through.

**The proof.** While a transaction has waited 100 ms (`D_PENDING_MS`), the server reads its TCP table every 100 ms.
Standalone that happens in `/proc/net/tcp` (the same read as BlinkG). Behind a proxy the server asks Cryon-Proxy,
and it is the same question as BlinkG. If the send queue is empty, the client's kernel has acknowledged everything
written before the read (or before the question, for proxy answers), minus 50 ms for flush.

The first such moment after a transaction cannot lie before the transaction's arrival plus the ACK's way back. The
answer takes the same uplink, so `answer - proof` is at least the time the game held it, minus one frame and uplink
jitter. Delayed ACK and a later read make the proof later and the hold time smaller. So it can only hide, not accuse.

**Rule.** A transaction counts as held if `answer - proof > margin` (100 ms: one frame at 10 fps plus jitter). A second
with at least 2 judged transactions counts as held when at least half of them are held. 6 held seconds among the latest
10 judged give a failure, and every held second after that gives one more. Every failure adds 1, and every clean second
subtracts 0.1. It is confirmed at 2.5. Alerts only.

**Limitation.** The queue is only empty when there is a pause between the server's packets. At ping above ~40-50 ms
there is always something on the way, so PingSpoofD does not judge those players (it is silent, not false). Holds under
~250 ms are seen poorly, because the proof comes at the earliest 100 ms after the write.

**Known false positive risks.** A client that answers transactions late while its ticks flow (only possible outside
vanilla, e.g. a client answering from another thread and stuttering). Freezes no longer fail (see 2026-11-28).

**Measured.** Unit tests only: `PingSpoofChecksTest`.
- Legit at 20 ms with frame wait, one 400 ms freeze and Windows delayed ACK (200 ms): 0 failures.
- FakeLag 350 ms for 15 s: fails and is confirmed.
- At 80 ms ping nothing is judged.

Traces have no kernel data. A live test with Vape/Drip FakeLag "only while fighting" at low ping is missing.

**Freezes and server pauses (2026-11-28).** the owner got PingSpoofD x5 legit on mc-test (Oracle E2.1.Micro, 1 GB with
swap). The trace `traces/oracle-lag/001_alfa-20261128-162056_legit_oracle-micro.actrace` shows that the game froze
~300 ms several times: keep-alives were answered during the freeze (the client's network thread), but transactions and
ticks only came afterwards, the answers before the frame's ticks. The kernel has acknowledged the transaction, the game
has not handled it, and that is exactly what PingSpoofD measures. The server was only running ~10 TPS at the same time
(one transaction per 100 ms).

- A transaction is now only judged when a tick has come after the proof and before the answer. If the whole uplink
  stands still (freeze, tabbed out with few fps, or outgoing FakeLag/Blink), BlinkB, D-F and FakeLagA judge it. PingSpoofD
  judges what it is for: answers held while movement flows (ping spoof, FakeLag on incoming).
- The hold time subtracts the server's own standstill: gaps of 150 ms+ between the server's own transactions
  (timestamped on the netty thread when they are encoded) minus one tick (`LatencyTracker.serverPausedNanos`). Meanwhile
  the answer has been lying unread on the server.
- `repeatedClientFreezesPassPingSpoofD` (freeze 300 ms every 1.3 s for 20 s) gave 10 failures before, now 0.
  `serverPausesPassPingSpoofD` 0, `fakeLagDuringServerPausesStillFailsPingSpoofD` still fails. FakeLag 350 ms for 15 s
  still fails.

## Every kind of server: which is the player's own connection? (2026-11-22)

**Gap it closes.** BlinkG, PingSpoofC and PingSpoofD read the kernel's TCP data for the player's socket. If a machine
stands in front of the server that terminates TCP (a host's DDoS proxy, TCPShield/HAProxy, a BungeeCord without IP
forwarding), the socket's peer is that machine: it acknowledges for the client, and its ping is a few ms. Before, such a
connection was only filtered out when two players were online from the same IP at once. A server behind a host with one
player online (e.g. a test) was read as direct, and PingSpoofC could then fail on ordinary ping.

**Rule (`PeerGuard`, shared by server and proxy).** A connection is only read when all of this holds:
- the game address is the socket's address (otherwise IP forwarding: TCPShield/HAProxy);
- the address is not loopback, private (10/8, 172.16/12, 192.168/16, fc00::/7), link-local or CGNAT (100.64/10);
- the address has not been seen with two different accounts, now or earlier. That is remembered across restarts in
  `plugins/Cryon/shared-addresses.txt` as salted SHA-256 hashes (no IPs in the file, at most 4,096);
- on the proxy: the kernel's ping to the client is at least 1 ms. Under 1 ms is a machine in the same data centre, not a
  player, and the address is not read again;
- the server has proven that players reach it directly: two accounts online at once (within 10 s) from different public
  addresses. A TCP proxy in front without forwarding makes every player come from its address, so it cannot give that.
  The proof is remembered (`direct` in the file). Until then nobody is judged, e.g. one person testing alone behind a
  host.

Each rule can only remove players from judging, never add. A household with two accounts on one IP loses BlinkG and
PingSpoofC/D, everything else works. `kernel-tcp: off` turns all reading off.
`local-network-test: true` (test server only, e.g. locally in WSL) skips all these guards for BlinkG and PingSpoofC-F:
private addresses are measured, and the proof with two IPs is not required. Nothing is stored in the files during the
test.

**Remaining risk.** A host with several proxy addresses where two players land on different ones looks like direct
connections until an address gets its second account. A TCP-terminating "gaming accelerator" (WTFast-like) with one
user on a node looks like a direct player until another user of the same node joins. Standalone, the RTO bound only
gives ~10 ms resolution, so the 1 ms rule only works on the proxy. `/ac net` shows for every player whether the
connection is read, and why not. Which setup keeps which check (direct, own proxy, classic TCPShield, TCPShield Sentry Tunnel):
`docs/NETWORK.md`. If an admin sees "direct" for a player who goes through a host, set `kernel-tcp: off`.

**Cost.** One lookup in a `HashMap` per player every 5 seconds (proxy: per question, at most ~1/s). An address is only
hashed the first time it is seen and when it is marked shared. At most 8,192 addresses in memory and 4,096 hashes in the
file.

**Measured.** `PeerGuardTest` (address classes, no judging before two players from different IPs, two accounts behind
one proxy never confirm, shared IP and the proof are remembered after restart, the file holds no IP, a broken file
starts over) and `ProbeServiceTest` (a second account on the same IP makes both unknown, ping under 1 ms is answered
unknown). A live test behind a host is missing.

## PingSpoofE: server list ping against game ping, without kernel data (2026-11-23)

**Gap it closes.** Constant FakeLag/Backtrack from login looks like high ping. PingSpoofC can only see it when the
server can read the kernel's TCP data, and it cannot behind TCPShield or a host proxy in front.

**The proof.** The multiplayer menu pings the server on its own connection: the server writes the `S00` answer, and
1.8.9 (`ServerPinger.handleServerInfo`) sends a `C01` ping on the network thread as soon as the answer is read. That
happens before the player is in a world, and lag modules only hold the game connection's packets. The round trip goes
all the way to the player's PC, also through TCPShield or a host proxy, because a proxy cannot answer `C01` for the
client. The server measures it from `S00` written to `C01` read. A huge favicon, TCP slow start and queues can only make
it bigger, and that only hides a cheat.

**Link to the player.** The measurement is stored per address as the server sees it. That is the `NetworkManager`'s
address, which the TCPShield plugin sets. The smallest measurement within 2 minutes is kept (from 2026-12-06; before,
the largest, which a client could inflate with many simultaneous server list pings queued behind each other). On join it
is handed to the player, but only if `PeerGuard` says the player's address is the player's own. It must not be private,
not used by two accounts, and two players must once have been online from different IPs. Behind a host proxy without
forwarding everyone comes from the same IP, and then nothing is used. The state is stored in
`shared-game-addresses.txt` (salted hashes).

**Rule.** From the first answer after join the fastest transaction answer is kept. After 60 s and at least 600 answers,
and again every 30 s until 180 s, a fastest answer more than `margin` (60 ms) above the server list ping fails. The
weight is 1-2 (2 at 160 ms above), threshold 2.5, so a constant FakeLag 200 is confirmed at the second verdict (90 s).
The fastest of over a thousand answers has neither frame wait nor queue in it. A download or chunk loading comes and
goes, and the fastest answer finds the gaps.

**Where it does not judge.** Players who join with "Direct Connect" or from Lunar's launcher (no ping from Minecraft).
Behind BungeeCord/Velocity (the proxy answers the server list). After 180 s (the measurement gets old), so a cheat that
is only turned on later is BacktrackG's/PingSpoofC's business.

**Known false positive risks.** The player switches network between the server list and join (e.g. Wi-Fi to a mobile
hotspot within 2 minutes). Or a line that is loaded for the *whole* first minute after join without a single calm second
(e.g. a big download started right after the server list). Alerts only, ban-vl 0, until a live test.

**Measured.** Unit tests (`PingSpoofChecksTest`): legit 30 ms with 30 fps and a 40 s download queue of 50-300 ms passes.
Constant FakeLag 200 fails 5 times and is confirmed. Without a server list ping nothing is judged. Traces before
2026-11-23 have no server list ping (record 55). Missing: a live test with a legit join from the server list (also
behind TCPShield) and Drip FakeLag Static 200 / Vape FakeLag Latency 300 turned on in the menu before join.

## PingSpoofF: login ping against game ping, without kernel data and without a server list (2026-11-23)

**Gap it closes.** PingSpoofE requires a server list ping right before join. A player who joins with Direct Connect or
from a launcher (Lunar) and has constant FakeLag/Backtrack from login was not judged behind TCPShield or a host proxy,
because there is no kernel data either (PingSpoofC/D).

**The proof.** Right after `JoinGame` is written, the server writes one keep-alive with its own id. 1.8.9 does not pass
`handleKeepAlive` on to the main thread: the answer is written on the network thread as soon as the packet is read.
`JoinGame` is at that moment only queued for the main thread, so the client has neither a world nor a player yet. Lag
modules that only work in a world (`thePlayer != null`) therefore hold nothing. Write to answer is one round trip on the
game connection's own path, also through TCPShield. Queues and TCP slow start can only make it bigger, and that only
hides a cheat. The answer is removed before the server or PingSpoofB sees it.

**Rule.** Same as PingSpoofE with the login ping as the reference: the fastest transaction answer after 60 s and 600
answers, and again every 30 s until 180 s. It fails if the answer is more than `margin` (60 ms) above the login ping.
The weight is 1-2, threshold 2.5, and alerts only.

**Where it does not judge.**
- Behind BungeeCord/Velocity (`bungeecord: true`), where the probe is off. There the proxy answers, not the client.
- For Via clients (protocol 47 only).
- When `PeerGuard` does not call the address the player's own (like E).
- When a cheat also holds packets without a world. Then the reference itself carries the hold, and there is nothing to
  see. It is silent, not false.

**Known false positive risks.** Like E: the network gets lastingly worse right after join (e.g. a switch to a mobile
hotspot) or a line that is loaded the whole first minute without a single calm second.

**Measured.** Unit tests (`PingSpoofChecksTest`):
- Legit 30 ms with 20 fps and a 40 s download queue of 50-300 ms passes.
- Constant FakeLag 200 fails 5 times and is confirmed.
- A login ping that is itself held gives 0.

Traces from before 2026-11-23 have no login ping (record 57), so the corpus gives 0. A live test is missing:
1. Legit join with Direct Connect, preferably behind TCPShield.
2. Drip FakeLag Static 200 / Vape FakeLag Latency 300, turned on before Direct Connect. Decides whether the module holds
   the keep-alive before the world.

## PingSpoofG: transaction answers held while keep-alives get through (2026-12-06)

**Gap it closes.** External review (B2): a client that only delays its `C0F` answers (e.g. 100 ms) and leaves `C03` and
`C00` alone inflates the floor. The lag checks and the hit validation's window use it. Above 80 ms the floor gate turns
off the whole Backtrack/FakeLag/Blink suite, and hits are judged against a world that is 100 ms old: free backtrack
without lag in the game. PingSpoofC only saw it with kernel data, PingSpoofE/F only in the first 3 minutes.

**The proof.** 1.8.9 answers keep-alives on the network thread as soon as the packet is read (`handleKeepAlive` does not
wait for the main thread). Transactions are answered at the start of the next frame. Of hundreds of answers some arrive
right before a frame, so the fastest transaction answer and the fastest keep-alive answer over 30 s are the same round
trip. Queues, loss and Wi-Fi hit both.

**Rule.** Every 5 seconds: the fastest transaction answer in the last 30 s minus the fastest keep-alive answer in the
same 30 s (at least 200 transactions and keep-alives in at least 5 seconds). Above `margin` (20 ms) fails. Weight 1-2
(2 at 120 ms), threshold 2.5, a passed verdict subtracts 1, so three failures in a row (15 s) confirm. O(30) every 5 s,
no allocation unless it reports.

**Where it does not judge.** A lag module that holds keep-alives too (constant FakeLag/Backtrack): that looks like ping
and is PingSpoofC/E/F's business. Delays under 20 ms. When the server sends fewer than 5 keep-alives in 30 s.

**Measured.** All 174 project traces (incl. Clumsy lag/loss, 150-340 ms ping, Vape/Drip FakeLag and Backtrack): at most
3.7 ms on legit, at most 8.7 ms in total (Vape FakeLag Dynamic 300, which holds both). 0 failures. Unit tests: a 30 ms
line with 20 fps frame wait and a 40 s download queue 0 failures; tabbed out at 4 fps 0 failures; only `C0F` delayed
100 ms fails and is confirmed; both held 0 failures. `CorpusTest` requires 0 on all traces. `AnswerGapStatsTest`
(`-Danswergap=<folder>`) measures the gap per trace.

**Known false positive risks.** ~~A client whose frames are locked in phase with the server's ticks at low FPS~~ (seen
live, fixed 2026-12-19, below). Alerts only, ban-vl 0, until a live test.

**Frame-locked clients (2026-12-19).** the owner (alfa) got PingSpoofG x2 while tabbed out: fastest of 710 transaction
answers 30 ms, fastest keep-alive 9 ms, "+21 ms held". An unfocused client with an FPS cap (Lunar/OptiFine) draws its
frames on a fixed schedule (`Display.sync`), and at 20, 10, 5 or 40 fps that schedule is locked to the server's 50 ms
ticks. Every transaction is written at the same point of the tick, so it arrives at the same point of the client's
frame and waits the same, up to a whole frame; the clocks drift too slowly for 30 s to find a short wait. The
"hundreds of answers, some arrive just before a frame" premise fails.

What a vanilla client can never do: wait longer than one server tick. A transaction still waiting when the next one
arrives is answered in the same frame as that one. So the gap may now reach `margin` plus one tick (50 ms, or the
window's mean transaction spacing on a slower server), *unless* a frame was proven skipped. The proof: a keep-alive is
answered while a transaction written before it waits (it overtook it), and before that transaction's answer a tick
arrives that is more than 20 ms after the keep-alive's answer and more than 30 ms after the flying packet before it.
That tick ran in a frame that started after the transaction had arrived, and a vanilla frame answers what has arrived
before it runs its ticks (the tail of the frame that was running when the keep-alive came is back to back with the
tick before it). With such ticks in at least 3 overtakes, and 10 % of them, in the window, `margin` alone applies, as
before. O(1) per packet, two more counters per second in the ring, no allocation.

| Simulated (`NetworkSimulation`, 2 min, 20 ms line) | Gap | Skipped frames | PingSpoofG |
|---|---|---|---|
| Legit, steady 20 / 10 / 5 fps (tabbed out) | 40-41 ms | 0 | 0 (before: fails) |
| Legit, steady 40 / 30 / 25 fps; random 60 / 144 fps | 0-15 ms | 0 | 0 |
| Legit, steady 20 fps on a 60 ms line, jitter 25, 2 % loss, uplink bursts | | | 0 |
| `C0F` held 60 / 100 ms (timer or in the cheat's tick, 60 and 144 fps) | 60-140 ms | all overtakes | fails every window |
| `C0F` held 40 ms | 40 ms | 5-25 % of overtakes | fails (3-6 of 6 seeds confirmed) |
| `C0F` held 20-30 ms | 20-40 ms | 0 | 0 (new limit) |

`LagNetworkSimulationTest` (6 seeds, every lag check): steady 5-40 fps tabbed out, steady 20 fps fighting (also on bad
Wi-Fi) give no confirmed violation; `C0F` held 60 and 100 ms confirmed 6/6. `CorpusTest` now replays every trace
through PingSpoofC-G too (before, only the keep-alive listener was registered, so its PingSpoofE/F/G asserts never
judged anything): G judges every trace long enough, largest gap 8.7 ms, 0 failures; E and F 0.

**What it costs.** A `C0F`-only delay under one tick is now caught only when it outlasts the client's next tick: a
held transaction whose next tick comes later than the hold looks exactly like a frame-locked client that waits that
long. The phase between the server's ticks and the client's is random per player, so a fixed 30-40 ms delay is still
caught for many players; at most 50 ms (+ `margin`) can pass. PingSpoofC/D see it with kernel data. Known false
positive risk: a frame-locked client (tabbed out) on a line whose uplink delays one tick by more than 15 ms behind the
packet before it in 10 % of overtakes, at a phase where keep-alives arrive while the frame runs its tick (the gap is
then close to a whole frame); not seen.

## PingSpoofH: a knockback moved the player before the transaction written ahead of it was answered (2026-12-20)

Code: `core/.../check/pingspoof/KnockbackOrderChecks` (Motion, Tick and Transaction listener).

**Gap it closes.** The red team's PingSpoof (keep-alive and transaction answers both held, the rest of the stream
fresh) passed at 94 ms. Holding both keeps PingSpoofA's order and PingSpoofG's gap, and the 60 ms "catch" before
2026-12-20 was AutoClickerH on the simulator's hand clicks. With both held the floor is inflated, and the hit
validation and the lag checks judge against a world that is that much older.

**The proof.** The server writes its own transaction right before the player's own `S12` in the same flush (T1). TCP
delivers them in that order. The 1.8.9 client runs scheduled tasks at the start of `runGameLoop` in the order they came
(`S32` answers, `S12` sets the motion), and only then runs the ticks; 1.7.10 does the same at the start of `runTick`.
So the first tick that moves by the knockback is always sent after the answer to T1, at any ping, loss, FPS, tab-out or
proxy. A client that holds its `C0F` answers while its flying packets go out sends that tick first.

**Rule.** Only `S12` with at least 0.1 up (`MIN_UP`; a move of 0.03 or more always sends a position). The tick is
recognised exactly: the client sends its box's minY, and the first tick after the knockback moves y by exactly
`velY / 8000` (to 1e-9). A tick that moves by that before T1 is answered is a candidate; it becomes "ahead" only when
the next tick moves by exactly `(up - 0.08) * 0.9800000190734863` too (the second tick of the same knockback), so a
jump or a step that happens to match one value cannot fail it. Exact ticks need two positions in a row with no
teleport in between. A knockback the tick of which is not exact (teleport, missing position) is dropped, never
judged. Once T1 is answered (or later), the knockback is judged: ahead fails with weight 1.5, in order passes.
Threshold 2.5, decay 0.05: the second knockback ahead confirms. 8 pending knockbacks at most (ring, oldest dropped).
O(1) per tick, no allocation.

**Where it does not judge.** Knockback under 0.1 up, a knockback the client cancels (AntiKB: VelocityA/B), a jump in
the tick that takes the knockback (the jump sets 0.42), knockback while riding or in a teleport. A hold under one
client tick is caught only when a tick falls inside it.

**Measured.** 85 project traces with the player's own `S12` (corpus, archive and new uploads, including Backtrack,
FakeLag, KnockbackDelay and Clumsy lag): 4,022 knockbacks read, all after their answer, 0 ahead, 0 failures. `CorpusTest`
requires 0 failures on every trace.

| Unit test (`KnockbackOrderChecksTest`, 2 min, 4 seeds) | Knockbacks ahead / read | Confirmed |
|---|---|---|
| Legit at 10 / 80 / 300 ms: clean, 5 % loss, Wi-Fi bursts, downlink holds, freezes, steady 4 fps (tabbed out), 15 fps, 300 fps | 0 | 0 |
| Backtrack, FakeLag, constant delay, keep-alive-only PingSpoof (200 ms) | 0 | 0 |
| PingSpoof 10 ms, 20 / 150 ms line | 111/431, 5/428 | 4/4, 0/4 |
| PingSpoof 20 ms | 92/388, 93/406 | 4/4 |
| PingSpoof 30 ms | 115/416, 252/394 | 4/4 |
| PingSpoof 60 / 94 / 200 / 500 ms | 295/337 - 304/333 - 263/285 - 289/312 | 4/4 |
| Only `C0F` held 60 ms | | 4/4 |

Red team: PingSpoof 94 ms → 0 ms (4 ms already caught by PingSpoofH); PingSpoof with only transactions held 36 ms → 0
ms. Simulator: `sim-legit-net-knockback`, `-bad` (150 ms, jitter 40, 3 % loss, bursts, 15 fps) and the 1.7 copy 0;
`sim-pingspoof-94-knockback` PingSpoofH 91, `sim-transaction-delay-30-knockback` PingSpoofH 23.

**Known false positive risks.** A client mod that applies `S12` off the game thread (it would fail VelocityA/B too).
Works the same behind TCPShield, BungeeCord and Velocity: only the order inside the player's own stream counts. Alerts
only, ban-vl 0.

## External review of PingSpoofChecks (2026-12-20)

A file-only review listed 17 findings. Each one was checked against the code and, for client behaviour, against the
decompiled 1.8.9 client.

**Fixed.**
- **PingSpoofB, found while checking it.** The vanilla client makes up keep-alive answers itself.
  `GuiDownloadTerrain.updateScreen` sends `C00` with id 0 every 20 ticks while the terrain screen is open. JoinGame opens the screen, and so does a
  Respawn into another dimension. `handlePlayerPosLook` closes it at the first `S08` after that, and the `C06` answer
  is sent from the same handler. If that screen stayed open for a second or more, B failed. Id 0 is now not judged
  while `PlayerContext.terrainScreenMayBeOpen()`. That holds from JoinGame (and from the session start, which comes
  after it) or any Respawn until the answer to the first teleport written after it. Any other id, or id 0 after that
  answer, still fails. The window is deliberately wide: `S07` carries no dimension in our events, so every Respawn
  opens it, also a death respawn in the same dimension (where the client does not show the screen). It only
  exempts id 0, and it closes at the respawn's teleport answer.
- **PingSpoofE/F.** A server too slow to reach 600 answers in 60 s judged every missed step at once, with the same
  fastest answer (60, 90 and 120 s on the first answer after 149 s). Each judgement now comes 30 s after the last one.
- **PingSpoofG** scanned its 30-second ring on every transaction answer until the window had 200 answers. It now
  scans at most once a second.
- **PingSpoofC.** The alert said "s in a row", but it counts samples. Samples skipped while the client does not answer
  do not break the run. That is on purpose: a cheat could otherwise reset it with a short stall every 19 s.

**Not changed, and why.**
- *PingSpoofB has no `pass` (9).* That is on purpose. A vanilla client never sends an unknown id other than the
  terrain screen's id 0 (above), and no legit trace has one. So two in one session confirm, however far apart they
  are. A decay would loosen it without a trace.
- *A retransmitted keep-alive answer counts as an overtake (1).* TCP delivers the stream in order. A lost segment
  holds back every byte after it until it is retransmitted, so the server always reads `C00` ahead of the transaction
  answers the client sent after it. This also holds behind TCPShield and BungeeCord/Velocity, where every hop is TCP.
  0 failures on 9,659 keep-alive answers in 224 traces, including Clumsy loss.
- *Lunar/Badlion or 1.7 answer keep-alives in the game frame (8).* A client that handles both in its game thread
  handles them in the order they came, so it never overtakes. 1.7.10 handles every packet in `runTick`, in order.
- *E/F stop after 180 s (3).* They compare against a ping taken before the join. Later in a session the network's own
  minimum can rise (a standing queue when someone else on the line streams, or a route change). Without kernel data
  that cannot be told apart from a constant hold, so judging after minute 3 would flag legit players. A delay switched
  on later is caught by PingSpoofC/D with kernel data. A delay on `C0F` only is caught by PingSpoofG and PingSpoofH.
- *E/F's reference is one sample (5).* It is the smallest server-list ping in 2 minutes. A sample can only be larger
  than the floor, which can hide a cheat but never flags. An IP change ends the TCP connection.
- *The overflow latch kills four checks (6).* `LatencyTracker` clears it once every transaction kept after the drop is
  answered. It only sets after about 50 s of unanswered transactions.
- *No reset on respawn (4).* Latency does not depend on the world. A respawn does not forge G's skipped-frame proof:
  the client stops ticks until its chunk loads, but every frame still answers its transactions first.
- *G's frame allowance, global skip flag, D's frozen skips, G's 5 keep-alive seconds (10, 11, 12, 17).* These are as
  designed and documented above. The allowance is the longest a vanilla transaction can wait: one server tick, or the
  mean spacing on a slower server. A low percentile would flag frame-locked clients.
- *Two eager `String.format` (15).* Java's `?:` evaluates one branch only. It formats only when it reports.
- *G's bookkeeping while disabled (16).* A few array writes per answer. They also feed `/ac info`.
- *Proxy clock against backend clock (13).* `ProxyQueueProbe` passes the backend's own send time and `System.nanoTime()`
  when the answer comes, so there is one clock.

## 1.9+ clients (2026-12-22)

All of PingSpoof (A-H) judges 1.9+ clients as a version branch, only flags. Transactions (1.17+: pings) are answered at
the start of a frame as on 1.8.9; keep-alives on the network thread up to 1.19.3. 1.19.4+ hold a keep-alive answer
while the window has been frozen for 200 ms and send it in the first tick after, behind that frame's transaction
answers, so PingSpoofA judges a 1.19.4+ client's overtaking keep-alive only when a flying packet came between the first
overtaking answer and its own. PingSpoofG counts an overtake without the skipped-frame proof for a client that skips
idle ticks only when it was ticking (a tick within 100 ms). ViaVersion's idle packet is no tick. `docs/CLIENT-1.9.md`,
"Lag families".
