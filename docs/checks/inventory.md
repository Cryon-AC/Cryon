# Inventory: InventoryWalkA, InventoryWalkB and the sword block fix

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

## Sword block fix (`mitigation.sword-block-fix`)

A 1.8.9 client releases a sword block (`C07 RELEASE_USE_ITEM`) before it attacks: while the use key is held, attack
clicks are dropped. A player who attacks while the server still sees them blocking skipped the release (a bug or
NoItemRelease) and would take half damage from every hit. On an attack by a blocking player, and when a window opens or
closes, the server ends the block by replacing the stack in hand with an equal copy: `EntityHuman` ends item use on its
next tick when the held stack is no longer the used one. Nothing is flagged; a legit client that blocks again sends a
new `C08`.
