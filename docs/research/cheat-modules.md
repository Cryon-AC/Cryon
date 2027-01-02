# Cheat-client modules: coverage map (2026-12-22)

Every module of the public open-source cheat clients that a server can see, with the simulator or red-team profile that
plays it and the checks that catch it. Issue #267. Sources: the module lists and documented behaviour (module pages,
settings, mode names) of LiquidBounce legacy (1.8.9) and nextgen (1.20+), FDPClient, Raven B+/bS, Vestige, Augustus and
Tenacity (1.8.9), Meteor, Wurst and Thunderhack (1.20+). Research only: no cheat code was read or taken.

Profiles: `sim-*` is a `SimScenarios` pattern (`docs/SIMULATOR.md`, replayed on every build), a plain id is a `RedTeam`
attack (`docs/REDTEAM.md`), "unit" means the check's own core tests only. The red team keeps how much
of each cheat still passes; this map only says whether a module is played at all and what flags it.

| Mark | Meaning |
|---|---|
| ✅ | Played by a profile (join-time client checks: by unit tests); the checks named catch the module's default settings. Tuned-down settings: `docs/REDTEAM.md`. |
| ⏳ | No profile yet; the area's owner (issue) adds it. Checks that target it are named. |
| 🔒 | Played, not caught in every form. Tracked privately; the issue names the check and the fix. |
| — | Nothing a server sees, or not possible against a 1.8.8 server. |

Client keys: LB (LiquidBounce legacy), LBn (nextgen), FDP, RV (Raven), VS (Vestige), AU (Augustus), TN (Tenacity),
MT (Meteor), WU (Wurst), TH (Thunderhack). Most modules exist in most clients under one of the names listed.

## Combat

| Module (also called) | Clients | Profile | Caught by | |
|---|---|---|---|---|
| KillAura (Aura, ForceField, MultiAura, Switch, LegitAura) | all | `KillAuraSimulation`, `aim-*`, `sim-wall-aura-*`, `sim-shift-closet-aura` | KillAuraA-N, AimA-O, WallA-E, HitboxA, ShiftA | ✅ red team #243, #244 |
| KillAura AutoBlock (packet, fake, interact) | LB FDP RV VS | `sim-autoblock-range-6`, `sim-bypass-autoblock-range-3.3` | ReachC, AutoBlockD, AutoBlockA/B | ✅ |
| TriggerBot (ClickAura) | LB WU RV | `sim-triggerbot-hand`, `TriggerTrapTest`, `ChargedFightSimulation` | TriggerBotC (trap), TriggerBotA; TriggerBotB on a modern server | ⏳ #243 |
| Aimbot, AimAssist | LB LBn RV VS WU | `aim-smoothing-*`, `aim-assist-yaw-only` | AimH/M/P, TriggerBotA | ✅ |
| Reach | all | `sim-reach-*`, `reach-*`, `misplace-*` | ReachA-D, HitboxB, MisplaceA/B | ✅ |
| HitBox (Hitboxes, Expand) | LB LBn FDP RV MT | `hitbox-*`, `sim-hitbox-0.1-blockhit` | HitboxB-D | ✅ |
| Backtrack (smart, legacy, on hit) | LB LBn FDP RV VS | `sim-backtrack-*`, `sim-bypass-smart-backtrack*`, `backtrack-*` | BacktrackA-G, HitboxB | ✅ |
| FakeLag (LagRange) | LBn FDP RV VS | `sim-fakelag-300`, `sim-bypass-random-fakelag`, `sim-bypass-lagrange-*`, `fakelag-*`, `lagrange-*` | FakeLagA-D, BlinkD | ✅ |
| TickBase | LBn FDP | `sim-bypass-tickbase-*`, `tickbase-*`, `tickbank-*` (#264) | TickBaseA/B, TimerA | ✅ |
| TimerRange | LBn FDP | `sim-bypass-timerrange` | TimerB | ✅ |
| Criticals (Packet, NoGround, Jump, LowJump, Hop, Visual) | all | `CriticalsTraceTest`, unit | BadPacketsL, TimerA, PredictionA, CriticalsC, D, GroundSpoofB | ⏳ #82 |
| Velocity, AntiKnockback (Simple, Cancel, Reverse, Jump reset, Delay, transaction modes) | all | `velocity-*` (+ #258) | VelocityA-J, KnockbackDelayB-E, PredictionA | ✅ #248 |
| KeepSprint | LBn FDP RV | corpus `keepsprint-*` | KeepSprintA/B | ✅ |
| SuperKnockback, WTap, MoreKB (Packet, WTap, SprintTap) | LB LBn FDP RV | `sim-wtap-module-*`, `wtap-*` | WTapA-E | ✅ |
| HitSelect | RV VS | `sim-hitselect-10`, `hitselect-10` | HitSelectA/B | ✅ |
| HitSelect that keeps the swings of the hits it takes away | not in the lists read | `sim-hitselect-swing-only` | HitSelectC | ✅ |
| AutoClicker (jitter, butterfly, drag, "human") | LB LBn RV VS AU MT | `sim-autoclicker-*`, `clicker-*` | AutoClickerA-J | ✅ |
| BlockHit, AutoBlock (legit) | RV VS | `sim-legit-blockhit-*`, `wtap-blockhit` | AutoBlockA/B; a plain block after the hit is what a hand does | ✅ |
| AutoBlock that holds packets (blink, lag) so the block stays up | not in the lists read | `sim-autoblock-*`, `autoblock-*` | BlockHitA, FakeLagD | ✅ red team #426 |
| AutoBlock on the own hurt time (blocks right before the next hit can land) | not in the lists read | `sim-autoblock-hurt-time-*` | BlockHitB | ✅ |
| AntiBot, Teams (target filters) | all | none: a target filter sends nothing | - | - |
| AutoPot, AutoHeal, AutoGapple, AutoPotion | LB FDP RV VS AU WU MT | `sim-autopot`, `sim-autopot-spread` | AutoPotB, C, D, PacketOrderC, BadPacketsK | ✅ |
| AutoSoup, AutoHead | LB FDP WU | `sim-autosoup` | PacketOrderC, D | ✅ |
| BowAimbot (silent), ProjectileAimbot, Quiver, Trueshot | LB LBn FDP MT WU | `sim-bowaimbot-silent` | FastBowB | ✅ |
| FastBow, BowSpam | LB FDP MT | `sim-fastbow` | FastBowA, TimerA, BadPacketsD/E/I | ✅ |
| AutoBow (release at full draw), AutoRod | LB LBn FDP | none | nothing to see beyond a hand's timing | — |
| AutoWeapon (spoof), MultiActions | LB LBn FDP MT | unit; `sim19-*mace*`, `sim19-attribute-swap`, `sim19-stun-slam*` | PacketOrderC, AutoBlockC; AutoToolC on a modern server | ⏳ #243 |
| Ignite, AutoTrap, AutoWeb, BlockTrap | LBn MT | unit | Interact, FastPlace | ⏳ #225 |
| TpAura, InfiniteAura | LBn WU | none | PredictionA, ReachA | ⏳ #224, #231 |
| AntiFireball (ProjectilePuncher) | LBn FDP | `sim-antifireball`, `-no-rotate`, `-small` | AntiFireballA/B | 🔒 |
| CrystalAura, AnchorAura | LBn MT TH WU | `sim19-crystalaura*`, `sim19-crystal-triggerbot`, `sim19-anchoraura*` | CrystalAuraA, AnchorAuraA on a modern server (a 1.8.8 server has neither); the client rules they break are judged on both (`modern-clients.md`, section 5) | 🔒 |
| AutoTotem, Offhand, AutoDoubleHand | LBn MT TH WU | `sim19-autototem*` | AutoTotemA, AutoTotemB and AutoTotemC on a modern server; without an open inventory also RefillA/B, InventoryWalkC on both (`modern-clients.md`, section 5) | 🔒 |
| MaceKill | LBn MT TH WU | `sim19-mace-kill*` | PacketOrderF, TimerA; over several ticks PredictionA, GroundSpoofB on a modern server (`modern-clients.md`, section 5) | 🔒 |
| Surround, SelfTrap, AutoWeb, Burrow, AutoCity, AutoAnvil | LBn MT TH WU | none | Blocks placed as any others, only faster than a hand turns: two in one tick FastPlaceB and PacketOrderA, without a look at them ScaffoldA and ScaffoldB, turned to them for the click only ScaffoldD and ScaffoldI, a made-up point or number on a modern server InteractF | — |
| NoMissCooldown, ElytraTarget | LBn MT TH WU | none | 1.9+ items and mechanics a 1.8.8 server does not have; the client rules they break are judged for 1.9+ clients (`modern-clients.md`, section 5) | — |

## Movement

| Module (also called) | Clients | Profile | Caught by | |
|---|---|---|---|---|
| Speed (BHop, LowHop, YPort, OnGround, Strafe, NCP, Verus, Vulcan, Hypixel) | all | `air-motion`, `jump-motion`, `speed-omit`, lowhop and strafe (#250) | PredictionA | ✅ #224 |
| Fly, Glide, Jetpack, AirJump, Damage fly | all | `glide-motion`, `highjump-motion` | PredictionA | ✅ #224 |
| HighJump | LB LBn FDP MT WU | `highjump-motion` | PredictionA | ✅ |
| LongJump | LB LBn FDP MT | none | PredictionA | ⏳ #224 |
| Step, ReverseStep, FastFall | all | step and fastfall (#250) | StepA/B, PredictionA | ✅ #224 |
| NoFall (SpoofGround, Packet, MLG, Blink) | all | smart NoFall (#250) | GroundSpoofA, PredictionA | ✅ #224 |
| AntiHunger | LB MT WU | none | GroundSpoofB | ⏳ #224 |
| Spider, WallClimb | all | `spider-motion` | PredictionA | ✅ |
| FastClimb, FastLadder, AirLadder | LB LBn MT WU | `ladder-speed`, `ladder-speed-omit` | FastLadderA, PredictionA | ✅ |
| Jesus, LiquidWalk, Dolphin, WaterSpeed | all | `water-speed`, `water-lift`, Jesus Solid (#250) | PredictionA | ✅ |
| NoWeb | LB LBn FDP MT WU | `web-speed` | PredictionA | ✅ |
| NoSlow (items, soul sand, slime, sneak) | all | `noslow-motion`, `soulsand-speed`, `slime-speed`, `sneak-speed` | NoSlowA/B, PredictionA | ✅ |
| IceSpeed, Slippy | LB MT | `ice-speed` | PredictionA | ✅ |
| Sprint (Omni, AllDirections, Hungry) | all | `sneak-sprint` | PredictionA | ⏳ OmniSprint: #41 |
| NoJumpDelay | LB LBn | `nojumpdelay`, `nojumpdelay-random` | JumpA | ✅ #224 |
| Phase, NoClip, Clip, HClip, VClip | LB LBn FDP MT | `phase-*` | PhaseA-D | ✅ |
| Blink | LB LBn FDP RV VS MT | `sim-blink-*`, `blink`, `blink-all` | BlinkA-G | ✅ |
| Freeze, Freecam | LBn MT WU LB | none public | Timer, Blink | 🔒 #241 |
| Strafe, TargetStrafe | LB LBn FDP | strafe (#250) | PredictionA | ✅ |
| Teleport, ClickTP, AntiVoid | LB LBn FDP MT WU | none | PredictionA, BadPacketsM | ⏳ #224 |
| InventoryMove (InvWalk, GUIMove) | all | `sim-invmove`, `sim-invmove-rotate`, unit (C) | InventoryWalkA-C | ✅ #223 |
| PerfectHorseJump | LB FDP | `sim-perfect-horse-jump` | HorseJumpA | ✅ |
| BoatFly, VehicleControl, EntitySpeed, EntityControl | LBn MT WU | `:live-test:clientOracleTest` | a 1.8.8 server moves the vehicle itself (`docs/checks/horsejump.md`), BadPacketsP for steer values; modern servers: VehicleA-C | ✅ |
| Parkour, AutoJump, SafeWalk, AutoWalk, AntiAFK | all | `sim-legit-bridge-*` | keys a hand presses | — |
| Eagle (FastBridge, LegitScaffold) | LB LBn FDP | `scaffold-eagle` | a sneak timed to the edge is what a hand does | — #126 |
| ElytraFly, ElytraBoost, TridentBoost, AutoWasp, NoLevitation, AutoWindCharge, NoPose | LBn MT WU TH | none | 1.9+ only | — |

## Player and world

| Module (also called) | Clients | Profile | Caught by | |
|---|---|---|---|---|
| Refill (Replenish, AutoRefill, Restock) | LBn MT WU | `sim-refill-no-open`, `sim-refill-simulated`, `sim-refill-slow` | RefillA/B/C | ✅ |
| AutoArmor, ElytraSwapper | all | same clicks as `sim-refill-*` | RefillA/B (named AutoArmor), AutoClickerF, RefillF; on a modern server for an elytra used from the hotbar BadPacketsK and PacketOrderC | ✅ #223 |
| InvManager (InventoryCleaner, ChestCleaner, AutoDrop) | all | `sim-invmanager-silent`, `sim-invmanager-no-open`, `sim-refill-*` | RefillA/B (named InvManager), InventoryWalkA/B | ✅ #223 |
| ChestStealer (AutoSteal) | all | `sim-cheststealer`, `sim-cheststealer-instant`, `sim-cheststealer-slow*` | ChestStealerA-D | ✅ |
| FastUse, FastEat (Instant, NCP, Timer) | LB LBn FDP | `sim-fastuse-*` | FastEatA, TimerA, BadPacketsE | ✅ |
| Regen, Zoot | LB FDP | `sim-regen-100`, `sim-regen-10` | RegenA, TimerA, BadPacketsE | ✅ |
| PotionSaver | LB | none public | Timer, Blink | 🔒 #241 |
| AutoFish | LB LBn FDP MT WU | `sim-autofish`, `sim-autofish-baits` | AutoFishA, AutoFishB | ✅ |
| AutoRespawn | LB LBn FDP MT WU | – | – | no advantage, check removed |
| NoRotate (NoRotateSet) | LB LBn FDP MT | `sim-norotate` | BadPacketsJ | ✅ |
| Derp, HeadRoll, Spinbot | LB FDP WU | `sim-derp` (toggled) | BadPacketsC | 🔒 #223 |
| AutoTool | all | unit | AutoToolA | ⏳ #225 |
| FastBreak, SpeedMine, PacketMine, InstantRebreak, NoSlowBreak | all | unit | FastBreakA, NukerC | ⏳ #82, #225 |
| FastPlace | all | unit | FastPlaceA-C | ⏳ #82, #225 |
| GhostHand, block Reach, NoBlockInteract, LiquidInteract | LB LBn MT | unit | InteractA-D | ⏳ #82, #225 |
| Nuker, Fucker (BedNuker, BedBreaker), CivBreak, SpeedNuker, Excavator | all | unit | NukerA-C, InteractA-D, FastBreakA | ⏳ #225 |
| Scaffold (Telly, Keep-Y, Expand, Godbridge, Snap), Tower | all | `sim-scaffold-*`, `scaffold-*`, `tower-*` | ScaffoldA-I, PredictionA | ✅ #126, #225 |
| AirPlace, LiquidPlace, BlockIn, AutoBuild, HoleFiller, ChestAura | LB LBn MT WU | unit | FastPlace, Interact, Scaffold | ⏳ #225 |

## Exploit and misc

| Module (also called) | Clients | Profile | Caught by | |
|---|---|---|---|---|
| PingSpoof | LB LBn FDP | `sim-bypass-pingspoof-*`, `pingspoof*` | PingSpoofA-H, HitboxA | ✅ |
| Disabler, transaction and keep-alive modes | LB LBn FDP | the PingSpoof and Blink profiles | PingSpoofA-H, BlinkA-G | ✅ #241 |
| Disabler, other modes (sprint, sneak, abilities, vehicle/input, place, digging) | LB LBn FDP AU | `sim-disabler-*` | WTapB, BadPacketsF/O/R/T/X | ✅ |
| ServerCrasher (Crasher, Kaboom) | LB WU | `PacketFuzzTest` chaos, `CrasherFeed` | CrasherA-E | ✅ #223 |
| Brand and channel spoofing (ClientSpoof) | LB FDP | unit | ClientA-I | ✅ |
| Plugins (tab-complete scan), ResourcePackSpoof, Spammer, AutoLeave, AutoLog, AutoQueue, AutoShop, NameProtect | most | none | vanilla packets, or nothing a server sees | — |
| ESP, Tracers, Nametags, Chams, XRay, Fullbright, Radar, Trajectories, Freelook | all | Anti-ESP (`docs/checks/anti-esp.md`), arrow path blocker (`docs/checks/arrow-path.md`) | the server hides what it can | — #242 |

## 1.7.10 and 1.9+ clients

The profiles above are 1.8.9 clients. 1.7.10 clients through ViaRewind get every check; their automation profiles
(`sim17-*`, as for combat) are not written yet. 1.9+ clients through ViaVersion get the checks in `Session.fullChecks()`
and the version branches in progress (#261); the 1.9+-only modules in the tables need items a 1.8.8 server does not
have. Both are on the gap list in #267.
