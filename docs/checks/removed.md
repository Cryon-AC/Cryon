# Removed checks

Taken out on 2026-12-22 in the clean-up from 247 checks to fewer and stronger ones. Each was measured on every real
trace and simulated cheat, and the attacks of its own unit tests were run against the rest: nothing went uncaught
without it, on the default settings. The ids are never used again; a
config or a violation history that still names one is read without an error. How each worked is in the git history.

| Removed | What it looked at | What catches it now |
|---|---|---|
| AimA, AimB, AimC, AimE, AimF | rotation heuristics (easing, tracking, pitch height, crossings) | AimH, M, P, KillAuraD, KillAuraN |
| AimD | the same turn 6 times in 20 | AimH, M, P, KillAuraD |
| AimI | hits on one spot of a moving target | AimM, KillAuraD, F, G |
| AimK, AimL | whole mouse steps added once per tick (GCD fix, smoothing) | AimH, M |
| AimG, AimN | a mouse step of its own in fights; even acceleration | nothing: see below |
| AutoClickerF | tight click windows over all sessions | AutoClickerA-E, G-J |
| BlinkA, BlinkC | long uplink stalls (log only); holds of one length over 1 s | BlinkB, D, E, F |
| FakeLagB | own packets held and flushed every few ticks | FakeLagA, C, D; a constant short hold through its bunched clicks (AutoClickerD, I) and the late answers to knockbacks (KnockbackDelayE) |
| LagScoreA | the lag checks added up | the lag checks themselves |
| KnockbackDisplaceA | yaw flick in the hit's packet | KnockbackDisplaceB, C |
| HitboxC | edge hits over time | HitboxA, B, MisplaceB (keeps its aim readings) |
| VelocityD | the share of the knockback taken | PredictionA (the share is in its detail) |
| SpeedB, SpeedC, StepA, StepB | strafe direction, sprint speed without sprint, step height | PredictionA |
| NoSlowB, SprintB, SprintC, WTapC (2026-12-23) | item use, walls and Blindness, sneaking, sprint stops, each with its own search in the prediction | PredictionA, which now holds every tick to those rules at once (`input-rules.md`) |
| VelocityA, B, C, F, H, J | the knockback's first tick, the ten after it, its height, a few percent cut, each in open air | PredictionA |
| KeepSprintA, KeepSprintB | a sprint hit that keeps the speed, or slows it too much | PredictionA (KeepSprint in `input-rules.md`) |
| NoSlowA | full speed while using an item | PredictionA (NoSlow in `input-rules.md`) |
| FastLadderA | a climb over 0.1176 a tick | PredictionA |
| ScaffoldG | the same turn for every block click | ScaffoldD, E, I |
| TimerC | drift of the arrival times (a slow speed-up at high ping) | TimerA |
| KnockbackDelayA | knockbacks held above 21 ms | KnockbackDelayB, C |
| FastEatA, FastBowA, RegenA | eating, drawing and healing on extra ticks | TimerA, BadPacketsE |
| FlyA, FlyB, SpeedA | gravity in the air, ground claimed over air, speed above the keys' most | PredictionA (every move against the whole of vanilla's physics), GroundSpoofA, B (claimed ground) |
| AutoRespawnA | a respawn before the death screen's buttons work | nothing: it gives no advantage in a fight |
| ShiftA | a cheat switched on mid-session | the checks on that cheat |

FlyA, FlyB, SpeedA and AutoRespawnA followed on 2026-12-23, when the movement prediction had taken over: of 82 replays
that SpeedA confirmed PredictionA confirms 80, and of 27 for FlyA 24. The others are a trace without blocks, which the
prediction cannot judge, and claimed ground, which GroundSpoofA or B confirms.

AimD, G, I, K, L and N followed the same day. Over 4,609 replays they confirmed 71 between them, all but 4 confirmed by
another rule too: one trace of hits through a wall (AimI, the trace has no blocks), one seed of a smoothing, and the
simulated attacks AimG and AimN were kept for on 2026-12-22 (an assist that rounds to a sensitivity of its own, a linear
assist in whole counts). No recorded cheat turns like either.
In the red team five smoothing holes grew from 0.016 to 0.031-0.047 of the angle per tick and one from 0.117 to 0.136
(`docs/REDTEAM.md`).

ScaffoldG, VelocityF and VelocityH went with them: 4,609 replays confirm the same with and without them. In the red team
two knockback attacks grow, both with the prediction switched off: one shaved in the air (0 to 0.78 % per tick) and one
cut after a delay on the ground (0 to 1.17 %).

VelocityA, B, C and J, KeepSprintA and B, NoSlowA and FastLadderA followed when PredictionA judged knockback, hits, items
and climbs on every block by itself. On the red team's attacks and the traces that hold blocks nothing goes uncaught without
them. A sprint jump's 0.2 without a jump (`velocity-phantomjump`) takes up to 89 s to confirm, a few other attacks up to
18 s. The 13 recordings only they caught hold no blocks, which PredictionA needs; the corpus lists them as `pending`.
A climb is judged as soon as the look is a third of a degree off the ladder's axis (`ClimbAndVoidTest`); a scripted client that looks
along it to the last bit is seen only where the climb starts or ends.

TimerC and KnockbackDelayA followed on the same measurement: no replay is lost. A 1 % timer at 200 ms ping is confirmed
after 33 instead of 20 s, a Vape knockback delay of 25-75 ms after 4.2 instead of 3.1 s. The fastest
timer nothing catches in two minutes at 150 ms ping goes from 0.08 to 0.16 %. FakeLagC was tried too and stays:
no replay is lost without it, but Vape's dynamic FakeLag is confirmed after 33 instead of 3.6 s.

Five more were on the list and stay, because each is the only one that catches an attack. All but BacktrackB had no row in the
simulator, so the measurement could not see them; they have one now.

| Stays | The attack only it catches | Simulator row |
|---|---|---|
| BacktrackB | a Blink that holds just the server's packets for 2 s | `blink-slinky-in-2.0s` (corpus) |
| CriticalsC | the game slowed on the way down and caught up on the ground (Slinky's Timer mode) | `sim-criticals-timer-0.8` |
| KnockbackDelayB | every knockback held about 15 ms | `sim-kbdelay-15` |
| KnockbackDelayE | knockbacks held behind a client that stops ticking | `sim-kbdelay-frozen-250` |
| VelocityG | a hit added in every knockback tick | `sim-velocity-attack-reduce` |
