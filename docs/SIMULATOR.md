# Replay-simulator (CI)

`SimulatorTest` (`replay/src/test/java/.../replay/SimulatorTest.java`) runs on every build (`./gradlew build`, GitHub
Actions). It replays every corpus trace (`corpus/corpus.tsv`) and every synthetic pattern (`SimScenarios`) through
every replayable check, wired exactly as `CorpusTest.run` wires them, and compares the violations per check with the
recorded baseline `replay/src/test/resources/simulator/baseline.tsv`. About 4 s for 140 traces.

`CorpusTest` asserts the hard rules (0 failed attacks on legit, every expected check raises on its cheat trace). The
simulator adds what those rules do not see: the *amount* each check flags, on every trace, against the last accepted
state.

## Rules

| Trace | Fails the build when |
|---|---|
| legit / pending (corpus or synthetic) | a check raises more violations than in the baseline: a new false flag (not in a family the trace lists as `~Family`: recorded with that cheat on, or `?Family`: nobody knows whether it was, e.g. `?AutoClicker`) |
| cheat (corpus or synthetic) | a check that flagged in the baseline raises nothing (lost detection) or less than half (weakened); on a trace listing `~Family` (only that cheat was on), a check of another family raises more than in the baseline |
| synthetic legit | any violation in a check family the generator models, except a documented false positive it names (`known`) |
| synthetic cheat | an expected check raises nothing |
| any | a trace is missing from the baseline, or the baseline holds a trace that is no longer replayed |

Everything else (a cheat flagged more, a legit trace flagged less) passes and shows in the report.

## Archive: every collected trace

`replay/src/test/resources/archive/` holds the collected traces that are not in the corpus (unconfirmed settings,
test-server recordings named after what flagged, reference autoclicker traces), listed in `archive/archive.tsv` with a
label and the source path under the project's `traces/`. The simulator replays them after the corpus as
`archive/<file>` with the same rules; `CorpusTest`'s hard rules do not apply to them. Labels: `legit` (no cheat),
`cheat` (a cheat was on, settings may be unconfirmed: guards against lost detections), `pending` (unknown: no new
flags allowed). Unusable traces (empty, no digging) and byte-identical duplicates stay out. A new trace that is not
good enough for the corpus goes here, so every collected trace runs on every PR.

Added 2026-12-09 (58 traces). Held by the baseline, worth a look in a fix thread: legit
`velocity-LEGITCPS034` VelocityB 11 / C 3 / F 9; pending `timer-join-flagged-01` FlyA 85; AutoRespawnA 1 on
the five test-server traces named AutoRespawnA; several autoclicker traces and two jump reset ("legit")
velocity traces raise nothing.

Added 2026-12-22: the four legit traces that only one test replayed (`legit-join-lag-10tps` for Timer,
`legit-staircase-stack-1/-2` for Tower, `legit-stuck-in-block-setbacks` for Timer; they were in `traces/`) and
`legit-bow-taps-echo-foxtrot-01`, so every check runs on them. Held by the baseline: `legit-stuck-in-block-setbacks`
BadPacketsD 14 / L 14 / M 272 (the setback bursts). PredictionA is not counted here (it needs the trace's blocks,
`PredictionTraceTest` and `:replay:consolidation` run it). What it confirms on them is the recording's: 25 on
`legit-staircase-stack-1`, where the recorder of 2026-11-29 missed blocks the player had just placed and landed on (the
first at tick 621), and 94 on `legit-join-lag-10tps` and 6 on `live-lag-029`, which start at a join and do not hold the
chunks (recorded from 2026-12-21): the client sinks 0.098 a tick until its chunk comes.

## Report

`replay/build/simulator-report.md`: status, problems and a table of flags per trace with the change against the
baseline. CI appends it to the job summary of the build (Actions → the run → Summary).

### Pull requests

On a PR, CI first fetches the base branch's `baseline.tsv` and passes it as `-Dsimulator.base=<file>`. The simulator
then also writes `replay/build/simulator-pr.md`: the status against the PR's baseline (the failing rules above) and
every trace whose flags differ from the base branch, ⚠️ on each change that would have failed there (more flags on
legit/pending, a lost or halved detection on cheat). A PR that rewrites the baseline therefore still shows what it
accepted. CI posts it as one PR comment (marker `<!-- simulator-report -->`) and edits that comment on each push.
Locally: `./gradlew :replay:test --tests '*SimulatorTest*' -Dsimulator.base=<main's baseline.tsv>`.

## After an intended change

A new corpus trace, a stricter or looser check, a new check: rewrite the baseline and commit it with the change.

```
./gradlew :replay:test --tests '*SimulatorTest*' -Dsimulator.update=true
git diff replay/src/test/resources/simulator/baseline.tsv
```

The diff is the review: every line that changes is a trace whose flags moved. Replays are deterministic (fixed seeds,
trace time only), so an unchanged build always matches.

To read a synthetic pattern like a real trace, write it out and summarise it:
`-Dsimulator.dump=<dir> [-Dsimulator.dump.match=<regex on the name>]` writes `<name>.actrace` per pattern, then
`./gradlew :replay:traceSummary -Dsummary=<dir>`.

## Synthetic patterns

Generated with fixed seeds by the core's ground-truth simulations (`core/src/testFixtures/.../sim/`), written as
`.actrace` in memory and replayed like the corpus. Each counts only the check families its generator models
faithfully (`scope`); the rest of its packets are not human (aim by atan2, standing still, ignoring knockback unless
`NetworkSimulation.knockbackMoves`).

| Generator | Families counted | Patterns |
|---|---|---|
| `VanillaCombatSimulation` (1.8.9 mouse-over, interpolation, send rules) | Reach, Hitbox, Timer, Backtrack, FakeLag, Blink, PingSpoof, Crasher | legit at 40 / 150 (jitter 80) / 300 ms; Reach 3.4 and 4.0 |
| `NetworkSimulation` (packet timing over the line, strafing target) | as above + AutoClicker | legit: clean, 2 % loss, Wi-Fi power-save bursts, freeze + low fps, 300 ms + 1 % loss; constant 200 ms delay (pending: that is ping); Backtrack 150, Backtrack on hit 300, FakeLag 300, Blink 0.6 (every 4 and 8 s) / 1 / 2 s, Timer 1.03 / 1.1 / 0.8, 20 CPS; legit 80 ms and 150 ms + bursts; bypass modes (below) |
| `NetworkSimulation` with a sword that goes up between the hits (`blockUpMs`: a hand, by mouse events; `Cheat.AUTOBLOCK`) | BlockHit, AutoBlock, AutoBlockC, AutoBlockD | legit: block-hitting at 60 ms + 3 % loss, 40 ms + Wi-Fi stalls, 20 ms + 8 hitches a second, 40 ms + second-long stalls; AutoBlock: the release held until the next block (20 ms; 80 ms, 3 ticks), the same with the answers let through (150 ms + 1 % loss, 3 ticks), everything from block to block at once (80 ms) |
| `SwordFightSimulation` (a 1.8.9 client that jumps, crits and blocks after each hit, or clicks and blocks: its own movement, mouse events by hand, the `S2F` for the sword's wear, which waits for the end of the block, and of the sword block fix, knockback) | AutoBlock, BlockHit, AutoBlockC, AutoBlockD, BadPackets, Timer; PredictionA in `SwordFightTest` | legit: crits with a block after each at 50 and 200 ms (jitter 60, 30 fps); NoItemRelease in the same fights |
| `KillAuraSimulation` with `Profile.human` (a hand and clicks fitted to a legit corpus trace, `docs/HUMAN-MODEL.md`; opponents stand still) | Aim, KillAura, Reach, Hitbox, Misplace, AutoClicker | legit only: each of the 14 fitted hands with its trace's clicks (or another player's), 40/80/150 ms, 60-240 fps, 2-12 s fights; `NetworkSimulation.Clicker.HUMAN`: each of the 7 fitted clickers in 6-15 s fights (network scope) |
| `KillAuraSimulation` with `SprintReset` / `hitSelectWait` (1.8.9 click, sprint and flying order, mouse-over; a 9-12 CPS hand; `reportSelfFlags`: the server's echo of the own flags, as live servers report it) | WTap, HitSelect | legit: hand W-tap (9 and 12 CPS), double-tap sprinter (exact toggle timer), blockhitting hand, two 30-minute stress hands (`resetRepeat`: a rhythm; `handDelays`: the most hit-locked and the most regular delay measured); sprint reset module (perfect, random hold with and without echo reports, fixed delay), HitSelect 10 ticks |
| `AutomationSimulation` (a standing 1.8.9 player: `runTick`'s packet order, `onUpdateWalkingPlayer`'s position and rotation rules, the join and server teleports; a 1.8.8 server that advances item use, bow draw and regeneration per flying packet) | AutoPot, Refill, ChestStealer, WTap, FastBow, AutoFish, HorseJump, AutoBlock, AntiFireball, BadPackets, PacketOrder, Timer, TickBase, Blink, PingSpoof, FakeLag | legit by hand: pots (40 and 150 ms), soup, refill, a chest (40 and 150 ms), eating (40 and 300 ms), regeneration, bow, fishing (40 and 150 ms, with and without the AutoFishB baits), deaths (40 and 300 ms), a horse, standing, server teleports, fireballs hit back (40 and 150 ms; also as 1.12.2, 1.21.1, 1.21.4 and 1.21.11 clients, `Config.protocol`) and a blaze's; the player-automation modules below |
| `LootSimulation` (a player who empties chests, or refills the hotbar, with shift-clicks: a mouse that moves by Fitts' law, clicks read per tick) | ChestStealer, Refill | legit: a fast hand, 12 clicks a second while sweeping over the rows, a fast refill; stealers and a refill that start like a hand |
| `ThrowSimulation` (a player who throws potions at the ground: a mouse read per frame in whole counts, looks in floats) | AutoPot | legit: turns of 80 ms down and back; a silent look held for three ticks |
| `CrystalSimulation` (a 1.9-1.21.11 player on a modern server who places and hits end crystals: the client in frames, its keys and clicks per tick, the server's tick, explosions that drop frames, ping swings, an own proxy) | CrystalAura, AnchorAura, AutoClicker, BadPackets, FastPlace, KillAura, PacketOrder | legit by hand: in turn, spamming, use held down, following a swinging ping, waiting for each crystal; a crystal aura (also with random and long delays and on 1.12) and a crystal triggerbot |
| `ChargedFightSimulation` (two players of a modern server fight with weapons that charge: walking in and out of reach, jumps, knockback, dives with a mace; the client in frames, a fitted hand's mouse, clicks by `ChargedHand`, which foresees, reacts or keeps the rhythm) | TriggerBotB | legit: hands from slow to better than anyone; triggerbots at once, late, at random, with a timer of their own or for critical hits only, and auto-maces |
| `AnchorSimulation` (a 1.16-1.21.11 player on a modern server who places, charges and sets off respawn anchors) | as above | legit by hand: key and click in turn, and slot keys rolled under a burst of clicks; anchor auras |
| `TotemSimulation` (a 1.11-26.4 player on a modern server whose totems pop: the client in frames, the swap key in ticks or on a screen, key repeats) | AutoTotem, AnchorAura, CrystalAura, PacketOrder | legit by hand: slot key and swap key once it sees the pop, the mouse on a totem in the open inventory, the swap key held or pressed all the time, totems taken from the hotbar; AutoTotem and AutoDoubleHand modules |
| `TotemBaitSimulation` (a 1.21.2+ player on a modern server whose totems pop, with AutoTotemB's and AutoTotemC's look-alikes) | AutoTotem | legit by hand: a refill after the pop, once more to be sure, the swap key pressed all around it, a mod that warns, a counter that shows no totems; modules that read the off hand's item, wait for it to be empty or wake at the pop, by keys or clicks, also with a player who helps by hand. Only in `TotemBaitChecksTest` and `SpareTotemChecksTest`: the look-alikes are dealt as it plays |
| `AnchorBaitSimulation` (the same player in an anchor fight, with AnchorAuraB's look-alikes) | AnchorAura | legit by hand: fast and slow, even and uneven, anchors forgotten or charged twice; a module that charges what the hand places, and an aura, both with a player who charges by hand once nothing happens. Only in `AnchorBaitChecksTest`, for the same reason |
| `CrystalBaitSimulation` (the same player in a crystal fight, with CrystalAuraB's look-alikes) | CrystalAura | legit by hand: right and left in turn, the use button held, a mod without the use delay or that shows a crystal at once, crystals always in hand; modules that read the hand's item, and an aura that takes them from the hotbar; the same with the crystals in the off hand. Only in `CrystalBaitChecksTest`, for the same reason |
| `SwapSimulation` (a 1.9-26.4 player on a modern server who takes a weapon out for one hit: the client in frames, slot keys, wheel and clicks per tick) | AutoTool, PacketOrder, BadPackets, AutoClicker, AnchorAura, AutoTotem, CrystalAura | legit by hand: slot keys, the wheel, a stun slam, the weapon's slot on the attack button with the sword's key held down; macros that put the weapon away in the tick of the hit, in the next or later |
| `BridgeSimulation` (a 1.8.9 client that bridges and towers over the void; `docs/REDTEAM.md`) | Scaffold, Tower, FastPlace, PacketOrder, Prediction, Sprint, GroundSpoof, Timer, NoSlow, Jump | 5 minutes each. legit: ninja, speed and telly bridges, a tower; scaffolds with silent rotations, a motion tower; places ahead of the player (`expand`) or into air (`airPlace`), FastPlace (`clickDelay`). With `scans` the trace names the boxes the platform read, as a click on air needs |
| `MiningSimulation` (a 1.8.9 client that digs the inside of a closed stone room: `PlayerControllerMP`'s START, FINISH and ABORT, the 5-tick pause, blocks that come back) | Nuker, AutoMine, Interact, FastBreak, AutoTool, BadPackets, PacketOrder | legit: by hand at 40 and 150 ms; Nuker that names a fixed face, packet mine with instant rebreak |
| `PathBotSimulation` (software that walks from block to block and digs, its yaw worked out again every tick) | AutoMine | the bot with a random offset on its yaw and without |
| `MovementSimulation` (1.8.9 movement over a world the trace holds every cell of; `docs/checks/prediction.md`) | the walk: NoSlow, Timer; the duel: KnockbackDelay, Timer | legit: a walk and a duel (a hit every 14-25 ticks), 5 minutes each; two timers on the knockback |

`NetworkSimulation.Config.timerSpeed` (added for the simulator) runs the client's ticks every `50 / timerSpeed` ms.

Knobs added for the Reach/Backtrack review (2026-12-20, used by the red team and `BacktrackWindowSimulationTest`, no
pattern of their own yet):

- The clicks of a frame are all in its first tick (2026-12-22, `clickTicks`), as LWJGL reads the mouse once per frame:
  the ticks a frame catches up after a hitch or at a low frame rate have none of their own.
- `NetworkSimulation.Config.mobType`: the target is a mob of that `S0F` type instead of a player.
- `NetworkSimulation.Config.fillerAttackMs`: a `C02` on an id the server never spawned whenever the client has sent no
  attack for that long (keeps every second "fighting").
- `VanillaCombatSimulation.Config.ackHoldMs` (from `ackHoldFromTick`) with `smartReach`: the client holds only its
  transaction answers, sees everything at once and attacks up to `reach` only where a client lagging by the hold would
  still hit (the ack-only Backtrack/Reach design).
- `NetworkSimulation.Config.twinTarget`: a second player stands and moves exactly where the target does, and every
  other attack names it (two opponents hit in turn, for BacktrackF's per-target move chain).
- `NetworkSimulation.Config.socket` (`SimSocket`): the connection under the session as the server's kernel knows it, read
  and reported as the plugin does (`ConnectionEvents.socketSample`): which transactions the client's machine has
  acknowledged, whether a segment of the client's had to wait, and Linux's bound of the round trip. `acksPass` is the
  worst line for BlinkG: every packet acknowledged at once, past anything that waits on the way up.
- `NetworkSimulation.Config.blinkHoldsIncoming`: a Blink holds the server's packets too (a Blink both ways, a lag switch);
  `blinkInFights` starts one only while fighting, `cheatMinMs` draws each one's length, and `blinkMixMs` makes two of
  three that much shorter.
- `respawnEveryTicks` / `teleportEveryTicks` with `eventHoldMs` and `holdReach`: the target is respawned (destroy +
  spawn) or the attacker teleported, and the client holds the answers (transactions or `C06`) after it for
  `eventHoldMs`, attacking up to `holdReach` meanwhile.

Findings from the first run (2026-12-08):

- `sim-legit-net-300ms-loss`: BacktrackE refuses 5 legit hits (300 ms line, jitter 40, 1 % loss). Documented in
  `docs/checks/backtrack-fakelag.md` (a lost segment on a slow line holds beyond any window that still catches
  Backtrack); allowed as `known`, held at 5 by the baseline.
- `sim-blink-600`: Blink that holds own packets (keep-alive answers pass) for 0.6 s every 4 s while standing still
  raised no Blink check. 1 s and 2 s are caught (BlinkF, BlinkE). Fixed the same day: BlinkD judges stalls of
  500 ms+ without the back-to-back chain (60 s window), now 23; `sim-blink-600-every-8s` added (6).
- 2026-12-19: the simulator's Blink sent the keep-alive answers it let through *behind* the held packets, so every
  `sim-blink-*` was in fact a blink that holds everything. `blinkHoldsKeepAlives` now chooses: on (all held), the four
  `sim-blink-600/1000/2000` scenarios keep their meaning and counts; off the answers go on the wire ahead of the
  held packets, `sim-blink-keepalives-300` (0.3 s every 4 s) is caught by BlinkB 28 (before the fix nothing).

## Bypass modes of open-source clients (2026-12-08)

`sim-bypass-*`: the 1.8.9-relevant combat/lag modules of LiquidBounce nextgen and FDPClient (both GPL-3.0; read as
research, no code taken), with their default settings unless the name says otherwise. `NetworkSimulation.Cheat` got
the matching behaviour (`SMART_BACKTRACK`, `RANDOM_FAKELAG`, `PINGSPOOF`, `PINGSPOOF_KEEPALIVE`, `TIMER_PULSE`,
`TICKBASE_CHARGE`, `TICKBASE_PAST`, `TICKBASE_FUTURE`, `TIMER_RANGE`) and `Clicker.LOGNORMAL`; their random draws use
their own generator, so the older scenarios replay unchanged. NetworkSimulation's scope now also counts TickBase.

| Pattern | Module (defaults) | Caught by (violations / confirmed, 2 min, 20 ms line) |
|---|---|---|
| `smart-backtrack` | Backtrack: 100-150 ms after own hits, chance 50 %, flush when the target would show closer | BacktrackA 159/158 |
| `smart-backtrack-always` | same, chance 100 % | BacktrackA 202/201 |
| `smart-backtrack-80ms` | same on an 80 ms line | BacktrackF 5 (nothing before 2026-12-15) |
| `smart-backtrack-150ms` | same on a 150 ms line, jitter 25 | BacktrackF 3 |
| `random-fakelag` | FakeLag: 300-600 ms holds, flush + 250 ms pause on own hits, answers held too | FakeLagA 12/11 (0-7 on other seeds; nothing at 80 ms); from 2026-12-19 also FakeLagD 6, at any floor |
| `lagrange-hold`, `-sleep`, `-sleep-150ms` (2026-12-22) | LagRange (`LAG_RANGE`): own packets held on an 80 ms line, or the whole client asleep (`lagRangeFreezes`), 140-300 ms while the target walks up, let go in the tick that shows it in reach, 300 s with seven fights | FakeLagD 19 / 17 / 14 (3 / 0 / 0 before) |
| `lagrange-aura` (2026-12-22) | The same with an aura that hits in that tick (`lagRangeHits`), behind the first tick of its frame | FakeLagD 55 (0 before) |
| `legit-net-strafing-stalls` (2026-12-22) | The same fights with 2 % loss both ways and a frame of 110-300 ms every ten seconds | 0 |
| `pingspoof-500` | PingSpoof: keep-alives and transactions held 500 ms | HitboxA 310/309 (hits on positions the server thinks the client has not seen) |
| `pingspoof-keepalive-500` | PingSpoof PingOnly | PingSpoofA 478/477 |
| `transaction-delay-100`, `-60-tick` (2026-12-19) | Only `C0F` held 100 ms (timer) / 60 ms (released in the cheat's tick), keep-alives pass | PingSpoofG 22 each |
| `legit-tabbed-out-20fps`, `-10fps-wifi` (2026-12-19) | Tabbed out with an unfocused FPS cap: frames on a fixed schedule (`steadyFrames`), locked to the server's ticks | 0 (PingSpoofG flagged this live before) |
| `legit-net-fights-12fps`, `-stutter` (2026-12-22) | The frame rate falls to 12 fps, or six frames a second take 50-100 ms, only while fighting (`fightFps`, `longFramesPerSecond`) | 0 (BacktrackA flagged both before #131) |
| `legit-net-fights-heavy-ticks` (2026-12-22) | The 12 fps fights on a PC that works 20 ms on every tick (`tickCostMs`): two ticks of a frame arrive 20 ms apart | 0 (BacktrackA flagged it before) |
| `legit-net-tcp-loss`, `-proxy` (2026-12-22) | 2 % loss sent again as TCP does (`Link.tcp`), and 1 % behind a proxy that sends each tick as one packet (`Link.oneSegment`) | 0 (BacktrackA flagged the proxy line before) |
| `legit-tabbed-out-4fps-lan` (2026-12-19) | The same at 4 fps on a LAN: most answers wait over 60 ms for their frame | 0 (FakeLagB flagged it before) |
| `legit-net-knockback`, `-bad` (2026-12-20) | `knockbackMoves`: every `S12` (0.375 up) moves the client the next tick and it falls back to y 64, as 1.8.9 does; `-bad` on a 150 ms line, jitter 40, 3 % loss, Wi-Fi bursts, 15 fps; also as 1.7 | 0 |
| `pingspoof-94-knockback`, `transaction-delay-30-knockback` (2026-12-20) | PingSpoof (both answers) held 94 ms / only `C0F` held 30 ms, with knockback moves | PingSpoofH 91 / 23 |
| `timer-pulse`, `-balanced`, `-mild` | Timer Pulse 0.5x/2x (also balanced 20/40 ticks), closet 0.9x/1.1x | TimerA + TimerB on all three |
| `tickbase-charge` | TickBase "Timer": 0.9x out of reach up to 3 ticks, spent at 5x | TimerA 12/10 |
| `tickbase-past` | TickBase Past, 4 ticks | TickBaseA 51/50 |
| `tickbase-future` | TickBase Future, 4 ticks | TimerA 162/161 |
| `tickbase-past-2`, `-future-2` (2026-12-15) | TickBase Past/Future, 2 ticks | TickBaseB 25, TimerA 51 |
| `tickbase-past-1`, `-future-1` (2026-12-15) | TickBase Past/Future, 1 tick | **nothing** |
| `tickbase-past-150ms` (2026-12-22) | TickBase Past, 3 ticks, on a 150 ms line | TickBaseB 55 (nothing before) |
| `tickbase-part` (2026-12-22) | TickBase Past, 7 ticks skipped and 3 made up (`tickShiftLost` 4), on an 80 ms line | TickBaseA 52 (nothing before) |
| `tickbase-spread` (2026-12-22) | TickBase Past, 3 ticks made up at 3x over several frames (`tickShiftCatchUp`), on a 150 ms line | TickBaseB 55 (nothing before) |
| `timerrange` | TimerRange Modern: 2 normal, 3 at 0.45x, 5 at 1.5x every 30-60 ticks | TimerB 14/13 |
| `autoclicker-lognormal` | Clicker "Human": log-normal intervals around 11-14 CPS | **nothing** |
| `reach-3.1` | closet reach 3.1 | ReachA 10/9, HitboxB 25/24 |

Swept further (3 seeds each, not in the baseline): smart Backtrack at 30-60 / 50-80 / 80-120 ms is caught by
BacktrackA at 20 ms; TickBase Past 3 ticks (TickBaseA) and Future 2-3 ticks (TimerA) are caught; Timer pulses
0.95x/1.05x and 0.8x/1.25x are caught by TimerA.

The automatic red team (`docs/REDTEAM.md`) searches these generators' cheat settings for the strongest one no check
flags; its baseline guards against a check getting weaker.

## Player-automation modules (2026-12-22)

`sim-*` from `AutomationSimulation`, part of the coverage map of public open-source clients' modules
(`docs/research/cheat-modules.md`, issue #267). Each module runs with the defaults its clients document; the legit
patterns do the same by hand (reaction 250-700 ms, turns over several ticks, real eating, drawing and respawn times).
Every legit pattern is clean in every check family, also over a sweep of 162 legit runs (9 activities, 20/150/300 ms
with a third of that as jitter, 30 and 144 fps, 3 seeds; not in the baseline) and of 36 more for the chest and for
fishing with baits.

| Pattern | Module (defaults) | Caught by (violations, 3-10 min, 40 ms line) |
|---|---|---|
| `autopot` | AutoPot: below 15 health every 500 ms, switch, one tick at pitch 90 (server-side), throw and switch back after that tick's flying packet | AutoPotB 70, PacketOrderC 70, BadPacketsK 68, AutoPotD 18, AutoPotC 4 |
| `autopot-spread` | AutoPot over three ticks with a visible look down, in the first tick the health is low | AutoPotC 3 (the reflex share, over the long-term profile) |
| `autosoup` | AutoSoup: switch, eat, drop the bowl, switch back in one tick | PacketOrderC 75, PacketOrderD 75, AutoPotC 4 |
| `refill-no-open` | Refill/AutoArmor/InvManager without opening the inventory, a shift-click every 100 ms | RefillA 12, RefillC 1 |
| `refill-simulated` | the same with "simulate inventory": open, click and close in one tick | RefillB 69 |
| `cheststealer` | ChestStealer: the first click in the first tick the window is seen, then one every 150-200 ms | ChestStealerA 35 |
| `cheststealer-instant` | ChestStealer with delay 0: every item in the first tick | ChestStealerA 43, ChestStealerB 38, ChestStealerC 6 |
| `cheststealer-slow` | ChestStealer that starts like a hand, then a slot every 150-200 ms, in order | ChestStealerD 28 |
| `cheststealer-slow-shuffled` | the same every 200-250 ms, in any order | ChestStealerD 13 |
| `refill-slow` | Refill that opens the inventory, starts like a hand, then a potion every 150-200 ms | RefillC 17 |
| `autopot-held` | AutoPot whose silent look down lasts three ticks | AutoPotD 51 |
| `fastuse-instant`, `-ncp` | FastUse Instant (35 flying packets and the release in the use tick), NCP (20 after 14 ticks) | TimerA 450 / 235, BadPacketsE 26 / 12 |
| `fastuse-timer` | FastUse with the game timer at 1.22x while eating | TimerA 64 |
| `regen-100`, `-10` | Regen: 100 / 10 extra flying packets per tick while health is below 18 | TimerA, BadPacketsE |
| `fastbow` | FastBow: use, 20 look packets and release every tick the bow is held | TimerA, BadPacketsD/E/I, AutoBlockA |
| `bowaimbot-silent` | BowAimbot, silent: the tick before the release looks 30-60 degrees away | FastBowB 21 |
| `autofish` | AutoFish: reels in the tick after the bite, casts again 500 ms later | AutoFishA 44 |
| `autofish-baits` | the same with the plugin's silent baits (2-5 s after a cast, at most every 20-40 s) | AutoFishA 39, AutoFishB 15 |
| `perfect-horse-jump` | PerfectHorseJump: full jump power whatever the key | HorseJumpA 61 |
| `norotate` | NoRotate: teleports answered with the own rotation | BadPacketsJ 16 |
| `derp` | Derp, headless and spinning, toggled on 20 s of every 60 s | BadPacketsC 2000 |
| `disabler-sprint` | Disabler, sprint mode: `C0B START_SPRINTING` every tick (1 min) | WTapB 1198 |
| `disabler-sprint-toggle`, `-sneak` | Disabler: STOP and START sprinting / START and STOP sneaking every tick | BadPacketsF 1199 each |
| `disabler-abilities` | Disabler: `C13` flying every tick without flight (the join's `S39` says survival) | BadPacketsO 1199 |
| `disabler-vehicle` | Disabler, vehicle/input mode: `C0C` every tick without riding | BadPacketsR 1199 |
| `disabler-place` | Disabler, place mode: an item use at the own block every tick | BadPacketsT 1199 |
| `disabler-dig` | Disabler, digging mode: `C07 ABORT` every tick with no dig started | BadPacketsX 1198 |
| `potionsaver` | PotionSaver: no movement packets 15 s of every 30 s | BadPacketsY |
| `freecam-cancel` | Freecam that cancels movement packets 45 s of every 90 s | BadPacketsY |
| `invmove` | InventoryMove: walks on with the inventory open (5 min, the legit walker releases its keys) | InventoryWalkA 278 |
| `invmove-rotate` | the same, also turning with the arrow keys while it is open | InventoryWalkA 273, InventoryWalkB 233 |
| `invmanager-silent` | InvManager/AutoArmor while walking, open inventory on: `C16`, 1-3 clicks and `C0D` inside one tick | RefillB 93 |
| `invmanager-no-open` | the same with open inventory off: 1-3 clicks, no `C16` and no `C0D` | RefillA 102, InventoryWalkA 286, InventoryWalkB 22 |
| `antifireball` | AntiFireball: hits large fireballs within 4.5 blocks, silent rotation | AntiFireballA 62 |
| `antifireball-no-rotate` | the same with rotations off | AntiFireballA 67 |
| `antifireball-small` | the same against a blaze's small fireballs | AntiFireballB 63 |
| `sim19-antifireball-*` | the three on 1.12.2, 1.21.1, 1.21.4 and 1.21.11 clients (each release's fireball flight, idle ticks not sent) | AntiFireballA or B |
| `sim19-crystalaura` | CrystalAura, 1.21.11: places and hits on four blocks around it as soon as it can | CrystalAuraA 260, also AutoClickerA, AutoClickerD, AutoClickerE, AutoClickerI, AutoClickerJ, BadPacketsV, FastPlaceA, InteractF, KillAuraG, TriggerBotA |
| `sim19-crystalaura-random-delay` | the same with a random extra tick before each hit and each place | CrystalAuraA 1251, also BadPacketsV, InteractF, KillAuraG |
| `sim19-crystalaura-1.12` | the same aura on a 1.12 client, which skips idle ticks | CrystalAuraA 180, also AutoClickerD, AutoClickerH, AutoClickerI, BadPacketsV, FastPlaceA, InteractF, TriggerBotA |
| `sim19-crystal-triggerbot` | the hand places and aims, the module hits | CrystalAuraA 9, also TriggerBotA |
| `sim19-crystal-triggerbot-paced` | the same, at most one hit every 10 ticks | CrystalAuraA 22 |
| `sim19-crystalaura-slow` | CrystalAura with 4-12 ticks before each hit and each place, turns by whole mouse steps | CrystalAuraA 755, also BadPacketsV, InteractF, KillAuraG |
| `sim19-crystalaura-no-rotations` | CrystalAura that never turns: the hand aims, the module clicks the middle of the block 4-12 ticks later | InteractF 277 |
| `sim19-crystalaura-offhand` | CrystalAura that sends the off hand's click alone, 3-6 ticks before each hit and each place, one degree off | InteractF 1615, also AutoClickerJ, BadPacketsV, KillAuraG |
| `sim19-crystalaura-inexact` | CrystalAura with 3-6 ticks before each hit and each place, one degree off | KillAuraG 243, also BadPacketsV |
| `sim19-anchoraura` | AnchorAura: places, charges and sets off a tick apart | AnchorAuraA 288 |
| `sim19-anchoraura-random-delay` | the same with 0-2 ticks between the clicks | AnchorAuraA 303, also PacketOrderC |
| `sim19-anchoraura-slow` | the same with 3 ticks between the clicks, always | AnchorAuraA 33 |
| `sim19-anchoraura-ready` | the same with 3-9 ticks between the clicks, drawn anew; the next item is in the hand the tick after each click | AnchorAuraA 69 |
| `sim19-anchor-macro` | the hand clicks 9 times a second, a macro changes the slot after each click | AnchorAuraA 72 |
| `sim19-autototem` | AutoTotem: swap key in the tick that saw the pop | AutoTotemA 81 |
| `sim19-autototem-random-delay` | the same 0-2 ticks later, on 1.20 | AutoTotemA 36 |
| `sim19-autototem-slow` | clicks the totem into the off-hand slot 4 ticks later, always | AutoTotemA 325, also InventoryWalkB, RefillB |
| `sim19-autototem-hotbar` | AutoDoubleHand: takes a totem from the hotbar 0-1 ticks after the pop | AutoTotemA 49 |
| `sim19-autototem-inventory` | clicks the totem into the off-hand slot at a delay drawn anew, without the inventory's screen, walking | AutoTotemA 269, RefillA 272 |
| `sim19-mace-macro` | the sword again 3 ticks after every hit with the mace | AutoToolC 16 |
| `sim19-mace-macro-next-tick` | the same in the next tick, three slots away, on 1.21 | AutoToolC 47 |
| `sim19-attribute-swap` | every hit with the weapon beside the sword, back in the next tick | AutoToolC 19 |
| `sim19-stun-slam-macro` | axe, mace and sword 2 ticks apart | AutoToolC 16 |
| `sim19-mace-macro-same-tick` | mace, hit and sword in one tick | PacketOrderC 600 |
| `sim19-stun-slam-same-tick` | axe, hit, mace, hit and sword in one tick, on 1.21 | PacketOrderC 591 |
| `sim19-mace-kill` | a fall of 22 blocks made up in the tick of every hit with the mace | PacketOrderF 4214, TimerA 4201, BadPacketsK 602 |
| `sim19-mace-kill-tick-ends` | the same, each packet with a tick end of its own | TimerA 4340 |
| `sim19-mace-kill-1.21` | the same on 1.21, which sends no tick ends, standing still | TimerA 963 |

AutoFishB's bait is a `serverFishSignal` record (`FISH_BAIT`); `CorpusTest` calls `baitSent` on it as `FishBaitService` does, judging the invisible variants only (silent, move).
`InventoryChecks` (InventoryWalkA-C) runs in `CorpusTest` and the simulator from 2026-12-22; it moved no flag on the
corpus, the archive or any other pattern. The legit walker (`legit-inventory-walk`, also at 150 ms with jitter 50 and
144 fps) walks a flat lane with the 1.8.9 ground physics and releases its keys in the tick it opens the inventory.
Modules that need the movement engine (AntiHunger, KeepSprint) or the world (place and dig modules) are profiled in
`RedTeam` and the build simulations, not here; the coverage map lists which ones still have no profile.

## Profiles for rules no profile made fire (2026-12-22)

Measured before the checks are merged into fewer ones (#395): 24 rules had never fired on a trace, a synthetic pattern or
a red team attack. 32 patterns cover them now:

- `sim-aura-*` (`KillAuraSimulation`): attacks without a swing or after the flying packet, sprint packets around the
  hit, two targets in one tick, camera locks, silent aim and switch auras. The hand is the simulation's default one, so
  only the checks in `AURA_SCOPE` are judged.
- The rest (`AutomationSimulation.Module`): disablers, hits with the inventory open, while dead or on a removed player,
  AutoBlock per tick, ignored teleports, sprinting while blocking, digs without a swing, mixed window clicks, AutoTool,
  AutoWeapon and crashers.

- `TimingScenarios`: attacks only one rule sees, which looked redundant until they had a row: `sim-kbdelay-15`
  (KnockbackDelayB), `sim-kbdelay-frozen-250` (KnockbackDelayE), `sim-criticals-timer-0.8` (CriticalsC),
  `sim-velocity-attack-reduce` (VelocityG); each model of `TimingScenarios` also runs as a legit player (`sim-legit-knockback`,
  `-jump-hits`, `-knockback-hits`). A new check needs a pattern here for each attack it is there for.

What one check adds: `./gradlew :replay:consolidation` writes which checks fire, confirm and come first for every trace
and red team attack to `replay/build/consolidation/`. `-Dchecks.off=<ids>` runs it, or `:replay:redTeam`, without
those checks.

## Rules that fewer than three tests made fail (2026-12-22)

Counted for #238 over the core and replay suites: the tests in which a rule failed (without the harnesses that run
everything at once) plus the synthetic and recorded cheats it flags here. 37 rules had fewer than three. 33 have at
least three now; the other four (AimB, FastBowA, StepA, StepB) are gone (`docs/checks/removed.md`).

`CoverageScenarios`: 29 cheats and, for each kind of action, a player who does the same by hand (13 patterns, no flag).

| Pattern | What it does | Caught by (violations) |
|---|---|---|
| `invmove-sprint`, `-150ms` | InventoryMove while sprinting, own inventory and a server's menu | InventoryWalkD 90 / 91, InventoryWalkA 66 / 67 |
| `aura-lets-go-late` | KillAura that hits on for 2 s after its target left the client's world | BadPacketsU 117 |
| `autosoup-while-dead` | AutoSoup that eats on the death screen | BadPacketsN 36, PacketOrderC/D |
| `fly-toggled` | Fly switched on and off without flight allowed | BadPacketsO 24 |
| `disabler-input` | Disabler, input mode: a second `C0C` with the largest float | BadPacketsP 3599 |
| `spectator-teleport` | SpectatorTeleport in survival | BadPacketsW 25 |
| `crasher-far` | positions far outside the world | CrasherD 120 |
| `invmanager-compact` | a gathering double click and a shift-click in one tick | PacketOrderE 21 |
| `antifireball-small-no-rotate` | AntiFireball without rotations against a blaze | AntiFireballB 65 |
| `constant-delay-200-status-ping` | own packets delayed from the start; the server list measured less | PingSpoofE 5 |
| `constant-delay-100-join-ping`, `pingspoof-150-join-ping` | the same against the ping of the join | PingSpoofF 5 each |
| `knockback-timer-0.73`, `-0.8` | a slower timer right after each hit, then caught up | KnockbackDelayD 180 / 144 |
| `scaffold-expand-3`, `-6`, `-6-keepy` | places up to 3 or 6 blocks ahead | ScaffoldA 2010 / 2375 / 2159, ScaffoldC - / 1622 / 2137 |
| `scaffold-airplace`, `-expand` | clicks the empty cell | ScaffoldF 1716 / 2084 |
| `fastplace-delay-3` | the held button clicks every 3rd tick | FastPlaceC 1978 |
| `hitselect-first-hit`, `-150ms` | no click until the opponent's hit, 10 minutes | HitSelectB 9 / 9 |
| `hitselect-swing-only`, `-150ms` | the hits of the damage pause taken away, their swings sent, 3 minutes | HitSelectC 15 / 13 |
| `blink-block` | holds its packets while it blocks | BlockHitA 22, BlinkD/F |
| `autoblock-hurt-time-50ms`, `-150ms` | blocks as many ticks after every hit it takes | BlockHitB 15 / 4 |
| `aura-three-targets-200ms` | switch aura over three players, a hit every 4 ticks | KillAuraM 280 |
| `nuker-face-down`, `-up` | Nuker that names the bottom or the top of every block | InteractE 449 / 506, AutoMineB 419 |
| `packetmine-rebreak` | a FINISH at the hole every 10 ticks | NukerB 521, BadPacketsX 597 |
| `automine-scanner`, `-rounded` | mining bot with vanilla's timing and faces that turns to the nearest block's exact middle, or to it in whole mouse steps; with AutoMineA's baits | AutoMineA 3 / 5, AutoMineB 418 / 168 |
| `automine-route` | macro: the button held down, a quarter turn every 2-3 s | AutoMineC 116 |
| `path-bot`, `-exact` | software that walks from block to block and digs, with a random offset on its yaw every tick and without | AutoMineD 60 / 28, AutoMineE 0 / 105 |

What a pattern cannot carry is a unit test: `MovementRulesTest` (the families that follow PredictionA's engine:
KillAuraH, mini jumps, FastLadderA, PhaseD, each next to a legit control), and in the core's `ClientChecksTest`
(ClientB/C/F/H), `CrasherChecksTest` (CrasherE), `PingSpoofChecksTest` (PingSpoofC/D) and `LagChecksTest` (BlinkG).

Replays now hear what the plugin hears. `CorpusTest.run` wires the checks by hand and had left AutoBlock, AutoPot,
AutoTool, BadPackets and InventoryWalk off listener lists they implement: the corpus, the red team and the Grim
benchmark judged less than a server does. Fixed without a new flag on a legit trace; `ReplayWiringTest` fails when a
check class misses a list again.

## Adding a pattern

Add it to `SimScenarios.all()` with a fixed seed, a label (`legit`, `cheat`, `pending`), the checks that must raise
(`-` for none) and, for a legit pattern with a documented false positive, `known`. Then rewrite the baseline.
