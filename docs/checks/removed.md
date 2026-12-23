# Removed checks

Taken out on 2026-12-22 in the clean-up from 247 checks to fewer and stronger ones. Each was measured on every real
trace and simulated cheat, and the attacks of its own unit tests were run against the rest: nothing went uncaught
without it, on the default settings. The ids are never used again; a
config or a violation history that still names one is read without an error. How each worked is in the git history.

| Removed | What it looked at | What catches it now |
|---|---|---|
| AimA, AimB, AimC, AimE, AimF | rotation heuristics (easing, tracking, pitch height, crossings) | AimD, G, H, I, K, L, M, N, P, KillAuraD, KillAuraN |
| AutoClickerF | tight click windows over all sessions | AutoClickerA-E, G-J |
| BlinkA, BlinkC | long uplink stalls (log only); holds of one length over 1 s | BlinkB, D, E, F |
| FakeLagB | own packets held and flushed every few ticks | FakeLagA, C, D; a constant short hold through its bunched clicks (AutoClickerD, I) and the late answers to knockbacks (KnockbackDelayE) |
| LagScoreA | the lag checks added up | the lag checks themselves |
| KnockbackDisplaceA | yaw flick in the hit's packet | KnockbackDisplaceB, C |
| HitboxC | edge hits over time | HitboxA, B, MisplaceB (keeps its aim readings) |
| VelocityD | the share of the knockback taken | PredictionA (the share is in its detail) |
| SpeedB, SpeedC, StepA, StepB | strafe direction, sprint speed without sprint, step height | PredictionA |
| NoSlowB, SprintB, SprintC, WTapC (2026-12-23) | item use, walls and Blindness, sneaking, sprint stops, each with its own search in the prediction | PredictionA, which now holds every tick to those rules at once (`input-rules.md`) |
| FastEatA, FastBowA, RegenA | eating, drawing and healing on extra ticks | TimerA, BadPacketsE |
| FlyA, FlyB, SpeedA | gravity in the air, ground claimed over air, speed above the keys' most | PredictionA (every move against the whole of vanilla's physics), GroundSpoofA, B (claimed ground) |
| AutoRespawnA | a respawn before the death screen's buttons work | nothing: it gives no advantage in a fight |
| ShiftA | a cheat switched on mid-session | the checks on that cheat |

FlyA, FlyB, SpeedA and AutoRespawnA followed on 2026-12-23, when the movement prediction had taken over: of 82 replays
that SpeedA confirmed PredictionA confirms 80, and of 27 for FlyA 24. The others are a trace without blocks, which the
prediction cannot judge, and claimed ground, which GroundSpoofA or B confirms.

Seven more were on the list and stay, because each is the only one that catches an attack. The last six had no row in the
simulator, so the measurement could not see them; they have one now.

| Stays | The attack only it catches | Simulator row |
|---|---|---|
| BacktrackB | a Blink that holds just the server's packets for 2 s | `blink-slinky-in-2.0s` (corpus) |
| AimG | an assist that rounds its turns to a sensitivity of its own | `sim-aim-other-sensitivity` |
| AimN | a linear assist in whole mouse counts, spread over the frames | `sim-aim-linear-counts` |
| CriticalsC | the game slowed on the way down and caught up on the ground (Slinky's Timer mode) | `sim-criticals-timer-0.8` |
| KnockbackDelayB | every knockback held about 15 ms | `sim-kbdelay-15` |
| KnockbackDelayE | knockbacks held behind a client that stops ticking | `sim-kbdelay-frozen-250` |
| VelocityG | a hit added in every knockback tick | `sim-velocity-attack-reduce` |
