# Automatic red team (hole map)

`RedTeamTest` (`replay/src/test/java/.../replay/RedTeam.java`) searches each cheat's settings against the simulator for
the strongest setting no check flags. The result per cheat is a hole: the largest advantage that passes every check
its generator models, the setting that reaches it, and what catches the next step up. Instead of waiting for someone
to find a bypass, the red team finds it first and says how much advantage is left.

```
./gradlew :replay:redTeam                                  # all attacks
./gradlew :replay:redTeam -Dredteam.match='fakelag.*'      # some of them
./gradlew :replay:redTeam -Dredteam.update=true            # rewrite the baseline after an intended change
```

Output: `replay/build/redteam/hulkort.md` (table, Danish) and `holes.tsv`. CI runs it as its own job and appends the
table to the job summary; a PR that touches neither `geometry`, `core`, `replay` nor the build files skips it
(`.github/scripts/heavy-needed.sh`, also for JMH-budget), `main` never does.

The attacks are searched side by side, one per core (`-Dredteam.threads=<n>`). Each search depends only on its own attack
(seeds and random come from the id), so the hole map is the same for any number of threads.

## How it searches

- **Generators** (core `testFixtures`, same as `SimulatorTest`): `BridgeSimulation` (scaffold, tower, eagle; see
  below), `VanillaCombatSimulation` (reach, hitbox; the `via-*` attacks are 1.12.2, 1.21.1 and 1.21.11 clients, judged
  by the checks and geometry a 1.9+ client gets, `ModernClientReplay`; `via-aura-*` are `KillAuraSimulation`'s),
  `NetworkSimulation` (timer, TickBase, backtrack, FakeLag, Blink, PingSpoof, clickers), `KillAuraSimulation` (aim
  smoothing, moved from the core tests to `testFixtures`; `disorderShare`: the share of the hits an aura puts out of the
  vanilla packet order), `AuraSimulation` (one to four strafing opponents, a hand with a bell-shaped speed, 2026-12-22),
  `MovementSimulation` (velocity). New knobs, all defaulting
  to the old behaviour (the simulator baseline is unchanged): `VanillaCombatSimulation.hitboxExpand`,
  `hitboxTop` with `aimHeight` (a box grown upwards only) and `farHitChance`, `NetworkSimulation.clickSigma` and `holds()` (what a lag cheat actually held),
  `KillAuraSimulation.Aura.SMOOTH` (`smoothMin`/`smoothMax`/`smoothNoiseDeg`/`smoothMouseCounts`/`smoothFrames`), the clickers
  `NetworkSimulation.Clicker.HUMANIZED`, `PLAYBACK` (recorded hand clicks, `HandClicks`), `BUTTERFLY`, `DRAG`, `BURST`
  and `TICKS` (whole tick gaps, optional CPS limiter), `NetworkSimulation.groundShare` and `blockShare` (clicks that hit
  the ground, a tick of sword block after a click; 2026-12-22, #326), `NetworkSimulation.serverTickMs` / `serverStalls` / `serverCatchUp` (server lag),
  `fightFps` / `longFramesPerSecond` / `longFrameMaxMs` / `tickCostMs` (a client whose frame rate falls, that stutters,
  or that works long on every tick in fights), `Link.tcp` / `Link.oneSegment` (lost packets sent again as TCP does, one
  by one or a tick at a time) and `cheatOnTick` for Smart Backtrack too (2026-12-22, #131), the Backtracks
  `FLUSH_ON_HIT`, `SPLIT_BACKTRACK` and `PULSE_BACKTRACK` with `postTransaction` (the transaction after a tick's moves,
  2026-12-22, #336), `MovementSimulation.velocityHorizontal`
  / `velocityVertical`, and for the velocity duel (2026-12-20) `velocityChance` / `velocityGroundOnly` /
  `velocitySneakTap`, `kbHoldMs` / `kbHoldChance`, `jumpResetChance` / `jumpNoise`, `kbTimerSpeed` / `kbTimerTicks` /
  `kbTimerCatchUp`, `hitMin` / `hitRange` and `bracketKnockback` (a transaction right before and after each `S12`, as
  `OutboundBridge` writes them; without it VelocityE/I could place almost no knockback); the server's knockback
  (`kbHorizontal` / `kbVertical` / `kbVerticalLimit`, `kbFromFront`, `kbSprintShare`), burning (`fireEvery`: fire's
  `S12` with the server's own motion), a Punch bow shot at itself (`selfPunchEvery` / `selfPunchLevel`) and
  `velocityPhantomJump` (2026-12-20), `velocityAirOnly` and the delayed cut `velocityDelayTicks` / `velocityCutTicks`
  (2026-12-21: the knockback tick takes the whole knockback, the share is taken off the motion that many ticks later),
  and for modern anti-knockback modes (2026-12-22, #248) `txHoldMs` / `txHoldChance` (the knockback taken at once, the
  transaction answers after it held, then sent at once), `velocityTurn` (the motion turned towards the look in the
  delayed cut's ticks) and `velocityWhere` (the cut only in water or lava, on a ladder, in a web, next to a wall or
  under a ceiling). The simulated world records its stone border too.
- **Pass**: the setting's trace raises no violation in the attack's scope (the families its generator models, as in
  `SimScenarios`) on all 5 search seeds. The vanilla setting must pass first, otherwise the attack reports a false
  positive. 5 other seeds confirm the hole ("nye seeds rene"); a hole that holds on fewer of them is seed luck at the
  edge.
- **One parameter**: 8 steps from vanilla towards the strong end, then bisection between the last pass and the first
  catch down to the resolution.
- **Several parameters**: random samples over the box (budget/4), then a pattern search from the 3 strongest passing
  ones: single steps that raise the advantage, then such a step plus one lateral step (a clicker's spread, a FakeLag's
  recoil can make room for more), steps halved when nothing passes. Budget 150 evaluations per attack
  (`-Dredteam.budget`). Deterministic: same code, same holes.
- **Measured advantage** (FakeLag): the hits flush a FakeLag's buffer, so the setting overstates the hold. The
  advantage is the longest hold every seed actually reached (`NetworkSimulation.holds()`).
- **Floor** (aim, velocity): `KillAuraSimulation`'s hand is a model, and its vanilla profile already raises AimD/F/H/I
  a few times; a setting passes when no check raises more than 2 above the vanilla profile on the same seeds
  (summed). The vanilla `MovementSimulation` walk raises VelocityC once in 5 seeds (on main after #328),
  so velocity uses the same floor with 0 slack.
  PredictionA has no floor: any PredictionA flag on a vanilla setting is a false flag and fails the run. The `*-omit`
  attacks therefore leave positions out only with the cheat on (before 2026-12-22 the omission was in the vanilla
  setting too, and PredictionA's catches disappeared in the floor), and `position-omit` tries the omission alone.

## Baseline

`replay/src/test/resources/redteam/holes.tsv`. The run fails when a hole grows more than 5 % over it (a check got
weaker) or a vanilla setting is flagged. A hole that shrinks passes and shows in the table. After a check change that
moves a hole on purpose, rewrite it with `-Dredteam.update=true` and commit it with the change.

## Hole map, 2026-12-20 (after FakeLagD, AimL, AimM, KnockbackDelayD, the AutoClicker red team and the Reach/Backtrack and F/G reviews)

Ordered by how much is left. "Next step" is the smallest stronger setting the search saw caught.

| Cheat | Max advantage without a flag | Setting | Next step caught by |
|---|---|---|---|
| Blink that holds the keep-alive answers too (Slinky) | **456 ms** every 4.3 s (449 before 2026-12-20) | | BlinkD |
| Blink of changing length held both ways (Slinky Both), every 4 s, 20 / 150 ms line | **402 / 808 ms** on average (402 / 925 before 2026-12-22) | drawn from the 150 ms below the longest | BlinkD / BlinkF |
| Blink of changing length, every 4 s, 20 / 150 ms line | **410 / 543 ms** on average (512 / 918 before 2026-12-22) | same | BlinkF |
| Same, two of three 240 ms shorter | **446 / 594 ms** on average (446 / 984 before 2026-12-22) | same | BlinkF |
| Blink of changing length, every 20 s, 20 / 150 ms line | **504 / 629 ms** on average (598 / 1,879 before 2026-12-22) | same | BlinkF |
| Lag switch in fights (line held both ways every 1.5 s), 20 / 150 ms line | **90 / 160 ms** on average (67 / 168 before 2026-12-22, by a rule that also confirmed legit Wi-Fi pauses) | same | BacktrackE |
| FakeLag (random holds, pause after hits), 80 ms line | **253 ms hold** (516 before FakeLagD) | hold 534-681 ms, recoil 485 ms, 1 % held | FakeLagD |
| FakeLag, 20 ms line | **253 ms hold** (2 of 5 new seeds; 350 before FakeLagD) | hold 56-598 ms, recoil 314 ms, 2 % held | FakeLagD |
| Blink that lets the keep-alive answers through (Vape) | **171 ms** every 2 s (165 before 2026-12-20, 461 before the simulator fix) | | BlinkB |
| LagRange, the whole client asleep while the target walks into reach, 20 / 80 / 150 ms line (2026-12-22) | **72 / 72 / 99 ms hold** (161 / 1,000 / 1,000 before) | | FakeLagD |
| LagRange, own packets held while the target walks into reach, 20 / 80 / 150 ms line (2026-12-22) | **64 / 62 / 63 ms hold** (364 / 305 / 358 before) | | FakeLagD |
| Autoclicker in combos (on 2-10 s, off 0.5-6 s) | **12.5 CPS** (3 of 5 new seeds; 16.0 before issue #37, 17.4 before 2026-12-20) | 80 ms ± 10 %, on 2.25 s, off 6 s | AutoClickerE |
| Autoclicker drawing whole tick gaps like a hand (in the client) | **15.6 CPS** | 6 % double, 12 % 2-tick, 7 % 3+ | AutoClickerA |
| Same, CPS limiter under AutoClickerA, longer tail | **15.5 CPS** (1 of 5 new seeds) | 49 % double, 17 % 2-tick, 17 % 3+ | AutoClickerH |
| Autoclicker, humanized (log-normal, drift, hesitations, I's runs broken) | **15.2 CPS** (3 of 5 new seeds) | sigma 0.48, 9 % hesitations | AutoClickerA |
| Autoclicker, log-normal ("Human") | **14.4 CPS** (4 of 5 new seeds; 13.7 before 2026-12-20, 15 before #333) | spread 1.5 CPS per combo, sigma 0.88 | AutoClickerA, AutoClickerH |
| Butterfly emulation (two-finger pairs) | **13.9 CPS** | second press 16 ms after the first, sigma 0.4 | AutoClickerH |
| Drag-click emulation | **12.6 CPS** over the fight | drags of 0.23 s at 56 CPS, 0.8 s apart | AutoClickerA |
| Recorded hand clicks (delta002) played faster | **12.5 CPS** (x1.17; 3 of 5 new seeds) | | AutoClickerH |
| Autoclicker in fights of 3-8 s with 35 s between them, 60 s of clicking (2026-12-22, #326) | **16.0 CPS** (17.3 before; closes with time) | 63 ms ± 33 %, 4.5 s | AutoClickerH |
| Autoclicker, part of its clicks on the ground (2026-12-22, #326) | **12.3 CPS** on the target (14.1 before) | none on the ground: the fixed delay below | AutoClickerE |
| Autoclicker, fixed delay | **12.3 CPS** | 81 ms ± 10.8 ms | AutoClickerE |
| Autoclicker with a tick of sword block after part of its clicks (2026-12-22, #326) | **8.0 CPS** | no block: the uniform delay below | AutoClickerH |
| Autoclicker, uniform delay | **7.2 CPS** (12.2 before 2026-12-20) | 63-213 ms | AutoClickerH |
| Smart Backtrack, 80 ms line | **33 ms** per hit (47 before 2026-12-22) | after 7 % of the hits, 500 ms | BacktrackF |
| Smart Backtrack, released in the client's tick, 80 / 20 ms line (2026-12-22, #131) | **55 ms** per hit / **closed** (42 before 2026-12-22, by the rule that also confirmed lossy legit lines) | after 11 % of the hits, 500 ms | BacktrackF / BacktrackA |
| Smart Backtrack, 150 ms line | **55 ms** per hit (42 before 2026-12-22, same reason) | after 13 % of the hits, 438 ms | BacktrackE |
| Smart Backtrack, 150 ms line, two opponents hit in turn | **31 ms** per hit (45 before 2026-12-22, 138 before F kept a chain per target) | | BacktrackF |
| Selective Backtrack (target's moves away), 20/80 ms | **48 ms** | | HitboxB |
| TickBase Past | **1 tick (50 ms)** | | TickBaseB |
| TickBase Past that loses some of the skipped ticks or makes them up over several frames, 20 / 150 ms line | **1 tick (50 ms)** (at 150 ms 3 ticks before 2026-12-22, with some lost) | | TickBaseA / TickBaseB |
| PingSpoof PingOnly (keep-alives) | **44 ms** | | PingSpoofA |
| Smart Backtrack, 20 ms line | **31 ms** per hit | | BacktrackA |
| Backtrack (all incoming held in fights), 80 ms / 20 ms | **8 ms / 8 ms** (4 at 80 ms before 2026-12-22, when quick clicking on a jittery line failed too; 28 before G judged floors over 80 ms) | | BacktrackG |
| Backtrack that lets everything through right before the hit, 20 / 80 ms line (2026-12-22, #336) | **12 / 28 ms** (36 / 36 before 2026-12-23) | | BacktrackG |
| Backtrack that holds only what comes after the target's moves, 20 / 80 ms line (2026-12-22, #336) | **28 / 32 ms** | | BacktrackF |
| Backtrack in pulses, 20 / 80 ms line (2026-12-22, #336) | **8 / 12 ms** (24 / 12 before 2026-12-23) | | BacktrackG |
| Ack-only hold of the answers after the moves alone, reach meanwhile, 40 ms (2026-12-22, #336) | **0.09 blocks** on the longest hit | | BacktrackF |
| Backtrack in short fights (2 s every 10 s), 20 ms | **8 ms** | | BacktrackG |
| Backtrack, fighting the whole session (no calm second), 100 / 80 / 20 ms | **489 / 306 / 294 ms** (≥ 500 at 80-100 ms before 2026-12-20) | | BacktrackE |
| Modern movement modes (2026-12-22, #224): Strafe (the motion turned towards the keys in the air), LowHop, FastFall/ReverseStep, Step 1.0 on a share of the wall contacts | **closed** (0.005° strafe, any lower hop or faster fall, one step caught) | | PredictionA |
| Lava, vines, ladders down, slime, Jesus (2026-12-22, #224): faster in lava, up or down vines, down a ladder, a higher slime bounce, a lift in lava, Jesus Solid on a share of the surface ticks, a damage boost along the keys for 10 ticks after each hit | **closed** (0.2 % faster, any extra motion, one Jesus tick caught) | | PredictionA, GroundSpoofA |
| AntiHunger/NoGround: the ground reported as air on a share of the on-ground ticks (2026-12-22, #41) | **closed** (0.2 % of the ground ticks caught) | | GroundSpoofB |
| Smart NoFall: the ground claimed once per fall over 3 blocks, with a pause between claims, position sent or look-only | **closed** (the first spoofed fall is caught; before #224 GroundSpoofA confirmed only a second failure within about a minute) | | GroundSpoofA, PredictionA |
| Movement branches (2026-12-20): faster in water, up a ladder, in a cobweb, on soul sand, ice or slime | **0 %** (0.2 % faster fails, also with every other position left out: 4-32 % before 2026-12-22, `docs/checks/prediction.md`) | | PredictionA |
| Backtrack on a mob (zombie), fighting the whole session, 80 / 20 ms | **306 / 294 ms** (≥ 500 before 2026-12-20) | | BacktrackE |
| Backtrack with filler attacks on a never-spawned id, 80 / 20 ms | **8 / 8 ms** (294 at 80 ms before 2026-12-20) | | BacktrackG |
| Backtrack, 100 ms line | **12 ms** (4 before 2026-12-22, 60 before G judged floors over 80 ms) | | BacktrackG |
| Backtrack as a 1.12.2 or 1.21.11 client at a sword's cooldown pace, still with the mouse still for half of the fight (2026-12-22, #376): constant / on a zombie without a pause / selective | **8 ms / 294 and 204 ms / closed** (a zombie: ≥ 500 before 1.9+ clients' hits on mobs counted) | | BacktrackG / BacktrackE / HitboxB |
| Ack-only hold (answers held, view fresh), reach where a lagging client would still hit, 40 ms | **0.69 blocks** on the longest hit (9 % of hits over 3.0, hold 173 ms) | reach 3.96 | BacktrackE |
| Spawn answer held, reach meanwhile, 40 ms | **closed** (0.019 caught; unjudged before 2026-12-20) | | HitboxB |
| Teleport answer (`C06`) held, reach meanwhile, 40 ms | **closed** (0.051 caught; unjudged before 2026-12-20) | | BacktrackE, HitboxB, ReachA |
| Reach, 150 ms line | 0.006 blocks (2-5 of 5 new seeds) | reach 3.006 | HitboxB |
| Timer, constant | 0.08 % | speed 1.001 | TimerA |
| Timer, slow (from join) | 1.16 % slower | speed 0.988 | TimerB |
| Timer, slow behind short Blink holds | 1.17 % slower (holds over 800 ms, which TimerB forgives as freezes, are caught) | speed 0.988, hold 106 ms every 1.9 s | TimerB, BlinkB |
| Velocity (horizontal, vertical or both) | **closed** (0.4 % caught; 0.8 % before 2026-12-23) | | PredictionA, VelocityA/B/F |
| Timer around knockback (slow after the hit, caught up after) | **9.7 ms** of knockback stretched (caught on 5 new seeds; 7.8 ms before the reference prior counted independent windows, #239; 93 ms before KnockbackDelayD, 2026-12-20) | speed 0.838 for 1 tick, catch-up 1.94 | KnockbackDelayD |
| Sprint jump's 0.2 without a jump on knockbacks 0.42+ up (sprint hits, KB plugins) | **closed** (7.3 % of the horizontal knockback; PredictionA caught it, VelocityB did not) | | PredictionA, VelocityB/D/F |
| Velocity on HCF knockback, burning, Punch II at itself | **closed** (0.4 % caught) | | PredictionA, VelocityB/D/F |
| Jump reset module with random jumps in fights | **20 % of knockbacks reset** (caught on 5 new seeds; every knockback before VelocityI) | chance 0.83, 4 % random jumps | VelocityI |
| Knockback Delay, rare long holds | **7.7 ms** per knockback (1 s on 0.8 % of them; 39 ms, 1 s on 4 %, before KnockbackDelayC) | holdMs 1000, chance 0.008 | KnockbackDelayC |
| Velocity on part of the hits (Chance), only on the ground, behind a sneak tap in the knockback tick | **closed** (0.4-0.8 % caught) | | PredictionA, VelocityB/D |
| Velocity cut one or more ticks after the knockback tick, horizontal or vertical, with and without PredictionA (2026-12-21) | **closed** (0.4 % caught) | | PredictionA, VelocityD; VelocityC/H/J without PredictionA |
| Aim smoothing through whole mouse counts spread over every frame (AimAssist style) | **0.117 of the angle per tick** (caught on the 5 new seeds; any share, 100 %, before AimM) | share 0.10-0.13, 2.1° noise | AimM |
| Aim smoothing at a constant speed (linear), over the frames | **5.5 degrees per tick** (AimM confirms it in 18 of 20 10-minute sessions) | 5.47°/tick, smooth noise | AimM |
| Aim smoothing along an eased (Bezier) path, over the frames | **0.28 of the angle per tick** (a 4-tick path; 4 of 20 10-minute sessions caught) | | AimM |
| Aim smoothing with momentum / with smooth noise and random counts | search seeds pass up to a share of 1 / 0.88, the new seeds catch both | | AimM, KillAuraI |
| Aim assist on top of a fitted human hand, in recorded fights (`aim-assist-hand`, 2026-12-22) | **0.23 of the angle per tick** (0.5 on 3 of 14 hands before AimP) | | AimP |
| The same shapes in recorded fights, opponents moving (`aim-fight-*`, 2026-12-22): linear / eased / momentum / jitter | **4.7 degrees** / **closed** (share 0.016 caught) / **0.09** / **0.13 of the angle per tick** (any share for the last two on standing opponents) | the noise above | AimP |
| Aim smoothing with a "GCD fix" | **closed** (share 0.023 caught) | | AimK |
| Aim smoothing through whole mouse counts, once per tick | **closed** (share 0.031 caught; 83 % passed before AimL) | | AimD, AimL |
| Aim assist turning only the yaw (pitch frozen), whole counts over the frames: share of the angle / constant speed / eased / momentum / smooth noise and random counts (`aim-assist-yaw-only`, `aim-yaw-only-*`, 2026-12-21/22, #381) | **0.016 of the angle / 0.47 degrees per tick / closed / 0.016 / 0.016** (without the frozen pitch: 0.195 / the whole range / 0.39 / the whole range / 0.97) | | AimP's frozen pitch (AimO until 2026-12-22), AimD, AimH |
| KillAura that turns a new random share of the angle every tick, towards a wandering point on strafing opponents, ten minutes of fights (2026-12-22, #243) | **0.28 of the angle per tick** (caught on the 5 new seeds; 0.49 before AimH's second rule) | share 0.03-0.52 | AimH |
| KillAura that resets its sprint in the tick of the hit / hits after its movement packet, on a share of the hits (2026-12-22, #243) | **closed** (0.4 % of the hits caught) | | KillAuraA |
| Same as a 1.12.2 or 1.21.1 client | **2.0 / 2.3 % of the hits** (100 % before 2026-12-22) | | KillAuraA |
| TickBase Future | **1 tick** (50 ms; what a frame gives a legit client, whom the tightened TimerA flagged for it until 2026-12-22; 2 ticks caught) | ticks 1 | TimerA |
| Reach and Hitbox, 40 ms line | **closed** (3.006 / +0.005 caught) | | HitboxB, HitboxC |
| Reach and Hitbox as a 1.12.2, 1.21.1 or 1.21.11 client, 40/150 ms (2026-12-22, #236) | **closed** (0.006 caught; up to 0.029 before) | | HitboxB |
| A box grown upwards only, aiming over the head, as the same clients (2026-12-22, #236) | **closed** (0.006 caught, on 1.21.11 at 150 ms 0.012; before, 1.21.1 1.5, the most searched, 1.21.11 0.47, 1.12.2 0.029) | | HitboxA |
| Misplace (target shown closer), with or without block-hits, 40/150 ms | **closed** (0.005 caught) | | MisplaceB, HitboxC; MisplaceA with block-hits |
| Timer Pulse | **closed** (any pulse caught) | | TimerA, TimerB |
| PingSpoof (keep-alives + transactions) | **closed** (4 ms caught; 94 ms before PingSpoofH, 2026-12-20) | | PingSpoofH |
| PingSpoof, transactions only | **closed** (4 ms caught; 36 ms before PingSpoofH) | | PingSpoofH |
| Phase after a stop against a wall (first position after the left-out ones) | **closed** (every burst the walls allow caught; ≥ 1.5 before 2026-12-20; "0.66" until 2026-12-21 was the shortest burst through a wall, with Phase not judged) | | PhaseA, PredictionA |
| HClip through panes, iron bars, fences, walls, a gate and doors from a stop (2026-12-21) | **closed** (any clip through caught) | | PhaseD |
| HClip through thin blocks on the first position after withheld ones (Blink) | **closed** | | PhaseD |
| HClip through full and thin blocks | **closed** | | PhaseB, PhaseD |
| NoClip creep into the block that stopped the move (micro-steps) | **closed** (any creep caught) | | PhaseA, PhaseC |
| VClip up through a ceiling | **closed** (3.003 caught) | | PhaseD |
| Speed with every other position left out | **closed** (0.12 % faster caught; 2.1 % before 2026-12-22) | | PredictionA |
| Sneaking at full speed (sneak reported 70 % of the time) | **closed** | | PredictionA |
| Movement as motion (team-3, 2026-12-20): NoSlow with an item in use, AirSpeed, bhop boost, sneak speed, glide, HighJump, Spider, lift in water | **0** (the first step up already fails), judged by every movement family | | PredictionA |
| Sprint while sneaking (sprint reported and kept while the sneak scales the input) | **2 % of sneak ticks** (caught on 5 new seeds; every sneak tick, 100 %, before the rule) | share 0.02 | PredictionA, NoSlowA |
| Burst after standing still | **0.009 blocks** (0.014 caught; "0.009 caught" until 2026-12-22 was one false PredictionA failure of the legit part) | | VelocityB |
| Sprint reset, W up 4-6 ticks after a stop in the hit tick (2026-12-21) | **100 % of hits** (a double tap explains each start) | | - |
| Blockhit after the hit (sword blocked 0-1 tick after it for 1-2 ticks) | **100 % of hits** (hands block the same way) | | - |
| HitSelect on the server's hurt time, 14 ticks (2026-12-21) | **100 % of hits** (a hand hit-selecting on the red flash clicks as late, as regularly) | | - |
| Sprint reset 0-2 ticks after the hit, W up 1-2 | **100 % of hits** (34 % before 2026-12-21: WTapA's old 6 of 10 also failed long sessions of W-tapping hands, #171; a sixth of these resets are fast, a hand's stress model 13.5 %) | | - |
| Sprint reset at a fixed 3-tick delay, W up 1-3 | **86 % of hits** (100 % before WTapE) | | WTapE |
| HitSelect, clicks dropped 10 ticks after a landed hit, 12 CPS | **71 % of hits** | | HitSelectA |
| Sprint reset, W up 2-3 ticks after a stop in the hit tick | **62 % of hits** (100 % before WTapD) | | WTapD |
| Sprint reset in the hit tick, W up 1-3 at random | **60 % of hits** (31 % before 2026-12-21, #171) | | WTapD |
| Sprint reset in the hit tick, W up 1 tick (Vape) | **31 % of hits** (10 % before 2026-12-21, #171; Vape's own resets are 39-77 % fast) | | WTapA |

What it means:

- **Velocity in a duel** (2026-12-20, `MovementSimulation` with a hit every 14-25 ticks, PredictionA and VelocityD
  judging too): partial reduction on some hits, only on the ground or behind a sneak tap is caught from 0.4-0.8 %.
  Without PredictionA a sneak tap in the knockback tick hid a ground cut from VelocityA/B/F (sneaking ground ticks were
  never judged); now judged on a proven full floor. A jump-reset module that also jumps at random passed VelocityE at
  any rate: VelocityI catches it from 20 % reset knockbacks. Knockback Delay that holds a second on a few knockbacks
  passed A/B (3 of 10): KnockbackDelayC catches it down to about 1 knockback in 100. A timer that slowed 5 ticks
  after the hit (93 ms stretched) stayed inside TimerA's balance until KnockbackDelayD (2026-12-20), which compares
  the ticks after each knockback with the ticks after the connection's other answers in the same fight: 9.7 ms is
  left (one tick slowed by about 16 %; 7.8 ms before #239 counted the reference prior in independent windows, and both
  are caught on 5 of 5 new seeds).
  A sprint jump's 0.2 taken without the jump on knockbacks that reach the jump height themselves (sprint hits,
  KB plugins) passed VelocityB; now only the jump motion counts as a jump.
- **Modern anti-knockback modes** (2026-12-22, #248): a transaction mode (the knockback taken and cut at once, the
  transaction answers after it held up to 1 s), a smooth reduce (a share off the motion in each of 1-10 ticks after
  the knockback tick), strafe and reverse (the knockback turned towards the look by up to 180 degrees) and a cut only
  where a model is least sure (water, ladder, web, next to a wall, under a ceiling) are caught at the first step with
  PredictionA (0.39 % for the places, as a plain cut); without it the Velocity checks alone catch them the same
  (VelocityB/F, VelocityH, and VelocityA/B/F for the places). Eight attacks keep it that way (`velocity-txhold`,
  `velocity-smooth`, `velocity-turn`, `velocity-where` and each `-open`). The attack-reduce mode (a hit sent in the
  knockback tick: vanilla x0.6) passed VelocityG's 40 knockbacks on part of the knockbacks or over a fast hand; its
  windows of 120 and 300 knockbacks catch it in a longer fight (`docs/checks/velocity.md`, VelocityG).
- **Every partial knockback setting** (2026-12-21, `docs/checks/velocity.md` VelocityJ): horizontal only at 1-99 %
  kept in 1 % steps (with and without PredictionA), and without PredictionA vertical, both, chance, ground only, air
  only, jump reset with a cut, sneak tap, and cuts 1-10 ticks after the knockback tick (1 or 3 ticks long) at
  0 / 25 / 50 / 75 / 90 / 95 / 98 % kept: every setting is caught, the vanilla setting raises nothing. Before
  VelocityJ, without PredictionA a vertical cut after the first tick and a horizontal cut in the first air tick after a
  ground hit passed every Velocity check. Four attacks keep it that way (`velocity-delay`, `velocity-delay-vertical`,
  and the same without PredictionA, `-open`).
- **Aim smoothing through mouse counts** was the biggest hole until AimL (2026-12-20): an aura that turns a drawn
  share of the angle per tick and sends it as whole mouse counts through `setAngles` once per tick passed every Aim
  check up to a share of 0.83. It lands on the float one frame of its counts makes on every turn, where a mouse above
  20 FPS lands an ulp or more off it on most turns; AimD and AimL now catch it from a share of 0.031 (AimL confirms
  shares of 0.2-0.83 within 40-80 s of a run; since its review margin of 300 turns between attacks it no longer fires
  at the floor itself), like AimK catches the same aura with a "GCD fix". The assist that spreads the same counts
  evenly over the frames of the tick (`aim-smoothing-frames`, an AimAssist that adds to every frame's mouse delta) is
  bit-exact vanilla and passed every check at any share until AimM (2026-12-20): its turn depends on the error to the
  target alone, a hand's carries on from its last turn. A fit of the turn on both over 300 fight ticks catches it from
  a share of about 0.12 per tick whatever its noise (confirmed within 70-105 s of a run from 0.25). What is left:
  an assist that keeps a hand's momentum (the player moving the mouse under it, as the recorded Vape AimAssist does, or
  smooth noise), or one that holds still every third tick (a 15 FPS client at tick level).
- **Aura with a new random share every tick** (2026-12-22, #243, `aura-random-share`): `AuraSimulation`'s aura turns
  by a share drawn anew each tick towards a point that wanders over a strafing opponent, in whole mouse counts spread
  over the frames, and misses some clicks. It leaves no pattern from tick to tick, so no Aim check saw it. Its turn
  onto a player is fastest in the very first tick, where a hand has to speed up: AimH's second rule counts that
  (`docs/checks/aim.md`).
- **Attack order** (2026-12-22, #243, `aura-sprintreset-*`, `aura-post-*`): an aura that resets its sprint in the tick
  of the hit, or hits after the tick's movement packet, on a share of its hits, the hand clicking the rest. Closed on
  1.8.9. As a 1.9+ client (`via-*`) it passed on every hit: KillAuraA judged the order there only as far as the swing.
  Now it judges the rest where a span is proven one tick, and counts a proof by timing alone an eighth
  (`docs/CLIENT-1.9.md`), which is what leaves the last 2 % of the hits.
- **Aura through a wall, with an AntiBot, on several players** (2026-12-22, #244; not searched, a regression test each):
  an aura that also clicked or dug at the wall it hit through was never judged by the Wall checks; now at least 95 of
  100 hits are, also when the wall was built just before the first click (`ClickedWallTest`, live test `CheatWallAura`).
  An aura with LiquidBounce legacy's AntiBot never hit KillAuraK's bait, which now looks like the player being fought,
  and one that hit it at once on a ping under 50 ms was not judged (`AuraBaitChecksTest`, live test `Cheat360Aura`). A
  switch aura that takes the next of three players every 1 to 4 ticks is KillAuraM's, which no longer counts a hand in a
  crowd: it asks how long the player keeps turning (`CrowdFightTest`, `MultiTargetTest`). One that smooths its turns
  (0.1-0.5 of the angle per tick, fixed or drawn anew, at 50-200 % sensitivity, the next player after 10 or 20 ticks) is
  confirmed in all of 192 fights of 5 minutes, before in 175, by AimH or KillAuraN; one that snaps between two players
  is KillAuraF's or KillAuraG's (`SwitchAuraTest`).
- **FakeLag** that flushes on the player's hit is FakeLagD's (2026-12-19, any floor): the burst after the stall has
  its only attack in its last tick far more often than the player's clicking explains. What passes holds only 1-2 %
  of the time, so a 2-minute session has too few stalls to count: the same settings are caught in 10 of 10 runs
  after 5 min (20 ms line) and 10 min (80 ms line).
- **Blink**: until 2026-12-19 the simulator sent the keep-alive answers a Vape blink lets through behind the held
  packets (a Slinky blink by another name); with them ahead, BlinkB proves the blink from 174 ms. A blink that holds
  them too (`blink-slinky`) passes under BlinkD's 500 ms spaced minimum: at that length a full-burst stall is one
  retransmission timeout plus the floor (legit up to 345 ms on normal servers, 517-607 ms on a small test server).
  Caught when it repeats its length (BlinkD) or is released by the hit (FakeLagD). Checked again 2026-12-20: a
  spaced minimum of 420 ms (gain: 456 → about 420) is within reach of one Windows retransmission (300 ms minimum
  timeout + the round trip + the server's delayed ACK + up to a tick), and the traces have no legit loss at a low
  floor to show otherwise, so it stays at 500 until a real packet-loss trace at low ping exists.
  Lengths drawn per blink (`blink-random`, `blink-mixed`, `blink-both`, `blink-rare`, ai:claude-2, 2026-12-22, without a
  hit in them) keep out of BlinkC's and BlinkD's equal lengths, and nothing judged them above an 80 ms floor. BlinkF now
  takes stalls longer than one lost packet makes them when the answers in them are on time, and judges at any floor with
  a minimum that grows with it (`docs/checks/backtrack-fakelag.md`). What is left at 20 ms is one timeout again; held
  both ways there are no answers on time, and only the length counts. A lag switch in fights is BacktrackE's at any ping.
- **Clickers** (2026-12-20, `docs/checks/autoclicker.md` "Red team"): eight clickers built to look human. The best
  (in-client tick draws, humanized delays) pass at 15-16 CPS; AutoClickerA under adaptive strictness and H stop the
  next step. G and H no longer start over after 3 s without clicks, which closed the combo clicker at 17.4 and bounded
  clickers above 7 CPS; since issue #37 E keeps its window too (at 20 CPS or less), which takes the combo clicker to
  12.5 CPS. At tick resolution a program
  that draws a hand's gaps is a hand: as `SIMULATOR.md` says, going further needs per-player statistics and hand
  references at 15-20 CPS.
  Since 2026-12-22 (#326) the clicks around a dig or a sword block count, and the windows outlast breaks of 30 s: over
  one a failure needs several times the evidence, since a hand comes rested to every fight. Fixed and narrow delays are
  caught in a few such fights; `clicker-fights` is what 60 s of clicking leaves.
- **PingSpoof** (2026-12-20): the 94 ms hole (the 60 ms before it was AutoClickerH on the simulator's hand clicks,
  not a PingSpoof check) is closed by PingSpoofH: a tick that moved by a knockback before the answer to the
  transaction written ahead of the `S12` (`docs/checks/pingspoof.md`). The attacks now move by their knockback
  (`knockbackMoves`). Holding only keep-alives passes at 44 ms (PingSpoofA at 48); it does not move the transaction
  floor the hit validation and the lag checks use. **Backtrack** at 4-45 ms: about one tick of advantage (BacktrackG judges floors over 80 ms and BacktrackF keeps a move chain per opponent since the F/G review, 2026-12-20).
- **Reach/Backtrack review (2026-12-20).** A client that fights without a calm second keeps its calm jitter unknown,
  so BacktrackE allows its benefit-of-the-doubt window (200 ms, on a floor over 80 ms growing 8.5 ms per ms up to
  1 s) plus the 100 ms interpolation path: 294-302 ms, 485 ms at 100 ms. Held without a break it becomes the floor
  after 30 s (ping, not Backtrack). The ack-only hold (Design 1: answers held, everything else fresh) is ping spoofing
  as far as the transactions can tell: the server must allow the reach a client that late would have. What limits it
  is the window (0.70 is caught by BacktrackE), PingSpoofC/D (kernel round trip, platform only: not in the simulator)
  and PingSpoofG. Holding the answer to a spawn or a teleport no longer hides hits: they are `HELD` and judged on the
  fresh view.
- **Sprint reset and HitSelect** (2026-12-21, issue #97): `KillAuraSimulation.SprintReset` (a module on a share of
  the sprinting hits, the rest with the sprint key held) and `hitSelectWait`/`hitSelectChance`, scope WTap and
  HitSelect, 5 min per seed, the server's echo of the own flags reported as on a live server. WTapD and WTapE closed
  two that passed at any share; their margins hold for whole sessions of the most regular hands
  (`docs/checks/wtap.md`), which leaves a module room on a share of its hits. What stays open is what a hand does too: a
  blockhit after the hit, a stop in the hit tick with a start late enough for a double tap (no sprint key) to explain
  it (the sprint is back 4+ ticks after the hit), and HitSelect on the server's hurt time. Waiting for the first hit
  (2026-12-23, #244; not searched) is HitSelectB's: over a clicker it is flagged within 25 waits in 468 of 480 fights,
  and a hand that pauses or hits once per knockback no longer is (`FirstHitTest`).
- **Aura while the player eats, blocks or digs** (2026-12-22, #323): `KillAuraSimulation.Busy` (a golden apple, a
  2-second sword block or a 23-tick dig every 5 s of a fight) and `Hide` (how the aura makes the use look over), scope
  KillAura, PacketOrder, FastBreak and AutoBlock. Before, 48-65 attacks a minute passed while eating, 75 while digging
  and up to 114 behind an inventory click; KillAuraA/E close all of them but an aura that hits through fewer than half
  of its meals after a slot flick (8-9 a minute) or a resent inventory (3) (`docs/checks/killaura.md`).
- **Reach, Hitbox, Misplace, Timer, Timer Pulse, Velocity, GCD-fixed aim, once-per-tick aim in
  mouse counts** are closed to rounding.
- **TickBase** (2026-12-22, issue #241): `tickbase-part-20ms` and `tickbase-part-150ms` add what real modules do beside
  the pure burst: ticks skipped and never made up (`tickShiftLost`, LiquidBounce's PauseAfterTick) and ticks made up at a
  chosen game speed over several frames (`tickShiftCatchUp`). TickBaseA and TickBaseB wanted 80 % of the pause back at
  once, which those miss, and a proof that got no further than ~100 ms minus the ping. The rule now proves the skipped
  tick itself (`docs/checks/tickbase.md`), so what stays open is one tick, which vanilla's own tick timing covers.
- **LagRange** (2026-12-22, issue #241): `lagrange-hold-*` and `lagrange-sleep-*` hold the own packets, or stop the whole
  client, while the target walks up, and let go in the tick that shows it in reach (`Cheat.LAG_RANGE`,
  `lagRangeFreezes`), with a player's own clicks, five minutes with seven fights. FakeLagD saw only the holds an attack
  ends; now it also counts how often the target comes into reach during a stall, against the fight itself, and proves
  attacks behind the first tick of a frame (`docs/checks/backtrack-fakelag.md`). What stays open is about two ticks
  (`FlushChecksTest`, `ReachStallsTest`, `sim-bypass-lagrange-*`).
- **Movement as motion** (ai:claude-2, 2026-12-20, `motionCheat`): `MovementSimulation.motionBranch`/`motionScale`,
  `fallSlow`, `jumpExtra`, `wallClimb`, `waterLift`, `sneakSprint` and `itemSprint` change the motion right before the
  move (`PlayerPhysics.corrX/Y/Z`), as a cheat that sets the motion does, so the collisions and the friction after it
  stay the client's. These attacks count every movement family (`MOVEMENT_FULL_SCOPE`: Phase, NoSlow, Sprint, Jump, FastLadder, InventoryWalk besides MOVEMENT_SCOPE), over the vanilla walk's floor (the replay has
  plain floors, so NoSlowA sees the simulator's ice and slime as speed). Every one is closed except the sprint
  kept while sneaking, which passed every check at any share until PredictionA judged it (`docs/checks/input-rules.md`).
- **Movement** (2026-12-20): the movement attacks run PredictionA too (`Attack.prediction`). A Phase through the first
  position after a stop against a wall passed at any length on main (a non-strict tick a block clipped was not
  judged); now the ground ceiling catches anything that goes through a whole block.
- **Phase** (2026-12-21): the movement attacks that go through blocks (`MOVEMENT_PHASE_SCOPE`) run PhaseA-D on the
  simulated blocks too (full cubes through `TraceBlockView`, every shape through `TraceWorld`). `thinWalls` puts a row
  of panes, iron bars, fences, walls, a gate and doors across the walk. A clip, creep or burst is measured only where
  one was sent (`sim.bursts + sim.clips`), and a clip counts only where every 1.8.9 path is blocked by 0.05 or more (x
  then z, every step lift on the ground): a corner shaved within the client's own 0.03 left-out slack is no phase.

## Velocity on 1.9+ clients (2026-12-22, #384)

Generator: `ModernMovementSimulation` (core `testFixtures`), a 1.9+ client of one release through ViaVersion with its
own sprint, sneak, jump and send rules (skipped idle ticks up to 1.21.1, the tick end from 1.21.2, the `LpVec3`
knockback from 1.21.9). New knobs, all off by default (the earlier runs are unchanged): `velocityEvery` (a fight, a
knockback about every second), `explosionEvery` (an `S27` push), `pairShare` (a second push in the same server tick: a
knockback, which replaces the first, or an explosion, which adds), `bracketKnockback` (the plugin's transactions around
each `S12` and after each `S27`, one flush), and the cheats `velocityHorizontal` / `velocityVertical` /
`velocityChance` / `velocityGroundOnly`, `velocityExplosions` / `velocityKnockbacks` (what the cut applies to),
`velocityDelayTicks` / `velocityCutTicks`, `kbHoldMs` / `kbHoldChance`, `txHoldMs` / `txHoldChance` and
`jumpResetChance`. The trace replays into the movement checks the plugin registers for a 1.9+ client
(`ModernMovementRig`: Timer, Velocity, VelocityHit, KnockbackDelay, Phase, PredictionA, BadPackets,
PacketOrder) against the run's arena (`ModernMovementReplay`; `ModernMovementReplayTest`: the replay flags exactly
what the run flags, a legit fight nothing). Rows `via-velocity-*-<release>` for 1.12.2, 1.21.1 and 1.21.11 (tick end):
both axes, horizontal only, Chance, explosions only, Delay 1, Knockback Delay, held transaction answers and the jump
reset module, with the 1.8.9 rows' units and scopes (the answer-hold rows without PingSpoof, Blink and FakeLag, which
judge 1.8.9 clients only) and the same floor (0 slack). First run (2 threads, 24 attacks, 556 s): every cut at the
search's resolution on all three releases; the jump reset module and rare long holds below their 1.8.9 rows. Before
this, a held knockback passed on every release (KnockbackDelay was not registered for 1.9+).
2026-12-23: `via-velocity-jumpreset-1.21.11` went from 16.9 % to 19.5 % (1.8.9: 19.8 %). What held it lower was one false
VelocityB: the module only jumps, and a sprint jump that reaches a ceiling only with its boost was taken for a cut.
With the simulated client in vanilla's pose under low blocks the same five fights give 25 %: VelocityI decides them by
one or two knockbacks.

## Scaffold, telly, keep-Y, eagle and tower (2026-12-21, #126)

Generator: `BridgeSimulation` (core `testFixtures`). A 1.8.9 client on a bridge out over the void: vanilla physics
(`PlayerPhysics`, jump delay, sneak edge stop), the pick from the previous eye along the previous yaw and the live
pitch (or the live yaw with a mouse-delay fix, one seed in three), `rightClickMouse` (4-tick delay, held button or
presses, use-item `C08` on a miss), the `onUpdateWalkingPlayer` send order and the server's `S20` after each sprint
change, the mouse in whole counts of the seed's sensitivity (0.2-1.0) with the sub-count remainder kept and about
15 % speed noise per tick, and a 25-100 ms line with jitter and stalls. The human bridges four ways: ninja
(backwards, sneaking), speed (backwards, a short sneak at the edge), telly (sprint-jump, turn back in the air, click
the outward face, turn forward before landing) and tower. A void fall is caught by a server teleport onto the
bridge. The module (`Technique.SCAFFOLD`) walks forward with the camera ahead and turns at most `turnSpeed` degrees
per tick to the face behind and back (`SNAP` at 360, `SMOOTH`, `KEEP` never back), with keep-Y, telly (turns from
the n-th air tick), movefix (keys for the turned look), GCD fix, keep sprint, a human steering the camera, and the
aim point (centre, nearest, random). Scope `BUILD_SCOPE`: Scaffold, Tower, FastPlace, PacketOrder and PredictionA
with Sprint, GroundSpoof, Timer, NoSlow and Jump. The replay world knows the player's own placements as
`BlockSync` does (`TraceWorld.placement`: air before the click, block or air until the client answered the first
transaction after it): without it a block placed later was already solid when an earlier tick was judged, and a legit
telly failed PredictionA on every fast flick.

The advantage is measured: blocks the module placed per minute (the fewest of the seeds), since a module that turns
too slowly places nothing. The vanilla setting is the ninja human.

| Attack | Before ScaffoldI | Now | Next step caught by |
|---|---|---|---|
| Silent rotations back to the camera (`scaffold-silent`, also with a steering human) | **95 placements/min** at 103 deg/tick | **0** | ScaffoldI |
| Telly scaffold, turns from the 2nd air tick (`scaffold-telly`) | **120/min** at 102 deg/tick | **0** | ScaffoldI |
| Keep-Y, sprint-jumping (`scaffold-keepy`) | **154/min** at 60 deg/tick | **0** | ScaffoldI |
| GCD fix, whole mouse steps (`scaffold-gcd`) | **96/min** at 102 deg/tick | **0** | ScaffoldI |
| Keep rotation with movefix (`scaffold-keeprot`) | 0 | 0 | ScaffoldD |
| Motion tower, jump again from the block just placed (`tower-motion`) | 0 | 0 | PredictionA, TowerA |
| Eagle: sneak pressed by the module exactly at the edge (`scaffold-eagle`) | **100 % of the edges** | **100 % of the edges** | - |

Before ScaffoldI, ScaffoldD caught only turns made within one tick, so a module that spread the turn over 2 ticks
passed everything. ScaffoldI does not care how fast the turn is: it flags the look coming back to the camera's own
float bits. Also measured with the module sweep (`-Dbridge.module`, 3 seeds each): snap rotations (D, E, I), keep
sprint with movefix (SprintA: sprinting with the keys backwards), movefix off (PredictionA).

Left open:
- **Eagle** is the human's own bridge with the sneak timed by the module. It sneaks on the first tick past the edge
  and lets go the tick after the block is placed, which is what a fast speed bridger does too. A per-player
  statistic of how the sneak is timed against the edge could find it, but a late-sneaking human falls inside the
  same window. Not judged.
- **Keep rotation** (never handing the look back) is legit backwards bridging, with the module's timing and aim.
  ScaffoldD catches the turns between faces, ScaffoldE a fixed aim point, PredictionA and SprintA the movement. The
  simulator's keep-rotation module bridges poorly (it falls often), so this hole is not measured well yet.
- ScaffoldI sees only a return to the exact look; see `docs/checks/scaffold.md`.

## False flags under server lag

`serverlag-*` turn the search around: a legit player (the `NetworkSimulation` client on a 20 ms line) while the
server lags, and the "advantage" is how bad the lag may get before any check raises a flag. A stall stops every
server write (transactions, the target's moves, knockback, vanilla and plugin keep-alives); the client's packets
still arrive and are judged on the Netty thread, as on a real server. The run fails when the tolerance shrinks.

| Server lag | Tolerated without a false flag | First false flag |
|---|---|---|
| Main thread stalls every 10 s (GC, a slow tick) | **≥ 5 s** (whole range; 1.24 s before #333) | - (AutoClickerH before #333) |
| Same, missed ticks caught up afterwards (Paper) | **≥ 5 s** (whole range; 0.30 s before #333) | - (AutoClickerH before #333) |
| Short stalls every second (lag spikes) | **≥ 0.9 s** (whole range) | - |
| Low TPS the whole time | **≥ 15 TPS below 20** (5 TPS, whole range) | - |

No lag check (Backtrack, FakeLag, Blink, PingSpoof, Timer, TickBase) raises anything on a legit player
under server lag, even at 5 s stalls every 10 s. The one false flag was AutoClickerH after a stall: the target freezes
and jumps on the client, and the clicks around it lined up the bounds of a few 50-interval blocks. Since #333 a block
during which the server paused (own transactions 150+ ms apart) is not judged. KnockbackDelayB, the case #328 fixed on a busy server, is outside this
generator's scope (its player ignores knockback); the live test is the place to run lag against it.

## False flags of slow clients

`slowframes-*` do the same with the client's frames (2026-12-22, #131): it answers at the start of a frame, so a slow
frame delays the answers as a held packet does.

| Slow frames, only in fights (20 ms line, 60 fps between them) | Tolerated without a false flag | First false flag |
|---|---|---|
| A lower frame rate | down to **5 fps**, the lowest searched (22 before #131, BacktrackA; 7.6 before #456, FakeLagA) | none |
| Six long frames a second | up to **300 ms** each, the longest searched (155 before #456, FakeLagA) | none |
| 12 fps, and every tick takes long | up to **29 ms** a tick (17 before, BacktrackA) | BacktrackA |

`lossy-*` lose packets on the way to the player and send them again as TCP does (`Link.tcp`); behind a proxy that sends
each tick as one packet (`Link.oneSegment`) every loss costs the same.

| Lost packets (20 ms line) | Tolerated without a false flag | First false flag |
|---|---|---|
| Every packet on its own | up to **4.8 %** | BacktrackB |
| Behind such a proxy | **≥ 10 %** (whole range; 0.6 before, BacktrackA) | - |

## Limits

- Holes are as good as the generators. Each attack counts only its generator's families (the rest of its packets
  are not human); a hole outside the scope (say, a Reach cheat that also trips a movement check) is not seen.
- One line per attack (20 or 80 ms, 40 or 150 ms for reach). A cheater on a worse line may get more.
- The search finds a local optimum within its budget; a hole is a lower bound on what is left.
