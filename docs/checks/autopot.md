# AutoPot / AutoSoup

AutoPot, AutoSoup and AutoPearl switch to the item, use it and switch back (or drop the bowl) without the player seeing
it, often with a short "silent" look down or away. Two rules, both exact for a 1.8.9 client.

## AutoPotA: slot switch or drop after a use in the same tick

**Rule.** `Minecraft.runTick` reads the hotbar keys, the scroll wheel and the drop key (`Q`) before it runs the attack
and use loops, and `syncCurrentPlayItem` sends `C09` before the `C08`/`C02` that is to use the slot. A slot picked later
in the tick (pick block) is only sent by the next tick's `updateController`, after the flying packet. A vanilla client
therefore never sends `C09` or `C07 DROP_ITEM/DROP_ALL_ITEMS` after a `C08` (item use or block click) or `C02` (attack)
in the same tick. AutoPot/AutoSoup does exactly that: `C09 pot` → `C08` → `C09 sword` (or `C08 soup` → `C07 drop bowl`)
in one tick.

**Buffer.** One failure per tick, weight 2. Threshold 2.5: the second failure is confirmed.

**Not judged:** ticks where the camera may be on another entity (ticks are not delimited), creative/spectator.

## AutoPotB: silent rotation for an item use

**Rule.** An item use (`C08` face 255) after a tick where the rotation jumped 20° or more from the tick before, and the
next tick's rotation is back within `margin` (2°) of the old one. The server uses the last flying packet's rotation for
the throw, so the pot goes where the cheat looked, while the camera was never there. A hand flicking down and up again
over two ticks lands somewhere other than where it started (more than 2° away).

**Buffer.** A failure weighs 2, a judged use without failure (jump ≥ 20°, but not back) subtracts 0.5. Threshold 2.5:
the second failure is confirmed.

**Not judged:** when the server forced a rotation (teleport) in this or the previous tick, camera away,
creative/spectator.

## False positives and traces

None known. Run against all corpus traces (`CorpusTest`, ping 0-300 ms, jitter and packet loss from the existing legit
traces): AutoPotA 0 failures on 18,368 ticks with use, block click or attack; AutoPotB 0 failures on 1,111 item uses
(no excursion with an exact return). Unit tests: `AutoPotChecksTest`. Alerts only (ban-vl 0).

**Missing:** cheat traces with AutoPot/AutoSoup (Vape, Drip, Slinky) with and without "silent rotation", and a legit
trace with fast manual pot PvP (scroll + right-click as fast as possible).

**Known gaps.** An AutoPot that spreads switch, use and switch back over three ticks and turns visibly (or not at all)
looks like a fast player and is not caught here. The long-term profile (reaction time from damage to pot) may catch it
later.
