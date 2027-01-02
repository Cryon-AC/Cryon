# The 25 checks

An owner sees 25 checks: in `/ac menu`, `/ac checks`, alerts, bans, `violations.log` and `config.yml`. Each is made of
rules, one per kind of cheat, and an alert's hover text and the console name the rule in brackets: `Reach (A)`,
`AutoBlock (BlockHitA)`. The alert in chat says in plain words what the player did (`flags.properties`). `violations.log`
writes the same without the space: `Reach(A)`.

One cheat often gives itself away in more than one way, so a rule can have several **signs**: Wall (A), a hit through a
wall, is also judged by WallC and WallD. To an owner they are one rule, with one switch, one count and one name. Each
sign judges on its own, with its own buffer, threshold and margin, because they rest on different evidence and adding
them up would make both weaker.

- A sign keeps its ID (`WallC`) in traces, replays, telemetry, the player history and the documents in
  [checks/](checks/), which describe what each one measures. The hover text and `violations.log` (`sign=WallC`) say which
  one judged.
- **A new way to see a cheat that already has a rule becomes a sign of that rule** (one line in `RuleGroups` in `core`).
  Only a cheat no rule covers gets a rule of its own.
- A rule that moved to another family is still found by its former ID, and a config.yml that uses it is rewritten at
  start: KillAuraE and J are AutoBlockC and D, KillAuraI, O and P are TriggerBotA, B and C.
- In `config.yml` a rule is `checks.<check>.rules.<rule>`: its letter (`checks.Reach.rules.A`), or its whole ID when it
  came from another family (`checks.AutoBlock.rules.BlockHitA`). See [CONFIG.md](CONFIG.md#checks).
- `/ac toggle Reach` switches a check, `/ac toggle ReachA` a rule with its signs, `/ac toggle ReachB` one sign;
  `/ac checks Reach` lists a check's rules.
- The table in the code is `Check` in `core`; everything must belong to exactly one check (`CheckTest`).

| Check | What it catches | Rules |
|---|---|---|
| Reach | Hits or clicks players from further away than vanilla can. | ReachA (also ReachB, MisplaceB), ReachC, ReachD (also MisplaceA), AntiFireballA (also AntiFireballB) |
| Hitbox | Hits that only land because the target's hitbox was made bigger. | HitboxA (also HitboxB), HitboxD |
| KillAura | Attacks in an order, at targets or with turns no real client makes (KillAura, KnockbackDisplace, weapon swaps). | KillAuraA, KillAuraG, KillAuraH, KillAuraL, KillAuraM, KillAuraQ, KillAuraR, AutoToolB (also AutoToolC), KnockbackDisplaceC (also KnockbackDisplaceD) |
| AutoBlock | Blocks with the sword while hitting, or blocks as no hand can. | AutoBlockA (also AutoBlockB), AutoBlockC, AutoBlockD, BlockHitA, BlockHitB |
| TriggerBot | Clicks by itself when a player comes under the crosshair. | TriggerBotA, TriggerBotB, TriggerBotC |
| Aim | Rotations made by an aimbot or aim assist instead of a mouse. | AimH (also AimM), AimP, AimQ, AimR, KillAuraD |
| Wall | Hits through blocks, another player, a painting or an item frame. | WallA (also WallC, WallD), WallB (also WallE) |
| AutoClicker | Clicks too fast or too regular for a hand. | AutoClickerA (also AutoClickerC), AutoClickerD (also AutoClickerI), AutoClickerE (also AutoClickerG, AutoClickerH, AutoClickerJ) |
| Velocity | Times its jumps, hits or its connection to the knockback the server sent. | VelocityE (also VelocityI), VelocityG, KnockbackDelayB (also KnockbackDelayC, KnockbackDelayD, KnockbackDelayE) |
| HitTiming | Hits or resets its sprint with a timing no hand keeps (WTap, HitSelect). | HitSelectA (also HitSelectC), HitSelectB, WTapA (also WTapD, WTapE, WTapF), WTapB |
| Criticals | Critical hits without a real fall. | CriticalsC, CriticalsD |
| Crystal | Uses end crystals, respawn anchors or totems as no hand can (CrystalAura, AnchorAura, AutoTotem). | AnchorAuraA (also AnchorAuraB), AutoTotemA (also AutoTotemB, AutoTotemC), CrystalAuraA (also CrystalAuraB) |
| Movement | Moves where vanilla physics cannot lead: Speed, Fly, Jump, Sprint, NoFall, NoSlow, KeepSprint, less knockback, ladders, boats and mounts. | BadPacketsG, GroundSpoofA, GroundSpoofB, HorseJumpA, JumpA, JumpB, PredictionA, VehicleA (also VehicleB) |
| Phase | Moves into or through blocks (Phase, NoClip, VClip). | PhaseA (also PhaseB, PhaseC, PhaseD) |
| InventoryWalk | Walks, turns or sprints with an inventory open. | InventoryWalkA (also InventoryWalkC, InventoryWalkD, InventoryWalkE), InventoryWalkB |
| Timer | The client runs faster or slower than 20 ticks per second, or saves ticks up (TickBase). | TimerA, TimerB, TickBaseA (also TickBaseB) |
| Backtrack | Holds the server's packets back to hit targets where they were. | BacktrackA (also BacktrackB, BacktrackC, BacktrackI, BacktrackJ), BacktrackE, BacktrackF, BacktrackH (also BlinkG) |
| Blink | Holds its own packets back while the game keeps running (Blink, FakeLag). | BlinkB, BlinkD (also BlinkE, BlinkF), BlinkH, FakeLagA (also FakeLagD, FakeLagE), FakeLagC |
| PingSpoof | Fakes a ping or answers the server's probes wrongly. | PingSpoofA, PingSpoofB, PingSpoofC (also PingSpoofE, PingSpoofF), PingSpoofD (also PingSpoofG, PingSpoofH), BadPacketsA, BadPacketsB, BadPacketsQ, BadPacketsY |
| Scaffold | Places blocks it cannot see, reach or place that fast (Scaffold, Tower, FastPlace). | ScaffoldA (also ScaffoldB), ScaffoldC, ScaffoldD (also ScaffoldI), ScaffoldE, ScaffoldF, ScaffoldH, ScaffoldJ, FastPlaceA (also FastPlaceC), FastPlaceB |
| BlockBreak | Digs or uses blocks too fast, too many at once, through walls or as a bot (FastBreak, Nuker, AutoTool, AutoMine), or finds ores nobody can see (XRay). | AutoMineA, AutoMineB (also AutoMineC, AutoMineD, AutoMineE), AutoToolA, FastBreakA, InteractA (also InteractB), InteractC, InteractD (also InteractE), InteractF, NukerA, NukerB, NukerC, XRayA |
| AutoItem | Uses items and inventories faster than a human (ChestStealer, AutoPot, Refill, AutoFish). | AutoFishA, AutoFishB, AutoPotB (also AutoPotD), AutoPotC, AutoToolD, ChestStealerA, ChestStealerC (also ChestStealerB), ChestStealerD (also ChestStealerE), ChestStealerF, FastBowB, RefillA, RefillB, RefillC (also RefillD, RefillE), RefillF |
| BadPackets | Sends packets, or an order of packets, a vanilla client never sends. | BadPacketsC, BadPacketsD, BadPacketsE, BadPacketsF, BadPacketsH, BadPacketsI, BadPacketsJ, BadPacketsK, BadPacketsL, BadPacketsM, BadPacketsN, BadPacketsO, BadPacketsP, BadPacketsR, BadPacketsS, BadPacketsT, BadPacketsU, BadPacketsV, BadPacketsW, BadPacketsX, BadPacketsZ, PacketOrderA, PacketOrderB, PacketOrderC, PacketOrderD, PacketOrderE, PacketOrderF, PacketOrderG, PacketOrderH, VehicleC |
| Crasher | Sends packets that only exist to lag or crash the server. | CrasherA, CrasherB, CrasherC, CrasherD, CrasherE, CrasherF, CrasherG, CrasherH |
| Client | Joined with a forbidden or disguised client. | ClientA, ClientB, ClientC, ClientD, ClientE, ClientF, ClientG, ClientH, ClientI, ClientJ |
