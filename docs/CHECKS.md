# The 24 checks

An owner sees 24 checks: in `/ac menu`, `/ac checks`, alerts, bans, `violations.log` and `config.yml`. Each is made of
rules, which look at the same cheat from different sides. A rule judges on its own, with its own buffer and limits, and
an alert names it in brackets: `Reach (A)`, `Aim (KillAuraD)`. `violations.log` writes the same without the space:
`Reach(A)`.

- A rule keeps its ID (`ReachA`) in traces, replays, telemetry, the player history and the documents in
  [checks/](checks/), which describe what each rule measures.
- In `config.yml` a rule is `checks.<check>.rules.<rule>`: its letter (`checks.Reach.rules.A`), or its whole ID when it
  came from another family (`checks.Reach.rules.MisplaceA`). See [CONFIG.md](CONFIG.md#checks).
- `/ac toggle Reach` switches a check, `/ac toggle ReachA` one rule; `/ac checks Reach` lists a check's rules.
- The table in the code is `Check` in `core`; a new rule must belong to exactly one check (`CheckTest`).

| Check | What it catches | Rules |
|---|---|---|
| Reach | Hits or clicks players from further away than vanilla can. | ReachA, ReachB, ReachC, ReachD; AntiFireballA, AntiFireballB; MisplaceA, MisplaceB |
| Hitbox | Hits that only land because the target's hitbox was made bigger. | HitboxA, HitboxB, HitboxD |
| KillAura | Attacks in an order, at targets or with turns no real client makes (KillAura, AutoBlock, KnockbackDisplace). | KillAuraA, KillAuraB, KillAuraE, KillAuraF, KillAuraG, KillAuraH, KillAuraI, KillAuraJ, KillAuraK, KillAuraL, KillAuraM; AnchorAuraA; AutoBlockA, AutoBlockB; AutoToolB; BadPacketsG; CrystalAuraA; KnockbackDisplaceB, KnockbackDisplaceC |
| Aim | Rotations made by an aimbot or aim assist instead of a mouse. | AimD, AimG, AimH, AimI, AimK, AimL, AimM, AimN, AimP; KillAuraD, KillAuraN |
| Wall | Hits through blocks or through another player. | WallA, WallB, WallC, WallD, WallE |
| AutoClicker | Clicks too fast or too regular for a hand. | AutoClickerA, AutoClickerB, AutoClickerC, AutoClickerD, AutoClickerE, AutoClickerG, AutoClickerH, AutoClickerI, AutoClickerJ |
| Velocity | Takes less knockback than the server sent, or takes it late. | VelocityA, VelocityB, VelocityC, VelocityE, VelocityF, VelocityG, VelocityH, VelocityI, VelocityJ; KnockbackDelayA, KnockbackDelayB, KnockbackDelayC, KnockbackDelayD, KnockbackDelayE |
| KeepSprint | Keeps its speed or its sprint after a sprint hit. | KeepSprintA, KeepSprintB; WTapB, WTapC |
| HitTiming | Hits, blocks or resets its sprint with a timing no hand keeps (WTap, HitSelect, BlockHit). | BlockHitA; HitSelectA, HitSelectB; WTapA, WTapD, WTapE |
| Criticals | Critical hits without a real fall. | CriticalsA, CriticalsB, CriticalsC, CriticalsD, CriticalsE |
| Movement | Moves where vanilla physics cannot lead: Speed, Fly, Jump, Sprint, NoFall, ladders and mounts. | FastLadderA; FlyA, FlyB; GroundSpoofA, GroundSpoofB; HorseJumpA; JumpA; PredictionA; SpeedA; SprintA, SprintB, SprintC; VehicleA, VehicleB |
| NoSlow | Is not slowed down while using an item. | NoSlowA, NoSlowB |
| Phase | Moves into or through blocks (Phase, NoClip, VClip). | PhaseA, PhaseB, PhaseC, PhaseD |
| InventoryWalk | Walks, turns or sprints with an inventory open. | InventoryWalkA, InventoryWalkB, InventoryWalkC, InventoryWalkD |
| Timer | The client runs faster or slower than 20 ticks per second, or saves ticks up (TickBase). | TimerA, TimerB, TimerC; TickBaseA, TickBaseB |
| Backtrack | Holds the server's packets back to hit targets where they were. | BacktrackA, BacktrackB, BacktrackC, BacktrackE, BacktrackF, BacktrackG; BlinkG |
| Blink | Holds its own packets back while the game keeps running (Blink, FakeLag). | BlinkB, BlinkD, BlinkE, BlinkF; FakeLagA, FakeLagC, FakeLagD |
| PingSpoof | Fakes a ping or answers the server's probes wrongly. | PingSpoofA, PingSpoofB, PingSpoofC, PingSpoofD, PingSpoofE, PingSpoofF, PingSpoofG, PingSpoofH; BadPacketsA, BadPacketsB, BadPacketsQ, BadPacketsY |
| Scaffold | Places blocks it cannot see, reach or place that fast (Scaffold, Tower, FastPlace). | ScaffoldA, ScaffoldB, ScaffoldC, ScaffoldD, ScaffoldE, ScaffoldF, ScaffoldG, ScaffoldH, ScaffoldI; FastPlaceA, FastPlaceB, FastPlaceC; TowerA |
| BlockBreak | Digs or uses blocks too fast, too many at once or through walls (FastBreak, Nuker, AutoTool). | AutoToolA; FastBreakA; InteractA, InteractB, InteractC, InteractD, InteractE, InteractF; NukerA, NukerB, NukerC |
| AutoItem | Uses items and inventories faster than a human (ChestStealer, AutoPot, Refill, AutoFish). | AutoFishA, AutoFishB; AutoPotA, AutoPotB, AutoPotC; AutoRespawnA; AutoTotemA; ChestStealerA, ChestStealerB, ChestStealerC; FastBowB; RefillA, RefillB |
| BadPackets | Sends packets, or an order of packets, a vanilla client never sends. | BadPacketsC, BadPacketsD, BadPacketsE, BadPacketsF, BadPacketsH, BadPacketsI, BadPacketsJ, BadPacketsK, BadPacketsL, BadPacketsM, BadPacketsN, BadPacketsO, BadPacketsP, BadPacketsR, BadPacketsS, BadPacketsT, BadPacketsU, BadPacketsV, BadPacketsW, BadPacketsX; PacketOrderA, PacketOrderB, PacketOrderC, PacketOrderD, PacketOrderE; VehicleC |
| Crasher | Sends packets that only exist to lag or crash the server. | CrasherA, CrasherB, CrasherC, CrasherD, CrasherE, CrasherF |
| Client | Joined with a forbidden or disguised client. | ClientA, ClientB, ClientC, ClientD, ClientE, ClientF, ClientG, ClientH, ClientI |
