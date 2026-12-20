# Automatic red team (hole map)

`RedTeamTest` (`replay/src/test/java/.../replay/RedTeam.java`) searches each cheat's settings against the simulator for
the strongest setting no check flags. The result per cheat is a hole: the largest advantage that passes every check
its generator models, the setting that reaches it, and what catches the next step up. Instead of waiting for someone
to find a bypass, the red team finds it first and says how much advantage is left.

```
./gradlew :replay:redTeam                                  # all 45 attacks, about 5 min
./gradlew :replay:redTeam -Dredteam.match='fakelag.*'      # some of them
./gradlew :replay:redTeam -Dredteam.update=true            # rewrite the baseline after an intended change
```

Output: `replay/build/redteam/hulkort.md` (table, Danish) and `holes.tsv`. CI runs it as its own step after the build
and appends the table to the job summary.

## How it searches

- **Generators** (core `testFixtures`, same as `SimulatorTest`): `VanillaCombatSimulation` (reach, hitbox),
  `NetworkSimulation` (timer, TickBase, backtrack, FakeLag, Blink, PingSpoof, clickers), `KillAuraSimulation` (aim
  smoothing, moved from the core tests to `testFixtures`), `MovementSimulation` (velocity). New knobs, all defaulting
  to the old behaviour (the simulator baseline is unchanged): `VanillaCombatSimulation.hitboxExpand` and
  `farHitChance`, `NetworkSimulation.clickSigma` and `holds()` (what a lag cheat actually held),
  `KillAuraSimulation.Aura.SMOOTH` (`smoothMin`/`smoothMax`/`smoothNoiseDeg`/`smoothMouseCounts`), `NetworkSimulation.serverTickMs` / `serverStalls` / `serverCatchUp` (server lag), `MovementSimulation.velocityHorizontal`
  / `velocityVertical`, and for the velocity duel (2026-12-20) `velocityChance` / `velocityGroundOnly` /
  `velocitySneakTap`, `kbHoldMs` / `kbHoldChance`, `jumpResetChance` / `jumpNoise`, `kbTimerSpeed` / `kbTimerTicks` /
  `kbTimerCatchUp`, `hitMin` / `hitRange` and `bracketKnockback` (a transaction right before and after each `S12`, as
  `OutboundBridge` writes them; without it VelocityE/I could place almost no knockback).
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

## Baseline

`replay/src/test/resources/redteam/holes.tsv`. The run fails when a hole grows more than 5 % over it (a check got
weaker) or a vanilla setting is flagged. A hole that shrinks passes and shows in the table. After a check change that
moves a hole on purpose, rewrite it with `-Dredteam.update=true` and commit it with the change.

## Hole map, 2026-12-19 (after FakeLagD and the simulator's Blink fix)

Ordered by how much is left. "Next step" is the smallest stronger setting the search saw caught.

| Cheat | Max advantage without a flag | Setting | Next step caught by |
|---|---|---|---|
| Aim smoothing through whole mouse counts | **83 % of the angle per tick** | share 0.43-1.0 per tick, 1.7° noise | KillAuraI |
| Blink that holds the keep-alive answers too (Slinky) | **449 ms** every 3.7 s | | BacktrackE |
| FakeLag (random holds, pause after hits), 80 ms line | **253 ms hold** (516 before FakeLagD) | hold 534-681 ms, recoil 485 ms, 1 % held | FakeLagD |
| FakeLag, 20 ms line | **253 ms hold** (2 of 5 new seeds; 350 before FakeLagD) | hold 56-598 ms, recoil 314 ms, 2 % held | FakeLagD |
| Blink that lets the keep-alive answers through (Vape) | **165 ms** every 2 s (461 before the simulator fix) | | BlinkB |
| Autoclicker, log-normal ("Human") | **13.7 CPS** (4 of 5 new seeds; 15 before #333) | spread 2.3 CPS per combo, sigma 0.85 | AutoClickerH |
| Autoclicker, fixed delay | **12.3 CPS** | 81 ms ± 10.8 ms | AutoClickerE |
| Autoclicker, uniform delay | **12.2 CPS** | 64-100 ms | AutoClickerH |
| PingSpoof (keep-alives + transactions) | **60 ms** | | AutoClickerH |
| Smart Backtrack, 80 ms line | **51 ms** per hit | hold 39-63 ms, every hit | BacktrackA |
| Selective Backtrack (target's moves away), 20/80 ms | **48 ms** | | HitboxB |
| TickBase Past | **1 tick (50 ms)** | | TickBaseB |
| PingSpoof PingOnly (keep-alives) | **44 ms** | | PingSpoofA |
| PingSpoof, transactions only | **36 ms** | | PingSpoofG |
| Smart Backtrack, 20 ms line | **31 ms** per hit | | BacktrackA |
| Backtrack (all incoming held in fights), 80 ms / 20 ms | **28 ms / 8 ms** | | BacktrackA / BacktrackG |
| Reach, 150 ms line | 0.006 blocks (2-5 of 5 new seeds) | reach 3.006 | HitboxB |
| Timer, constant | 0.08 % | speed 1.001 | TimerA |
| Velocity (horizontal, vertical or both) | 0.4 % knockback removed | | VelocityA/B/F |
| Timer around knockback (slow after the hit, caught up after) | **93 ms** of knockback stretched (caught on 5 new seeds) | speed 0.73 for 5 ticks, catch-up 1.45 | TimerA |
| Jump reset module with random jumps in fights | **20 % of knockbacks reset** (caught on 5 new seeds; every knockback before VelocityI) | chance 0.83, 4 % random jumps | VelocityI |
| Knockback Delay, rare long holds | **7.7 ms** per knockback (1 s on 0.8 % of them; 39 ms, 1 s on 4 %, before KnockbackDelayC) | holdMs 1000, chance 0.008 | KnockbackDelayC |
| Velocity on part of the hits (Chance), only on the ground, behind a sneak tap in the knockback tick | **closed** (0.4-0.8 % caught) | | PredictionA, VelocityB/D |
| Aim smoothing with a "GCD fix" | **closed** (share 0.023 caught) | | AimK |
| TickBase Future | **closed** (1 tick caught) | | TimerA |
| Reach and Hitbox, 40 ms line | **closed** (3.006 / +0.005 caught) | | HitboxB, HitboxC |
| Misplace (target shown closer), with or without block-hits, 40/150 ms | **closed** (0.005 caught) | | MisplaceB, HitboxC; MisplaceA with block-hits |
| Timer Pulse | **closed** (any pulse caught) | | TimerA, TimerB |
| Phase after a stop against a wall (first position after the left-out ones) | **0.66 blocks** (≥ 1.5 before 2026-12-20; caught on 5 new seeds) | burst 0.656 | PredictionA |
| Speed with every other position left out | **2.1 %** | speed 1.021 | VelocityB, VelocityF |
| Sneaking at full speed (sneak reported 70 % of the time) | **closed** | | PredictionA |
| Burst after standing still | **closed** (0.009 caught) | | PredictionA |

What it means:

- **Velocity in a duel** (2026-12-20, `MovementSimulation` with a hit every 14-25 ticks, PredictionA and VelocityD
  judging too): partial reduction on some hits, only on the ground or behind a sneak tap is caught from 0.4-0.8 %.
  Without PredictionA a sneak tap in the knockback tick hid a ground cut from VelocityA/B/F (sneaking ground ticks were
  never judged); now judged on a proven full floor. A jump-reset module that also jumps at random passed VelocityE at
  any rate: VelocityI catches it from 20 % reset knockbacks. Knockback Delay that holds a second on a few knockbacks
  passed A/B (3 of 10): KnockbackDelayC catches it down to about 1 knockback in 100. What is left is a timer that
  slows 5 ticks after the hit (93 ms), inside TimerA's balance.
- **Aim smoothing through mouse counts is the biggest hole.** An aura that turns a drawn share of the angle per tick
  and sends it as whole mouse counts through `setAngles` (what the hand does) passes every Aim check; only a
  near-instant lock (share 0.83+) raises KillAuraI. The same aura with the usual "GCD fix" (`d - d % gcd`) is caught
  at once by AimK. Next: a check on the *distribution* of turn shares near a target (a hand's share depends on the
  angle left and the reaction time; a drawn share does not), and the KillAura simulation's hand made human enough
  that the floor can go.
- **FakeLag** that flushes on the player's hit is FakeLagD's (2026-12-19, any floor): the burst after the stall has
  its only attack in its last tick far more often than the player's clicking explains. What passes holds only 1-2 %
  of the time, so a 2-minute session has too few stalls to count: the same settings are caught in 10 of 10 runs
  after 5 min (20 ms line) and 10 min (80 ms line).
- **Blink**: until 2026-12-19 the simulator sent the keep-alive answers a Vape blink lets through behind the held
  packets (a Slinky blink by another name); with them ahead, BlinkB proves the blink from 174 ms. A blink that holds
  them too (`blink-slinky`) passes under BlinkD's 500 ms spaced minimum: at that length a full-burst stall is one
  retransmission timeout plus the floor (legit up to 345 ms on normal servers, 517-607 ms on a small test server).
  Caught when it repeats its length (BlinkD) or is released by the hit (FakeLagD).
- **Clickers**: anything that draws its delays at random passes below about 15 CPS (log-normal) or 12 CPS
  (fixed/uniform). As `SIMULATOR.md` says, telling a random clicker from a hand needs per-player statistics.
- **PingSpoof** under 60 ms, **Backtrack** at 8-51 ms: about one tick of advantage.
- **Reach, Hitbox, Misplace, Timer, Timer Pulse, TickBase Future, Velocity, GCD-fixed aim** are closed to rounding.
- **Movement** (2026-12-20): the movement attacks run PredictionA too (`Attack.prediction`). A Phase through the first
  position after a stop against a wall passed at any length on main (a non-strict tick a block clipped was not
  judged); now the ground ceiling catches anything that goes through a whole block.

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

No lag check (Backtrack, FakeLag, Blink, PingSpoof, Timer, TickBase, LagScore) raises anything on a legit player
under server lag, even at 5 s stalls every 10 s. The one false flag was AutoClickerH after a stall: the target freezes
and jumps on the client, and the clicks around it lined up the bounds of a few 50-interval blocks. Since #333 a block
during which the server paused (own transactions 150+ ms apart) is not judged. KnockbackDelayB, the case #328 fixed on a busy server, is outside this
generator's scope (its player ignores knockback); the live test is the place to run lag against it.

## Limits

- Holes are as good as the generators. Each attack counts only its generator's families (the rest of its packets
  are not human); a hole outside the scope (say, a Reach cheat that also trips a movement check) is not seen.
- One line per attack (20 or 80 ms, 40 or 150 ms for reach). A cheater on a worse line may get more.
- The search finds a local optimum within its budget; a hole is a lower bound on what is left.
