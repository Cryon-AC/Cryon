# PacketOrderA, PacketOrderB, PacketOrderC, PacketOrderD, PacketOrderE, PacketOrderF, PacketOrderG, PacketOrderH

What one 1.8.9 client tick can hold. Exact rules from `Minecraft.runTick`, judged at each tick-ending flying packet.
Code: `core/.../check/packetorder/`: `PacketOrderChecks` gets the packets and judges B, `CrosshairRule` A, `SlotRule` C,
`ScreenRules` D and E, `KeyPacketRule` G, `TwoButtonsRule` H; F and G are for 1.21.2+ clients only. Alerts and `violations.log` only (ban-vl 0, no mitigation). Ideas from Grim's `MultiActionsF` and `NoSwingBreak` (see
`CREDITS.md`).

| Check | Fails when | Targets |
|---|---|---|
| PacketOrderA | one tick names two different things the crosshair can point at: an entity (attack, `C02` right click) and a block (`C07` START/FINISH, `C08` with a position), or two different entities across attack and right click, or two different blocks across dig and block click | multi-aura, aura + Scaffold/Nuker/ChestAura in the same tick, AutoBlock that clicks a block while hitting |
| PacketOrderB | a `C07` START or FINISH in a tick without a `C0A` arm swing | packet Nuker/FastBreak/GhostHand that send digs without the click |
| PacketOrderC | a `C09` slot change after other actions of its tick that is not directly followed by the attack, right click, dig, release or `C08` it synced for; up to 1.12.2 also a slot change alone in the tick after a click | NoSlow and AutoBlock "switch" modes (`C09` to another slot and straight back), AutoPot, AutoSoup, AutoTool and weapon swaps that put the old item back a tick later |
| PacketOrderD | a `C16` open inventory after a swing, attack, right click, `C08`, release, dig, drop or window click/close of its tick; a `C07` drop after a swing, attack, right click, `C08`, release, dig or window click/close; a window click or close after the tick's `C16` or after its clicks; an attack, swing, right click, `C08` or dig after the tick's `C0D` | AutoArmor, InventoryCleaner, AutoPot and ChestStealer modules that open the inventory and click at once, drop and open around their own clicks, or fight on in the tick they close it |
| PacketOrderE | one tick holds a pickup (`C0E` mode 0 on a slot, or the double click's mode 6) and a shift-click (mode 1) | AutoArmor, InventoryCleaner, Refill and ChestStealer modules that mix both kinds of click |
| PacketOrderF | 1.21.2+: a tick sends a second movement packet before its `CLIENT_TICK_END` | packet criticals, MaceKill, TPAura, NoFall and Blink modules that send positions of their own |
| PacketOrderG | 1.21.2+: `PLAYER_INPUT` twice in a tick, with the keys sent last, behind the tick's movement packet, or before a dig or right click of its tick; up to 1.21.5 a sneak action that is not the shift key | modules that spoof keys or sneaking for the server, and clicks sent from the movement hook |
| PacketOrderH | a `C07` START while the client is still using an item (1.8 and 1.17+ clients); a right click (item use, block or entity) while it is still breaking a block (1.17+) | Nuker and BedBreaker modules that dig while the player blocks, eats or draws a bow, MultiTask; from 1.17 also while it builds |

## Rules

**A.** `runTick` picks the crosshair target once (`objectMouseOver`) and every click of the tick uses that pick:
`clickMouse` attacks the picked entity or digs the picked block, `rightClickMouse` sends `C02` INTERACT(_AT) for the
picked entity or `C08` with the picked block's position, and the held button (`sendClickBlockToController`) digs the
picked block. Nothing re-picks inside a tick. Legit combinations that stay one target: attack and right click on the
same player (blockhit), dig and block click on the same block (instant break leaves a stale pick), block click and
`C08` use item (face 255, no target), ABORT naming the old block (not counted). Same-kind pairs are left to their own
checks: two attacks HitboxA and KillAuraM, two digs NukerA, two block clicks FastPlaceB. Without a `digTarget`/`placeTarget`
record (older traces) only entity-vs-block is judged.

**B.** `clickMouse` swings (`EntityPlayerSP.swingItem` always sends `C0A`) before `clickBlock` sends START; the held
button sends START (new block) or FINISH from `onPlayerDamageBlock`, which returns true, and `runTick` swings right
after. So every START/FINISH tick holds a swing, before or after it. Adventure mode without `CanDestroy` and
spectators send no START at all. ABORT and RELEASE are not judged.

**C** (2026-12-11). `PlayerControllerMP.syncCurrentPlayItem` sends `C09` only when the held slot differs from the last
one it sent, and it is called only from `updateController` (the start of `runTick`, before the mouse and key input,
so before any other action of the tick) and as the first line of `attackEntity`, `interactWithEntitySendPacket`,
`isPlayerRightClickingOnEntity` (`C02`), `sendUseItem`, `onPlayerRightClick` (`C08`, also when it returns early: then
`rightClickMouse` falls back to `sendUseItem`), `onStoppedUsingItem` (`C07` RELEASE) and `onPlayerDamageBlock`. So a
`C09` is either the first action packet of its tick or the packet right before its action (a keep-alive answer, sent
from the network thread, may sit between). The one sync without a packet after it is `onPlayerDamageBlock` while the
attack button is held on a block (damage in progress, the 5-tick `blockHitDelay` after a break, a block turned to
air), and `clickBlock` refusing the dig in adventure mode. A drop (`C07` DROP) does not sync.

A `C09` fails when an action packet (C0A, C07, C08, C0B, C0E, C02, attack) came before it in the tick and the next
client packet is not `C02`, `C07` START/ABORT/FINISH/RELEASE or `C08`. Not judged while a dig START is open or a dig
packet is at most 6 ticks old, and while adventure or spectator mode is possible. One failure per tick.

Why it matters: the server (1.8.8 `PlayerConnection`) only sets the held index on `C09`; `EntityHuman.t_` ends an item
use only if the held stack differs when the player ticks. A switch to another slot and straight back in one tick keeps
the server's sword block or eating, while this plugin's NoSlow model (and the client cheat) treat the use as ended,
so the NoSlow rule skips those ticks. Typical sends: `C09(slot+1) C09(slot)` before the flying packet every tick of an item
use, or after a hit `C02, C09(other), C09(back), C08`.

Not judged: ticks where the camera may have been another entity (no flying packets then) and ticks where spectator
mode is possible. A failure weighs 2, a judged tick removes 0.05, threshold 3.5: the second failure within ~30 judged
ticks is confirmed.

## Measured (2026-12-04)

| Set | A judged ticks | A failures | B judged ticks | B failures |
|---|---|---|---|---|
| Corpus (`CorpusTest`, 120 traces) | 44,206 | 0 | 2,960 | 0 |
| `/mnt/project-files/traces` (175 traces) | 26,738 | 0 | 1,910 | 0 |

No trace holds a cheat that does either, so the cheat side is unit tests only.

**PacketOrderC (2026-12-11):** 537 `C09` on the 178 corpus and archive traces, almost all at the tick start;
7 judged ticks with a slot change after other actions, 0 failures; `/mnt/project-files/traces` (175 traces) the same
7 judged ticks, 0 failures. Unit tests: vanilla syncs before attack, right click, use and release pass; switch-and-back
every tick while eating, a swap after a hit and a `C09` before a drop fail; slot changes while mining and after a break
are not judged. Wanted: legit traces with fast hotbar scrolling in fights, and NoSlow/AutoBlock "switch" traces.

**2026-12-20:** "mining" is `DigState.digging()` (`isHittingBlock`): an instant break (grass) no longer turns slot
judging off until the next slow dig ends.

**2026-12-31, modern servers:** a screen that opens over a dig leaves it open without a packet
(`MultiPlayerGameMode.isDestroying`). A click on the same block then goes on with it without a START: a swing, and the slot
packet when the next tick holds the button (`continueDestroyBlock`). `ResumedDig` takes the second swing at that block for
that click, so that slot packet is no failure (`ModernDigTest.aDigGoesOnBehindAScreenWithoutAStart`).

**2026-12-22:** the mining exception no longer covers a `C09` after a FINISH in the same tick: `onPlayerDamageBlock` syncs
the slot before it digs, and nothing after it in the tick syncs. An AutoTool that takes the tool for the FINISH and
switches back in that tick fails (`switchingBackInTheTickOfTheBreakFails`).

**2026-12-22, wheel after a break:** `blockHitDelay` (5 after a break) counts down only in the ticks the held button is on
a block. A player who breaks a block, looks away with the button down and comes back on a block a second later sends a
slot sync and a swing there, without a dig, and that failed when the wheel had turned in two ticks in a row (packet
fuzzer, 1 of 300 modern-server seeds). After a break, a `C09` directly followed by the swing passes, unless the tick
holds an attack or use, which would have synced the slot before; at most 5 pass per break, as many as the delay has
(`heldButtonBackOnABlockLongAfterABreakPasses`).

**Slot changes between clicks on 1.8.9 and 1.7.10 (2026-12-22).** The 1.9+ rule below holds there too: `runTick` reads
the wheel and the hotbar keys, then every attack click, every use click (`rightClickMouse` sets `rightClickDelayTimer`
to 4), pick block, and last the held use, which the delay rules out after a use. So a slot change between two attacks,
two uses, or a use and an attack of one tick fails, also when it directly precedes its click. Attack, pick block, held
use is vanilla and passes. Not judged in a tick where a teleport or respawn may have applied or the camera may have been
away: those can join two ticks into one span. `slotChangeBetweenTwoClicksOfATickFails`,
`pickBlockBetweenAttackAndHeldUsePasses`.

## PacketOrderD: inventory key, drop key and clicks (2026-12-22, #268)

Read from the decompiled 1.8.9 client (`Minecraft.runTick`, Mojang's jar) and the same method of 1.7.10, which has the
same order:

1. `updateController` (`C09` sync).
2. An open screen handles every queued mouse and keyboard event (`GuiScreen.handleInput` drains both queues) and ticks
   (`C0E` clicks, `C0D` close).
3. Only with no screen, or one that lets the keys through (`GuiInventory`), the key handling: mouse and keyboard queues
   (empty after 2), hotbar keys, the inventory key (`C16`, then `displayGuiScreen(GuiInventory)`, which releases every
   key), the drop key (`C07` drop), chat, then either the release of a used item or the attack/use/pick clicks
   (`C0A` with `C02`/`C07` START, `C08`, `C02` interact), the held use button, and `sendClickBlockToController` (dig,
   or ABORT).
4. The world tick: `C0B`s and the flying packet.

So in one tick a `C16` never follows a swing, attack, right click, `C08`, release, dig, drop or window click/close; a
drop never follows those (except `C16`); and no window click or close follows the tick's `C16` (the new screen takes
input from the next tick). A tick that opens the inventory, closes a window or drops is judged at its flying packet;
the first broken rule fails (weight 2, threshold 2.5, decay 0.05; alerts only).

**The tick a window closes** (same rule, from 2026-12-22). Step 2 empties both queues into the screen, the mouse first
and the keyboard, whose key closes it, last (`GuiScreen.handleInput`), and LWJGL fills them only in `Display.update()`,
after the frame's ticks. `displayGuiScreen` let every key go when the screen opened. So behind a `C0D` step 3 finds no
click: no attack, swing, right click, `C08` or dig START/FINISH until the next tick, and none of them can stand before
a `C0E` or `C0D` of its own tick either. `leftClickCounter = 10000` says the same for the attack key, but the
click-delay fix every PvP client has takes that away; the empty queues stay. A release (`C07`) and an `ABORT` may follow
the `C0D`: a server window that opened during a use or a dig keeps step 3 from running, and it catches up in the tick
the window closes. A window the server closes sends no `C0D` and is not judged.

1.9+ clients (this rule only, spans proven one tick, attacks only: from 1.9 closing a screen reads the held keys again,
`KeyBinding.updateKeyBindState`, so a held use may follow at once):
- 1.9-1.12.2: as 1.8.9 (`GuiScreen.handleInput`, read in 1.9.4 and 1.12.2).
- 1.13+: keys and clicks come from GLFW callbacks between the ticks, and the attack behind a closed screen is stopped by
  `Minecraft.missTime = 10000` (`MouseHandler.grabMouse`). Mods that bring 1.8's click-delay fix to these clients take
  that away, and a hand may press the inventory key and click inside 50 ms, so the tick must also hold a window click.
- 1.21.2+, whose ticks end with a packet of their own: a click in the player's own inventory behind a close of the same tick,
  and a second close of the own inventory in one tick. A close comes from the screen, between two ticks, and only
  `Minecraft.handleKeybinds`, inside the next tick, opens the inventory again. A module that opens nothing sends click and
  close for each item it moves. `OpenScreenTest`; adapted from TotemGuard's `InventoryC` (`CREDITS.md`).

- Not judged: a tick with an action sent after the previous flying packet (BadPacketsK's "post"), a camera on another
  entity, possible spectator mode (hotbar keys and middle click drive the spectator menu), 1.9+ clients except above.
- Only robust rules: with the game window unfocused and pause-on-lost-focus off (F3+P), `displayGuiScreen` keeps the
  keys pressed, so attacks and drops after the tick's `C16` are not judged.

**Measured.** All 191 traces in `replay/src/test/resources` (corpus, archive and the rest): 125 ticks with an
inventory open or a drop judged on 32 traces, 0 failures. `PacketOrderInventoryTest`: the vanilla order passes (open,
drop, attack, abort; click, close, release in `GuiInventory`; drop then item use), each broken rule fails, spectator
not judged. 24-seed packet fuzzer: 0 flags. Wanted: AutoArmor/InventoryCleaner traces. Source: GrimAC's PacketOrderG,
K and L (idea only, no code copied; the order there is a newer client's).

With the closing tick: 192 traces, 168 judged ticks on 34 of them, 0 failures. Over all 354 recorded traces (1.8.9)
clients closed 86 windows; the first click came one tick later twice, two ticks later twice, never in the same tick, and
no window click or close followed a click of its tick (206 ticks with window input). 24-seed packet fuzzer and simulator:
0 flags. An item use (`C08` with face 255) now counts as a click here as the table says; it was left out. Source of the
closing tick: TotemGuard's InventoryF (idea only, no code copied).

## PacketOrderE: pickup and shift-click in one tick (2026-12-22, #268)

Read from the decompiled 1.8.9 `GuiContainer` and the same class of 1.7.10:

- `mouseClicked` and `mouseReleased` send mode 1 when shift is down and mode 0 when it is not; the double click sends
  mode 6 without shift and only mode 1 with it. Shift is `Keyboard.isKeyDown(42) || isKeyDown(54)`, which reads the
  state LWJGL stored at its last `Keyboard.poll()`, once per frame in `Display.update()`.
- `GuiScreen.handleInput` handles every queued mouse event in one loop inside one `runTick`, with no poll in between.
  So however many clicks one tick holds, they all see the same shift state, also at low fps, where the queue holds
  clicks from before and after shift was pressed.

A tick with two or more such clicks is judged at its flying packet (weight 2, threshold 2.5, decay 0.05; alerts only).
A single click proves nothing and drains no buffer.

- Not counted: mode 0 on slot -999 (a held stack dropped outside the window is sent with shift up or down; Grim counts
  it), number keys (2), middle click (3), drops (4), drags (5).
- Not judged: possible creative mode (`GuiContainerCreative` makes up its own clicks), a tick with an action sent after
  the previous flying packet, 1.9+ clients.
- Known risk: a client mod that clicks for the player (Inventory Tweaks sorting, Mouse Tweaks' wheel) in the same tick
  as the player's own shift-click. That is a mod sending clicks no key made, and it takes two such ticks to alert.

**Measured.** 192 traces in `replay/src/test/resources`: only 14 ticks hold two or more of these clicks (2 traces),
0 failures. The rule stands on the client's code, not on the traces. `PacketOrderInventoryTest`: clicks of one shift
state pass, a mix fails, creative is not judged. Wanted: AutoArmor/InventoryCleaner and fast chest-looting traces.
Source: GrimAC's PacketOrderA (idea only, no code copied).

## 1.9+ clients (from 2026-12-22)

Version branches (`docs/CLIENT-1.9.md`, "BadPackets and PacketOrder"): a 1.9-1.21.1 client sends nothing in
an idle tick, so A and C are judged only on spans proven one tick (`TickSpans`); B is not judged in a tick
in which ViaVersion's `cancel-swing-in-inventory` (1.16+) may have dropped the swing (a window the server opened was
open in its view). `PacketOrderVersionTest`; 300 fuzzer version seeds without a flag.

**PacketOrderA, a crystal that was hit (1.9+, 2026-12-22).** The widely used "crystal optimizer" mods take an end
crystal out of the client's world at the hit and pick again, so the tick's right click meets the block or the player
behind it. A hit on an end crystal therefore names no target when it is the tick's first (`HitCrystals`); a block or
another entity clicked before it still conflicts, and so do two things clicked after it. Without the rule every simulated
legit crystal fight with such a mod was flagged within seconds.

**PacketOrderC, slot changes between clicks (1.9+, 2026-12-22).** `Minecraft.handleKeybinds` reads the hotbar keys, then
every attack click, then every use click, then pick block, then a held use, and every use sets `rightClickDelay` to 4,
which rules the held one out for that tick. So no slot change lies between two attacks, between two uses, or between a
use and an attack of one tick, even when it comes directly before the click it belongs to. Between an attack and a use
only a pick block could change the slot, on the client up to 1.21.3 (`Inventory.setPickedItem`), on the server from
1.21.4. A drop is no click (it does not sync the slot), so a hotbar key and a drop before an attack pass. Judged on
spans proven one tick, also while a block is dug (the held button digs after every click). This is an anchor aura that
charges and sets off in one tick, or a weapon swap around a second hit. `PacketOrderVersionTest`; no trace yet.

**PacketOrderC, the slot put back (1.7-1.12.2, 2026-12-23).** `runTick` sends the slot (`updateController`), then reads
the wheel and the hotbar keys, then the clicks, and every attack, use and release sends the slot first. So after a click
the client and the server agree, and the next key or notch is one of a later tick: it is sent by that tick's own click or
at the start of the tick after it. A slot change at the start of the tick right after a click, with no click, dig, release
or swing behind it, is no hand's. AutoPot, AutoSoup, AutoTool, AutoWeapon and rod modules do it when they put the old item
back. Not judged: while an `S09`, a respawn or a join may have changed the slot, after a teleport or a stalled client (over
75 ms between the two flying packets), in creative, adventure and spectator mode. Left: a pick block in the tick of a use,
which moves the slot after the clicks; every slot change that is fine takes 0.05 off the buffer and one failure alone
confirms nothing. From 1.13 the wheel turns between the ticks, so the rule stops there (`Protocols.wheelInTick`).
886 slot changes in 52 legit and cheat 1.8.9 traces: 0 like it; the one trace that has two is a 1.9+ client with a wheel.
300 fuzzed clients each on 1.8.9, 1.7.10-26.4, with world events and with teleports: 0 flags. (The fuzzer had its own slot
order wrong: it read the key before it sent the slot, and sent a dig's START with a sync `clickBlock` does not do.)

## PacketOrderF and PacketOrderG: a 1.21.2+ client's own tick (2026-12-28)

`Minecraft.tick` ends with `CLIENT_TICK_END` in every world tick. Read before ViaVersion or on a modern server
(`TickEnds`, `docs/CLIENT-1.9.md`), it shows which packets one tick sent, without waiting for an answer to the server:

1. between the ticks: the answers to the server's packets, teleports and rotations included, and window clicks;
2. `handleKeybinds`: slot, swap, drop, attacks, uses, digs;
3. `LocalPlayer.tick` (from 26.3 `sendChanges`, after every entity's tick): the sneak action (up to 1.21.5), `PLAYER_INPUT`
   if a key changed, the sprint action, then the movement packet;
4. `CLIENT_TICK_END`.

Read in the decompiled 1.21.3, 1.21.4, 1.21.5, 1.21.6, 1.21.8, 1.21.10, 1.21.11, 26.1.2, 26.2, 26.3 and 26.4.1 clients:
`Minecraft.tick`, `runTick` (the server's packets are handled before the frame's ticks, from 1.21.9 by `PacketProcessor`)
and every class that writes a packet.

**F** counts the movement packets of 3: `sendPosition` sends at most one. Not counted, because the server side cannot tell
them from another: a packet with a rotation while a teleport or rotation waits for its answer or was answered in that
tick, a position-and-look packet at the last position (ViaVersion's for a use), and everything while riding (a sprint
action and the vehicle's move follow the rider's packet). Known: up to 26.2 a client also sends one position-and-look
packet when a modern server teleports the vehicle it has just removed under the player (`removedPlayerVehicleId`); one
failure alone confirms nothing.

**G** judges the key packet. `lastSentInput` keeps it from repeating the same keys, but for the first one of a new player
(join, respawn). Up to 1.21.5 `sendShiftKeyState` sends the sneak action of the same key in the same tick, so what the
client last said of sneaking is the shift key at every movement packet; from 1.21.6 ViaVersion or the bridge makes the
action from the key. Not compared: while a respawn is on the way, while riding, and before the player's first sneak action.

The same tick end makes "sent after its tick's movement packet" exact in BadPacketsK and KillAuraA; an attack behind its
tick's key packet counts as one behind a sprint or sneak change (KillAuraA).

**Measured.** `TickEndOrderTest`: 6,000 ticks each of 12 releases (1.21.2-26.4) with clicks, uses, keys, sneaking,
teleports and respawns: 0 failures; packet criticals, four status packets, an attack or a place behind the movement, each
stray key packet and each sneak without the key fail. 300 fuzzed clients each of `versions`, `worlds`, `teleports` and
`modernServer`: 0 flags. No trace yet. Ideas from Grim's `PacketOrderO` and `BadPacketsR` (`CREDITS.md`).

**MaceKill** (`MaceKillTest`, `SwapSimulation`): before a hit with a mace the module sends a position far up and the old
one again, and up to 5 status packets so the server takes the long move. Fights of 5 minutes, standing and strafing:

| Client | Confirmed at |
|---|---|
| 1.21.2+ | PacketOrderF, first hit |
| 1.21.2+, each made-up packet with a tick end of its own | TimerA, first hit (without the status packets the second) |
| 1.20.5-1.21.1 (no tick ends), strafing | TimerA, second hit |
| 1.20.5-1.21.1, standing still: ticks without a packet hide some | TimerA, third to sixth hit |
| The same fights without the module | 0 flags |

Spread over more ticks, one move in each, it is PredictionA's and GroundSpoofB's on a modern server
([prediction.md](prediction.md), "A fall made up for a mace").

## PacketOrderH: both mouse buttons at once (2026-12-31)

Read in Mojang's own clients (1.8.9 and 26.4.1):

1. `rightClickMouse` (`startUseItem`) returns at once while `isHittingBlock` (`isDestroying`): no `C08`, no `C02`
   interact from the first hit on a block until it breaks or the button is released.
2. `clickMouse` and `sendClickBlockToController` (`continueAttack`) do nothing while the player uses an item: no START.

**Whom it judges.** Honest players have mods that bring 1.7 back, where neither guard exists, so what those do was read in
their code:

| Client | Dig during a use | Right click while breaking |
|---|---|---|
| 1.7.10 | allowed by the game | allowed by the game |
| 1.8.9 | **judged**: old animations mods only move the arm (OverflowAnimations) | allowed by those mods |
| 1.9-1.16.5 | allowed by Golden Age Combat, on by default | the same |
| 1.17+ | **judged**: Golden Age Combat has it off, OverflowAnimations and Animatium wait for the server to allow it | **judged**, the same |

**Dig during a use.** The use must have started in an earlier tick and surely still go on: `UseTicks`, the same
tracking KillAuraE uses for hits (a slot change of the client's or the server's, a window click, a new stack from the server,
a food or potion eaten to the end and the server's own flag all end it).

**Right click while breaking.** A START alone does not tell whether the block broke at once and left the client not
hitting it. The client's next dig packet does: it sends an ABORT only while it is hitting a block, and a FINISH only for
the last block it hit. It keeps that one also after it broke, so a FINISH proves it only when the START did not follow a
dig packet for the same block. The right clicks since a START are judged there.

Two *different* blocks in one tick are PacketOrderA's, a hit during a use is KillAuraE's. Alerts and `violations.log` only.

**Known false positive.** A server plugin can allow players of Animatium or OverflowAnimations to mine and use items at
once (`mining_item_usage`, `left_click_item_usage`). Turn PacketOrderH off there.

**Measured.** `sim-breaker-and-block` (`AutomationSimulation`) fails at every block it breaks; `sim-legit-old-animations`,
a 1.8.9 player who places and blocks while breaking, fails nothing. 0 failures on every other recorded and simulated trace.
`TwoButtonsTest`: each release above with and without the module. Ideas from Grim's `MultiActionsB` and DuckyAntiCheat's
`MultiActionsA` (`CREDITS.md`).

## Modern servers (from 2026-12-22)

A, B and C also judge clients on a modern server: the client's own packets arrive untranslated, so B needs no
exception for a dropped swing there. D and E are 1.8's. 2,000 fuzzed connections and the live test on Paper 1.21.11: 0
flags.

A click with a spear (1.21.11+) is a dig status of its own, `STAB`, and syncs the slot as an attack does
(`MultiPlayerGameMode.piercingAttack`). From 2026-12-23 C knows it (`clientHiddenAttack` with `STAB`); before, a spear's key
and its click after another action of the tick failed.

## Known false positives and risks

None in the traces. Risks: a client mod that clicks outside `runTick` (none known for 1.8.9); a lossy uplink cannot
cause either, since TCP keeps the order and a tick's packets stay between its two flying packets. Wanted: Nuker and
FastBreak (packet mode) traces, and an aura + Scaffold trace.

## Researched and dropped (2026-12-04)

- **Attack position in the tick**: time from an attack to its tick's flying packet. Vanilla
  is mostly 0-7 ms (median 0-0.1 ms); KeepSprint traces show medians of 3-7 ms, but legit players under jitter
  reach the same, so it cannot be judged without false positives.
- **Aim reaction lag** (cross-correlation of yaw turns with the target's own angular motion, lags 0-8 ticks): legit
  players peak anywhere from lag 1 to 6 and so do the aim traces; no separation.
