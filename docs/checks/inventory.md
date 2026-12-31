# Inventory: InventoryWalkA-E, the sword block fix and the sword's wear

Code: `core/.../check/inventory/InventoryChecks`; window state in `PlayerContext` (`openWindow()`);
sword fix in `platform-spigot18/.../ItemUseFix`.

## Packets (recorded in traces since 2026-10-22)

`C09` held slot, `C0E` window click, `C0D` close window, `C16` open inventory, `S2D` open window, `S2E` close window,
`S09` held slot. A window counts as open on the client once the client proved it: `C16` (sent right before it opens
its own inventory) or a click in it. A server-opened window (`S2D`) waits for the first click, since the client opens
it only when it processes the packet.

## InventoryWalkA

While a window is open the 1.8.9 client reads no movement keys (`displayGuiScreen` releases all key bindings, key
presses go to the screen), so the player only coasts: friction keeps at most 0.91 of the horizontal speed per tick
(air), less on any ground. A tick with a proven open window, horizontal speed of at least 0.15 blocks and more than
0.92 of the previous tick's speed is a walking tick. `margin` (5) walking ticks in one window fail, then every 10 more;
weight 1-2 (2 at 0.30 blocks/tick); threshold 2.5; a window closed without failing removes `decay` (0.5).

Not judged: until a server velocity, explosion, teleport or respawn has been applied and 20 ticks after, while
possibly riding, and ticks whose positions the client omitted (under 0.03 blocks of movement).

Needs traces: InvWalk cheats, and legit inventory use right after sprinting, on ice, in water and with knockback.

## Screens that close without a packet (2026-12-28, #723)

- **Nether portal.** In the tick after a move that ended in one, `EntityPlayerSP.onLivingUpdate` calls
  `displayGuiScreen(null)` without a `C0D`; the inventory key in a portal still sends a `C16`. PredictionA sees it on
  the main thread (`PortalScreens`: a proven window while the client stands in block 90) and tells `WindowState`
  through which proof the screen is gone, so the window counts as closed until the next proof. What A and B counted in
  that window meanwhile is forgotten. Before, every walking tick after it failed the InventoryWalk rule and A until
  another window was opened and closed.
- **Sign editor (`S36`) and book (`MC|BOpen`)** take the place of the open window: they count as a server close.

A's grace after a knockback or teleport now lasts until a transaction written after it is answered: behind a line that
was frozen for longer than the 20 ticks, the knockback's first tick counted as walking.

## InventoryWalkB (2026-11-19)

`displayGuiScreen` calls `setIngameNotInFocus`, and `EntityRenderer.updateCameraAndRender` turns the player with the
mouse only while `inGameHasFocus`. Nothing else turns a 1.8.9 player on foot except a server rotation (S08, respawn).
A window certainly open (C16 or a click sent after the client processed the last server close) at the end of the
previous tick and still open at this one was on screen for every frame in between, so this tick's yaw and pitch must
equal the previous tick's exactly (`margin` 0 degrees). The proof's own tick is never judged: the frames before it had
no screen (a click can even be a world click buffered before an S2D opened the window). A tick with C0D is not judged
either (the window is no longer proven when its flying packet arrives).

Each failure adds 2 (threshold 2.5, decay 0.5 per window closed); after a failure the window must be proven again, so
a screen closed without a packet fails at most once ("Screens that close without a packet"). Not judged: ticks that may carry a server rotation,
possibly riding. Catches InvMove that turns with the arrow keys, and auras, AimAssist, AutoArmor or AutoPot that turn
the camera while a window is open. Alerts only, ban-vl 0.

Measured: 0 failures on all corpus and project traces (~860 judged ticks with a window open, mostly short inventory
use). Known false-positive risks: none in the client code; a mod that turns the camera inside a GUI would flag. Needs
a legit trace with much inventory and chest use while running, being hit and teleported, and an InvMove trace.

## 1.9+ clients (2026-12-22)

InventoryWalkA and B judge 1.9+ clients (C does not). Screens release keys and mouse as in 1.8.9; a 1.12+ client opens
its own inventory without `C16`, so the first click proves it open. A client that skips idle ticks (1.9-1.21.1) is
judged by A only on ticks whose span and the previous one's are proven one tick (`TickSpans`). For 1.13+ clients a
walking tick must also be faster than `0.9 * previous + 0.015`: swimming along the ground in a current keeps that much
without input. For every version, B no
longer judges a tick with a client close (`C0D`): a 1.13+ client closes, turns and reopens between two ticks.
Details and sources: `docs/CLIENT-1.9.md`, "Inventory checks".

**On a modern server (2026-12-30)** B judges every client (`InventoryTurnChecks`). Walking behind a window is PredictionA's
there, which knows what else keeps a player moving (wings, currents, ice, attributes): A does not run, and D needs a
client up to 1.12.2. A dialog the server shows (1.21.6+) takes the place of the open window like a book, so it counts
as a close. In a portal a 1.20+ client closes its window with a packet.

## InventoryWalkC (1.21.2+)

Every other client is held to the same rule by PredictionA: a tick with a proven window on the screen can only coast
(InventoryWalk in `input-rules.md`). Until 2026-12-23 that was InventoryWalkC too.

A 1.21.2+ client sends its keys (`PLAYER_INPUT`, read in front of ViaVersion: `ViaInputTap`, `docs/CLIENT-1.9.md`), so
no movement engine is needed (`check/inventory/InventoryWalkChecks`, Via on this server only). Decompiled 1.21.11:
`Minecraft.setScreen` lets go of every key (`KeyMapping.releaseAll`), and while a screen is open a press never reaches a
key mapping (`KeyboardHandler.keyPress` sets them only without a screen). A click proves the window open; the screen
opened before it, so every tick that ends after the click ran behind the screen until the client's `C0D` (the server's
`S2E` counts from when it is sent). Its keys (sent before its movement packet) are all up:

- Movement keys down at the end of such a tick fail (weight 1). A click before any tick ran behind the screen (a frame
  without a tick) is judged at the next tick end, after the keys it lets go of.
- The jump key from the second tick in a row: auto-jump armed before the screen opened presses it once
  (`LocalPlayer.aiStep: input.makeJump()`).
- Sneak and sprint keys only from 1.21.9 (protocol 773): before it a toggled one stays down behind a screen
  (`ToggleKeyMapping.release` lets go of it from 1.21.9; Grim's `MultiActionsC` counts sneaking only there too).

Measured (`InventoryWalkChecksTest`): a vanilla client opening chests 20 times
(clicks before and after the first tick behind the screen, closes with keys pressed again) 0 failures in 220 judged ticks;
InvMove (forward+sprint) every tick; jumping in the inventory from the second tick; toggles before 1.21.9 0; an
unproven or server-closed window not judged. Needs a real 1.21.x trace with keys.

From 2026-12-23 also 1.21.2+ clients on a 1.21.2+ server, whose keys arrive untranslated: an AutoTotem that clicks without
closing walks on behind its own window (`docs/checks/refill.md`, "Modern servers"). Requires more testing.

**Simulator (2026-12-22).** `InventoryChecks` now runs in `CorpusTest` and `SimulatorTest` (it did not before): no flag
moved on the corpus or archive. `sim-invmove` (InventoryMove, walks on with the inventory open) raises InventoryWalkA
278, `sim-invmove-rotate` also InventoryWalkB 233; the legit walker (keys released while open, 40 ms and 150 ms with
jitter) raises nothing. An InvManager that opens, clicks and closes inside one tick is never on screen at a tick end, so
this family cannot see it; RefillB (first click too soon after `C16`) and RefillA (no `C16`) catch it
(`sim-invmanager-*`, `docs/checks/refill.md`).

## The debug modifier key (InventoryWalkE, 1.21.9-26.1)

From 1.21.9 the F3 of F3+B is a binding (`key.debug.modifier`). With a screen open `KeyboardHandler.keyPress` still lets that
key through, and `KeyMapping.set` presses every binding on it. A player who puts it on W walks with the inventory open, with
the plain game. 26.2 presses the modifier alone. Read in 1.21.11, 26.1, 26.2, 26.3 and 26.4.1.

- It is one key of the keyboard (`ScreenKeys`), so two keys behind a screen, together or one after the other, are flagged as
  before. One key alone is not judged by InventoryWalkC, InventoryWalkA or RefillA until the client has said more.
- **On a modern server** the client is then asked once for the keys of its bindings, as for ClientJ (`client.md`, "Asking for
  mods"; not with `client.mod-texts: []`). On the same key: InventoryWalkE tells staff once, and no rule judges that key.
  Not on it: InventoryWalkC judges it from then on.
- **On a 1.8.8 server** nothing can be asked. InventoryWalkA does not judge these releases where their keys are not reported
  (ViaVersion on the proxy).
- PredictionA's InventoryWalk judges no 1.9+ client.

InventoryWalkE is no cheat, but the advantage is real: the player walks while it sorts its inventory. Alert only.
Requires more testing.

## InventoryWalkD (2026-12-22, #268)

`Minecraft.displayGuiScreen` releases every key (`KeyBinding.unPressAllKeys`) and key events go to the screen while
it is open, so `MovementInputFromOptions` reads forward 0. In the first world tick with the screen, `onLivingUpdate`
stops the sprint (`moveForward < 0.8`) and `onUpdateWalkingPlayer` sends `C0B STOP_SPRINTING` before that tick's flying
packet; it cannot start again while the screen stays. A window click (`C0E`) or close (`C0D`) sent while the window was
certainly open at the previous tick-ending flying packet (so a world tick ran with the screen) and the last `C0B` still
says sprinting is an InvMove that keeps the keys held.

- Not judged: the first tick of a window (a server window opens before the tick's input and can be clicked or closed
  before the world update stops the sprint), any click after a new `S2D` until the window is proven again (a screen
  closed without a packet, as by a portal, leaves the old window "open"), riding, and sprint before the first sprint
  action. 1.13+ clients: swimming along the ground they keep the sprint without input.
- Sneaking is not counted: the toggle-sneak mods of legit 1.8.9 clients set `MovementInput.sneak` themselves, with a
  screen open too, and sneaking in a chest gives nothing.
- Exact: every failure adds 2 (threshold 2.5, decay 0.05 per judged click or close). Alerts only, ban-vl 0.
- Catches InvMove/GuiMove that keeps sprinting (most do, so the run speed is kept in the chest), and
  AutoArmor/ChestStealer/InventoryCleaner that click while running without opening a real screen.

**Measured.** `InventorySprintTest` (vanilla open, click and close 20 times: 40 judged, 0 failures; server window
clicked in its first tick, a portal close followed by a new window, a toggled sneak, InvMove). All 185 corpus
and archive traces: 123 clicks/closes judged on 16 traces, 0 failures. Source: GrimAC's MultiActionsC/D (idea only,
no code copied).

## Sword block fix (`mitigation.sword-block-fix`)

A 1.8.9 client releases a sword block (`C07 RELEASE_USE_ITEM`) before it attacks: while the use key is held, attack
clicks are dropped. A player who attacks while the server still sees them blocking skipped the release (a bug or
NoItemRelease) and would take half damage from every hit. On an attack by a blocking player, and when a window opens or
closes, the server ends the block by replacing the stack in hand with an equal copy: `EntityHuman` ends item use on its
next tick when the held stack is no longer the used one. Nothing is flagged; a legit client that blocks again sends a
new `C08`.

Not at thorns damage: its damager is the player who was hit and may be blocking (from 2026-12-22, both fixes).

## Sword wear waits (`mitigation.sword-wear-waits`)

Every hit that lands wears the sword, and the server writes the new stack to the client (`S2F`). `EntityPlayer.onUpdate`
compares the stack in use by identity, so that packet ends a 1.7/1.8 client's block without a `C07`, while the server goes
on blocking: the "sword bug" of a legit block-hitter, and the cover of a client that keeps its releases back
([KillAuraE](killaura.md)). From 2026-12-26 it waits (`core/.../self/SwordWear`; the packet itself in `P/WornSword`) until

- the client's `C07` RELEASE or another slot in hand,
- 1 s after the hit without a block,
- a window opens,

and the next flying packet takes it along. At most one waits per player, the newest. Everything else goes out at once: any
change of the item, its count or its NBT, a repaired sword, an equal copy (the sword block fix), a slot not in hand, a
sword with fewer than 40 hits left (gold never waits), and everything outside a fight. An `S30`, an `S07` or a newer
`S2F` for the slot replaces what waits. Only the client's durability bar is behind meanwhile: the 1.8.9 client wears its
sword itself for every hit it sends (`attackTargetEntityWithCurrentItem`), so it had its own count between two hits
before too. A legit player's block now lasts until the key is up, as with a sword that does not wear. 1.9+ clients
compare the item, not the stack: nothing waits for them.

Measured on the live Paper 1.8.8 (`LiveServerTest`, `LegitCritBlocker`: a crit and a block on every jump): 10 of 21
blocks ended by a slot packet without it, 0 of 22 with it, 0 flags. Unit tests: `SwordWearTest`, `WornSwordTest`,
`SwordFightTest`.

## Item use fix (`mitigation.item-use-fix`)

The same for a meal, a drink or a drawn bow (2026-12-22, #323). A slot flicked out and back within one server tick, or a
resent inventory, ends the client's use but not the server's: the player would eat and hit at once. The kernel notes an
attack after a `C08` with no `C07` RELEASE since (`core/.../self/StaleUse`); no client sends one while it uses its item.
If the server's own flag byte (`S1C`, bit 16) still says "using" when that attack lands, the stack in hand is replaced
by an equal copy and the server's use ends in the same tick. Nothing is flagged, and an honest client loses nothing: its
own meal was over already, and a new `C08` starts a new one on both sides.

Measured on the live Paper 1.8.8 (`LiveServerTest`): `CheatGhostEater` lands hits in 15 meals, 0 finished (all of them
without the fix); `LegitEater` eats 12 golden apples between its exchanges, 0 lost, 0 flags. Unit tests: `StaleUseTest`.
