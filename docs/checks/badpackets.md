# BadPacketsA, BadPacketsB, BadPacketsC, BadPacketsD, BadPacketsE, BadPacketsF, BadPacketsG, BadPacketsH

Code: `core/.../check/badpackets/`: `BadPacketsChecks` gets the packets and judges the short rules, `AnswerRules` A, B and
M, `SilenceRule` Y, `PositionRules` E and L, `LookRules` C's pitch, D's looks and V, `SwordBlockRule` G, `FieldRules` T
and W, `RidingRules` P and R, `ClickCounters` S. 1.8.9 rules; 1.7.10 and 1.9+ clients through version branches (1.9+:
`docs/CLIENT-1.9.md`, "BadPackets and PacketOrder"). New check: alerts and `violations.log` only, nothing is
punished.

| Check | Fails | Targets |
|---|---|---|
| BadPacketsA | an answer to an own transaction that skips older pending ones, or answers one that is not pending (never sent, or answered before) | Cheats that drop or cancel transaction answers (disablers, "transaction" Velocity/Backtrack modes that only cancel the confirmations, broken packet-cancel modules) |

| BadPacketsB | an own transaction left unanswered more than 10 s (+ `margin`) beyond the fastest recent round trip, while the client sent a flying packet at least every 110 ms the whole time | Clients that stop answering transactions but keep playing ("transaction disablers", which blind Velocity, KnockbackDelay, Backtrack and Reach's entity model), and inbound holds over a second |

## Model

The 1.8.9 client answers every `S32` for window 0 that is not accepted (`NetHandlerPlayClient.handleConfirmTransaction`),
in a game frame, in the order it read them; the anti-cheat writes one every server tick. So the answers come back one
by one, oldest first. Every check that reads transactions (Reach's entity model, Velocity, KnockbackDelay, the lag
checks, Timer's clock) relies on that. A cheat that drops some answers (so the server thinks it has not seen a
velocity or an entity move yet) or makes one up breaks the order; a cheat that holds the whole stream does not (that
is the lag checks' job).

Another anti-cheat on the server may ping with the same ids (Grim does). `PingLog` keeps every ping written to the client,
ours and others', and an answer belongs to the oldest one with its id. Only ours reach the checks and are kept from the
server; the other plugin gets its own, or takes them before us. An answer to no ping at all still fails.

No timing: lag, jitter and loss delay answers, TCP keeps their order. Not judged after more than 1024 transactions
went unanswered (the oldest are dropped and their late answers would look unknown), nor before the first matched
answer (a trace started mid-session receives answers to transactions written before it began).

Several big anticheats have a transaction-order check; this is our own
implementation on top of `LatencyTracker`, no code copied.

## BadPacketsB: unanswered while ticking

A 1.8.9 client that keeps ticking keeps processing what it receives, and answers each transaction in the next frame.
So while its flying packets keep arriving (no gap over 110 ms since the oldest unanswered transaction was sent), that
transaction can only stay unanswered as long as the downlink delays it. Grim uses the same idea as a hard limit (it
kicks after a long time); here it is a flag with a limit taken from the corpus.

The limit is the age of the oldest unanswered transaction minus the fastest of the last 64 round trips (the floor),
checked each tick. Legit worst case on all traces (with ticks smooth the whole time): 689 ms above the floor
(Clumsy Lag 75 + Drop 3%, floor 162 ms), 428 ms on low-ping bad wifi (legit-player-02). The limit is 1000 ms: a lower
one catches no further cheat trace, and a cheat that never answers grows without bound. A frozen client (no ticks)
and a held uplink (ticks and answers held together, answers first in the burst) do not fail; a client that hitches
resets the smooth run.

Fails once per unanswered transaction: a failure adds `1 + min(1, excess / 2 s)`, each tick removes `decay` (0.002),
threshold 2.5, so a second hold within a few minutes is confirmed.

## BadPacketsB on bad connections (2026-11-09)

The limit was 1000 ms. The owner saw BadPackets flag legit players with bad internet live. A slow downlink queues the
transactions behind chunk data (teleport, join, flying into new chunks) for seconds, and a lossy one holds them for
TCP retransmission timeouts (200 ms doubling), while the uplink and the ticks stay smooth. Neither shows in our
traces, which were recorded with Clumsy on a fast line. Grim does not flag a late transaction at all; it only kicks
after 60 s without an answer. The limit is now 10 s: a client that stops answering (a disabler) still fails, holds of
a few seconds are left to BacktrackB (blink-cheat-04: BacktrackB 9/8; BadPacketsB 0, was 11/10).

## BadPacketsB: overtaken by a keep-alive (2026-12-22)

The 10 s rule fails once per unanswered transaction, so a client that stops answering for good failed once and was never
confirmed. The second rule needs no clock: the client answered a keep-alive written after the oldest unanswered
transaction, so it has read both (one TCP stream). It handles the transaction at the start of its next frame, and one
frame runs at most ten ticks. After 20 ticks it dropped the transaction. Weight 2, again every 100 ticks while it stays
unanswered, so it is confirmed about 5 s after the first failure. It also judges a client that never answered at all.

Simulator: `sim-disabler-transaction-stop` B; all legit network patterns (loss, bursts, freezes, 4-20 fps, 300 ms) and
all legit traces 0.

## Buffer and cost

A failure adds 2, each answer in order removes `decay` (0.0005, about 0.01 a second). Threshold 2.5: the second failure
within about 150 s is confirmed. Until 2026-12-22 `decay` was 0.05, which forgot a failure within two seconds; the rule is
exact, so there is no noise to forget (`sim-disabler-transaction-drop`). `margin` is unused. Cost: O(1) per answer, no memory beyond the existing
pending ring, nothing allocated unless a failure is reported.

## Modern servers (from 2026-12-22)

A, B and M also judge clients on a modern server: pings (`ClientboundPingPacket`, 1.17+) are answered on
the main thread in the order they came, and each teleport is confirmed by its id, so the rules are the same. From
2026-12-28 C (clicks on an entity not sent yet), U (clicks on one that is gone) and K (post) too; their facts hold on every
release. `LiveModernServerTest` on Paper 1.21.11: 0 flags for legit
clients through teleports, a second configuration phase and `/tick`; a client that leaves every 20th ping out gives
BadPacketsA, one that ignores a teleport BadPacketsM, and neither gives anything else.

From 2026-12-30 every letter that has its packets there, for a 1.14+ client; one before that, which ViaBackwards
translates, is held to A, B, C, K, M, U and V. The bridge tells the raw fields of a dig, an entity action and a spectate
as the 1.8 one does. What differs:

- **I**: a brush is in use from the click on the block, and an off hand's use alone starts one too. Both count.
- **T**: only digs and entity actions. The exact point of a click is ClickPointChecks'.
- **W**: also a spectator's click on an entity, a packet of its own from 26.1 on.
- **Y**: not while the server's `/tick` may have slowed the client's ticks.
- **P, Q and S** have no packet there: 1.21.2+ sends its keys, 1.17+ neither window transactions nor click numbers.

Measured: 0 failures in the packet fuzzer's modern servers (1.20.6 to 26.4 clients and servers, world changes and `/tick`).
`LiveModernPacketsTest` on Paper 1.20.6, 1.21.11 and 26.4.1: a hand with a bow, a shield in the other hand, a brush, the hotbar and the jump
key 0 flags; a release every tick is BadPacketsI's, the same slot every tick BadPacketsD's.

## Known false positives and gaps

- None measured. In theory: a proxy that reorders one connection, or a client mod that answers transactions off the
  game thread out of order (none known).

## BadPacketsC, D and E: packets the client never sends (2026-11-17)

Exact rules of the 1.8.9 client, judged on tick-ending flying packets (teleport answers come from the packet handler
and follow none of them) and on `C09`. No timing, no margin; each failure adds 2, so the second within a few seconds
is confirmed.

| Check | Fails | Client rule |
|---|---|---|
| BadPacketsC | a pitch beyond +-90 (only judged when the last one was within), a `C09` slot outside 0-8, an attack or (from 2026-12-22) a right click (`INTERACT`/`INTERACT_AT`) on its own entity | `setAngles` clamps the pitch; `currentItem` is 0-8; `getMouseOver` never returns the camera entity |
| BadPacketsD | a `C05`/`C06` rotation equal to the last one sent, or a `C09` to the slot of the last `C09` | `onUpdateWalkingPlayer` sends a rotation only when it differs from `lastReportedYaw/Pitch`; `syncCurrentPlayItem` sends a slot only when it differs from `currentPlayerItem` |
| BadPacketsE | 21 tick-ending flying packets in a row without a position | `positionUpdateTicks >= 20` forces a position. 1.21.2+: not in ticks only the tick end may have sent (the world loads after a join or respawn, a camera on another entity, death: `docs/CLIENT-1.9.md`) |
| BadPacketsF | Two sprint or two sneak actions before one tick-ending flying packet (NoStop) | `onUpdateWalkingPlayer` sends at most one of each per tick; since 1.19.3 a rider's sprint is its tick's last packet, behind the look, so one of them is the tick before's; 0 on all traces, see `wtap.md` |

**BadPacketsC for 1.9+ clients (2026-12-22): a click on an entity the client was not sent.** A crosshair only picks what
is in the client's world, so an attack or right click on an entity id fails if that id's first spawn is written only
after the click, or was written but certainly not processed (a transaction written before it is not answered). Crystal
auras that attack the id their next crystal will get do this. The server counts entity ids up, so only ids above every
one the client was sent are looked at (`UnspawnedTargets`, no entity map), and nothing fails until that id really is
spawned: an id only another plugin's hidden packets use never is. Ids from 2^30 (name tag and NPC plugins) are left out.
A removed and re-shown entity is not a first spawn. 1.8.9 clients are judged as before.

Not judged: riding (a `C06` every tick), a tick in which a server teleport, join or respawn may have applied (a new
player entity reports from 0/0 and from position 0; the session starts in `PlayerJoinEvent`, so it can miss a spawn
plugin's `S08` written earlier in that event, whose answer it then sees as a tick), an attack on itself while the
camera may be on another entity or spectator mode is possible, and a pitch out of range equal to the last teleport answer's (a server teleport can set one; the next frame with
focus clamps it). Before 2026-12-22 every pitch after an out-of-range one was left unjudged, so a pitch that was out of
range from the join on was never judged; `Entity.setAngles` runs in every frame with focus, mouse moved or not. A server `S09` changes the client's slot but not `currentPlayerItem`, so its echo is a change. The first
`C09` after a join is not judged (traces write a join mid-session).

Targets: Freecam and packet modes that send only `C03` (E), Derp/headless and some aura rotations (C, D), silent
slot switchers that resend a slot (D), broken target selection (C).

Measured: all 103 corpus traces and all 136 traces in `/mnt/project-files/traces`: **0 failures**. A first version
assumed the slot after a join is 0 (a new `PlayerControllerMP`): 3 legit traces failed, because a trace writes the
join when it starts mid-session. Sprint/sneak repeats (`C0B` start while started) are not judged: a legit trace
(`legit-stuck-in-block-setbacks`) sends a second START_SPRINTING without a STOP in between.

Cost: O(1) per tick and per `C09`, no allocation unless a failure is reported. New checks: alerts and `violations.log`,
ban-vl 0. Idea source: Grim's BadPackets/duplicate-rotation checks (GPL, ideas only, own implementation).

## BadPacketsG and H: sprint while blocking, actions with a window open (2026-11-17)

Two more exact client rules. Ideas from Grim's Sprint/NoSlow and Inventory checks and Vulcan's Inventory checks (GPL
and closed source: ideas only, own implementation from the 1.8.9 client code).

| Check | Fails | Client rule |
|---|---|---|
| BadPacketsG | sprinting at the end of a tick while blocking with a sword (`C08`, no release since), unless the next tick brings a `C09` or, from 1.9, a click on the slot in hand (until 2026-12-22 also up to 1.8.9, where the release comes before any click: `docs/checks/killaura.md`, KillAuraE; the durability `S2F` ends the block only once the client may have processed it) | `onLivingUpdate` scales `moveForward` by 0.2 while an item is used; sprinting needs 0.8, so `setSprinting(false)` runs in the tick the block starts and `C0B STOP_SPRINTING` goes out before that tick's flying packet. A slot change ends the use in the client's tick, but its `C09` is only sent by `updateController` at the start of the next tick |
| BadPacketsH | an attack, arm swing, `C07 START_DESTROY_BLOCK` or `C08` while a window is proven open; from 1.21.2 also a drop (`C07`), another hotbar slot (`C09`) or a right click on an entity (`C02`); on newer servers also the start of a glide and the key of a horse's inventory | `displayGuiScreen` calls `KeyBinding.unPressAllKeys()` and mouse input goes to the screen until `closeScreen` sends `C0D` |

BadPacketsG judges swords only: a bow is drawn only when the client has arrows, and an arrow pickup may reach the
client after the server. Not judged while riding (no 0.2 scaling there). A block whose `C08` was sent before the client
processed a server packet that ends it (slot set, `S09`, also to the slot in hand, respawn) counts until the client answered the transaction before
that packet (`SureUse`, 2026-12-25; it did not count at all before). One failure per block, so a NoSlow that keeps sprint
fails once per block-hit, and so does NoItemRelease, whose sprint starts again when the key is up. A failure weighs 2, a
judged tick removes 0.0005 (until 2026-12-25 0.05), threshold 2.5: the second one is confirmed.

BadPacketsH: the window is open from `C16` (own inventory) or the first click in it, and closed by `C0D`, `S2E` or a
respawn. A click sent before the client processed the server's `S2E` (still in flight) does not prove the window:
the proof must come with a transaction answered that was written after the last close. A screen closed without a
packet (a nether portal closes it) could give one failure; after every failure the window must be proven again
(another click or `C16`), so that case is never confirmed.

From 1.21.2 the client tells where its ticks end, and two more actions count, which a program that moves items or takes a
totem in hand behind the player's screen makes:
- **The drop key** (`C07 DROP_ITEM`, `DROP_ALL_ITEMS`). `Minecraft.handleKeybinds`, its only sender, runs without a screen;
  dropping out of a window is a click.
- **Another hotbar slot** (`C09`). Slot keys and the wheel reach the hotbar without a screen only, but
  `MultiPlayerGameMode.tick` tells of the slot at the start of the *next* tick, under any screen. So the first tick after the
  window was proven does not count, nor does a slot the server gave with an `S09` that the client may not have answered yet.

On a newer server a glide that starts (`START_FALL_FLYING`: the jump key, pressed anew in the air) and the request for a
horse's inventory (the inventory key) count too: no key gets past an open screen. A program that puts an elytra on behind
its own inventory and opens it at once does the first.

**Items thrown out of a window** are no actions on the world. From 1.16 to 26.2 `Player.drop(ItemStack, boolean, boolean)`
swings the arm on the client for every stack it throws, also behind a screen, and `handleInventoryMouseClick` sends the
click after it: a held drop key makes about 30 such swings a second, a row of crafted items several for one click. Until
2026-12-31 BadPacketsH and BadPacketsK took them for swings at the world. Arm swings directly before a window click now count
for neither, and one with a window proven open is no click of the mouse (`ActionOrder.windowClick`, `MenuDropTest`).

Targets: KillAura with inventory open (AutoArmor,
InvManager, ChestStealer while fighting), Inventory Move cheats that keep clicking the world.

Measured: all 191 uploaded traces (incl. 250 sword/bow uses with item records and 1,738 ticks with a proven open
window) and all corpus traces: **0 failures** for G and H. `BadPacketsChecksTest` covers block stops sprint, the
silent slot change, kept sprint (once per block), the attack after `C16`, re-proof, and a click in flight after `S2E`.

1.21.2+: `OpenScreenTest`, 200,000 ticks of a client whose slot keys, wheel, drops, clicks and closes come in any order around
screens that it or the server opens, up to 5 ticks behind the server: 0 failures. Drop and slot are adapted from TotemGuard's
`InventoryA` (`CREDITS.md`).

Cost: O(1) per tick, no allocation unless a failure is reported. Alerts and `violations.log`, ban-vl 0.

## BadPacketsI: release without use (2026-11-21)

**Rule.** A `C07 RELEASE_USE_ITEM` with no `C08` item use (face 255) since the last release. `PlayerControllerMP.onStoppedUsingItem`
is the only sender of the release and runs only while `isUsingItem()`; `itemInUse` is set only by `sendUseItem`, right
after its `C08`, and cleared by the release. Until the first `C08` or `C07` of a session (a trace started mid-use) the
state is unknown and nothing is judged. Targets: auras whose AutoBlock sends an unblock before every hit without having
blocked, and NoSlow modes that spam releases.

Measured: all uploaded traces and the corpus, 2,157 releases judged, **0 failures**. `BadPacketsChecksTest` covers a
second release and the mid-session start. A failure weighs 2, the second is confirmed. Alerts only, ban-vl 0.

**1.9+ clients.** The server's flag byte with the use bit starts a use on them (`docs/CLIENT-1.9.md`, "The server's flag
byte"). After a tap shorter than the round trip it arrives when the key is up, and the client releases a second time
without a `C08`. Each such byte excuses one release: the first that arrives after the client may have processed it.
Before (2026-12-22, `ModernAutoBlockTest`): a legit 1.9.4 blockhitter failed 6 times in 2 minutes at 50 ms ping; now 0 on
6 releases, 4 ViaVersion settings and 0-300 ms. A release spam is still caught at every ping.

## BadPacketsJ: NoRotate (2026-11-22)

`NetHandlerPlayClient.handlePlayerPosLook` sets the position and rotation from the `S08` with
`Entity.setPositionAndRotation`, which stores `yaw % 360` and `pitch % 360` (a relative axis adds the client's own
rotation), and answers at once with a `C06` carrying exactly that rotation. NoRotate keeps the client's camera and
answers with its own yaw and pitch, so the answer differs from the server's to the bit.

- Judged: every teleport answer (`PlayerContext` matches it to the `S08` by its exact position, after the client
  acknowledged the transaction written before the teleport) whose `S08` set yaw or pitch absolutely. A relative axis
  is not judged: the client's rotation at that moment is not known to the bit.
- Repeated `S08`s to one position before an answer (a plugin setting back in a burst) are merged; their answers may
  carry any of up to 4 distinct rotations, and more than 4 or mixed relative flags leave the teleport unjudged.
- Teleport to where the client already stands (2026-11-23): a `C06` at the teleport position with another rotation,
  sent from the client's last reported position, is held back. With no movement and no ground (the first tick after
  the chunk loads at join, or hovering) a tick's `C06` is identical in position and flag to an answer, and the client
  can send it in the frame that processed the transaction before the `S08` but not yet the `S08` itself. The real
  answer then follows; only if no answer with the server's rotation comes before the next transaction's answer is the
  held-back `C06` judged as the answer (the client answers at once, TCP keeps the order). Found live: the owner at join
  after a server start, "answered a teleport to yaw 152.12 pitch 15.73 with yaw 152.12 pitch 15.69" at 98 ms.
- Exact, margin 0. Each failure adds 2 (threshold 2.5): the second within a few judged teleports is confirmed.
  Alerts only, ban-vl 0.

Corpus: 50 teleports in all 144 traces (all absolute), 50 answers with the server's rotation, 0 failures. The two
`S08`s a timer trace got 0.2 ms apart at one position, with different yaws, are answered in order with each
yaw.

## BadPacketsK: post (2026-11-22)

The 1.8.9 client answers server packets (transactions, teleports) only in the scheduled tasks at the start of a frame,
before its ticks. Inside a tick, `runTick` handles keys, mouse and the open screen (C0A swing, C07 dig/release/drop,
C08 block/item click, C09 slot via `syncCurrentPlayItem`, C0E window click, and from 2026-11-22 C02 INTERACT/INTERACT_AT
right clicks on an entity), and `onUpdateWalkingPlayer` then sends the
tick's sprint/sneak C0B and its flying packet. So no action packet can be followed by a transaction or teleport answer
before the flying packet that closes its span. A cheat acting in the "post" motion event sends its action after the
flying packet; the next frame's answer then lands between the action and the next flying packet.

- `PlayerContext` stores, for the first action of each span, the acknowledged transaction and teleport answer count at
  its arrival; when the span's flying packet arrives with either changed, the action was post (`postActionThisTick`).
- 1.21.2+ clients whose tick ends are read (from 2026-12-28, `docs/CLIENT-1.9.md`): an action between a tick's movement
  packet and its `CLIENT_TICK_END` is post, without an answer in between (`ActionOrder.afterMovement`).
- The sprint C0B of a 1.19.3+ client that may ride says nothing: `LocalPlayer.tick` sends a rider's look, its vehicle's
  place and only then its sprint (from 2026-12-30: the real 1.21.11 client was flagged as it got into a boat).
- From 26.3 the client also aborts its dig between two ticks: a teleport, the pause menu and, from 26.4, every screen
  that opens (`Protocols.abortsBetweenTicks`, from 2027-01-02). An answer after such an `ABORT` says nothing there; one
  behind its tick's movement packet still fails.
- Not judged in a tick where a teleport or respawn may have applied (`rotationForcedThisTick`: a fresh player can skip
  a flying packet) or while the camera may be on another entity. Attacks are KillAuraA's. C0D, C16, chat, C0C and
  abilities are not judged (sent from places that are not tick-bound, or no event in our model).
- Exact, margin 0, each failure adds 2 (threshold 2.5). Alerts only, ban-vl 0.

1.7.10 sends a changed slot at the start of its tick before it handles the server's packets (`updateController`), so on
1.7 a `C09` does not count as the first action (2026-12-28; before, two scrolled slots within 150 s confirmed).

Same idea as GrimAC's `Post` check (see `CREDITS.md`), restricted to the 1.8.9 client.

**Slow computers and bad lines (2027-01-01).** A 1.9+ client that skips idle ticks may act in one. Where a frame is about as
long as a tick, one frame now and then runs two: the second turns nowhere, sends its swing alone, and the next frame answers
before the next movement packet. K saw that as post: 19 failures in 51 s for a simulated player at 51 ms a frame that swings
in those ticks. K, F, L and D now ask how late the frames may have run the ticks (`SkippedTicks.longFrames`, as PredictionA):
0 there, and as many one-tick spans judged on a steady line (11.2 instead of 11.8 % at 20 fps, no change from 30 fps on).
On a line with jitter or loss about 1 skipped tick in 200 to 6,000 is still called one tick, so a K failure that only the
timing tells has weight 1: the first alone is not reported, the second within about 150 s is and the third confirms.
Where the client's tick ends are read, where it sends a packet every tick or where the move proves the tick it stays 2.
From 2027-01-02 jitter of up to 12 ms no longer makes a frame look like two: of 1,800 simulated players that stay at
20 fps for two minutes K had reported 100 and L 12 (`PacketFuzzTest`, `-Dfuzz.fps=20`), now neither reports any.
The anchors that have to say so went from half to 40 %, and the share of one-tick spans that are proven on a steady line
from 35 to 34 % at 60-240 fps, from 33 to 30 % at 30-40 fps and from 27 to 19 % at 25 fps.

Measured: 0 failures on all corpus traces and all 146 project traces (every cheat trace too: the recorded clients send
their actions in the pre event). Several ticks in one frame
(low FPS catching up) pass: no answer falls between them.

**Modern servers (2026-12-28).** `Minecraft.tick` runs `handleKeybinds` before the level's tick sends the movement
packet, and pings are answered between ticks, so the rule is the same. Modules there often turn first, send their
movement and click after it; within a few clicks a ping's answer falls in between. Not judged while riding. 2,800
simulated anchor fights of 5 minutes and 42 crystal fights: 0 failures; a crystal aura that clicks after its movement is
confirmed on every release from 1.12 to 1.21.11, and so is an anchor aura on a real server (`LiveModernPvpTest`).

**Stabs (2026-12-31, #956).** A click with a spear (1.21.11+) is sent where an attack is. It counts as an action of its own:
a 26.4 client sends no swing after it. Macros for carts, spears and totems that run when a tick has ended are K's, whatever
delays they draw ([autotool.md](autotool.md)).

**Memory (2026-12-22).** K passed on every tick with `decay` 0.05, so a failure was forgotten in two seconds. A client
that answers transactions itself on its network thread leaves an answer inside a tick only now and then (the gap between a
click and its flying packet is about a millisecond of every 50). `decay` is now 0.0005: two within about 150 s confirm.
C, E, F and V passed on every tick or look the same way and got the same value. Corpus, archive and simulator: no flag
moved, 0 legit. D and L keep 0.05: a trace that starts in the middle of a session fails them at its start.

## BadPacketsL: a position the client would have left out (2026-11-22)

`EntityPlayerSP.onUpdateWalkingPlayer` sends the position only when

```
++positionUpdateTicks;
boolean flag2 = dx * dx + dy * dy + dz * dz > 9.0E-4D || positionUpdateTicks >= 20;
```

with `dx/dy/dz` measured from `lastReportedPosX/Y/Z`, the position it last sent (Y is the box's `minY` in both places,
which is also what goes on the wire). After sending, it stores the position and resets the counter. So a tick-ending
`C04`/`C06` within 0.03 of the last one, fewer than 20 ticks after it, cannot come from a 1.8.9 client. Cheats that
send it:

- NoFall and GroundSpoof modes that resend the current position with `onGround = true`.
- Packet Criticals, Step and Phase modes with small offsets (1.0E-5, 0.0625 then 0.0625 + 1.1E-5, and so on).
- Regen/FastHeal modes that spam position packets.

L judges every tick. A confirmed failure drops the player's hits (`mitigate`, from 2026-12-24, when it took over from
CriticalsA and B).

- A teleport answer (`C06` sent from `handlePlayerPosLook`) does not change `lastReportedPos` on the client. It is not
  a tick-ending packet and is not judged. The history restarts in a tick where a teleport, join or respawn may have
  applied (a respawn gives a new player that reports from 0, 0, 0), and while riding (no `onUpdateWalkingPlayer`).
- A tick the client skips because its chunk is not loaded sends nothing and counts nothing, on both sides.
- The comparison is the same double arithmetic as the client: exact, margin unused. Each failure adds 2 (threshold
  2.5). Alerts only, ban-vl 0.

Measured on all corpus traces and the 146 project traces (legit and cheat, ping up to 300 ms, jitter and loss): 142,087
judged positions, 0 failures. 3,496 of them were heartbeats (moved 0.03 or less, sent at exactly the 20th tick) and
1,823 moved just over 0.03 (squared distance between 9.0E-4 and 1.5E-3), so both sides of the rule occur in legit play
and hold exactly.

## BadPacketsM: ignored teleport (2026-11-22)

`NetHandlerPlayClient.handlePlayerPosLook` applies every `S08` and answers it at once with a `C06` at the new
position, from the packet handler, before it handles the next packet. So once the client answers a transaction
written after an `S08` and has not answered the `S08`, it dropped the teleport. `PlayerContext` already removed such
teleports from its queue and counted them (`unansweredTeleports`); BadPacketsM now judges each one on the next
tick-ending flying packet.

Cheats: AntiSetback/NoTeleport, disablers that cancel `S08`, and Phase or Fly modes that keep moving after a setback.
Our setbacks (and every check that waits for a teleport answer) rely on the client taking the teleport, so this also
protects mitigation.

- Exact, margin unused. One failure per ignored teleport; each adds 2 (threshold 2.5). A matched answer decays the
  buffer. Alerts only, ban-vl 0.
- An answer is matched by position, the same way the other teleport-based checks match it. If the matching ever misses a
  real answer, this check fails it: the corpus shows no such miss.

Measured on all corpus traces and the 146 project traces: 52 teleports answered, 0 ignored.

### Join with a spawn plugin (2026-12-19)

Reported live: `BadPacketsM` once at join, 27 ms ping. CraftBukkit 1.8.8's `PlayerList.a` fires `PlayerJoinEvent`
(a spawn plugin teleports there, the `S08` goes out at once) and then sends the join `S08` to the same place and
rotation in the same server tick, with no transaction of ours between them. The client answers the first, ticks while
the terrain downloads (a new player in an unloaded chunk falls 0.098 per tick), and answers the second with the same
`C06`. The old matching took that second answer as a late answer to the first, so the second teleport counted as
ignored at the next transaction. Now a `C06` that is exactly the pending head's answer (position and rotation) answers
the head first; a late answer is only taken when it is not also that. No grace: an ignored teleport still fails at the
first transaction after it.

The other way round (2026-12-28, soak test): the spawn plugin's `S08` left just before the session began, and its answer and
the client's first tick, which repeats the position, were already on their way through PacketEvents, which had not named
their player yet. Without the join they counted as two ordinary ticks: `BadPacketsD` and `L` once each, in about one of 500
logins after a `/reload`. The session now knows the player's entity id from its start, so the join always comes first
(`JoinWorldTest`).

### Answers of a dead 1.9+ player (2026-12-24)

Seen in the extended live test: a legit 1.9+ player that died on a slow line and lay dead for some seconds failed
`BadPacketsM` at the respawn, once per teleport. ViaVersion passes on 20 movement packets of a dead player, the ones it
makes up for idle ticks among them, and drops the rest until the respawn (`MovementTracker.countMovement`), answers to
teleports too, but not transactions. The server repeats an unanswered teleport, so one death could fail many times. For
a 1.9+ client on a 1.8 server, teleports passed by from the death until the first movement packet after the respawn no
longer count (`LifeState.movesDropped`); a dead player's movement does nothing on the server. 1.8.9 clients have no
translator between and are judged as before. Reproduced with ten bots at 150 ms that were killed while chunks loaded:
up to 147 failures per bot before, 0 after.

The same drop hits a player that fights on because a stalled line has not told it of its death: its hits, swings and
sprint packets still come, with no movement packet between them, and failed `KillAuraA`, `HitboxA`, `ReachA`,
`BadPacketsF` and `BadPacketsK`. From half a second after the death (ViaVersion's 20 packets last longer) until the
respawn, a 1.9+ client's sprint packets are not counted per tick, and until it has heard of its death its hits and swings
are not judged (`PlayerContext.ticksMissing`); the server ignores a dead player's packets. A hit after it answered the
death still fails. From 2026-12-26 a tick with such a swing is not one without a swing for `PacketOrderB`, `FastBreak` and
`KillAuraA` either: a stall that held back a dig and its tick let them up later than that half second (packet fuzzer).

1.7.10 clients (ViaRewind) answer with the `S08`'s raw rotation and onGround and a rounded y (`docs/CLIENT-1.7.md`);
they are now matched exactly too.

Live test: a helper plugin teleports at join (`LOWEST`) and holds the join for 150 ms, with rejoin and respawn bots.
Old code: 6 BadPacketsM on 4 legit and cheat bots. New code: 0, and 0 on the corpus.

### Setback bursts and teleports dropped with an answer (2026-12-22)

`legit-stuck-in-block-setbacks` (a legit player stuck in a block, the server sends 10-40 identical `S08`s per burst)
failed M 272 times (266 confirmed). Every rise in unanswered teleports there comes with a transaction answer that skipped
older ones: a stretch of inbound packets, answers and `C06`s alike, is missing from the trace. Why is not known.

Only that pattern is exempt: five or more unanswered `S08`s, all to the place of the last teleport answer, lost together
with transaction answers. BadPacketsA logs such a skip with weight 0. For a few hours every teleport proven by a skipping
answer was left to BadPacketsA, which also excused a single ignored `S08`; any other one fails M again. That trace: M 0,
A 6 (weight 0). The D and L failures at its start are answers to `S08`s written before the trace began (a trace artefact;
a live session sees every `S08`).

## BadPacketsN: actions while dead (2026-11-22)

A dead 1.8.9 client cannot touch the world. `Minecraft.runTick` opens `GuiGameOver` in the first tick after the
health reached 0 (from `S06` health 0, or `S19` status 3, which sets the health to 0). The check runs before the
key and mouse handling, and with a screen open no click or key reaches the world: no `clickMouse`, no
`rightClickMouse`, no digging. The screen stays (or reopens) until the respawn `S07` gives a new player.

BadPacketsN fails an attack (`C02` ATTACK), arm swing (`C0A`), dig start (`C07` START), block or item click (`C08`) or
entity right click (`C02` INTERACT) sent while the client is certainly dead
(`PlayerContext.certainlyDead()`):

- it answered a transaction written after the death packet, so it processed the death; and
- it has not answered the transaction written just before the respawn, so it has not processed the respawn.

KillAura and other modules that keep acting on the death screen (reported for KillAura) send exactly that.

- Sprint/sneak (`C0B`), slot changes (`C09`) and item releases are not judged: releasing keys when the screen opens
  can legitimately send them.
- Exact; one failure per tick, each adds 2 (threshold 2.5). Alerts only, ban-vl 0.

Measured: 0 failures on all corpus traces.

## BadPacketsO: flying abilities without flight (2026-11-22)

The 1.8.9 client sends `C13 PlayerAbilities` only from `EntityPlayerSP.sendPlayerAbilities`, which runs when it:

- toggles flying with a double jump, which needs `capabilities.allowFlying`;
- enters spectator flight; or
- lands while flying (`onGround && isFlying`).

The client only flies when the server allowed it or set it flying (`S39` flags 4 or 2, also for creative and
spectator). So a `C13` while every `S39` the client may have processed denied both (`possiblyMayFly()` false) comes
from a Fly module that set `isFlying` itself. Such a module sends the packet when it lands, or when it toggles with
`allowFlying` set on its own.

- Judged only once an `S39` was seen. The server sends one at join, so this means from the start of a session. A
  trace started mid-session waits for the next one.
- An `S39` that grants flight counts from the moment it is written. One that takes flight away counts only once the
  client has answered a transaction written after it.
- Exact; one failure per tick, each adds 2 (threshold 2.5). Alerts only, ban-vl 0.

Traces record `C13` from 2026-11-22 (record 54); older traces have none.

## BadPacketsP: steering no keys can give (2026-11-22)

**Gap it closes.** While the player rides (horse, pig, boat), 1.8.9 sends `C0C` every tick with `moveStrafing` and
`moveForward`. A vehicle speed or boat fly module that scales the input, or a client sending NaN/∞, was not judged.

**The proof.** `MovementInputFromOptions` sets each axis to 0 or ±1 (two keys at once give 0), when sneaking
`(float) (v * 0.3D)`. `EntityLivingBase.onLivingUpdate` multiplies by `0.98F` before `EntityPlayerSP.onUpdate` sends the
packet. The allowed values are therefore 0, ±0.98 and ±0.294 in the client's float arithmetic. Item use (`×0.2F`) does
not apply while riding in 1.8.9, but is allowed anyway, so the rule is only stricter than necessary in the player's
favour. Everything else fails. The comparison is exact (bit for bit), and there is no margin.

**Buffer.** Every failure adds 2 (threshold 2.5: the second failure is confirmed), every valid packet subtracts 0.05.
Alerts only, ban-vl 0.

**Known false positives.** None known in vanilla, Lunar or Badlion (same input code). A mod with analog controller
input would fail. That is not 1.8.9 vanilla.

**Measured.** Unit tests (`BadPacketsChecksTest`: all key combinations pass; ×2, NaN and 0.5 fail). Corpus: traces
before 2026-11-22 have no `C0C`, so nothing is judged.

## BadPacketsQ: decoy transaction, the client makes its own answers (2026-11-23)

**Gap it closes.** All the lag compensation (Reach, Velocity, KnockbackDelay, lag checks) trusts that the client
answers transactions when it has read them. A client that makes the answers itself (disabler, ping spoof,
backtrack/blink that answers at once and holds the rest back) makes the transactions blind. The answer it makes looks
like a real answer.

**The proof.** `NetHandlerPlayClient.handleConfirmTransaction` only answers an `S32` with `accepted = false` for window 0
or the open window, and the answer always has `accepted = true`. Every 2-6 seconds (random) the plugin writes a *decoy
transaction*: window 0 and the next id in the plugin's own id sequence (impossible to tell from a ping), but with
`accepted = true`. A 1.8.9 client reads and ignores it. A client that answers everything answers it too. The same goes
for the server's own confirmations of window clicks (`accepted = true`). Also fails:
- an answer with `accepted = false` (1.8.9 always sends `true`),
- an answer to a server transaction that was accepted or never written.

A decoy transaction is only judged as long as the client has not read past it (a later own transaction is not answered
yet), so an answer to it can never be a late answer to something else. Answers to the server's rejected clicks
(`accepted = false`) are matched on window and id. An unknown answer before the first answer to an own transaction is
not judged (trace started in the middle of a session). Decoy transactions are only sent to 1.7-1.16.5 clients (1.9-1.16.5
ignore an accepted `S32` as 1.8.9 does; ViaVersion turns `S32` into a ping for 1.17+ and drops accepted ones), and only
when `BadPacketsQ` is on. ViaVersion's own `C0F(window, 0, true)` right after a 1.20.5-1.21.4 window click is not
judged. The answer is dropped before the server sees it.

**Buffer.** Every failure adds 2 (threshold 2.5: the second failure is confirmed). An auto-answerer answers every decoy
transaction, so it is confirmed after 4-12 s. Alerts only, ban-vl 0.

**Known false positives.** None in vanilla, Lunar, Badlion or Forge (same handler). Another plugin that sends `S32` with
window 0, a negative id and `accepted = true` itself would be counted as bait. No known plugin does.

**Measured.** 258 traces (corpus and all project traces, incl. Clumsy, backtrack, fakelag and blink): 0 failures. The
legit clients ignored all 671 of the server's accepted click confirmations and answered all 4 rejected clicks
correctly. Unit tests in `BadPacketsChecksTest`. The decoy transactions do not exist in older traces.

## BadPacketsR: riding packets without riding (2026-11-23)

**Gap it closes.** Disablers send `C0C` (steering), horse jumps or horse inventory to confuse other anticheats, without
the player sitting on anything.

**The proof.** `EntityPlayerSP.onUpdate` only sends `C0C` while `isRiding()`, and `C0B RIDING_JUMP`/`OPEN_INVENTORY`
only while `isRidingHorse()`. The client only mounts when the server sends `S1B` with its entity (a client-side
`interactFirst` never mounts in `isRemote`), and it dismounts when its vehicle leaves its world (`S13`). So the client's
riding is a subset of the server's. A riding packet while every `S1B`, respawn and removal of its vehicle written to the
player has been processed (a later transaction is answered) and none of them left it on an animal/vehicle fails. Exact;
only judged once the player's own entity is known.

**Buffer.** Like P. Alerts only, ban-vl 0.

**Known false positives.** None known. Players riding at join get their `S1B` after the login, which the plugin sees.
On respawn the state is uncertain until the respawn is processed.

**Measured.** Unit tests (packets before an attach/dismount is processed, respawn while riding). Traces hold `C0C`
from 2026-11-22. `C0B OPEN_INVENTORY` is recorded from now on (entity action 6).

## BadPacketsS: click number the client's counter cannot give (2026-11-23)

**Gap it closes.** InvManager, ChestStealer and AutoArmor that build their own `C0E` packets instead of clicking through
`PlayerControllerMP` were only judged on timing (ChestStealerA/B, RefillA/B).

**The proof.** `PlayerControllerMP.windowClick` takes the click number from `openContainer.getNextTransactionID()`,
which is `++transactionID` on a `short` in the container. A new container starts at 0. Window 0 (the player's own
container) lives as long as the player entity, i.e. until the next respawn (`S07`). Every `S2D` makes a new container
for its window. Every click therefore has the number of the previous click in the same container + 1, and the first has
number 1. Until the client has read a respawn or an `S2D` (a transaction written after it is answered), the old
container's next number is also allowed. The counter wraps at 32767 as in the client.

**Not judged.**
- The first click after a join or a trace start. It just teaches the counter.
- A click until the client has read a respawn (or a window opened again under the same id) whose number fits both
  containers (2026-12-22): the next click teaches the counter. Before, a player's first inventory click ever, sent while
  a respawn was on its way, made the next one a false flag.
- The click after one CrasherB dropped (2026-12-20): the client counted the dropped click in a window not known here, so
  the next click teaches the counter again (before this a CrasherB flag was always followed by a false BadPacketsS).
- A window whose `S2D` was not seen.
- When creative is possible: `GuiContainerCreative` clicks window 0 with its own container's counter.
- 1.14-1.16.5 (2026-12-22): a drag end on slot -999 in a server window. ViaVersion writes one with a random number
  for every trade the client selects; the next click teaches the window's counter again. From 1.17 S is not judged.

**Buffer.** Like P. An inserted click gives two failures (its own number and the next real one), so it is confirmed at
once. Alerts only, ban-vl 0.

**Known false positives.** None in vanilla, Forge, Lunar or Badlion. Mods like Inventory Tweaks and Mouse Tweaks click
through `windowClick`. A mod that sends `C0E` directly fails, but that is automation.

**Measured.** Unit tests (`BadPacketsChecksTest`: chest, own inventory, respawn with clicks before and after it is read,
overflow, creative and hand-built clicks). Traces did not store the click number until now (new record 58), so the check
is not measured on traces.

## BadPacketsT: fields 1.8.9 always fills the same way (2026-11-23)

**Gap it closes.** Modules that build `C07`, `C08` and `C0B` themselves (NoSlow, AutoBlock, AutoPot, disablers) often
fill fields that the vanilla client sets to fixed values differently. Typically they send `RELEASE_USE_ITEM` at
-1, -1, -1.

**The proof (1.8.9 source).**
- `C07` drop and drop-all (`EntityPlayerSP.dropOneItem`) and release (`PlayerControllerMP.onStoppedUsingItem`) are
  always sent with `BlockPos.ORIGIN` (0, 0, 0) and `EnumFacing.DOWN`. Start, abort and stop have a face 0-5.
- `C08` item use (`new C08PacketPlayerBlockPlacement(stack)`) is always sent at -1, -1, -1 with cursor 0. A block click
  has face 0-5 and cursor `(int) (f * 16)` for a point inside the block's box, i.e. at most 16.
- `C0B` is always sent for the player's own entity. Only the horse jump has a value (`aux`), all others have 0.
- (2026-12-22) A `C08` item use always carries the held stack: `rightClickMouse` calls `sendUseItem` only with
  `getCurrentItem() != null`, and the packet writes that stack. A common NoSlow packet is
  `C08(-1, -1, -1, 255, null)`, which no vanilla client sends. The bridge marks a `C08` with no item (absent or air)
  in bit 24 of the raw cursor field (`RAW_PLACE_NO_ITEM`); a block click with an empty hand is vanilla and not judged.
- (2026-12-22) `C07` ABORT names DOWN, or the face of a START sent right after it. `PlayerControllerMP.clickBlock`
  aborts the old block with the new block's face and sends the new START on that face from the same method;
  `resetBlockRemoving` aborts with DOWN. So an ABORT with face 1-5 must be followed by START with that face as the
  very next main-thread packet (`PlayerContext.clientPackets()`; a keep-alive answer comes from the network thread
  and may come between). Fails at the next `C07` or at the end of the tick if the START never came. Packet miners
  and nukers that abort on the hit face send exactly that. 1.7.10 has the same `clickBlock`; ViaRewind rewrites its
  face-255 abort to DOWN.

Exact, no margin. The last two rules come from the Grim comparison (#268: Grim's BadPacketsU and PositionBreakB,
ideas only, own implementation on the raw fields).

**Buffer.** Like P. Alerts only, ban-vl 0.

**Known false positives.** None known (Forge, Lunar and Badlion use the same packet constructors).

**Measured.** Unit tests. Raw fields are stored in traces from now on (record 59), so older traces do not measure the
check.

## BadPacketsU: hit on a player the client has removed (2026-11-23)

**Gap it closes.** An aura that stores its target id, or a backtrack that keeps removed entities alive, can hit a
player the client no longer has.

**The proof.** `handleDestroyEntities` removes the entity from the world. Packets are processed before the tick's
`getMouseOver`, and entity ids are never reused in 1.8. When a transaction written after `S13` is answered and no new
spawn (`S0C`) has come, no click can hit the player. Only players the plugin has seen spawn are counted. Up to 64
removed players are remembered at a time. Exact. A 1.7.10 client runs `getMouseOver` before it handles the tick's
packets, so for 1.7 the answer must have come before the previous tick-ending flying packet (`docs/CLIENT-1.7.md`).

**Modern servers (2026-12-28).** End crystals count too (`RemovedEntities`), attacks and right clicks: an aura that hits the
crystal it stored after it is gone. A respawn into a new world clears the list.

**Fixed 2026-12-28.** Only a new player spawn took an id off the list. Disguise plugins remove the player and show a mob or
an object under the same id, and every hit on it failed. Now any spawn does.

**Buffer.** Like P. Alerts only, ban-vl 0.

**Known false positives.** None.

**Measured.** 263 traces (corpus and project traces) with 46,342 hits and 64,494 removed entities gave 0 failures. Unit
tests. Missing a cheat trace.

## BadPacketsV: yaw wrapped to ±180 (2026-11-28)

**Gap it closes.** An aura or silent rotation that computes its yaw with `atan2` (-180 to 180) and sends it without
adding it on top of the client's own yaw. The client's yaw is typically 3,000+ after a bit of play, so the sent yaw jumps
whole turns. Same idea as Grim's AimModulo360 (idea only, own code), here with the requirement that the jump lands within
30° of a whole turn.

**The proof.** `EntityPlayerSP.setAngles` adds the mouse's turn to `rotationYaw` without a limit, and only a teleport
(`S08`) sets it to `yaw % 360`. The check fails when one tick-ending rotation turns more than 320° and at most 30° from a
whole number of turns (e.g. 179 to -179, or 3,000 to 120), the tick before turned under 30°, and the new yaw lies within
±360. Not judged while riding, in a teleport or respawn tick, while the camera may be elsewhere, or in the 110 ms after a
gap of over 110 ms between ticks: a game that hung gives one tick the whole turn the mouse made meanwhile.

**Buffer.** Weight 2, threshold 2.5, decay 0.0005: the second failure within about 150 s confirms. Alerts only, ban-vl 0.

**Known false positives.** None. A hand can turn 320°+ in one tick with very high sensitivity, but not from a calm tick
and exactly to a whole turn. With hung frames the simulated legit fighters did (4 of 210 two-minute fights, one of them
twice within 7 s; 0 since 2026-12-22, when turns after a gap were left out).

**Measured (2026-11-28).** 266 traces (121 corpus, 145 project traces, legit and cheat): 0 failures. The largest turn in
one tick ever: 178° (180° flicks, 182 turns over 150°, none over 210°). None of our aura traces wrap
yaw, so none of them is caught: the check takes clients that do (typically home-made/cheap auras and rotation
modules without "yaw fix"). Unit tests in `BadPacketsChecksTest`.

## BadPacketsW: spectate outside spectator mode (2026-12-22, #268)

**The proof.** The 1.8.9 client sends `C18` only from the spectator menu (`GuiSpectator`: teleport to a player or a
team), and `Minecraft.runTick` feeds the menu (mouse wheel, number keys, middle click) only while `isSpectator()`. A
`C18` while the client cannot be a spectator fails: no applied or pending spectator game mode (`GameModeTracker`; a
change written to the client keeps both modes possible until a later transaction is answered). Not judged while the
game mode is not known yet. The packet has no other event, so the bridge records it as raw fields of kind
`RAW_SPECTATE` (4) and it is in traces from 2026-12-22.

**Why.** The 1.8.8 server ignores a spectate outside spectator mode, so a client that sends one runs a teleport exploit
or a packet module (Grim: BadPacketsK). Weight 2, threshold 2.5, decay 0.05. Alerts only, ban-vl 0.

**Known false positives.** None from vanilla. `isSpectator()` reads the player's own tab-list entry (`S38`); a plugin
that shows the player as a spectator in its own tab list while the server keeps it in another mode would make the menu
usable (it would also give the client noclip, so no plugin does that).

**Measured.** `BadPacketsChecksTest.spectateOnlyAsSpectatorW`: unknown game mode not judged,
survival fails, spectator passes from the write, the change back to survival passes until the client answered past it.

## BadPacketsX: a dig stopped that was never started (2026-12-22)

**Gap it closes.** Disabler "digging" modes and packet miners (CivBreak-style rebreaks) send `C07 ABORT_DESTROY_BLOCK`
or `STOP_DESTROY_BLOCK` (FINISH) on their own, every tick or at will. No other check judged a stop with no dig behind it:
FastBreakA times only a FINISH after its START, NukerC compares the stop's block with the started one and learns it
from the first stop.

**The proof** (1.8.9 bytecode). `PlayerControllerMP` sends ABORT from `clickBlock` (for the block it was hitting, right
before a new START) and from `resetBlockRemoving`, both only while `isHittingBlock`. Only a survival START sets it, and
ABORT and FINISH clear it, in every release. So an ABORT with no START since the last ABORT or FINISH never comes from
the client.

FINISH is weaker: `onPlayerDamageBlock` asks `isHittingPosition` (the block and item of the last START), not
`isHittingBlock`. When the crosshair leaves the block for the air, an entity or beyond the reach with the button held,
`resetBlockRemoving` sends the ABORT but keeps the block; back on it, the client digs on from zero without a new START.
START, ABORT, FINISH is therefore vanilla. After a FINISH `onPlayerDestroyBlock` sets the block's y to -1, so the next
one needs a START: FINISH after FINISH fails up to 1.13.2 (`Protocols.keepsBrokenBlock`: from 1.14 the client keeps the
block, and digs on when it comes back), and not where adventure mode is possible (there it returns before that; a player
may be switched to it in the middle of a dig).

Any START counts (also creative, or a block broken at once), so the rule never needs to know whether the block broke.
The state is learned from the first C07 START, ABORT or FINISH after a join or trace start. Exact.

**Buffer.** Like U: each failure adds 2, alerts only, ban-vl 0.

**Known false positives.** None.

**Measured (2026-12-22).** Corpus and archive (122 traces, 47 of them with digs: 1,063 STARTs, 571 ABORTs, 418
FINISHes): 0 failures. The packet fuzzer's vanilla client (24 seeds) and every simulator pattern: 0. Caught:
`sim-disabler-dig` (an ABORT every tick), 1,198 of 1,199 stops (the first one only learns). Unit tests in
`BadPacketsChecksTest`.

## BadPacketsZ: a teleport that never was (2027-01-01)

A modern server numbers its teleports, and the client confirms each one once, in order, as it handles it
(`ClientPacketListener.handleMovePlayer`). BadPacketsM judges the ones it leaves out. Z judges an id the server never sent, and
one that was confirmed before: a client that answers in advance, so that its next position passes for a teleport's answer.
A confirmation of that kind never hides a tick from the other checks either way (`TeleportQueue.onConfirm`).

**Not judged:** ids below the first one the session saw (a reload with players online), and a client that left more than 64
teleports unanswered. A 1.8.8 server's teleports have no id. Weight 2: the second is confirmed. Alerts only, ban-vl 0.

## BadPacketsY: answers without movement packets (2026-12-22)

**Gap it closes.** Freecam and Freeze modules that cancel every `C03`, and PotionSaver, send no flying packet for seconds
while transactions and keep-alives are answered on time. The server's player stands still. Timer judges only packets that
arrive, Blink and TickBase judge the release, and here none comes.

**The proof.** Transactions are answered at the start of a frame and the frame then runs its ticks, each with a flying
packet, also when standing still. After the last flying packet one answer arrives at time `a`; a later answer is to a
transaction written at `b`. The client wrote both from frames at least `b - a` apart (TickBaseA's proof), whatever the
network did. 600 ms fails, and every further 600 ms again. Answers more than 500 ms apart restart the count: a frame that
long runs few ticks, over a second none. A frozen game answers everything in one frame and proves nothing.

A client that skips idle ticks (1.9-1.21.1) still sends a position every 20 ticks: 2.5 s there, and ViaVersion's idle
filler does not count as a packet of the client.

**Not judged:** dead (the client stops ticking 20 ticks after the death), riding, a camera on another entity, a respawn or
world change since the last tick, until the first tick after a teleport, and right after entering a chunk (1.14+ clients
stop in one they do not have). Nor from the moment a proxy names the release until the client's next own packets: a 1.21.4+
client sends none while it loads its world after the join (up to 30 s from 1.21.9), and the packets ViaVersion wrote for it
before the naming had started the count (packet fuzzer, `proxied`: 17 of 300 seeds before, 0 after).

**Buffer.** Each failure adds 2, a flying packet removes 0.05 (threshold 2.5): the second failure of one silence confirms,
after about 1.2 s. Alerts only, ban-vl 0.

**Measured.** 187 corpus and archive traces: the longest such stretch of a living player is 282 ms on legit traces and 390 ms
on a timer trace. One failure, unconfirmed, on `archive/velocity-test-04`: the player died (20 empty ticks after the killing
hit, then silence until the respawn), and the trace predates the death record that excuses it. Caught:
`sim-potionsaver`, `sim-freecam-cancel`.

**Known false positives.** None. A client mod that answers transactions off the game thread and freezes for over 600 ms
would fail; none was seen.
