# Credits

Cryon is released under the [GNU General Public License v3.0](LICENSE). This file is the single place that says
what was copied from or inspired by other projects. Source files that contain copied code keep only the original
project's one-line copyright notice; everything else is listed here.

## Copied code

Code taken from another project and kept (possibly modified) in this repository.

| File | Source | License | What was taken |
|---|---|---|---|
| `geometry/.../FastMath.java` | GrimAC `utils/math/LegacyFastMath.java` ([GrimAnticheat/Grim](https://github.com/GrimAnticheat/Grim)), which reproduces OptiFine's 1.8 `MathHelper` "Fast Math" | GPL-3.0 | The 4096-entry sine table (half a step in, right angles exact) and its `sin`/`cos` lookups, as they are. Used by PredictionA for clients with OptiFine Fast Math on. |
| `geometry/.../ModernFastMath.java` | GrimAC `utils/math/OptifineFastMath.java` ([GrimAnticheat/Grim](https://github.com/GrimAnticheat/Grim)) | GPL-3.0 | The newer OptiFine table (no half step, entries rounded to 8 decimals, cosine a quarter table on), which Lunar ships. The predictor's choice between the two tables is our own. Also tried as a fourth exact look vector by Reach/Hitbox, walls, scaffold and interact (2026-12-06). Indexed in double from 1.21.11 on, as GrimAC's `V1_21_11OptifineFastMath.java` does (2027-01-02). |
| `replay/src/test/.../replay/grim/GrimReach.java` (test code, benchmark only) | GrimAC `checks/impl/combat/Reach.java` and `Hitboxes` ([GrimAnticheat/Grim](https://github.com/GrimAnticheat/Grim) at `509db82`) | GPL-3.0 | The 1.7/1.8 branch of Grim's reach check, ported to the trace's events: the attack queue, the measurement on the next flying packet or transaction answer, the rays from both eye heights along the current and (last yaw, current pitch) look, `maxReach + 3` long, and the box margin (threshold 0.0005, `0.1f` border, 0.03 when the movement before last had no position). For 1.9+ clients (2026-12-21) the `canSkipTicks` branch: no border, the move threshold always (0.03, 0.0002 from 1.18.2), the third look (last yaw, last pitch) and `getPossibleEyeHeights`' three heights. Used only by `GrimBenchmarkTest` and `GrimViaComparisonTest` to compare Cryon with Grim. |
| `replay/src/test/.../replay/grim/GrimEntity.java` (test code) | GrimAC `utils/data/interpolation/LegacyEntityInterpolation.java`, `utils/data/ReachInterpolationData.java`, `PacketEntityReplication` | GPL-3.0 | Grim's transaction-split entity positions for 1.7/1.8 clients: old and new interpolation box, 3 steps for living entities, low/high bounds, the union of both until the second transaction, the pre-1.16.2 non-relative teleport growth, and (1.9+) the high bound at the last step while ticks may be skipped (`isTickingReliablyFor`). |
| `replay/src/test/.../replay/grim/GrimTimer.java` (test code) | GrimAC `checks/impl/timer/Timer.java`, `TimerLimit.java`, `NegativeTimer.java` | GPL-3.0 | The balance against the transaction-proven clock (drift 120 ms, TimerLimit's 1000 ms cap, NegativeTimer's 1200 ms), Timer cancelling the packets it flags. |
| `replay/src/test/.../replay/grim/GrimReference.java` (test code) | GrimAC `GrimPlayer.addTransactionResponse`, `LatencyUtils`, `CheckManagerListener` (flying order), `checks/impl/misc/TransactionOrder`, `checks/impl/badpackets/BadPacketsO`, `max-transaction-time`, default `config.yml` and `punishments.yml` | GPL-3.0 | Transaction handling and real-time tasks, the packet order Grim runs its listeners in, the two packet-order checks, the 60 s transaction timeout, and the alert thresholds of the default punishment groups (Reach 1, Hitboxes 5, Simulation 100, Misc 10, BadPackets 20, violations kept 300 s). |

No other source file contains code copied from another project. The four `grim/` files are test code: they never ship in
the plugin jar and exist only so `GrimBenchmarkTest` ([docs/GRIM-BENCHMARK.md](docs/GRIM-BENCHMARK.md)) can measure Cryon
against Grim on the same inputs.

Copyright lines: a file keeps the one-line notice of the source it was copied from. `GrimReach.java` and
`GrimEntity.java` carry `Copyright (C) 2021 DefineOutside`, the notice of Grim's `Reach.java` and
`ReachInterpolationData.java`. The other sources (`LegacyFastMath`, `OptifineFastMath`, `Timer`, `TimerLimit`,
`NegativeTimer`, `GrimPlayer`, `LatencyUtils`, `TransactionOrder`, `BadPacketsO`, `CheckManagerListener`) carry no
copyright header of their own, so ours names the GrimAC contributors. The sine tables in the two `FastMath` files are
computed at class load from OptiFine's formula; no OptiFine code or data is in this repository.

Licenses verified on 2026-12-22 against each project's `LICENSE` file: GrimAC (GPL-3.0), Updated-NoCheatPlus,
Hawk, Nemesis, Medusa, LiquidBounce (all GPL-3.0), AntiCheatAddition (GPL-3.0, 2026-12-31), GrimML (MIT, 2026-12-31), KarhuAC (MIT), PacketEvents (GPL-3.0), bStats Metrics (MIT),
Adventure and examination (MIT), ViaVersion (GPL-3.0), BungeeCord and SpecialSource (BSD-3-Clause), Velocity API
(`api/`, MIT), Shadow (Apache-2.0), FML 1.7.10 (LGPL-2.1, MCP data excluded, see Dependencies). All are compatible
with GPL-3.0 for the use made of them.

Audit (2026-12-22): every source file was compared line by line with the sources of GrimAC, Updated-NoCheatPlus, Hawk,
Nemesis and Medusa. Apart from the files above, the only shared lines are PacketEvents/Bukkit API boilerplate (event
handler signatures, wrapper constructors).

## Ideas (no code copied)

Ideas, detection approaches or packet rules learned from other anticheats and reimplemented here from scratch for the
1.8.9 protocol. Closed-source anticheats were studied only through their public documentation and resource pages.

### GrimAC ([GrimAnticheat/Grim](https://github.com/GrimAnticheat/Grim), GPL-3.0)

| Our check / module | Grim source | What we took and what we changed |
|---|---|---|
| PredictionA (`core/.../movement/`) | Movement prediction engine | The approach: predict every input the client could have pressed and follow the client's position. The physics model is our own, written for 1.8.9 only. |
| PredictionA setback | `SetbackTeleportUtil` | Teleport to a position the prediction accepts and keep the player's velocity. Ours: the target is where the closest 1.8.9 input ends the first failed tick, its motion is resent as `S12` right after the `S08`, and the answer tick is judged with an unknown on-ground so a setback never lends a jump. |
| PredictionA, several pending velocities | `KnockbackHandler`/`ExplosionHandler` (first maybe-handled and newest knockback) | The idea that a velocity whose transaction may or may not be answered is a set of possibilities to try, not a reason to skip the tick. Ours tries every prefix of the pending velocities in write order (`S12` sets, `S27` adds), merges prefixes that leave the same motion, and requires the newest once the transaction after it is answered (#88). No code copied. |
| PredictionA, 1.8 edge cases | `predictionengine/`, `utils/nmsutil/`, `CollisionData`, `UncertaintyHandler.isNearGlitchyBlock` | Checklist only, no code copied: every case where Grim treats 1.7/1.8 clients differently was compared with our engine (`docs/checks/prediction.md`). Grim's note that 1.8 chests and anvils have "glitched" boxes led to the shared-bounds model; Grim gives slack near them, ours tries the exact variants the client can hold. |
| PhaseA-D | Collision checks | Replay the client's own collision rule instead of fixed limits (Grim's `Phase`: a box may not enter a collision box it was not in). Own models. |
| ReachA/B, HitboxA/B | Transaction-based entity tracking, `block-impossible-hits` | Track other players as the client saw them using transaction answers; cancel hits that are impossible. Own geometry, stricter (both eye positions, every candidate position). |
| Velocity, KnockbackDelayB, PredictionA (`OutboundBridge`) | `KnockbackHandler` ("wrap velocity between two transactions") | A transaction written right before the player's own `S12` (same flush) and one right after it, so the velocity sits between two answers with nothing else between them. Own checks on top. |
| BacktrackA-D, FakeLag, Blink | Transaction-based latency handling, transaction timeout | Latency from transaction answers; only a client that stops answering for a long time is judged as such. Own checks for held/delayed streams, which Grim does not have. |
| TimerA/B | `Timer` (balance clamped to the clock proven by transactions) | Same lower bound on the client's clock. Own implementation, plus a slow-timer check and catch-up time bound to the frame that answered the transactions. |
| Timer, Velocity and PredictionA for 1.9+ clients (`core/.../version/TickGaps.java`, `Protocols`) | `NegativeTimer` (resets on point-three ticks), `getMovementThreshold`, `PointThreeEstimator`, the per-version branches in the movement engine | The idea of judging newer clients as version branches in one engine, and the version facts read there (motion cutoff 0.003 from 1.9, 1.21.5 horizontal cutoff by length, 1.14 axis order, 1.16.2 sneak edges in the air), checked against the decompiled clients. The proof of adjacent ticks from the fall and how Velocity widens its slack are our own. No code copied. |
| BadPacketsA-F, KillAuraA | `PacketOrder`, BadPackets and duplicate-rotation checks | Exact 1.8.9 packet-order and packet-content rules. |
| PacketOrderD (2026-12-22, #268) | `checks/impl/packetorder/PacketOrderG.java`, `PacketOrderK.java`, `PacketOrderL.java` | Ideas only, no code copied: inventory open, drop and window input against the tick's other actions. Ours takes the order from the decompiled 1.8.9 and 1.7.10 `Minecraft.runTick` (screen input, then inventory key, drop key, clicks) and judges only the rules that hold with any key state. |
| PacketOrderE (2026-12-22, #268) | `checks/impl/packetorder/PacketOrderA.java` | Idea only, no code copied: pickup and quick-move clicks in one tick. Ours is proven from the decompiled 1.8.9 and 1.7.10 `GuiContainer` and leaves out the held stack dropped outside the window, which vanilla sends the same way with shift down. |
| PacketOrderF, PacketOrderG (2026-12-28) | `checks/impl/packetorder/PacketOrderO.java`, `checks/impl/badpackets/BadPacketsR.java`, `checks/impl/timer/TickTimer.java` | Ideas only, no code copied: `CLIENT_TICK_END` as the border of a tick, with one movement packet and nothing behind it. Ours also reads it in front of ViaVersion on a 1.8 server, leaves out only the packets that may answer a teleport or rotation, and judges the key packet (once a tick, changed, before the movement, equal to the sneak action). |
| BadPacketsW (2026-12-22, #268) | `checks/impl/badpackets/BadPacketsK.java` | Idea only, no code copied: a spectate packet outside spectator mode. Ours keeps spectator possible while a game-mode change is in flight (transactions) and records the packet in traces. |
| CrasherF (2026-12-22, #268) | `checks/impl/crash/CrashB.java`, `CrashH.java` | Ideas only, no code copied: a creative inventory action outside creative and an over-long tab completion. Ours keeps creative possible while a game-mode change is in flight (transactions) and uses the 1.8.9 chat field's 100 characters instead of 256; Grim's "64 characters without a space" rule is left out (a long link completed with Tab is legit). |
| InventoryWalkD (2026-12-22, #268) | `checks/impl/multiactions/MultiActionsC.java`, `MultiActionsD.java` | Idea only, no code copied: a window click or close while sprinting. Ours judges only after a whole tick with the window certainly open (transaction-proven, not the tick the server opened it) and never right after a new server window, so a screen closed without a packet cannot fail. |
| InteractE (2026-12-22, #268) | `checks/impl/breaking/PositionBreakA.java` | Idea only, no code copied: the dug face must face the eye. Ours judges full cubes on their exact cell with both 1.8.9 eye heights and the omitted-position slack only when the last flying packet left the position out, and skips ABORT (which names the next block's face). |
| BadPacketsC, BadPacketsT (2026-12-22, #268) | `checks/impl/combat/SelfInteract.java`, `badpackets/BadPacketsU.java`, `breaking/PositionBreakB.java` | Ideas only, no code copied: a right click on the own entity, an item use `C08` without an item, and an ABORT with a face other than DOWN that no START on that face follows. Ours checks the START is the very next main-thread packet (`clientPackets()`), not just the next dig, and fails an ABORT whose START never comes by the end of the tick. |
| KillAuraA for 1.9+ clients (`PlayerContext.swingFollows`, `Protocols.swingsAfterAttack`) | `checks/impl/packetorder/PacketOrderB.java` | Facts only, no code copied: a 1.9+ client swings after its attack, and from 1.21.11 a spectator attacks without one. Ours judges the order behind ViaVersion on a 1.8 server (the swing must follow directly; transaction answers and ViaVersion's idle packet may come between) and was checked against the decompiled clients. |
| BadPacketsG, BadPacketsH | Sprint/NoSlow and Inventory checks | Sprint while blocking; world actions with a window open. Rules derived from the 1.8.9 client. |
| BadPacketsK (post) | `checks/impl/misc/Post.java` | Idea and packet list: an action packet between the tick's flying packet and the next transaction answer is "post". Ported to our packet model (`PlayerContext.postActionThisTick`); 1.9+/ViaVersion branches dropped, attacks left to KillAuraA, teleport/respawn and camera exemptions added. |
| PacketOrderA, PacketOrderB | `multiactions/MultiActionsF.java`, `breaking/NoSwingBreak.java` | A judges every pair of different crosshair targets in one tick across attack, entity right click, dig START/FINISH and block click by position (Grim: entity next to block only); same-kind pairs are left to HitboxA/NukerA/FastPlaceB. B accepts the swing before or after the dig (a held button swings after `onPlayerDamageBlock`) and judges FINISH too. |
| PacketOrderH (2026-12-31) | `checks/impl/multiactions/MultiActionsB.java` | Idea only, no code copied: breaking a block while using an item, and that 1.7.10 may. Ours judges only a use that surely still goes on (`UseTicks`), and also right clicks between a START and its ABORT or FINISH. |
| AutoBlockA, AutoBlockB | `checks/impl/packetorder/PacketOrderI.java` | Idea only, no code copied. Own rules from the 1.8.9 client: B judges release and `C08` in one tick in both orders; A (not in Grim) tracks the sword block across ticks and fails any `C08` while it surely still goes on, with the client-side ends (slot change, window click, server stack replacement, creative) that end a use without a packet. |
| BadPacketsV | `AimModulo360` | A yaw that jumps by whole turns. Ours also requires the jump to land within 30° of n·360 from a calm tick. |
| KillAuraE | Packet-order checks | An attack while using an item. |
| KillAuraD | Aim processor (sensitivity from the GCD of rotation changes) | Replaced with a fit of the vanilla sensitivity step formula over calm pitch changes only. |
| KillAuraJ | BadPackets checks on `INTERACT_AT` | Hit vector inside the hitbox. Ours is stricter: the point must lie on the surface of the expanded box, `INTERACT_AT` and `INTERACT` must come as a pair, and no right click while an item is in use. |
| AimA-E, KillAuraF (snap; removed) | Aim processor | Rotation heuristics on combat rotations and how exactly a large turn ends on the target. Own statistics and limits from our trace corpus. |
| NukerB | `breaking/AirLiquidBreak.java` | Idea only, no code copied: digging air or a liquid. Ours judges only a block the client had settled (`BlockSync`) and the click's own START/FINISH. |
| NukerC | `breaking/WrongBreak.java` | Idea only, no code copied: ABORT/FINISH must name the block that was started. Ours follows the 1.8.9 `PlayerControllerMP` exactly, incl. the y -1 (1.7: 255) abort after an instant break. |
| CrasherE | `chat/` checks | Idea only, no code copied: limit chat and tab-complete. Own token buckets for chat/commands and tab-complete. |
| Platform | — | Using PacketEvents alongside ProtocolLib, as Grim does. |
| PredictionA and VelocityD for 1.9+ clients (`ModernMove`, `FluidTravel`, `PoseFit`, `Footing` and the other version branches of `PlayerPhysics`, `ModernBlocks`, `Protocols`, `IdleTicks`) | `predictionengine/predictions/input/` (`InputTransformer`, `DoubleInputTransformer`, `ModernInputTransformer`), `movementtick/MovementTicker.move`, `utils/nmsutil/Collisions` (`collide`, the step, `maybeBackOffFromEdge`, `isAboveGround`, `canFallAtLeast`), `BlockProperties` (friction, air speed), `JumpPower`, `MainSupportingBlockPosFinder`, and from #230 `CollisionData` (`LADDER`, `SNOW`), `PredictionEngineNormal.handleOnClimbable`/`endOfTick`, `Collisions.onClimbable`/`onInsideBlock`, `BlockProperties.getBlockSpeedFactor`, and from #263 `blocks/connecting/` (`DynamicConnecting`, `DynamicCollisionFence`, `DynamicCollisionWall`, `DynamicCollisionPane`), and from #230 (shapes) `DynamicStair`, `DynamicChest`, `DoorHandler`, `TrapDoorHandler`, `CollisionData.FARMLAND`, `Collisions.trapdoorUsableAsLadder` (at `509db82`) | Facts and checklist, no file copied: which release changed the input vector (float, double, square movement), the sneak pose and edge rules, the ground and air speeds, the jump, the 1.14+ axis order and step, the 1.21 candidate step heights, the clip epsilon, the 1.14+ tiny-move rule (and its 1.21.2 exception), the friction block; the 1.9 ladder depth, the 1.14 jump climb, the 1.15 soul sand speed factor, the 1.13 one-layer snow; the 1.9+ fence, wall and pane shapes and which release joins what. Written into our own engine as version branches; world states the branches do not model are uncertain (Grim models more of them), and skipped idle ticks are tried as runs of one held input from the last state (Grim widens by the move threshold instead). |
| Reach/Hitbox for 1.9+ clients (`AttackGeometry.setVersion`, `Protocols`) | `GrimPlayer.getPossibleEyeHeights`, `getMovementThreshold`, `checks/impl/combat/Reach.java` | Idea and checklist only, no code copied: per-version eye heights (1.27 crouching from 1.14, 0.4 swimming), no 0.1 border from 1.9, the 0.03/0.0002 move threshold. Each fact was checked against the decompiled vanilla clients (`docs/CLIENT-1.9.md`). Grim tries all three eye heights for every 1.9+ hit and the head yaw for every 1.8+ client; ours uses the pose the client can be in, the current rotation only from 1.11, and the 1.13+ look formula and 1.21.11+ sine index, which Grim does not model. Skipped ticks (`SkippedTicks`, `IdleSkips`, the skip clock in `TrackedPlayer`): own model. Grim widens every 1.9+ entity to its whole interpolation (`ReachInterpolationData`: high bound = all steps when ticks can be skipped) and grows the box by the move threshold; ours lets each view take only the skipped ticks the packet timing allows and none where the movement proves the client sent every tick (comparison: `GrimViaComparisonTest`). |
| Use-item position packets of 1.17-1.20.6 (`version/UseRotations`) | `CheckManagerListener.isMojangStupid` (the 1.17 duplicate position-and-look packet) | Idea only, no code copied: that 1.17+ sends a position-and-look packet within the move threshold, with onGround unchanged, that is not a tick. The fact was read in the decompiled 1.17.1 and 1.20.4 clients (`MultiPlayerGameMode.useItem`, `docs/CLIENT-1.9.md`). Grim drops every such packet by position alone; ours waits for the use-item packet that follows (or the rotation last sent) and holds two for ViaVersion's cancelled sword use. |
| 1.7 clients (`LegacyBlocks`, `PlayerPhysics.legacy`, `SelfState.eyeHeightUncertain`, KillAuraJ) | `ClientVersion.V_1_7_10` branches (`Collisions` step, `CollisionData` cake/carpet, `MultiActionsB/E`, `PacketOrderC`) | The list of places where a 1.7 client behaves differently. Each was checked against the decompiled 1.7.10 client and written from that (the 0.5 step with its `ySize` sneak gate and full-height step down, the 1.7 cake and carpet boxes, no `INTERACT_AT`); ViaRewind's own mappings for the blocks it replaces. See `docs/CLIENT-1.7.md`. |

### NoCheatPlus ([Updated-NoCheatPlus](https://github.com/Updated-NoCheatPlus/NoCheatPlus), GPL-3.0)

| Our check | NCP check | What we took |
|---|---|---|
| KillAura family (studied) | `NoSwing`, `Angle` | Attacks without an arm swing and a multi-target angle heuristic were studied; our KillAura checks use their own rules. |
| WallA-C | `Visible` | Judging hits through blocks. Ours proves a wall from the blocks the client had (acknowledged state) instead of ray tracing the server's world. |
| ChestStealerC | `inventory.FastClick` (`limit.normal` 15 clicks per second, `ActionFrequency(5, 200 ms)`) | The number 15 window clicks per second (2026-12-20). NCP counts every click but adds only the excess to a decaying violation level and acts at 150; ours counts only aimed clicks on a new slot (repeats on one slot, drags and double-click collects free), over 20 client ticks instead of server time, and fails at the first second over 15, once per window (stricter, hence log only); no cancel. Own code. |

### AntiCheatAddition ([Photon-GitHub/AntiCheatAddition](https://github.com/Photon-GitHub/AntiCheatAddition), GPL-3.0)

| Our check | Their check | What we took |
|---|---|---|
| RefillC, ChestStealerD (two far slots in one tick) | `Inventory.MultiInteraction` (the fewest ticks between two clicks, by the way between their slots and by the kind of click) | Judging every kind of click by the way since the last one, number keys and pick-ups too, not only shift-clicks. Theirs goes by the server's time and leaves out clicks on one material; ours by client ticks, only ways no mouse makes, and a frame that hung counts for the player. Own code. |

### Hawk ([HawkAnticheat/Hawk](https://github.com/HawkAnticheat/Hawk), GPL-3.0)

| Our check | Hawk check | What we took |
|---|---|---|
| KillAuraM, KillAuraA, WallA-C | `FightMulti`, `FightSynchronized`, occlusion checks | Several entities in a short time; attacks timed with movement packets; hits on hidden targets. |

### Karhu ([Karhu-Anticheat/KarhuAC](https://github.com/Karhu-Anticheat/KarhuAC), MIT), Nemesis ([sim0n/Nemesis](https://github.com/sim0n/Nemesis), GPL-3.0), Medusa ([infinitesm/Medusa](https://github.com/infinitesm/Medusa), GPL-3.0)

| Our check | Their check | What we took |
|---|---|---|
| AutoClickerG | Karhu `AutoClickerL`/`AutoClickerI`, Nemesis `AutoClickerB`/`C` (standard deviation of click delays below 0.45 ticks, any rate) | The idea that a low spread of tick delays shows a fixed-delay clicker. Ours subtracts the least variance whole ticks force at the mean (`f(1-f)`), so one margin means the same at every rate, judges only 5-10.5 CPS (above that a hand's gaps are as tight, measured on corpus), and needs 8 sliding judgements in a row. Own O(1) code. |
| AutoClickerH | Karhu `AutoClickerP` (oscillation, max minus min of 50 delays, too stable over 8 samples) | Comparing the bounds of 50-delay blocks. Ours compares the exact shortest and longest gap of consecutive blocks, counts pauses up to 20 ticks (Karhu drops delays of 10+), requires a 2+ tick spread (D/E cover spread 1) and judges every block. Own code. |

### DuckyAntiCheat ([Barpadzik/DuckyAntiCheat](https://github.com/Barpadzik/DuckyAntiCheat), GPL-3.0)

| Our check | Their check | What we took |
|---|---|---|
| PacketOrderH (2026-12-31) | `MultiActionsA` | Idea only, no code copied: two actions at once that the client keeps apart, such as breaking and placing. Theirs gives up a dig after a timeout on the server's clock; ours takes the client's own next dig packet as proof, read from the decompiled clients. |

### Closed-source anticheats (public descriptions only)

| Our check / feature | Source | What we took |
|---|---|---|
| AutoClickerE | Vulcan, Karhu, Intave (public descriptions of their AutoClicker checks: deviation, kurtosis, skewness, outliers) | Measured that at 1.8.9 tick resolution only the outlier count separates humans from clickers; own implementation. |
| Timer mitigation (`mitigation.timer-drop`) | Intave (Timer that skips movement packets instead of only flagging) | Drop the extra tick before the server handles it. Own implementation. |
| CPS cap (`mitigation.cps-cap`) | Intave `ClickSpeedLimiter` | Cap clicks per second. |
| AimA-E, KillAuraF (removed) | Vulcan, Karhu ("aim" and "snap" checks) | The kind of rotation statistics to look at. |
| BadPacketsH | Vulcan Inventory checks | Actions with an inventory open. |
| Hit mitigation | Polar (mitigate combat instead of banning) | General approach only; no method is public. |

### TotemGuard ([Bram1903/TotemGuard](https://github.com/Bram1903/TotemGuard), GPL-3.0)

Read in full at `48655b5` on 2026-12-31. The rules below follow its checks; the code is our own, written on our model of the
client's screens and ticks.

| Our check | TotemGuard source | What we took and what we changed |
|---|---|---|
| BadPacketsH, the drop key and another hotbar slot behind an open screen (1.21.2+) | `InventoryA` | Adapted: both rules, and its two exceptions for the slot (a screen that opened since the last tick end, a slot the server selected). Ours takes a screen for open only after a click the client made in it behind the server's last close, and needs a new proof after each failure. |
| BadPacketsH, a glide, a horse's inventory and a right click on an entity behind an open screen | `InventoryA` | Adapted: the actions it judges that ours did not. |
| BadPacketsH, BadPacketsK, arm swings of items thrown out of a window | `InventoryA` | Its note that menu drops swing the arm, which showed two false flags of ours. We leave out the swings that a window click follows at once. |
| AutoTotemA, two clicks at once | `AutoTotemA` | The idea: a totem picked up and put into the off hand within 5 ms. Ours counts every such move, needs both clicks in one client tick with no answer of the client between them, since a held-back line delivers them together too, and weighs them as odds. |
| PacketOrderD, the own inventory behind a close (1.21.2+) | `InventoryC` | Adapted: a click in the own inventory after a close, and a second close of it, in one tick. |
| PacketOrderD, clicks in the tick a window closes | `InventoryF` | The idea. Theirs rests on the 1.21 client's `missTime`; ours on the empty input queues of the 1.7.10-1.12.2 clients, which no click-delay mod changes, and it covers window input after clicks too. |
| ChestStealerF, clicks in a window that is not open | `InventoryD` | The idea. Ours also fails a click after the client's own close. |
| `/cryon probe <player> totem [pop]`, a test staff asks for | `ManualTotemA` | The idea. Theirs hurts the player until its totem pops, times the next one and gives everything back; ours shows only that player's client five pops, or a look-alike item 16 times, at moments drawn by lot, and the real totem stays in the hand. |
| InventoryWalkE, the debug modifier key on a movement key | `DebugModifierKeybinds` | The idea: the case, and asking the client for its bindings. |
| BadPacketsZ, a teleport confirmed that was never sent | `TickC` | The idea. Ours goes by the teleports Cryon follows anyway, so ids from before a reload and those of a client that left too many unanswered are not judged. |
| ClientJ, texts of forbidden mods | `AnvilNameEcho`, `ModSession` | The idea: an item's name on an anvil the server opens and closes within a bundle comes back as the client reads it. Ours asks for all texts in one name with empty fallbacks, checks a client that answers against a text nobody has, and waits for a moment when the player cannot notice. The default texts are keys from the mods' own language files. |

### Prisma ([razzo715/prismaanticheat](https://github.com/razzo715/prismaanticheat), Apache-2.0)

| Our check / module | Prisma source | What we took and what we changed |
|---|---|---|
| Bedrock players (`BedrockPlayers`) | `compat/Floodgate.java` | The rule that Floodgate's zero UUID counts on its own only behind a proxy, because without one only Floodgate on the server itself gives it out. Ours also asks Geyser, knows linked accounts, and gives these players no session at all. No code copied. |

### Other public sources

- TriggerBotA (triggerbot): common premium-anticheat idea (clicks only while on a target); GrimAC has no such check.
  Own design: an exact miss from `C0A` without `C02`, crosshair exits from our own look-ray model.
- AimQ (one point of the body): GrimML's research notes ([GrimML](https://github.com/vanillaxtra/grimml), MIT) report
  that some auras meet the exact eye height far more often than people do. Idea only; own rule, limits and measurements.
- TriggerBotC (triggerbot trap): AntiTriggerBot (Modrinth) and TriggerBotCheck (BuiltByBit) put a visible NPC before a player
  who is taken aside for the test (public descriptions only). Own design: an invisible one in the middle of play, at moments
  drawn by lot, and the odds of those lots as the proof; no code taken.
- AutoToolD and AimR (rocket macros, aim while gliding): DoneAntiTarget (GPL-3.0) and AntiElytraTarget (MIT) look at slot
  changes around rockets and at looks that stay on a target while gliding (ideas only, no code taken). Theirs use fixed
  limits in milliseconds and degrees; ours weigh how often a hand could do the same.
- KillAuraQ (spear stabbed before it is charged): the idea is from GrimAC's `FastStab` (GPL-3.0; no code taken). Own rule
  from the 1.21.11 client: counted ticks and the attack speed the client may know.
- KillAuraR (shield breaker): PrismaAnticheat's `AutoWeaponCheck` with `ShieldWatch` (Apache-2.0) and MainframeAC's
  `macroShieldAttack` (GPL-3.0) judge how soon the axe comes after the client saw the shield, Prisma with a ping right behind
  the packet (ideas only, no code taken). Theirs use fixed limits in ticks; ours weighs how evenly a hand could do it, from the
  tick the crosshair is on the shield.
- KillAuraM (switch aura): common idea ("multi/switch aura" over a short time). Own design and own window; no code
  taken.
- Backtrack research: Grim issue #1080, LiquidBounce issues #5168 and #8115, Slinky's Backtrack documentation,
  AntiFakeLag's Modrinth page (descriptions only).
- Kauri / Anticheat-base: statistics helpers (std-dev, kurtosis, skewness, GCD of rotations) as a list of features to
  test; tested and rejected for clicks, see `docs/research/other-anticheats.md`.

- ClientG-I (settings, borrowed brand, score): Lunar Client's Apollo documentation (the `lunar:apollo` channel) and the
  1.8.9 client (`NetHandlerPlayClient.handleJoinGame`, `GameSettings`, `EnumPlayerModelParts`). Model only, own
  implementation.
- Players behind walls (`SightService`, `SightLine`): the idea of not sending a client what it cannot see, from
  [RaycastedAntiESP](https://github.com/Cubicake/RaycastedAntiESP) (AGPL-3.0; idea only, no code copied) and
  [AntiESP](https://github.com/alex-9347/AntiESP) (its description). Ours hides only what is proven hidden from everywhere the eye can
  be when the packet arrives, instead of casting single rays, and leaves the server's own tracker running.

### ViaVersion ([ViaVersion/ViaVersion](https://github.com/ViaVersion/ViaVersion), GPL-3.0)

- Client versions behind a proxy (`ClientVersions`, `ViaDetails`): the format of ViaVersion's player details
  (`vv:proxy_details`, `ConnectionDetails.sendPlayerDetails`, sent by ViaVersion on Velocity after each server join)
  and which fields carry the client's version. Read from the source (2026-12-20), own parser; no code taken.
- The protocol numbers and release names in `core/.../version/Protocols.java` are facts of the protocol, listed as
  ViaVersion's `ProtocolVersion` names them.
- Sword blocking of 1.9+ clients (`core/.../version/SwordBlocking.java`, the 1.9+ branch of `AutoBlockChecks`,
  `ViaSwordBlocking`): how ViaVersion translates `USE_ITEM` and releases with its shield patch and settings
  (`WorldPacketRewriter1_9`, `EntityTracker1_9.setSecondHand`), the blocking swords of 1.21.4+
  (`BlockItemPacketRewriter1_21_4`/`1_21_5`, from 5.2.1/5.3.0) and that its packets are queued (`scheduleSend`).
  Read from the source (2026-12-22), facts only; the model and the test's translation are our own.
- The 1.21.11+ item pick (`AttackGeometry` item looks, `Protocols.picksWithItemRange`): that ViaVersion 5.7.0+ gives
  every item a 1.21.11+ client holds on a 1.8 server an `attack_range` component (reach 3, creative 4, margin 0.1;
  `BlockItemPacketRewriter1_21_11`, option `use-1_8-hitbox-margin`). Read from the source (2026-12-22), facts only;
  what the client does with it was read in the decompiled 1.21.11 and 26.1 clients (`docs/CLIENT-1.9.md`).
- Fences, walls, panes and vines of 1.13+ clients (`BlockShapes.modernJoin`, `ModernBlocks`, `ViaBlockSettings`,
  from #263): how `v1_12_2to1_13/blockconnections` joins them (`AbstractFenceConnectionHandler`, `WallConnectionHandler`
  with its `up` rule, `GlassConnectionHandler`'s cross on a 1.8 server, `VineConnectionHandler`, `ConnectionData`'s
  stored blocks) and the `ViaVersionConfig` settings that switch it. Its `blockConnections.nbt` table was read to check which 1.8 cubes
  every fence, wall and pane joins. Read from the source (2026-12-22); no code or data taken.
- Stairs, chests and doors of 1.13+ clients (`BlockShapes`, `ModernBlocks.unmapped`, from #230): how
  `StairConnectionHandler`, `ChestConnectionHandler` and `DoorConnectionHandler` set their shape, type and joined
  state, and which 1.8 data `mappings-1.12to1.13.nbt` maps to which 1.13 state (straight stairs, single chests, door
  halves). Read from the source and the mapping file (2026-12-22); no code or data taken.
- The attack charge of 1.9+ clients (`core/.../combat/AttackCharge.java`, PredictionA's KeepSprint rule,
  `AntiCheatPlugin.viaAttackSpeed`): the attack speed ViaVersion writes into the player's own `UPDATE_ATTRIBUTES`
  (`EntityPacketRewriter1_9`: 20 from 5.1 on, 15.9 with `minimize-cooldown` before). Read from the source
  (2026-12-22), facts only; the charge model is our own, from the decompiled clients.

### Not used

- Open-Karhu is a decompiled leak with no license. It was not read and nothing comes from it.

## Minecraft 1.8.9 client behaviour

The movement engine (`core/.../movement/`), the Interact checks (`EntityRenderer.getMouseOver`, `PlayerControllerMP`)
and many exact packet rules model the behaviour of the Minecraft 1.8.9 client (Mojang) so that a legitimate client is
reproduced to rounding. Method and class names in comments (MCP names such as `onUpdateWalkingPlayer`) refer to that
client for readers. Minecraft is a trademark of Mojang/Microsoft; this project is not affiliated with them.

The behaviour of newer clients (1.9-26.4, `docs/CLIENT-1.9.md`) was read from Mojang's own client jars, decompiled
for reading only (Vineflower); no Minecraft code is in this project.

## Dependencies

| Library | License | Use |
|---|---|---|
| [PacketEvents](https://github.com/retrooper/packetevents) 2.15.1 | GPL-3.0 | Packet access. Shaded into the plugin jar unchanged, relocated to `com.rajozost.anticheat.libs.packetevents` (as Grim does), so servers need no separate plugin and another plugin's PacketEvents never meets ours. |
| [Adventure](https://github.com/KyoriPowered/adventure) 4.26.1, [examination](https://github.com/KyoriPowered/examination) 1.3.0 | MIT | PacketEvents' text and NBT types. Shaded unchanged, relocated to `com.rajozost.anticheat.libs.kyori`; their license texts ship in the jar under `META-INF/licenses/`. |
| [bStats Metrics](https://github.com/Bastian/bstats-metrics) (inside `packetevents-spigot`) | MIT | Bundled by PacketEvents in its own jar and shaded with it (relocated to `com.rajozost.anticheat.libs.packetevents.impl.bstats`). Cryon never starts it, so no metrics are sent; the license text ships in the jar under `META-INF/licenses/bstats-MIT.txt`. |
| Spigot/Bukkit API 1.8.8 | GPL-3.0 (Bukkit) | Server API, `compileOnly`. |
| JUnit 5 | EPL-2.0 | Tests only. |
| [JMH](https://github.com/openjdk/jmh) 1.37 | GPL-2.0 with Classpath Exception | Benchmarks only (`replay/src/jmh/`). |
| SnakeYAML 1.33, Guava 17.0, Commons Lang 2.6 | Apache-2.0 | Tests only (the Bukkit config classes need them on the test classpath). |
| [Shadow](https://github.com/GradleUp/shadow) 8.3.9 | Apache-2.0 | Build only: shades and relocates PacketEvents. |
| Paper 1.8.8 (PaperSpigot), PacketEvents plugin jar | GPL-3.0 (Paper's patches; the server contains Mojang code) | Live test only (`docs/LIVE-TEST.md`): downloaded at test time, never committed or shipped. |
| [SpecialSource](https://github.com/md-5/SpecialSource) 1.11.4 | BSD-3-Clause | Physics oracle only (`docs/PHYSICS-ORACLE.md`): renames the downloaded vanilla 1.8.8 server for the test JVM. |
| Spigot BuildData mappings (1.8.8) | Spigot | Physics oracle only: the names SpecialSource applies; cloned at test time, not committed. |
| Minecraft 1.8.8 and 1.7.10 servers (Mojang) | Mojang EULA | Physics oracles only: downloaded at test time (SHA-256 checked), run in the test JVM as the reference for `PlayerPhysics`; never committed or shipped. |
| Minecraft 1.20.6 to 26.4.1 clients, their libraries and Mojang's published names (Mojang) | Mojang EULA | Client oracle only (`ClientOracleTest`): downloaded at test time (SHA-256 checked), run in a JVM of their own as the reference for `PlayerPhysics`; never committed or shipped. |
| FML 1.7.10 `conf/` (`joined.srg`) with MCP `methods.csv`/`fields.csv` | FML: LGPL-2.1; MCP data: not redistributable | 1.7 physics oracle only (`PrepareVanilla17`): the names applied to the 1.7.10 server, downloaded from FML's repository at test time (SHA-256 checked); never committed or shipped, so nothing of MCP is redistributed. |
| Gradle wrapper | Apache-2.0 | Build only. |
