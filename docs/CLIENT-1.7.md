# 1.7 clients (ViaRewind)

From 2026-12-13 a 1.7.2-1.7.10 client (protocol 4/5) that joins through ViaRewind (with ViaVersion on the 1.8.8
server) gets every check, like a 1.8.9 client. ViaRewind turns its packets into 1.8 packets, so the checks see the
1.8 protocol; where the 1.7.10 client itself behaves differently, the checks follow the 1.7.10 client. Each rule
below was read from the decompiled 1.7.10 client (`client.jar` e80d9b3b, Vineflower) and compared with 1.8.9.
1.9+ clients (ViaVersion) are judged by their own release's rules ([`CLIENT-1.9.md`](CLIENT-1.9.md)) and stopped like a 1.8.9
client (ClientE logs them; `client-version.kick`, off by default, keeps them out).

The protocol is known at join (`Session`, PacketEvents' client version), passed to `PlayerContext.clientVersion` and
written as the first record of every trace (record 63), so `PlayerContext.legacyClient()` holds for the whole session
and its replays.

## Movement (PredictionA with its input rules, GroundSpoof, KillAuraH)

`PredictionChecks` predicts a 1.7 client in `LegacyBlocks`, a view of the server's world as the client sees it:

| 1.7.10 | 1.8.9 | Where |
|---|---|---|
| Step height 0.5 (`EntityPlayer.stepHeight`) | 0.6 | `PlayerPhysics` |
| One step variant (lift found where the box stands), then down by the full step height | Two variants, the better one; down by the lift | `LegacyMove.move` |
| No step while the sneak key is held in the air: `EntityPlayerSP` sets `ySize` to 0.2, `moveEntity` multiplies it by 0.4 and steps only if `ySize < 0.05` or the player sneaks on the ground | No such gate | `LegacyMove.move` |
| Cake 0.4375 high, carpet 0 high | 0.5, 0.0625 | `BlockShapes` (`BlockStates.legacy`) |
| Slime is lime stained glass, barrier is glass (ViaRewind): no bounce, no slowdown, glass friction, panes join them | Slime bounces and slows | `LegacyBlocks.map` |
| 1.8 woods' fences, gates, doors are oak; iron trapdoor is a trapdoor; red sandstone stairs/slab are sandstone | — | `LegacyBlocks.map` (same boxes, mapped for the joins) |
| No Depth Strider (1.7 has no such enchantment) | Boots' level | `LegacyBlocks.depthStrider` |
| Flying: the sprint does not double the fly speed; up and down by a fixed 0.15 | Doubled; `flySpeed * 3` | `PlayerPhysics` |
| A respawn's new player starts without the old one's sprint and sneak flags (`Minecraft.setDimensionAndSpawnPlayer` copies nothing) | It takes over the old one's data watcher: the sprint flag stays, its speed modifier does not | `SelfState.newEntity`, `ClientSpeed.sprintEither` |
| `posY` is the eye (`minY + 1.62 - ySize`): the water/lava climb-out test measures the rise of the eye | The feet | `PlayerPhysics.exitY` |
| `World.isAnyLiquid` starts one block lower on each axis whose min is negative | No such step | `WallProbe.offsetFree` |
| Pistons: a sticky retract that pulls nothing sets the head's cell to air itself; a moving block's box is pulled back in place (an inverted plate stays inverted); no slime launch | The head stays until the server's block change; `new AxisAlignedBB` orders the box | `PistonMotion` |

Proven against vanilla 1.7.10 (`live-test` `oracle17Test`, `docs/PHYSICS-ORACLE.md`): the movement on every
surface, the pistons, and a legit 1.7.10 client end to end through PredictionA (0 flags; a 3 % faster one is caught).
Piston moves are followed for 1.7 clients like for 1.8 (`BlockSync.pistonList`) when the 1.7 client plays the same
move itself (`PistonMove.legacyExact`: a straight row, at most one pulled block, no slime block and no 1.8-only block);
the cells of other moves stay unknown, so those ticks are not judged.

The rest of the movement code is the same in both (moveFlying, jump, friction, water, lava, ladders, webs, soul sand,
sneaking at edges, the 0.005 motion cut, the 0.03 / 20-tick position send rule, the sprint and sneak `C0B` order).

The other movement checks (PhaseA) keep their 1.8 bounds: 1.7 moves are a subset there
(lower step, no slime bounce), so they can only be more lenient, never stricter.

## Eye height (Reach, Hitbox, ReachC, Scaffold, Interact, Wall)

1.7.10's eye is `posY = minY + 1.62 - ySize`: 1.54 while sneaking (like 1.8), but after the key is released `ySize`
decays by 0.4 per tick (0.032, 0.0128, ...), so the eye is between 1.54 and 1.62 for some ticks.
`SelfState.eyeHeightUncertain()` tries both heights for 12 ticks after a sneak change (1.8: the tick of the change):
they bound every distance. What a look hits need not lie between what the two ends hit, so a block click also tries the
height the eye has in its tick (`BlockPick.risingEye`, 2027-01-02).
1.7 always aims along the current look (no MC-67665); the 1.8 look interpretations include it.

## Aim before the tick's packets (Reach, Hitbox, ReachC, BadPacketsU, Interact)

1.8.9 handles server packets at the start of a frame, before its ticks (`docs/reference/client-1.8.9.md` P1), so a
tick's `getMouseOver` sees them. 1.7.10's `runTick` runs `getMouseOver` first ("pick") and handles the queued packets
after it (`PlayerControllerMP.updateController` in "gameMode"), still before the clicks ("mouse") and the flying
packet ("level"). The packet order is the same (answers before the tick's clicks), but a 1.7 click aims at the world
of the previous tick-ending flying packet. `PlayerContext.pickAcked()` is that point (the acknowledged sequence at the
previous tick end) for 1.7 clients:

| Packet handled in the click's tick | 1.7.10 pick saw | Rule |
|---|---|---|
| Own `S08` (answered with `C06` before the click) | the eye and rotation before the teleport, never reported | The attack is not judged (`NO_ATTACKER_STATE`, no arrival cancel, no ReachC) |
| `S13` destroy of the target | the target still in the world | BadPacketsU only counts a destroy acknowledged by the previous tick end |
| Game mode change (creative to survival) | the old mode (reach 6) | Creative reach and spectator count if possible at the previous tick end (`GameModeTracker.possiblyAtPick`) |
| Mount/dismount (`S1B`) | the old riding state | Riding counts if possible at the previous tick end |

Other entities' moves only set interpolation targets, applied in the entity update after the clicks in both
versions. Two rules differ (`UpdateRules`, docs/CLIENT-1.9.md "Other entities"): a teleport (`S18`) targets
`y / 32 + 0.015625` (`bjb.handleEntityTeleport`, `setPositionAndRotation2(..., 3)`; ViaRewind passes player positions
unchanged), and 1.7.10 has no near-teleport rule (1.8 keeps an entity within 1/32 where it is). Spawns and destroys of other entities in the tick are lenient on 1.7
(the model holds the entity longer or sooner than the client). Checked in the decompiled client: `bao.runTick` order
"pick", "gameMode", "mouse", "level"; `bje.updateController` calls `NetworkManager.processReceivedPackets`; the `S08`
handler (`bjb`) sets the position and sends the `C06` at once. Tests: `LegacyPickTest`.

Mobs move on the client by their own motion as well (`EntityLivingBase.onLivingUpdate` runs `moveEntityWithHeading` for
every mob; 1.8 only on the server): `OwnMotion`, `docs/checks/reach-hitbox.md` "Mobs". Players
(`EntityOtherPlayerMP`) do not.

## Packets

| 1.7.10 | Check |
|---|---|
| Right click on an entity sends only `INTERACT` (no `INTERACT_AT`; ViaRewind passes it on) | KillAuraJ does not require `INTERACT_AT`; ReachC judges the nearest point instead of the hit point |
| `sendClickBlockToController` has no `isUsingItem()` guard: holding attack on a block digs and swings while a sword blocks or food is eaten | PacketOrderH, which fails a dig during an item use, does not judge 1.7.10; no other check flags a dig or swing then |
| `rightClickMouse` has no `getIsHittingBlock()` guard: a block click while digging | PacketOrderA only flags two *different* blocks (same pick: passes); PacketOrderH does not judge 1.7.10 |
| Face 255 on `ABORT`/release digs; use-in-air at y 255 | ViaRewind rewrites them to the 1.8 values (face 0, y -1): BadPacketsT passes |
| Digs the block ViaRewind shows (an iron trapdoor as a wooden one) | FastBreak times the 1.7 block (`LegacyBlocks.map`) |
| Swing before attack, `syncCurrentPlayItem` before attack/dig/use/release, transaction answers to `S32` accepted=false only | Same as 1.8.9 |
| `updateController` sends a changed slot (`C09`) and then handles the queued packets, so the tick's transaction answers come after it (`bje.e`: `k()`, then `ej.a()`) | BadPacketsK does not take a `C09` as the first action of the tick (`ActionOrder`); what follows it is judged |
| `handlePlayerPosLook` answers an `S08` with the packet's own yaw/pitch (not `% 360`) and its `onGround`; ViaRewind writes `y + 1.62F` and the client's last `onGround`, so the answer's y is `y + 1.62F - 1.62F` and may be on ground | `TeleportQueue` matches that answer exactly (`legacyAnswerY`); BadPacketsM |

## Known gaps

- The rules are from the client's code, 11 synthetic 1.7 patterns (`sim17-*` in
  `SimScenarios`) and the live test's 1.7.10 bots (`docs/LIVE-TEST.md`, scenario `versions`).
- Block hit boxes for aiming at blocks (Scaffold, Interact) are 1.8's (1.7 differs for a few rare blocks: ascending
  activator rails, buttons on floors and ceilings shown as levers, wall banners shown as signs).
