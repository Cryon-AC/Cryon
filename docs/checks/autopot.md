# AutoPot / AutoSoup

AutoPot, AutoSoup and AutoPearl switch to the item, use it and switch back (or drop the bowl) without the player seeing
it, often with a short "silent" look down or away. AutoPotB is exact for a 1.8.9 client, AutoPotC is statistical.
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

Details and sources: `docs/CLIENT-1.9.md`, "Inventory checks". Only flags for 1.9+ (`Punisher.viaFlagOnly`).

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

**Item.** The used item comes from a new trace record (`traceUsedItem`, record 65, from 2026-12-19): the held item's id
and damage value as the server saw it when the `C08` arrived. Older traces have none, so they are not judged.

**Measured.** No trace with the record exists yet: 0 heals counted on 352 trace files. Unit tests:
`AutoPotChecksTest` (reflex heals over sessions fail, heals 4-6 ticks after the hit pass, only the first heal after a
hit counts, other items and old traces are ignored). **Known false-positive risk:** none measured; a human who pots
mid-combo by chance gets ~30 %. **Needs** traces with
the new jar: legit pot PvP and soup PvP (several minutes each), and AutoPot/AutoSoup with and without delay.
