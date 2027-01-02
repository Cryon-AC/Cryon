# PingSpoof (A-H)

Code in `core/.../check/pingspoof/`: `PingSpoofChecks` (A, B), `KernelPing` (C), `KernelHold` (D), `ReferencePing` (E, F),
`AnswerGap` (G), `KnockbackOrderChecks` (H). Alerts and `violations.log` only, nothing is punished.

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
coming. The 1.8 server does not kick for it. Each keep-alive counts once, with full weight, also when its answer comes
after all. Exempt: one that was still
unanswered when the next was written, because an old BungeeCord remembers only the last id and drops the first answer.
Simulator: `sim-disabler-keepalive-drop`; legit patterns and traces 0.

PingSpoofB only judges once one keep-alive was matched (earlier ones may have been written before tracking began, e.g.
a trace started mid-session). If more than 64 are waiting the oldest is forgotten, and B judges again once every one that
waited then is answered or forgotten. An answer does not forget the older ones still waiting: a 1.19.4+ client keeps the
keep-alives of a frozen window for the first tick after it, and answers one that comes just before that tick at once, so
the older answers come behind a newer one (until 2026-12-28 they counted as made up).

Several big anticheats list ping-spoof checks built on keep-alives versus transactions; this is our own implementation
of the order rule, no code copied.

## Buffer and cost

A PingSpoofA failure adds `1 + min(1, ahead / 20)` (`ahead` = later transactions answered first), a PingSpoofB failure
adds 2, an answer in order removes `decay`. Defaults: threshold 2.5, decay 0.05, margin unused. So the second failure is
confirmed.

Cost: one array slot per pending keep-alive (64 longs more per player) and O(1) work per keep-alive answer (one every
few seconds); nothing is allocated unless a failure is reported.

## Known false positives and gaps

- None measured. In theory: a modified client that answers keep-alives later than transactions on purpose, or a proxy
  that reorders one connection (no known one does).
- A spoof that holds keep-alives for less than one server tick is not seen (and changes the shown ping by < 50 ms).

## PingSpoofC: game ping above network ping (2026-11-19)

**Hole it closes.** A client that holds packets for a constant time from login on (fakelag-cheat-03,
fakelag-cheat-01, a constant Backtrack, a ping spoof that delays everything) looks exactly like a player with that
much more ping: one-way delay cannot be measured, and every check judging holds works against the floor
(`backtrack-fakelag.md`, "Constant delay is ping").

**The proof.** The client's operating system acknowledges every TCP segment the moment it arrives, whatever the game
does with the data afterwards, so the kernel's round trip on the socket that talks to the client (`tcpi_rtt`) is the
network's own ping. The game's round trip (transaction written to answer read) is that, plus at most one client frame (1.8.9 handles received packets at the start of every frame). A delay added inside the
client, in either direction, shows only in the game's round trip.

**Where it is read.** The `rto` column of `/proc/net/tcp`, once a second ("The kernel's bound" below). Not behind
BungeeCord/Velocity or HAProxy/TCPShield: there the server's peer is the proxy.

**The rule.** Each sample: `excess = game ping - kernel rtt`, where the game ping is the fastest of the last 64
transaction round trips (~3 s) and of the keep-alives of the last 5 s. A client that holds its transactions only is
PingSpoofG's. A sample with excess over `margin` (40 ms) extends a run; under it, the run restarts and the
buffer loses `decay`. A run of 20 samples (20 s) fails, then every 10 more; weight 1-2 (2 at 140 ms excess), threshold
2.5, so a constant 200 ms FakeLag is confirmed after ~30 s. Not judged while a transaction is stalled, and a run ends
where nothing could be measured for 5 s. From 2026-12-28 only a line where the player's own machine was shown to acknowledge
is judged ("A machine in between" below).

**Why legit cannot fail it.** Delayed ACKs (Linux up to 40 ms, Windows up to 200 ms) and network queues raise the kernel
value, never lower it; the game value is a minimum over ~60 answers, so frame waits and spikes vanish.

**Known false-positive risks.** Anything that acknowledges TCP for the client: a TCP-terminating VPN/"gaming
accelerator" or a satellite performance proxy between player and server. Then the kernel times the accelerator. Until
2026-12-28 every player more than 40 ms from theirs failed; now such a line is recognised and not judged, unless the
accelerator is within ~4 ms of the player. Alerts only.

**Frames in step with the server (2026-12-26).** A tabbed out client at 10 fps can keep every transaction waiting for its
frame alike, up to 100 ms, and failed. It answers keep-alives on its network thread, without that wait, so they count too
(`framesInStepWithTheServerPass`).

**Measured.** Unit tests (`PingSpoofChecksTest`: constant 200 ms hold fails and confirms; 250 ms real ping, delayed
ACKs, 30 fps and a 15 s hold pass).

## The kernel's bound (2026-11-22)

The Linux server reads an upper bound for the kernel's ping to the client itself, without
native code and without `ss`: the `rto` column of `/proc/net/tcp`. Linux sets `RTO = srtt + rttvar`, and
`tcp_rtt_estimator` never lets `rttvar` fall below `tcp_rto_min` (200 ms; `tcp_rto_min_us` is read if the kernel has it,
6.11+). The column is in 10 ms units, rounded down. So `srtt < (rto + 1) * 10 ms - 200 ms` (`KernelRto`). The bound is
at most ~10 ms above the real ping when the connection is calm. Jitter, retransmission and a new socket only make it
bigger, and that can only hide a cheat, never give a false alarm.

`TcpQueueProbe` (`NetRoute`, which BlinkG already uses) decides which players have
their own socket: not loopback, the same IP as the player's game address (not TCPShield/HAProxy with IP forwarding in
front) and not two players on one IP. The table is read once a second, and more often while an answer is late ("The
socket samples" below).

Until 2026-12-26 the 200 ms was read as 2 microseconds on Linux 6.11+: the kernel gives a setting in one read, and Java's
`Files.readAllBytes` asks for a single byte first. The bound was 200 ms too high there, so PingSpoofC could not fail.

**Risk:** a route with `rto_min` under 200 ms (`ip route ... rto_min`) would underestimate ping. If a client socket
shows an RTO below the minimum, PingSpoofC gives up until restart with a warning in the log. If it is not seen (because
all players have high ping), the risk is still there, but such a route is rare on Minecraft hosts.

**Measured:** `KernelRtoTest` (the bound is never below srtt for 0.5-400 ms and at most +14 ms on a calm connection),
`PingSpoofChecksTest.standaloneBoundStillCatchesAConstantHold` (legit 20/80 ms passes, a constant 200 ms hold fails and
is confirmed).

## PingSpoofD: hold time per transaction (2026-11-22)

**Gap it closes.** PingSpoofC judges on the fastest transaction over ~3 s. A FakeLag that is only on in fights
("only while fighting", dynamic Backtrack) therefore slips through.

**The proof.** While an answer is late, the server reads which of its transactions the client's machine has acknowledged
("The socket samples" below).

The game reads everything it has received at the start of a frame, before the frame's ticks. So a tick that was due long
after the machine had the transaction, and still came before the answer, was run by a game that held it back
(`SocketAcks.unreadNanos`). When a tick was due is the client's own 50 ms clock (`TickDue`), set by the ticks that came
soonest after their turn. A lost packet, a full queue or a slow frame delays the tick's arrival, not its turn, so none of
them counts. Delayed ACK and a later read make the proof later and the hold smaller: they can hide, not accuse. A line
that keeps the ticks waiting for 50 ms on average (much loss at a high ping) shows no clock, and nothing is judged.

**Rule.** A transaction counts as held if the tick was due more than the margin after the proof (50 ms, or what the
client's own ticks are usually late if that is more). A second with at least 2 judged transactions counts as held when at
least half of them are held. 6 held seconds among the latest 10 judged, all within two minutes, give a failure, and every
held second after that gives one more. (On a calm line most seconds have nothing to judge, so without that limit, from
2026-12-28, ten judged seconds could reach many minutes back.) Every failure adds 1, and every clean second subtracts
0.1. It is confirmed at 2.5. Alerts only.

**1.7.10** writes its small packets together until the ones before are acknowledged (`TCP_NODELAY` is false in its
`NetworkManager`; 1.8.9 sets it true), so its ticks and answers wait up to a round trip in its own socket. That and the
server's own 40 ms delay are added to its margin, and from ~130 ms ping nothing is judged.

**Limitation.** Holds under ~100 ms are not counted (the margin and the wait for a tick).

**Known false positive risks.** A client that answers transactions late while its ticks flow (only possible outside
vanilla, e.g. a client answering from another thread and stuttering). Freezes do not fail (see 2026-11-28). Not judged where
a machine in between acknowledges for the player ("A machine in between" below).

**Measured.** `PingSpoofChecksTest`, `TickDueTest`, and the network simulator (`LagNetworkSimulationTest`,
`KernelHoldSimulationTest`: 1.7 and 1.8 clients, 20-250 ms ping, jitter, loss, Wi-Fi, full uplink, 20-200 fps, ticks of
up to 48 ms): 0 failures on legit lines.
- Legit at 20 ms with frame wait, one 400 ms freeze and Windows delayed ACK (200 ms): 0 failures.
- FakeLag 350 ms for 15 s: fails and is confirmed.
- FakeLag 350 ms at 80 and 200 ms ping: fails and is confirmed (before 2026-12-26 nothing was judged above ~40 ms).

**Freezes and server pauses (2026-11-28).** A legit player got PingSpoofD x5 on a small slow server (1 GB with
swap). `legit-slow-server-01` shows that the game froze
~300 ms several times: keep-alives were answered during the freeze (the client's network thread), but transactions and
ticks only came afterwards, the answers before the frame's ticks. The kernel has acknowledged the transaction, the game
has not handled it, and that is exactly what PingSpoofD measures. The server was only running ~10 TPS at the same time
(one transaction per 100 ms).

- A transaction is only judged when a tick was due after the proof and came before the answer. If the whole uplink
  stands still (freeze, tabbed out with few fps, or outgoing FakeLag/Blink), BlinkB, D-F and FakeLagA judge it. PingSpoofD
  judges what it is for: answers held while movement flows (ping spoof, FakeLag on incoming).
- When the server itself stands still, the answer and the tick before it lie unread on the server for the same time. Only
  when the tick was due counts (from 2026-12-26; before, the server's pauses were subtracted from the hold).
- `repeatedClientFreezesPassPingSpoofD` (freeze 300 ms every 1.3 s for 20 s) gave 10 failures before, now 0.
  `serverPausesPassPingSpoofD` 0, `fakeLagDuringServerPausesStillFailsPingSpoofD` still fails. FakeLag 350 ms for 15 s
  still fails.
- A computer that stops altogether (a garbage collection, too much to do; 2027-01-02) stops its network thread too, and
  the first frame after it runs the ticks that are due before that thread has read what came meanwhile. So the ticks a client
  catches up on after 150 ms without one prove nothing (`TickDue.caughtUp`; also for BacktrackH). Simulator, stops of
  400 ms every 2.5 s: 13-16 failures in two minutes before, now 0 (`computersThatStopAltogetherPass`). Live, all
  bots on one computer that stood still 0.2-0.6 s about every three seconds (`-Dlive.stops=PLAYERS`): 3 of 28 honest bots
  failed on 1.8.8 and 9 of 27 on 1.21.11; now none.

## The socket samples (2026-12-26)

What the server's kernel knows of each player's connection, for BlinkG, PingSpoofC and PingSpoofD, and in every trace.

**Which bytes the client's machine has.** Until now only an empty send queue proved anything, and above ~40 ms ping the
queue is never empty: there is always a packet on its way. Now the plugin counts the bytes it writes to each connection
(`WireBytes`, the first handler of the pipeline) and remembers at which byte each of its own transactions ended. Bytes
written minus the send queue is what the client's machine has acknowledged, at any ping and in the middle of a stream.

**When.** `SocketSampler` (its own thread, asleep most of the time) reads the table once a second, and from an answer is
20 ms late until it comes, at most every 20 ms. It rests 25 times as long as a read took, so it never uses more than 4 %
of one core. A read serves every player (0.55 ms with 131,072 hash buckets).

**A lost packet looks like a hold.** When one of the client's own packets is lost, everything behind it waits in the
server's kernel, answers included, while the acknowledgements in those same packets are read at once. The kernel counts
packets that had to wait like that (`TCPOFOQueue` in `/proc/net/netstat`, `SocketLoss`), for the whole server, not per
player. A sample carries since when the count has not moved: only then is it known that nothing waited. Another
player's lost packet can hide a hold that way, never prove one.

**An upload that fills the player's line** keeps every tick waiting for seconds, and some routers send the bare
acknowledgements past it. The answers wait in it as well, so only a tick between two answers as fast as the last minute's
fastest (at most 25 ms slower) shows the client's clock, or one at most 35 ms late by it (`TickDue`, 2026-12-26). 20 kinds of upload, 8 to 250 ms, 1.8.9,
1.12.2 and 1.17, 1,440 honest sessions of 4 min: no failure past the first 70 s. A player who joins in the middle of such
an upload can still fail until it ends (23 sessions). Holds of 100 to 500 ms are caught as before, for a client whose
clock runs up to 1 % slow too.

**A machine in between (2026-12-27, sharper from 2026-12-28).** A gaming accelerator, some mobile networks and other proxies end the player's TCP
connection on the way and acknowledge for it. What is lost or waits behind that machine then looks like a hold: the packets
are acknowledged, and the kernel sees nothing wait. Such a machine is nearer than the game. A player's own machine answers a
keep-alive on its network thread, no sooner than it acknowledges it. So the line has a machine in between if the game's
fastest answer of the whole connection is later than the kernel's fastest acknowledgement of it
(`SocketAcks.relayed`, `behindNanos`): the other end of a connection never becomes another machine, and holding packets back
makes neither faster.

- The kernel's fastest acknowledgement is the lowest of two bounds: the one from its retransmission timer, up to 10 ms too
  high, and how long ago the newest acknowledged transaction was written when a sample saw it (2 ms are allowed on top). To
  find that soon, the first 100 samples of a connection come every 100 ms, later ones once a second. A 1.7 client's answers
  wait in its own socket, so only the first bound counts for it.
- The game's fastest answer is a transaction, a keep-alive, the server list's ping (PingSpoofE) or a ping at login
  (PingSpoofF). The last two are from before the client had a world to hold packets in.

| | Game's fastest answer less the timer's bound |
|---|---|
| Direct, real TCP over a virtual network, 9-119 ms, up to 25 ms jitter and 2 % loss | -22 to -4 ms |
| Direct, bots on a real 1.8.8 server | -10 ms |
| Behind a machine 16, 30, 60 and 120 ms from the bot, the same server | 3, 17, 47 and 107 ms |

BlinkG, BlinkH, PingSpoofC and PingSpoofD do not judge such a line, nor one of the first 5 seconds of a connection, and
BacktrackH allows for the way from there to the game. Simulated: 3,960 honest sessions of 5 minutes behind one (3 to 120 ms
from the player, 13 to 220 ms ping, 11 kinds of line). 0 failures of the five in the 2,640 with it 6 ms away or more, 10
single ones and none confirmed in the rest. Holds that start later on a direct line are caught as before, 1.7.10's sooner.

**Known false-positive risk:** a machine within ~4 ms of the player cannot be told from the player's own.

**The record.** `ConnectionEvents.socketSample`: when it was read, whose connection it is (the player's, a proxy's or not
known yet), when the newest acknowledged transaction was written, since when no packet has waited, the bound on the
round trip and the bytes in the queue. Only a sample of the player's own connection proves anything (`SocketAcks`). It
holds no address. Traces from before, servers that are not Linux and players behind a proxy have no such samples, and
the three checks stay silent there, as before.

**What waits in the server's own socket (2026-12-29).** The table's congestion window goes to `WireBytes`, which works out
when each segment leaves and reports an own transaction that waits longer than the one before it
(`ConnectionEvents.serverTransactionWaits`). BacktrackF needs it
([backtrack-fakelag.md](backtrack-fakelag.md)).

**Tests:** `SocketAcksTest`, `TcpTableTest`, `SocketLossTest`, `WireBytesTest` (a real connection), and `LiveServerTest`
on a real server: samples in every trace. `SimSocket` gives the network simulator the same samples.

## Every kind of server: which is the player's own connection? (2026-11-22)

**Gap it closes.** BlinkG, PingSpoofC and PingSpoofD read the kernel's TCP data for the player's socket. If a machine
stands in front of the server that terminates TCP (a host's DDoS proxy, TCPShield/HAProxy, a BungeeCord without IP
forwarding), the socket's peer is that machine: it acknowledges for the client, and its ping is a few ms. Before, such a
connection was only filtered out when two players were online from the same IP at once. A server behind a host with one
player online (e.g. a test) was read as direct, and PingSpoofC could then fail on ordinary ping.

**Rule (`PeerGuard`, shared by server and proxy).** A connection is only read when all of this holds:
- the game address is the socket's address (otherwise IP forwarding: TCPShield/HAProxy), and the kernel has a connection
  with that address at its other end (otherwise a proxy changed it; from 2026-12-26);
- the address is not loopback, private (10/8, 172.16/12, 192.168/16, fc00::/7), link-local or CGNAT (100.64/10);
- the address has not been seen with two different accounts, now or earlier; from 2027-01-02 a few may share it ("A few
  accounts on one address" below). That is remembered across restarts in `plugins/Cryon/shared-addresses.txt` as salted
  SHA-256 hashes (no IPs in the file, at most 4,096);
- on the proxy: the kernel's ping to the client is at least 1 ms. Under 1 ms is a machine in the same data centre, not a
  player, and the address is not read again;
- the server has proven that players reach it directly: two accounts online at once (within 10 s) from different public
  addresses. A TCP proxy in front without forwarding makes every player come from its address, so it cannot give that.
  The proof is remembered (`direct` in the file). Until then nobody is judged, e.g. one person testing alone behind a
  host.

Each rule can only remove players from judging, never add. `kernel-tcp: off` turns all reading off.

**A few accounts on one address (2027-01-02).** Several accounts are only a hint of a proxy: a family has them too. The
connection itself tells more. Where players are known to reach the server directly, an address with two to four accounts
(`Verdict.HOUSEHOLD`) is now judged as soon as its own connection shows that the player's machine is at the other end
(`OwnMachine`), and for as long as it does:
- the game has answered as soon as the kernel's own round trip allows, as `SocketAcks.direct` asks of everyone (behind a proxy
  the game is further away than the machine that acknowledges);
- the kernel's bound is at least 15 ms. It is up to 10 ms too long, so a nearer machine may be a proxy next door with the
  player close behind it;
- the first 10 s have passed, for the bound of a new connection is too long.

Five accounts or more are never judged, and that is remembered too (a `+` after the hash). Nothing changes on a server not yet
proven direct, and what the connection does not show costs only coverage, never a false flag. Marks from before count as a few accounts. Tests:
`OwnMachineTest`, `PeerGuardTest`, `NetRouteTest`. Not tried on a live server.

`local-network-test: true` (test server only, e.g. locally in WSL) skips all these guards for BlinkG and PingSpoofC-F:
private addresses are measured, and the proof with two IPs is not required. Nothing is stored in the files during the
test.

**Remaining risk.** A host with several proxy addresses where two players land on different ones looks like direct
connections until an address gets its second account. A TCP-terminating "gaming accelerator" (WTFast-like) with one
user on a node looks like a direct player here until another user of the same node joins; how soon it acknowledges tells
("A machine in between" above). Standalone, the RTO bound only
gives ~10 ms resolution, so the 1 ms rule only works on the proxy. `/cryon net` shows every player's route, and whose game
has been further away than its network since the login. Which setup keeps which check (direct, own proxy, classic TCPShield,
TCPShield Sentry Tunnel): `docs/NETWORK.md`. If an admin sees "direct" for a player who goes through a host, set `kernel-tcp: off`.

**Cost.** One lookup in a `HashMap` per player every 5 seconds (proxy: per question, at most ~1/s). An address is only
hashed the first time it is seen and when it is marked shared. At most 8,192 addresses in memory and 4,096 hashes in the
file.

**Measured.** `PeerGuardTest` (address classes, no judging before two players from different IPs, two accounts behind
one proxy never confirm, shared IP and the proof are remembered after restart, the file holds no IP, a broken file
starts over).

## PingSpoofE: server list ping against game ping, without kernel data (2026-11-23)

**Gap it closes.** Constant FakeLag/Backtrack from login looks like high ping. PingSpoofC can only see it when the
server can read the kernel's TCP data, and it cannot behind TCPShield or a host proxy in front.

**The proof.** The multiplayer menu pings the server on its own connection: the server writes the `S00` answer, and
1.8.9 (`ServerPinger.handleServerInfo`) sends a `C01` ping on the network thread as soon as the answer is read. That
happens before the player is in a world, and lag modules only hold the game connection's packets. The round trip goes
all the way to the player's PC, also through TCPShield or a host proxy, because a proxy cannot answer `C01` for the
client. The server measures it from `S00` written to `C01` read. A huge favicon, TCP slow start and queues can only make
it bigger, and that only hides a cheat. Under 1 ms the ping did not wait for the answer (a launcher or a server-list tool
that writes both at once), and nothing is stored.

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
is only turned on later is BacktrackI's/PingSpoofC's business.

**Known false positive risks.** The player switches network between the server list and join (e.g. Wi-Fi to a mobile
hotspot within 2 minutes). Or a line that is loaded for the *whole* first minute after join without a single calm second
(e.g. a big download started right after the server list). Alerts only, ban-vl 0, until a live test.

**Measured.** Unit tests (`PingSpoofChecksTest`): legit 30 ms with 30 fps and a 40 s download queue of 50-300 ms passes.
Constant FakeLag 200 fails 5 times and is confirmed. Without a server list ping nothing is judged. Traces before
2026-11-23 have no server list ping (record 55). Missing: a live test with a legit join from the server list (also
behind TCPShield) and fakelag-cheat-03 / fakelag-cheat-01 turned on in the menu before join.

## PingSpoofF: login ping against game ping, without kernel data and without a server list (2026-11-23)

**Gap it closes.** PingSpoofE requires a server list ping right before join. A player who joins with Direct Connect or
from a launcher (Lunar) and has constant FakeLag/Backtrack from login was not judged behind TCPShield or a host proxy,
because there is no kernel data either (PingSpoofC/D).

**The proof.** Right after `JoinGame` is written, the server writes a keep-alive with its own id, and the next one when it is
answered, four in all (`JoinPings`; one until 2026-12-28): the fastest counts. 1.8.9 does not pass
`handleKeepAlive` on to the main thread: the answer is written on the network thread as soon as the packet is read. 1.7.10
handles it there too (`S00PacketKeepAlive.hasPriority`), and so do 1.9+ clients. For 1.20.2+ ViaVersion keeps it until the
client's configuration is done, which only makes it later.
`JoinGame` is at that moment only queued for the main thread, so the client has neither a world nor a player yet. Lag
modules that only work in a world (`thePlayer != null`) therefore hold nothing. Write to answer is one round trip on the
game connection's own path, also through TCPShield. Queues and TCP slow start can only make it bigger, and that only
hides a cheat. The answer is removed before the server or PingSpoofB sees it.
On a modern server a 1.8 client gets the first of them at its login already: ViaVersion goes through the
configuration alone, so the client has no world yet. Behind `JoinGame` the event loop first translates the whole join, and the
answer would wait 40 to 110 ms for it (measured on Paper 1.21.11).

**Rule.** Same as PingSpoofE with the login ping as the reference: the fastest transaction answer after 60 s and 600
answers, and again every 30 s until 180 s. It fails if the answer is more than `margin` (60 ms) above the login ping.
The weight is 1-2, threshold 2.5, and alerts only.

**Where it does not judge.**
- Behind BungeeCord/Velocity (`bungeecord: true`), where the probe is off. There the proxy answers, not the client.
- When `PeerGuard` does not call the address the player's own (like E).
- When a cheat also holds packets without a world. Then the reference itself carries the hold, and there is nothing to
  see. It is silent, not false.

**Known false positive risks.** Like E: the network gets lastingly worse right after join (e.g. a switch to a mobile
hotspot) or a line that is loaded the whole first minute without a single calm second.

**Measured.** Unit tests (`PingSpoofChecksTest`):
- Legit 30 ms with 20 fps and a 40 s download queue of 50-300 ms passes.
- Constant FakeLag 200 fails 5 times and is confirmed.
- A login ping that is itself held gives 0.

Simulated: 0 failures in 1,750 honest sessions of 200 s as a 1.7.10, 1.8.9, 1.12.2, 1.16.5 and 1.20.4 client, 12 to 300 ms
ping, 5 to 60 fps with and without frames in step with the server, on lines with loss, Wi-Fi stalls and full queues.

Traces from before 2026-11-23 have no login ping (record 57), so the corpus gives 0.

## PingSpoofG: transaction answers held while keep-alives get through (2026-12-06)

**Gap it closes.** External review (B2): a client that only delays its `C0F` answers (e.g. 100 ms) and leaves `C03` and
`C00` alone inflates the floor. The lag checks and the hit validation's window use it. Above 80 ms the floor gate turns
off the whole Backtrack/FakeLag/Blink suite, and hits are judged against a world that is 100 ms old: free backtrack
without lag in the game. PingSpoofC only saw it with kernel data, PingSpoofE/F only in the first 3 minutes.

**The proof.** 1.8.9 answers keep-alives on the network thread as soon as the packet is read (`handleKeepAlive` does not
wait for the main thread). Transactions are answered at the start of the next frame. Of hundreds of answers some arrive
right before a frame, so the fastest transaction answer and the fastest keep-alive answer over 30 s are the same round
trip. Queues, loss and Wi-Fi hit both.

**Rule** (code: `core/.../check/pingspoof/AnswerGap`). Every 5 seconds: the fastest transaction answer in the last 30 s minus the fastest keep-alive answer in the
same 30 s (at least 200 transactions and keep-alives in at least 5 seconds). Above `margin` (20 ms) fails. Weight 1-2
(2 at 120 ms), threshold 2.5, a passed verdict subtracts 1, so three failures in a row (15 s) confirm. O(30) every 5 s,
no allocation unless it reports.

**Where it does not judge.** A lag module that holds keep-alives too (constant FakeLag/Backtrack): that looks like ping
and is PingSpoofC/E/F's business. Delays under 20 ms. When the server sends fewer than 5 keep-alives in 30 s.

**Measured.** All 174 project traces (incl. Clumsy lag/loss, 150-340 ms ping, FakeLag and Backtrack): at most
3.7 ms on legit, at most 8.7 ms in total (fakelag-cheat-02, which holds both). 0 failures. Unit tests: a 30 ms
line with 20 fps frame wait and a 40 s download queue 0 failures; tabbed out at 4 fps 0 failures; only `C0F` delayed
100 ms fails and is confirmed; both held 0 failures. `CorpusTest` requires 0 on all traces.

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
window's mean transaction spacing on a slower server), *unless* answers were proven held.

**The proof is the order of packets (2026-12-28).** A keep-alive is answered while a transaction written before it waits
(it overtook it). Then an *older* transaction is answered, then a tick comes, and only then the first one's answer. The
older one was answered with the first there already, and a vanilla frame answers everything that has arrived before it runs
a tick. The older answer must come 2 ms after the keep-alive's: if both packets came in while the game read its queue, the
network thread waits, answers the keep-alive itself and only then writes what the game had answered. With such a proof in
at least 3 overtakes, and 10 % of them, in the window, `margin` alone applies. O(1) per packet, two counters per second in
the ring, no allocation.

Before, a tick more than 20 ms after the keep-alive's answer and 30 ms after the flying packet before it was the proof.
A computer whose ticks take most of 50 ms each runs several in one frame, that far apart.

**A keep-alive answered while the game stands still counts for nothing (2026-12-28).** If no tick or transaction answer
came in the last 100 ms, the line may have been fast only then, with no transaction answered to show it: a download that
pauses with the game, or uploads that share the line.

**Many overtakes without the proof clear the player (2026-12-28).** An answer held for more than a tick is proven by nearly
every keep-alive that overtakes it. So 15 overtakes in the window with fewer proofs than above say that the line changed, not
the answers: a full uplink that empties for a moment while the game freezes lets one keep-alive through much faster than
every answer. 6,000 random honest players of 10 minutes: 33 failed and 4 were confirmed, now 2 and 0. `C0F` held for 50 ms
is still confirmed in 59 of 60, 60 ms and more in all.

| Simulated, G failed / confirmed | Before | Now |
|---|---|---|
| Legit, 3,000 random players of 10 min (line, computer, frame rate, version) | 171 / 71 | 24 / 0 |
| Legit, a fight on a computer with ticks of 30-40 ms, 400 players of 5 min | 8 / 3 | 0 / 0 |
| ... 40-45 ms | 11 / 6 | 0 / 0 |
| ... 45-49 ms | 38 / 12 | 0 / 0 |
| ... 49-60 ms | 88 / 36 | 0 / 0 |
| `C0F` held 50 ms, 240 players of 3 min: confirmed | 223 | 240 |
| `C0F` held 60 ms and more | 238-240 | 240 |

`LagNetworkSimulationTest` (6 seeds, every lag check): steady 5-40 fps tabbed out, steady 20 fps fighting (also on bad
Wi-Fi) give no confirmed violation; `C0F` held 60 and 100 ms confirmed 6/6. `CorpusTest` now replays every trace
through PingSpoofC-G too (before, only the keep-alive listener was registered, so its PingSpoofE/F/G asserts never
judged anything): G judges every trace long enough, largest gap 8.7 ms, 0 failures; E and F 0.

**What it costs.** A `C0F`-only delay under one tick is caught only when the wait for a frame comes on top, since a held
transaction then looks like a frame-locked client's. PingSpoofC and D see it with kernel data, and PingSpoofH sees one
from ~20 ms at the first knockback.

**One fast keep-alive counts once (2026-12-23).** The live test confirmed G on a legit 1.12.2 client at 12 fps on a
300 ms line with 40 ms jitter each way: the fastest of 877 transaction answers took 314 ms, one keep-alive 242 ms. On
such a line a keep-alive now and then beats every transaction of the window by more than a frame, and it stayed the
fastest for 30 s, so the same keep-alive failed three times in 10 s. A failure now needs a keep-alive of its own, one
answered since the last failure; in between, G neither fails nor passes. A client that holds its transaction answers
shows the gap on every keep-alive.

| Simulated, G confirmed | Before | Now |
|---|---|---|
| Legit at 12, 20 and 60 fps, 5 min, 60-300 ms with 40-80 ms swing each way, 2-3 % loss | 0 of 540 | 0 of 540 |
| Legit at 12, 20 and 60 fps, 5 min, 160-200 ms swing each way, 3-4 % loss | 36 of 360 | 1 of 360 |
| `C0F` held 40-150 ms, 20 and 60 fps, 2 min, 40-300 ms lines, up to 3 % loss | 720 of 720 | 720 of 720 |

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

**Where it does not judge.** Knockback under 0.1 up, a knockback the client cancels (AntiKB: PredictionA), a jump in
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

**Known false positive risks.** A client mod that applies `S12` off the game thread (it would fail PredictionA too).
Works the same behind TCPShield, BungeeCord and Velocity: only the order inside the player's own stream counts. Alerts
only, ban-vl 0.

## Why the rules are as they are

- **PingSpoofB skips id 0 while the terrain screen may be open** (`PlayerContext.terrainScreenMayBeOpen()`):
  `GuiDownloadTerrain.updateScreen` sends `C00` with id 0 every 20 ticks from JoinGame or a Respawn until the first
  `S08`. `S07` carries no dimension in our events, so every Respawn opens the window until that teleport's answer. B has
  no `pass`: a vanilla client never sends another unknown id, so two in one session confirm, however far apart.
- **PingSpoofA:** TCP delivers in order, also behind a proxy, so a retransmitted keep-alive answer never overtakes.
- **PingSpoofC** counts samples. Samples skipped while the client does not answer do not break the run, or a cheat could
  reset it with a short stall. After 5 s without one it starts over: the ones before say nothing of the ones after.
- **PingSpoofE/F** judge at most once per 30 s, and stop after 180 s: they compare with a ping from before the join, and
  the network's own minimum can rise later in a session. Their reference is the smallest server-list ping in 2 minutes;
  a sample can only be too large, which can hide a cheat but never flags.
- **PingSpoofG** allows the longest a vanilla transaction can wait: one server tick, or the mean spacing on a slower
  server. A low percentile would flag frame-locked clients. A respawn does not forge its proof: the client stops ticks
  until its chunk loads, but every frame still answers its transactions first.
- `LatencyTracker`'s overflow latch sets after about 50 s of unanswered transactions and clears once the ones kept at the
  last drop are answered, also while newer ones are on their way.

## 1.9+ clients (2026-12-22)

All of PingSpoof (A-H) judges 1.9+ clients as a version branch. Transactions (1.17+: pings) are answered at
the start of a frame as on 1.8.9; keep-alives on the network thread up to 1.19.3. 1.19.4+ hold a keep-alive answer
while the window has been frozen for 200 ms and send it in the first tick after, behind that frame's transaction
answers, so PingSpoofA judges a 1.19.4+ client's overtaking keep-alive only when a flying packet came between the first
overtaking answer and its own. PingSpoofG counts an overtake without the proof of a held answer for a client that skips
idle ticks only when it was ticking (a tick within 100 ms). ViaVersion's idle packet is no tick. `docs/CLIENT-1.9.md`,
"Lag families".

Modern servers under `/tick rate` below 20 (2026-12-29): with frames as long as the server's ticks every answer can wait
the same part of a frame, so PingSpoofE and F take the server's tick beyond 50 ms off every round trip. Before, a
player at 5-10 fps was confirmed at rate 10 (`ViaLagSimulationTest.legitUnderTickRates`).
