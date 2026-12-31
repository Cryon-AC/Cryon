# BlockHit

| Check | Fails | Targets |
|---|---|---|
| BlockHitA | the client held its packets so that its sword block stayed up | AutoBlock with Blink or FakeLag |
| BlockHitB | the block starts exactly as many ticks after every hit taken | AutoBlock on the own hurt time |

## BlockHitA: held packets that keep a sword block up on the server

**The cheat.** The server halves the damage on a player blocking with a sword, and decides it when the hit lands. A
vanilla 1.8.9 client cannot hit while blocking (the attack key is ignored while the use key is held), so its sword comes
down before every hit of its own. A client that holds back its own packets hides that from the server. It does so in one
of two ways, and BlockHitA has a rule for each. Both report as BlockHitA.

### Rule 1: a block held through a hit

The client blocks and then holds back everything (Blink/FakeLag timed to the block). It stands as "blocking" on the
server for the whole hold, while it keeps hitting on its own screen. When the packets come out, release and hit come in
one burst. An episode:

1. The server's view: the client is blocking (`C08` with a sword, no release yet) when its flying packets stop for
   150 ms-2 s.
2. The server's knockback for at least one hit on the player was written in that gap.
3. The transaction answers in the burst are more than 150 ms above the fastest recent round trip, and that is at most
   80 ms (a stable connection, otherwise not judged).
4. Within 3 ticks after the gap come a release and then a hit.

Every tick subtracts 0.002 (0.04 per second), threshold 2.5. On a line that is otherwise quiet an episode adds 1, so the
third within about 25 s is confirmed.

**Lines that stall (2026-12-23, #426).** A line that loses packets and a client that hitches fall silent as well, and
someone who block-hits is often blocking and getting hit right then: 256 of 980 simulated five-minute fights of
block-hitting hands were flagged (all on lines with 3 % loss, Wi-Fi stalls, power save or stalls of a second). But such
a line stalls as often at any other time. So the last 16 silences that meet 1 (without the block) and 3 are remembered,
and an episode weighs `2 * share - 1`, where `share` is how many of them were episodes: 1 when there was no other
silence, nothing when half of them were none. A silence that began in a block, with a release and a hit in the burst,
but in which nobody hit the player, counts for neither side. The same 980 fights: 2 flags.

### Rule 2: a release that waits for the next block (AutoBlock)

From 2026-12-23 (#426), code in `SwordDown`. The client hits and blocks again right after its release, as a hand can
too, but it holds the release back until the next block is ready. The two reach the server together, and the server
hardly ever sees the sword down. Each hold is short (1-6 ticks), so the lag checks have little to go on.

**What gives it away.** Jitter, lost packets, a stalled line and a stuttering client bring ticks closer together too,
but none of them knows which ticks have the sword down. For each block that follows a release by 1-6 ticks: did the two
packets arrive closer together than those ticks take, by half a tick (25 ms) or more? That is compared with every other
span of as many ticks around it (256 ticks, half of them before and half after it, so it is judged 6.4 s later). The
share of short ones among those is the chance that this connection did it by itself, taken as 5 % at least.

The sum over the blocks is the logarithm of a bet that a line without knowledge of the sword loses in the long run:
`ln(0.1 + 0.9 / chance)` for a short span, `ln(0.1)` for any other; it never goes below 0. There are two, because there
are two ways to hide a release:

| Against the spans | Finds |
|---|---|
| that have the sword up at some point | clients that hold back only the ticks with the sword down |
| all of them | clients that send everything from block to block at once, so that most of their other spans are short too: a small win each time, but every time |

The bet returns at most what was put in on average, so from any one block each sum has a chance below e^-20 (1 in 480
million) to reach the limit of 20 by luck. At least 7 short spans in a row are needed. At the limit both sums start over, and the
report alone is confirmed. Spans that end within 50 ms of each other are one event: a stall that let go.

**The client's own frames.** One thing on an honest client does know when the sword comes down. A hit's particles and
sounds can make the next frame long; the release is read late, at the start of the frame after it, and the ticks that
follow are on time again: too short a span, at every hit. So each span gets back what its first tick was late (120 ms at
most). Not when a transaction answer shows that the client was running: it answers at the start of a frame, before that
frame's ticks, so when an answer comes after the tick was due and more than 10 ms before the tick itself, the tick
waited for something else. (In 37 honest traces of the repository, those without simulated loss, the first answer after
the due time was 336 of 396 times less than 1 ms ahead of its tick, 364 times less than 10 ms.) An answer that arrives
in one burst with a late tick says that the way here was slow, not the frame; then nothing is given back either.

Not judged: 1.9-1.21.1 clients, which skip idle ticks and so have no arrival time for each of them, and blocks with the
off hand.

**Measured (simulated).** `NetworkSimulation` with a hand that block-hits by mouse events (button down and up in ms,
read by the first tick of a frame as in `runTick`), five-minute fights, 14 lines (10-250 ms; jitter up to 40 ms; up to 6
% loss; Wi-Fi stalls, power save, stalls of up to 2.5 s; a server at 14 TPS), 10 frame rates (15-1000 fps, up to 8
hitches a second) and 7 hands. "At a hit": the frame after each hit takes this much longer, half to one and a half
times.

| Players | At a hit | Work per tick | Hours | Rule 2 | Highest sum (of 20) | Rule 1 |
|---|---|---|---|---|---|---|
| 1.8.9 | nothing | - | 163 | 0 | 11.1 | 3 of 1,960 fights |
| 1.8.9 | nothing | 30 ms | 163 | 0 | 11.0 | 4 of 1,960 |
| 1.8.9 | 20 or 40 ms | - or 30 ms | 653 | 0 | 13.2 | 7 of 7,840 |
| 1.8.9 | 60 or 80 ms | - or 30 ms | 653 | 0 | 15.5 | 3 of 7,840 |
| 1.8.9 | 120 ms | - or 30 ms | 327 | 0 | 18.0 | 0 of 3,920 |
| 1.8.9, 7 other lines (20-120 ms) whose lost packets (1-8 %) TCP sends again | nothing, 40 or 80 ms | - | 245 | 0 | 16.8 | 2 of 2,940 |
| 1.21.11 | nothing, 40 or 80 ms | - or 30 ms | 980 | 0 | 14.9 | 11 of 11,760 |

Rule 1's 30 flags: 24 on the lines that stand still for 0.4-2.5 s every 3-10 s, 3 with power save, 3 on lines that lose
3-8 %. Rule 2 on a PC that works 45 of the 50 ms on every tick, 0-80 ms more at a hit: 0 flags in 327 h, highest 11.0.

AutoBlock, until the first flag of a fight without a break (20 fights each, median / slowest):

| What the client holds back | 20 ms | 40 ms, Wi-Fi stalls | 80 ms, jitter 15 | 60 ms, 3 % loss |
|---|---|---|---|---|
| the release until the block, 1 tick | 14 / 15 s | 16 / 18 s | 15 / 18 s | 29 / 44 s |
| ... 3 ticks | 17 / 18 s | 18 / 21 s | 20 / 26 s | 45 / 175 s |
| the same, 1 tick, but its transaction answers pass | 14 / 16 s | 15 / 17 s | 16 / 22 s | 33 / 112 s |
| ... 3 ticks | 17 / 18 s | 18 / 19 s | 17 / 18 s | 23 / 35 s |
| everything from block to block, 2 ticks up and 1 down | 19 / 20 s | 19 / 20 s | 18 / 18 s | 27 / 54 s |
| ... 4 up and 2 down | 27 / 28 s | 26 / 27 s | 26 / 26 s | 41 / 154 s |

The same as a 1.21.11 client.

The red team plays it as `autoblock-*` (`docs/REDTEAM.md`). A module that keeps a hand's packet order without holding
anything is AutoClicker's subject: 0 flags from rule 2 in 210 h.

**Real traces.** 0 failures of both rules on the 192 traces in the repository (and of rule 1, before the change above,
on the 136 project traces of 2026-11-17). 33 of the 192 have sword blocks, 440 of them within 1-6 ticks of a release;
the highest sum was 0.14 of the limit. None of them has an AutoBlock that holds packets, so what is caught is simulated:
`BlockHitChecksTest`, `SwordDownTest`, `BlockHitSimulationTest`, `sim-autoblock-*` and `sim-legit-blockhit-net-*` in the
simulator. Alerts only (ban-vl 0, `mitigate: false`).

**Known false positives.** Rule 1: a line that stands still for about a second every few seconds (above). Rule 2: none
seen. What could: a client that sends its packets late whenever the sword is down without a cheat behind it, or whose
frame takes far more than 120 ms longer at every hit.

**Trace tip.** A trace of a client with an AutoBlock (`/ac trace <player>` while it fights with a sword), and one of a
legit block-hitter on a line that loses packets, can validate both.

## BlockHitB: blocks that start as many ticks after every hit taken (2026-12-31, #931)

**The cheat.** The player can be hurt again 10 ticks after a hit. An AutoBlock reads the client's own hurt time and lifts the
sword a set time before it runs out, so that the next hit is halved, and lets it down in time for its own next click. It
holds no packets, and every packet order is a hand's.

**What gives it away.** The block starts in the same tick after every hit. A hand blocks after its own clicks, answers a
hit or aims at the next one, and is off by 25 ms (one standard deviation) at the very best: the same tick again in 0.68 of the
cases, if the press is aimed at the middle of the tick. The rule takes 0.7 for a hand and 0.92 for a module.

**Rule** (`BlockTimingChecks`). One sample per hit taken: the first block that starts after it, up to 12 ticks later. The
ticks from the hit to the block are compared with those seen last. The same again (2 ticks or more) adds ln(0.92 / 0.7),
any other ln(0.08 / 0.3), never below 0; at 0 the ticks are learned anew. `Evidence` reports at a million to one, and two
reports confirm: about 60 blocks in a row, fewer than one miss in six.

| Left out | Why |
|---|---|
| The client may have handled the knockback in either of two ticks | The count has to be certain |
| Two ticks up to the block came within 20 ms (one frame, jitter); another tick than expected still counts against a module | The same (`TickGrid`) |
| Nobody certainly within 2.8 blocks before and after the expected tick | A module waits for its range, and then its block comes later. Asked whatever became of the block, so it favours nobody |
| A block less than 8 ticks after the one before | A button pressed all the time falls in with hits every 10 ticks: at 10 presses a second every fifth comes 500 ms after the last |
| A block after one that a server packet ended | The client begins it again by itself while the key is held |

O(1) per packet and at most two scans of the tracked players per hit taken, no allocation. Alerts and `violations.log` only.

**Measured (simulated,** `HurtBlockSimulation`: five-minute fights, an opponent that hits every 10-13 ticks and is pushed
off and runs in again; 10-190 ms, 12-200 fps, 200 fights a row).

| Hand | Flagged | Most evidence (13.8 reports) |
|---|---|---|
| Aims 150-395 ms after each hit, 20 ms off | 0 of 800 | 7.0 |
| ... 25 ms off | 0 of 800 | 5.2 |
| ... 35 or 50 ms off | 0 of 1,600 | 2.2 |
| ... 15 ms off, which no hand is after a third of a second | 13 of 800, all at 200 fps | 36.1 |
| Blocks 25 ms off after its own hits, 6-40 clicks a second, both players hitting at every chance | 0 of 1,000 | 4.4 |
| Presses the block 2-20 times a second, 5 or 10 % uneven | 0 of 2,800 | 3.8 |

| AutoBlock, 40 fights a row | Flagged | First flag (median) |
|---|---|---|
| 3 ticks after the hit; 10, 50, 100 (jitter 15) and 200 ms | 160 of 160 | 60-67 s |
| 5 ticks | 160 of 160 | 99-111 s |
| 7 ticks | 159 of 160 | 193-229 s |
| 5 ticks, does nothing about half of the hits | 40 of 40 | 195 s |
| 5 ticks, 1-3 ticks late for one hit in ten | 32 of 40 | 206 s |
| ... for one in five | 0 of 40 | - |

The later the block, the more often the opponent stands out of reach by then in this simulation.

**Real traces.** 0 failures on all recordings, but they have only 10 blocks after a hit taken. Requires more testing.

**Known false positives (theoretical).** A block pressed by a machine: a clicker set to exactly 2 presses a second against
an opponent that hits every 10 ticks (51 of 200 fights at 1 % unevenness).

**Trace tip.** `/ac trace <player>` of a hand that block-hits against someone who hits back for some minutes.

## 1.9+ clients (from 2026-12-22)

They block with what ViaVersion gives them (a shield up to 1.21.3, the sword from 1.21.4; `docs/checks/autoblock.md`)
and cannot attack while they do either. A 1.9-1.21.1 client that stands and blocks sends no flying packet,
so a gap between those is no hold. For a client that skips idle ticks the hold is a silence of everything: it answers
the server's transaction every tick, moving or not. ViaVersion's idle packets are not the client's and do not end one.

`ModernBlockHitTest`, 9 releases, pings of 10, 25 and 40 ms, walking and standing still: six held blocks are flagged
everywhere; six ordinary blocks through a hit with 30 ms of jitter never fail. No real 1.9+ trace with blocks yet.

Rule 2 judges clients from 1.21.2 on, which send something every tick: simulated as 1.21.11 it flags the same AutoBlocks
as on 1.8.9, after as long.

BlockHitB judges every release (`BlockTimingChecksTest`, 1.9-1.21.11 with and without the tick end, 60 ms): a module is
flagged, a hand is not. A client that skips idle ticks is judged by its clock (`TickGrid`).
