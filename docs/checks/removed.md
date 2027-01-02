# Removed checks

Taken out on 2026-12-22 in the clean-up from 247 checks to fewer and stronger ones. Each was measured on every real
trace and simulated cheat, and the attacks of its own unit tests were run against the rest: nothing went uncaught
without it, on the default settings. The ids are never used again; a
config or a violation history that still names one is read without an error. How each worked is in the git history.

| Removed | What it looked at | What catches it now |
|---|---|---|
| AimA, AimB, AimC, AimE, AimF | rotation heuristics (easing, tracking, pitch height, crossings) | AimH, M, P, KillAuraD |
| AimD | the same turn 6 times in 20 | AimH, M, P, KillAuraD |
| AimI | hits on one spot of a moving target | AimM, KillAuraD, G |
| AimK, AimL | whole mouse steps added once per tick (GCD fix, smoothing) | AimH, M |
| AimG, AimN | a mouse step of its own in fights; even acceleration | AimH, M, P, KillAuraD |
| AutoClickerB (2026-12-28) | slow click gaps that never come in pairs | AutoClickerE, H and I. Two fingers in turns (butterfly clicking) have the same gaps, and failed it at 13+ clicks a second (`autoclicker.md`). The clicker recordings it caught fail E too |
| AutoClickerF | tight click windows over all sessions | AutoClickerA, C-E, G-J |
| BacktrackG (2026-12-27) | a step of the fastest answers in 3 fights | BacktrackI, which sees holds a fifth as long, from a few more fights. Settings of BacktrackG in `config.yml` are removed at startup and not moved to BacktrackI |
| BlinkA, BlinkC | long uplink stalls (log only); holds of one length over 1 s | BlinkB, D, E, F |
| FakeLagB | own packets held and flushed every few ticks | FakeLagA, C, D; a constant short hold through its bunched clicks (AutoClickerD, I) and the late answers to knockbacks (KnockbackDelayE) |
| LagScoreA | the lag checks added up | the lag checks themselves |
| KnockbackDisplaceA | yaw flick in the hit's packet | KnockbackDisplaceC, D |
| KnockbackDisplaceB (2026-12-31) | the yaw held away for 2-5 ticks before the hit; off by default since 2026-11-17 | KnockbackDisplaceC (the angle), D (how the flicks are made). Honest players flick by hand, and B failed them |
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
| KillAuraK (2026-12-23) | hits on a fake player behind the view; off by default | the other KillAura checks on hits on real players |
| TriggerBotC, until then KillAuraP (2027-01-02) | clicks on invisible players, which only that client was told of for a fifth of a second | TriggerBotA, B and D, which judge the hits on real opponents. Modules that skip invisible players never clicked on one, and honest players lost a hit to one now and then |
| KillAuraB (2026-12-23) | two players hit in one tick | HitboxA (the look meets only one of them), KillAuraM, WallB |
| KillAuraN (2026-12-23) | a smoothed turn onto a new target | AimH (also the first tick of a turn) |
| TowerA (2026-12-24) | a tower faster than a jump | PredictionA, which now moves on blocks the client has just placed (24 of 24 red team towers, at most 0.2 s later) |
| SprintA (2026-12-24) | 1.21.2+: sprint without the forward key, or hungry | PredictionA (OmniSprint, HungrySprint in `input-rules.md`) |
| KillAuraF (2026-12-24) | a turn in one tick that ends on the centre and stays | AimH, KillAuraD, G, I |
| CriticalsA, B (2026-12-24) | a position too close to the last, or back at ground height, next to a hit | BadPacketsL (it drops the hit now), TimerA |
| CriticalsE (2026-12-24) | a hit after a hop no key makes | PredictionA, on the hop itself |
| AutoPotA (2026-12-24) | a slot switch or drop after a use in one tick | PacketOrderC |
| ShiftA | a cheat switched on mid-session | the checks on that cheat |

FlyA, FlyB, SpeedA and AutoRespawnA followed on 2026-12-23, when the movement prediction had taken over: of 82 replays
that SpeedA confirmed PredictionA confirms 80, and of 27 for FlyA 24. The others are a trace without blocks, which the
prediction cannot judge, and claimed ground, which GroundSpoofA or B confirms.

AimD, G, I, K, L and N followed the same day. Over 4,609 replays they confirmed 71 between them, all but 4 confirmed by
another rule too: one trace of hits through a wall (AimI, the trace has no blocks), one seed of a smoothing, and the
simulated attacks AimG and AimN were kept for on 2026-12-22 (an assist that rounds to a sensitivity of its own, a linear
assist in whole counts). No recorded cheat turns like either.

ScaffoldG, VelocityF and VelocityH went with them: 4,609 replays confirm the same with and without them. In the red team
two knockback attacks grow, both with the prediction switched off: one shaved in the air (0 to 0.78 % per tick) and one
cut after a delay on the ground (0 to 1.17 %).

VelocityA, B, C and J, KeepSprintA and B, NoSlowA and FastLadderA followed when PredictionA judged knockback, hits, items
and climbs on every block by itself. On the red team's attacks and the traces that hold blocks nothing goes uncaught without
them. The 13 recordings only they caught hold no blocks, which PredictionA needs; the corpus lists them as `pending`.

TimerC and KnockbackDelayA followed on the same measurement: no replay is lost. FakeLagC was tried too and stays: no
replay is lost without it, but `fakelag-cheat-02` is confirmed much later.

The seven of 2026-12-24 were measured on 5,135 replays: every one they confirmed is confirmed without them, except
`sim-tower-motion`, a scenario without blocks, which PredictionA cannot judge (`BridgeSimulationTest.motionTowerIsPredictionA`
runs the same tower with them). BadPacketsL has one trace of a legit player it confirms: about 30 identical setbacks
in a row while stuck in a block, where BadPacketsD already dropped hits.

AutoClickerC and D were on the list of 2026-12-24 too and stay: without C drag clicks get more room in the red team, and
without D a clicker that picks whole tick gaps.

Seven more were on the list of 2026-12-22 and stay, because each is the only one that catches an attack. The measurement could not
see them: BacktrackB and FakeLagA need calm time before the fight, which most recordings lack (`CorpusTest` adds it), and
the others had no row in the simulator; they have one now.

| Stays | The attack only it catches | Simulator row |
|---|---|---|
| BacktrackB | a Blink that holds just the server's packets for 2 s | `blink-cheat-04` (corpus) |
| FakeLagA | own packets held 200 ms and let go at the hit | `fakelag-cheat-04` (corpus, after a calm start) |
| KillAuraD | smoothed aim without whole mouse steps | `sim-aura-smooth-unrounded` |
| CriticalsC | the game slowed on the way down and caught up on the ground (Timer mode) | `sim-criticals-timer-0.8` |
| KnockbackDelayB | every knockback held about 15 ms | `sim-kbdelay-15` |
| KnockbackDelayE | knockbacks held behind a client that stops ticking | `sim-kbdelay-frozen-250` |
| VelocityG | a hit added in every knockback tick | `sim-velocity-attack-reduce` |
