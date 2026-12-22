# Removed checks

Taken out on 2026-12-22 in the clean-up from 247 checks to fewer and stronger ones. Each was measured on every real
trace and simulated cheat: nothing went uncaught without it, on the default settings. The ids are never used again; a
config or a violation history that still names one is read without an error. How each worked is in the git history.

| Removed | What it looked at | What catches it now |
|---|---|---|
| AimA, AimB, AimC, AimE, AimF, AimG, AimN | rotation heuristics (easing, tracking, repeated turns, crossings, sensitivity, acceleration) | AimD, H, I, K, L, M, P, KillAuraD, KillAuraN |
| AutoClickerF | tight click windows over all sessions | AutoClickerA-E, G-J |
| BlinkA, BlinkC | long uplink stalls (log only); holds of one length over 1 s | BlinkB, D, E, F |
| FakeLagB | own packets held and flushed every few ticks | FakeLagA, C, D; a constant short hold only through its bunched clicks (AutoClickerD, I) |
| LagScoreA | the lag checks added up | the lag checks themselves |
| KnockbackDelayB, KnockbackDelayE | short holds; holds behind a frozen client | KnockbackDelayA, C, D |
| KnockbackDisplaceA | yaw flick in the hit's packet | KnockbackDisplaceB, C |
| HitboxC | edge hits over time | HitboxA, B, MisplaceB (keeps its aim readings) |
| CriticalsC | slow ticks on the way down | CriticalsD, TimerA-C |
| VelocityD | the share of the knockback taken | PredictionA (the share is in its detail) |
| VelocityG | hits timed into the knockback tick | VelocityC, H, KeepSprintA |
| SpeedB, SpeedC, StepA, StepB | strafe direction, sprint speed without sprint, step height | PredictionA, SpeedA, WTapC |
| FastEatA, FastBowA, RegenA | eating, drawing and healing on extra ticks | TimerA, BadPacketsE |
| ShiftA | a cheat switched on mid-session | the checks on that cheat |

BacktrackB was on the list too, but it is the only one that catches a Blink that holds just the server's packets for 2 s
(`blink-slinky-in-2.0s`), so it stays.
