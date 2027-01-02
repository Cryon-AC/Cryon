# The 23 checks

An owner sees 23 checks: in `/ac menu`, `/ac checks`, alerts, bans, `violations.log` and `config.yml`. Each is made of
rules, which look at the same cheat from different sides. A rule judges on its own, with its own buffer and limits, and
an alert's hover text and the console name it in brackets: `Reach (A)`, `Backtrack (BlinkG)`. The alert in chat says in
plain words what the player did (`flags.properties`). `violations.log` writes the same without the space:
`Reach(A)`.

- A rule keeps its ID (`ReachA`) in traces, replays, telemetry, the player history and the documents in
  [checks/](checks/), which describe what each rule measures.
- A rule that moved to another check is still found by its former ID, and a config.yml that uses it is rewritten at
  start: KillAuraI, O and P are TriggerBotA, B and C.
- In `config.yml` a rule is `checks.<check>.rules.<rule>`: its letter (`checks.Reach.rules.A`), or its whole ID when it
  came from another family (`checks.Reach.rules.MisplaceA`). See [CONFIG.md](CONFIG.md#checks).
- `/ac toggle Reach` switches a check, `/ac toggle ReachA` one rule; `/ac checks Reach` lists a check's rules.
- The table in the code is `Check` in `core`; a new rule must belong to exactly one check (`CheckTest`).

| Check | What it catches | Rules |
|---|---|---|
| Reach | Hits or clicks players from further away than vanilla can. | ReachA, ReachB, ReachC, ReachD; AntiFireballA, AntiFireballB; MisplaceA, MisplaceB |
| Hitbox | Hits that only land because the target's hitbox was made bigger. | HitboxA, HitboxB, HitboxD |
| KillAura | Attacks in an order, at targets or with turns no real client makes (KillAura, AutoBlock, KnockbackDisplace). | KillAuraA, KillAuraE, KillAuraG, KillAuraH, KillAuraJ, KillAuraL, KillAuraM, KillAuraQ, KillAuraR; AnchorAuraA, AnchorAuraB; AutoBlockA, AutoBlockB; AutoToolB, AutoToolC; BadPacketsG; CrystalAuraA, CrystalAuraB; KnockbackDisplaceC, KnockbackDisplaceD |
| TriggerBot | Clicks by itself when a player comes under the crosshair. | TriggerBotA, TriggerBotB, TriggerBotC |
| Aim | Rotations made by an aimbot or aim assist instead of a mouse. | AimH, AimM, AimP, AimQ, AimR; KillAuraD |
| Wall | Hits through blocks, another player, a painting or an item frame. | WallA, WallB, WallC, WallD, WallE |
| AutoClicker | Clicks too fast or too regular for a hand. | AutoClickerA, AutoClickerC, AutoClickerD, AutoClickerE, AutoClickerG, AutoClickerH, AutoClickerI, AutoClickerJ |
| Velocity | Takes less knockback than the server sent, or takes it late. | VelocityE, VelocityG, VelocityI; KnockbackDelayB, KnockbackDelayC, KnockbackDelayD, KnockbackDelayE |
| HitTiming | Hits, blocks or resets its sprint with a timing no hand keeps (WTap, HitSelect, BlockHit). | BlockHitA, BlockHitB; HitSelectA, HitSelectB, HitSelectC; WTapA, WTapB, WTapD, WTapE, WTapF |
| Criticals | Critical hits without a real fall. | CriticalsC, CriticalsD |
| Movement | Moves where vanilla physics cannot lead: Speed, Fly, Jump, Sprint, NoFall, NoSlow, KeepSprint, less knockback, ladders, boats and mounts. | GroundSpoofA, GroundSpoofB; HorseJumpA; JumpA, JumpB; PredictionA; VehicleA, VehicleB |
| Phase | Moves into or through blocks (Phase, NoClip, VClip). | PhaseA, PhaseB, PhaseC, PhaseD |
| InventoryWalk | Walks, turns or sprints with an inventory open. | InventoryWalkA, InventoryWalkB, InventoryWalkC, InventoryWalkD, InventoryWalkE |
| Timer | The client runs faster or slower than 20 ticks per second, or saves ticks up (TickBase). | TimerA, TimerB; TickBaseA, TickBaseB |
| Backtrack | Holds the server's packets back to hit targets where they were. | BacktrackA, BacktrackB, BacktrackC, BacktrackE, BacktrackF, BacktrackH, BacktrackI, BacktrackJ; BlinkG |
| Blink | Holds its own packets back while the game keeps running (Blink, FakeLag). | BlinkB, BlinkD, BlinkE, BlinkF, BlinkH; FakeLagA, FakeLagC, FakeLagD, FakeLagE |
| PingSpoof | Fakes a ping or answers the server's probes wrongly. | PingSpoofA, PingSpoofB, PingSpoofC, PingSpoofD, PingSpoofE, PingSpoofF, PingSpoofG, PingSpoofH; BadPacketsA, BadPacketsB, BadPacketsQ, BadPacketsY |
| Scaffold | Places blocks it cannot see, reach or place that fast (Scaffold, Tower, FastPlace). | ScaffoldA, ScaffoldB, ScaffoldC, ScaffoldD, ScaffoldE, ScaffoldF, ScaffoldH, ScaffoldI, ScaffoldJ; FastPlaceA, FastPlaceB, FastPlaceC |
| BlockBreak | Digs or uses blocks too fast, too many at once, through walls or as a bot (FastBreak, Nuker, AutoTool, AutoMine), or finds ores nobody can see (XRay). | AutoMineA, AutoMineB, AutoMineC, AutoMineD, AutoMineE; AutoToolA; FastBreakA; InteractA, InteractB, InteractC, InteractD, InteractE, InteractF; NukerA, NukerB, NukerC; XRayA |
| AutoItem | Uses items and inventories faster than a human (ChestStealer, AutoPot, Refill, AutoFish, item macros). | AutoFishA, AutoFishB; AutoPotB, AutoPotC, AutoPotD; AutoToolD; AutoTotemA, AutoTotemB, AutoTotemC; ChestStealerA, ChestStealerB, ChestStealerC, ChestStealerD, ChestStealerE, ChestStealerF; FastBowB; RefillA, RefillB, RefillC, RefillD, RefillE, RefillF |
| BadPackets | Sends packets, or an order of packets, a vanilla client never sends. | BadPacketsC, BadPacketsD, BadPacketsE, BadPacketsF, BadPacketsH, BadPacketsI, BadPacketsJ, BadPacketsK, BadPacketsL, BadPacketsM, BadPacketsN, BadPacketsO, BadPacketsP, BadPacketsR, BadPacketsS, BadPacketsT, BadPacketsU, BadPacketsV, BadPacketsW, BadPacketsX, BadPacketsZ; PacketOrderA, PacketOrderB, PacketOrderC, PacketOrderD, PacketOrderE, PacketOrderF, PacketOrderG, PacketOrderH; VehicleC |
| Crasher | Sends packets that only exist to lag or crash the server. | CrasherA, CrasherB, CrasherC, CrasherD, CrasherE, CrasherF, CrasherG, CrasherH |
| Client | Joined with a forbidden or disguised client. | ClientA, ClientB, ClientC, ClientD, ClientE, ClientF, ClientG, ClientH, ClientI, ClientJ |
