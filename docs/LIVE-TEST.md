# Live test

A real PaperSpigot 1.8.8 server (build 445, Java 8) with PacketEvents 2.14.0 and the plugin, played by scripted 1.8.9
bots over protocol 47. Module `live-test/`. Runs as its own CI job (`Live-test (rigtig server)`) on every push and PR.

```
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.java=/path/to/java8/bin/java          # 26 bots, 60 s
LIVE_TEST=1 ./gradlew :live-test:test -Dlive.scenario=perf -Dlive.java=...          # B4: platform CPU
```

The physics oracle (`./gradlew :live-test:oracleTest`, `docs/PHYSICS-ORACLE.md`) lives in the same module (source set
`oracle`) and the same CI job, but needs no server: it runs vanilla 1.8.8's movement code in the test JVM.

| Property | Default | Meaning |
|---|---|---|
| `live.java` / env `LIVE_JAVA` | the test JVM | Java that runs the server (1.8.8 needs Java 8) |
| `live.cache` | `live-test/build/live/cache` | Paper jar, its patched jar, PacketEvents (sha256 checked) |
| `live.seconds` | 60 | play time of the main scenario |
| `live.only` | all | comma list of bot names (a cheat bot and its dummy) |
| `live.fps` | 60 | bot frame rate |
| `live.perf.bots`, `live.perf.seconds` | 40, 30 | perf scenario: bots (fighter/target pairs 16 blocks apart), measured window |
| `live.perf.baseline` | true | perf scenario: `false` skips the plain-Paper run (when profiling the plugin) |
| `live.serverArgs` | none | extra JVM options for the server, e.g. `-XX:StartFlightRecording=...` |

Output in `live-test/build/live/`: `live-test-report.md` (table per bot, problems, violations.log), `live-perf-report.md`,
`server/console.log`, `server/plugins/AntiCheat189/` (violations.log, a trace per bot). CI uploads them as artifact
`live-test-build<run>` and puts both reports in the build summary.

## Bots (`Bot`)

One thread per bot runs the 1.8.9 frame loop (`Minecraft.runGameLoop`): scheduled packets at the frame start, then
ticks from a 20 Hz timer (no catch-up after a 1 s freeze), mouse turns applied per frame as whole mouse counts through
`setAngles`. Each tick follows `Minecraft.runTick`: held item sync, pick (block ray 4.5, entity ray 3.0 with the
previous tick's yaw), attack/use clicks (`leftClickCounter`, `rightClickDelayTimer`), `onLivingUpdate` sprint rules,
core `PlayerPhysics` for the move, then `onUpdateWalkingPlayer` (C03-C06 rules, C0B before the flying). Knockback,
S08 (answered with C06 at once), S32 (C0F), keep-alive on the network thread, chunks and block changes for collision,
other players' 3-step interpolation. Packets that arrived in one socket read are handed to the frame together (as
Netty fires them). Bots join with Resistance 255 so fights never end.

Like the client, a bot ticks from `JoinGame` on, also while the terrain downloads: `JoinGame` and `Respawn` give a new
player at 8.5, 65, 8.5 with rotation 0/0, which falls 0.098 a tick in an unloaded chunk. The script starts once the
bot's chunk is loaded. A dead bot keeps ticking until its death time reaches 20 and respawns after 1.5-3 s.

The server runs a helper plugin (`live-test/src/helper`, `LiveHelper`): it teleports every joining player to a spawn
at `LOWEST` priority of `PlayerJoinEvent` (like a spawn plugin, before the join's own `S08`), holds the join 150 ms
(`live.join.delay`) and sets the respawn location.

## Scenario (`LiveServerTest`)

| Bot | Script | Must |
|---|---|---|
| LegitFighter, LegitTarget | `Fighter` (reaction delay, aim point, W-tap, log-normal clicks) vs. a `Walker` | 0 flags, 10+ hits |
| LegitWalker | `Walker`: sprint, jumps, sneak, inventory open/close | 0 flags |
| LegitBuilder | `Builder`: towers dirt 3-5 high, clicks once the aim has settled | 0 flags, 5+ blocks |
| LegitChest | `ChestUser`: opens a full chest, shift-clicks stacks out | 0 flags, 2+ stacks |
| LegitTabbedOut20, LegitTabbedOut10 | no input, frames capped to a steady 20 / 10 fps (unfocused FPS limit, `Bot.steadyFrames`): locked to the server's ticks | 0 flags (PingSpoofG flagged this live before 2026-12-19, FakeLagB at 10 fps in run 801) |
| CheatReach | reach 3.4-3.75 | ReachA/B or Hitbox |
| CheatKeepSprint | no sprint stop or ×0.6 on hits | KeepSprintA/B |
| CheatVelocity | ignores own S12 (hit by VeloHitter) | VelocityA-D/F |
| CheatAura | swings at two players at once | KillAuraA/B, HitboxA |
| CheatTimer | timer 1.05 | TimerA-C |
| CheatNoSlow | blocks with a sword while sprinting at full speed | NoSlowA/B, PredictionA |
| CheatBlink | holds every packet 2.5 s out of 6 | Blink/FakeLag |
| CheatFly | hovers after jumps | FlyA/B, PredictionA, GroundSpoof |
| CheatPhase | HClip through a 1-block wall | PhaseA/B, PredictionA |
| CheatAirPlace | C08 against an air block | ScaffoldF |
| CheatScaffold | walks backwards placing under itself, no rotation | ScaffoldA-C/E |
| CheatPingSpoof | answers transactions 100 ms late (`Bot.transactionDelayNanos`), keep-alives at once | PingSpoofG |
| CheatSlotClick | every 2 s a window click on slot 60 of its own 45-slot inventory (`Bot.rawWindowClick`); the server log must show no `Error executing task` | CrasherB |
| LegitRejoin | `Dummy`, disconnects and joins again at 20 s and 40 s | 0 flags, 2+ rejoins |
| LegitRespawn | `Dummy`, killed at 10 s and 30 s | 0 flags, 2+ respawns |

Dummies (ReachDummy, SprintDummy, VeloHitter, AuraDummyA/B) are legit and must stay at 0 too. A creeping phase (0.05 a
tick into the wall) is no test: vanilla's own check already pulls any box deeper than 0.0625 back.

The test fails on a legit flag, a cheat not caught, too little activity, a lost connection, or a plugin exception in
the server log. Flags on legit bots that do not fail it (listed under "Flag på legit-bots, der ikke fejler testen"):
`KNOWN` in `LiveServerTest`, false flags open in their own task (remove the entry when the fix is merged), and the
statistical checks on human input (Aim, AutoClicker, ScaffoldE, CombatScoreA): a scripted bot is not a human, so those are
measured on real traces in the corpus. ScaffoldE logs every click on the same 1/16 cell as the last one after the aim
moved; with the Builder's random aim point that is about 1 in 64 clicks, so a run of 45-60 blocks has one about every
second time (confirmation needs five in a row). CombatScoreA counts with them: it adds the same kind of measurements
(aim spread, clicks, accuracy) and other checks' near misses, and those checks fail the run under their own ID. The
VeloHitter's fixed 0.6 deg turns give AimD on some runs, and with them CombatScoreA.

### Found by the live test (2026-12-19)

- KnockbackDelayB on legit bots with 21 players: transaction v is the tick-start one, the own S12 comes from the
  tracker later in the tick, so on a busy server a 60 FPS client answers v and v+1 in different frames (onset 10-14 ms
  on 40-50 % of knockbacks). 0 with 2 players. Fixed in #328 (a transaction right before the own S12).
- BadPacketsM at join with a spawn plugin (two `S08` to the same place in one server tick, answered with the same
  `C06`), and BadPacketsD/L when the session missed the spawn plugin's `S08` (it starts in `PlayerJoinEvent`):
  `docs/checks/badpackets.md`. AutoRespawnA on a bot that sent no flying packets while dead (a bot bug).

## Platform CPU (`LivePerfTest`, B4)

The same load (40 bots fighting in pairs, most within tracking range of each other) on plain Paper and on Paper +
PacketEvents + plugin; server CPU per thread group from `/proc/<pid>/task` over the window, `/ac perf` and
`/ac perf detail` from the same window, and the main thread's measured extra next to what `/ac perf` shows. See
`docs/PERFORMANCE.md`.

Profiling the server: async-profiler (`asprof -d 28 -e itimer -i 1ms -t -o collapsed -f out.txt <pid>`) attached once
`Perf measurement reset.` is in `perf-on/console.log`, or a flight recording through `live.serverArgs`.
