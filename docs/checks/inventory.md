# Inventory: InventoryWalkA-D and the sword block fix

Code: `core/.../check/inventory/InventoryChecks`; window state in `PlayerContext` (`openWindow()`, `windowProven()`);
sword fix in `platform-spigot18/.../SwordBlockFix`.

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

## InventoryWalkB (2026-11-19)

`displayGuiScreen` calls `setIngameNotInFocus`, and `EntityRenderer.updateCameraAndRender` turns the player with the
mouse only while `inGameHasFocus`. Nothing else turns a 1.8.9 player on foot except a server rotation (S08, respawn).
A window certainly open (C16 or a click sent after the client processed the last server close) at the end of the
previous tick and still open at this one was on screen for every frame in between, so this tick's yaw and pitch must
equal the previous tick's exactly (`margin` 0 degrees). The proof's own tick is never judged: the frames before it had
no screen (a click can even be a world click buffered before an S2D opened the window). A tick with C0D is not judged
either (the window is no longer proven when its flying packet arrives).

Each failure adds 2 (threshold 2.5, decay 0.5 per window closed); after a failure the window must be proven again, so
a screen closed without a packet (portal) fails at most once. Not judged: ticks that may carry a server rotation,
possibly riding. Catches InvMove that turns with the arrow keys, and auras, AimAssist, AutoArmor or AutoPot that turn
the camera while a window is open. Alerts only, ban-vl 0.

Measured: 0 failures on all corpus and project traces (~860 judged ticks with a window open, mostly short inventory
use). Known false-positive risks: none in the client code; a mod that turns the camera inside a GUI would flag. Needs
a legit trace with much inventory and chest use while running, being hit and teleported, and an InvMove trace.

## InventoryWalkC (2026-12-11)

`GuiScreen` opening (`Minecraft.displayGuiScreen`) calls `KeyBinding.unPressAllKeys`, and while a screen is open key
events go to the screen, so `MovementInputFromOptions` reads forward 0, strafe 0, no jump and no sneak. A tick a
proven window was on screen for its whole span (InventoryWalkB's rule: open at the end of the last tick and of this
one, proven by `C16` or a click since it opened) can therefore only coast. PredictionA's engine judges it: when the
strict, exact tick was explained with keys or a jump, `MovementPredictor.noKeys` runs every start the search tries
(Depth Strider, on-ground, velocity, its alternative, attack slowdowns, effect alternatives) without input; if none
ends within the tolerance, it fails. Knockback, ice, water, falling and coasting after a sprint pass, since they need
no keys. Catches InvMove/GuiMove (walking, strafing, jumping in the inventory or a chest), also with a timer or speed
on top. A cheat that only turns the camera is InventoryWalkB.

Weight 1-2 (2 at 0.05 block), threshold 3.0, `decay` 0.05 per judged tick. Alerts only, ban-vl 0. Not judged: possibly
flying, riding, creative/spectator, or any tick PredictionA does not judge strictly (positions left out, unknown
blocks). Cost: only in judged ticks with a window open, one more search without input (at most a few dozen runs).

**Measured.** `MovementPredictorTest.inventoryWalkIsSeen` (simulated 1.8.9 client, 20 seeds x 3000 ticks, inventory
opened now and then for 10-50 ticks, with knockback, slabs, stairs, ice, soul sand, webs, water): legit 0 of 15,022
screen ticks; InvMove 8,240 of 15,022 (the rest are ticks the cheat's keys were up anyway). Real traces: only a few
ticks with a window open while the move was strict (`legit-hitflick-delta002` 2, `blink-eat-alfa-03` 2,
`backtrack-peterpleb` 7), 0 failures; `PredictionTraceTest` asserts 0 on every legit trace. Needs an InvMove trace and
a legit trace with much chest/inventory use while moving.

## InventoryWalkD (2026-12-22, #268)

`Minecraft.displayGuiScreen` releases every key (`KeyBinding.unPressAllKeys`) and key events go to the screen while
it is open, so `MovementInputFromOptions` reads forward 0 and no sneak. In the first world tick with the screen,
`onLivingUpdate` stops the sprint (`moveForward < 0.8`) and `onUpdateWalkingPlayer` sends `C0B STOP_SPRINTING` and
`STOP_SNEAKING` before that tick's flying packet; neither can start again while the screen stays. A window click
(`C0E`) or close (`C0D`) sent while the window was certainly open at the previous tick-ending flying packet (so a world
tick ran with the screen) and the last `C0B` still says sprinting or sneaking is an InvMove that keeps the keys held.

- Not judged: the first tick of a window (a server window opens before the tick's input and can be clicked or closed
  before the world update stops the sprint), any click after a new `S2D` until the window is proven again (a screen
  closed without a packet, as by a portal, leaves the old window "open"), riding, and sprint before the first sprint
  action (sneak starts known: the client's sent state is off at spawn).
- Exact: every failure adds 2 (threshold 2.5, decay 0.05 per judged click or close). Alerts only, ban-vl 0.
- Catches InvMove/GuiMove that keeps sprinting or sneaking (most do, so the run speed is kept in the chest), and
  AutoArmor/ChestStealer/InventoryCleaner that click while running without opening a real screen.

**Measured.** `InventorySprintTest` (vanilla open, click and close 20 times: 40 judged, 0 failures; server window
clicked in its first tick, a portal close followed by a new window, sneak released and kept, InvMove). All 185 corpus
and archive traces: 123 clicks/closes judged on 16 traces, 0 failures. Source: GrimAC's MultiActionsC/D (idea only,
no code copied).

## Sword block fix (`mitigation.sword-block-fix`)

A 1.8.9 client releases a sword block (`C07 RELEASE_USE_ITEM`) before it attacks: while the use key is held, attack
clicks are dropped. A player who attacks while the server still sees them blocking skipped the release (a bug or
NoItemRelease) and would take half damage from every hit. On an attack by a blocking player, and when a window opens or
closes, the server ends the block by replacing the stack in hand with an equal copy: `EntityHuman` ends item use on its
next tick when the held stack is no longer the used one. Nothing is flagged; a legit client that blocks again sends a
new `C08`.
