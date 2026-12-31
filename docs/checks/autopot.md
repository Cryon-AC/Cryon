# AutoPot / AutoSoup

AutoPot, AutoSoup and AutoPearl switch to the item, use it and switch back (or drop the bowl) without the player seeing
it, often with a short "silent" look down or away. AutoPotB is exact for a 1.8.9 client, AutoPotC and D are statistical.
PacketOrderC judges the packet order (a slot switch or drop after a use in the same tick); AutoPotA judged it a second
time until 2026-12-24 ([removed.md](removed.md)).

## AutoPotB: silent rotation for an item use

**Rule.** An item use (`C08` face 255) after a tick where the rotation jumped 20° or more from the tick before, and the
next tick's rotation is back within `margin` (2°) of the old one. The server uses the last flying packet's rotation for
the throw, so the pot goes where the cheat looked, while the camera was never there. A hand flicking down and up again
over two ticks lands somewhere other than where it started (more than 2° away).

**Buffer.** A failure weighs 2, a judged use without failure (jump ≥ 20°, but not back) subtracts 0.5. Threshold 2.5:
the second failure is confirmed.

**Not judged:** when the server forced a rotation (teleport) in this or the previous tick, camera away,
creative/spectator.

## 1.9+ clients (2026-12-22)

Both judge 1.9+ clients. For a client that skips idle ticks (1.9-1.21.1), B judges only a use whose span and the jump's span are
proven one tick, and C counts each span as the most ticks it may hold.

**AutoPotB, 1.17+.** The use aims with a rotation of its own (`UseRotations`): 1.17-1.20.6 `MultiPlayerGameMode.useItem`
sends a position-and-look packet right before it, a 1.21+ use packet carries yaw and pitch, which ViaVersion writes as
one. It is the camera's rotation in the key handling; nothing turns the camera before the same tick's `sendPosition`,
which sends every changed rotation. A use that turned from the last rotation must therefore be followed by a flying
packet with exactly that rotation; any other one fails, at any angle (no `margin`), weight 2. Not judged: riding (a boat
turns its passenger after the keys), 20 ticks after a server rotation, a second use in one tick, and for 1.21+ the first
three uses after one without a rotation (ViaVersion's `fix-1_21-placement-rotation` off).
`AutoPotVersionTest`: vanilla's packet rules for 1.17.1, 1.20.4, 1.21.1, 1.21.4 and 1.21.11, 40,000 ticks each, also
with ViaVersion's idle filler and the fix off: 0 failures.

Details and sources: `docs/CLIENT-1.9.md`, "Inventory checks".

## On a modern server (2026-12-30)

From 1.20 on all three judge 1.16.2+ clients. A look the client sent before its join event is not known: a teleport
right after the join may turn it to the one it had, and then no tick sends it (`SelfState.endTick`; bots on Paper 1.21.1
failed AutoPotB with every use until 2026-12-30).

- **B**: a 1.21+ server gets the rotation in the use itself, so nothing else can stand for it (`Protocols.useNamesRotation`).
  A 1.21.2+ client also reports the end of each tick: then every use is held to the look its own tick ends with, also
  one that repeats the look of the tick before. Two uses of one tick with different rotations fail.
- **C** knows a potion of Instant Health by its base potion (a plugin's potion of its own effects is not counted) and a
  player's head by its type.
- **D** is as it was.

Measured on Paper 1.20.6, 1.21.11 and 26.4.1 (`LiveModernThrowTest`, 1.21.11 clients): a hand that throws, one that heals
two to nine ticks after the damage and an archer 0 flags of any rule. A throw with a rotation of its own fails B every
time, a look turned away for two ticks in 10 of 16 throws, and heals in the tick after the damage confirm C at the 50th.

## False positives and traces

None known. Run against all corpus traces (`CorpusTest`, ping 0-300 ms, jitter and packet loss from the existing legit
traces): AutoPotB 0 failures on 1,111 item uses
(no excursion with an exact return). Unit tests: `AutoPotChecksTest`. Alerts only (ban-vl 0).

**Missing:** cheat traces with AutoPot/AutoSoup (Vape, Drip, Slinky) with and without "silent rotation", and a legit
trace with fast manual pot PvP (scroll + right-click as fast as possible).

## AutoPotC: heals faster than a human reacts, over all sessions (2026-12-19)

**Measure.** The first heal after each health drop: a healing potion (id 373 with potion type 5, splash or drinkable)
or mushroom stew (282). The drop is an `S06` with lower health than the last; the earliest client tick that may have
handled it is the tick in which the client answered the transaction written before that `S06` (or the `S06` was
written, if that came later). That is never later than the real handling, so the measured delay is never shorter than
the real reaction. A heal more than 20 ticks after it is not timed to the drop and not counted. A heal within 2 ticks
(at most ~150 ms) is a **reflex**: a hand that times a heal to a hit needs 200 ms or more, and a heal not timed to the
hit lands that close only by chance (about 3 in 10 when hits come every 10 ticks).

**Long term.** Heals and reflex heals go into the long-term profile (`profiles.dat` version 5, 16 bytes more per
player) at the end of each session and are loaded at join. Once 40 heals are known (all sessions together), every 10
new heals judge the reflex share: above `margin` (0.6) fails, weight 1-2, threshold 2.5, a passed judgement removes
0.5. Only judges in a session with heals.

**Golden apples and player heads (2026-12-28).** Items 322 and 397:3 (heads of UHC and kit servers) count as heals too:
AutoGapple and AutoHead start them like a potion. Only the first use after the item came to hand counts: a use button
held down starts the next meal by itself, also right after a hit where a plugin resends the inventory and so ends the
meal before it (`mealsStartedAgainByAHeldButtonAreNotCounted`).

**Item.** The used item comes from a new trace record (`traceUsedItem`, record 65, from 2026-12-19): the held item's id
and damage value as the server saw it when the `C08` arrived. Older traces have none, so they are not judged.

**Measured.** No trace with the record exists yet: 0 heals counted on 352 trace files. Unit tests:
`AutoPotChecksTest` (reflex heals over sessions fail, heals 4-6 ticks after the hit pass, only the first heal after a
hit counts, other items and old traces are ignored). **Known false-positive risk:** none measured; a human who pots
mid-combo by chance gets ~30 %. **Needs** traces with
the new jar: legit pot PvP and soup PvP (several minutes each), and AutoPot/AutoSoup with and without delay.

## AutoPotD: looks away for a throw and back as no hand can (2026-12-28)

AutoPotB needs a look that lasts one tick. A module that turns first, throws a tick or more later and then hands the
camera back passes it. D judges the look around every throw: splash potions (373 with the splash bit, 438, 441), ender
pearls, water buckets and experience bottles. Code: `ThrowLook`, one pool of evidence (`Evidence`) with two kinds; the
stronger one counts, less ln 2. A report needs ln 1,000,000, the next one ln 10 more; the second confirms.

- **Snap:** the pitch turns 20 degrees or more in one tick, stays for 1-5 ticks with the throw in them, and turns back in
  one tick. The tick before and the one after are calm (at most 3 % of the turn, at most 1.5 degrees). A hand speeds up
  and slows down, so its turn shows in the ticks beside it. +0.81, any other throw -1.79 (0.90 against a hand's 0.40).
- **Return:** the look after the throw is one from before it, bit for bit, up to 30 ticks later (`LookReturns`), after a
  turn of 20 degrees or more in yaw or pitch. What it counts depends on the mouse step: up to +3.2 for a fine one, nothing
  from 0.2 degrees on, where a hand stops on the count it left now and then. Any other throw -0.28.

Several throws in one look down count as one. Not judged: ticks with a server rotation, a camera on another entity,
riding, creative and spectator. The snap is not judged either when two ticks around the throw came less than 10 ms apart:
they ran in one frame, and the mouse was read only once for both. Below 20 frames a second that is nearly every throw.

**Results** (`ThrowSimulation`: a mouse read once a frame in whole counts, floats as in `Entity.setAngles`; 40 players of
200 throws for each setting).

| Who | Snaps | Flags |
|---|---|---|
| Hand, 130 ms down and 150 ms back, any sensitivity | 0.01 % at most | 0 |
| Hand, 100 / 80 / 60 ms each way, 144 frames a second | 0.4-2 / 3-7 / 14-20 % | 0 |
| Hand, 60, 80 and 130 ms each way, 10-60 frames a second | - | 0 |
| Hand, 40 ms each way (faster than any), 60 frames a second and more | 31-39 % | 0 |
| The same at 30 / 20-25 frames a second | - | 3 of 40 / all |
| Module, look held 1-4 ticks, camera moving at 0 / 20 / 60 degrees a second | 86-100 % | all, confirmed after 21 / 21-25 / 32-38 throws |

A hand that always comes back to the same pixel (no sideways move, 0.1 degrees exact, 11 sensitivities): 0 flags. Real
looks: with every item use of the corpus taken as a throw (2,098) 0 snaps and 0 returns; with every tick taken as one
(135,266) 0 snaps and 22 returns. Tests: `ThrowLookTest`; simulator `sim-autopot-held`, `sim-legit-pots-flick`. Alerts and
`violations.log` only. Requires more testing.
