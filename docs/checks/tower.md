# Tower

## TowerA: up under itself faster than a jump

**Rule.** A tower placement is a click on top of block `(x, y, z)` while the player's box (last sent position, as the
client's `canBlockBePlaced` sees it) overlaps the column and the feet are at or above `y + 2` (the top of the new
block). A chain is placements in the same column, each one layer above the previous. The player must be above each new
block, so the chain only rises as fast as a 1.8.9 jump:

```
feet per air tick: 0.42, 0.7532, 1.0013, 1.1661, 1.2492, 1.2522, 1.1767, 1.0247, lands at 1.0
```

The click in tick `t` uses the position from tick `t-1`, so a layer can be placed from the 3rd air tick's click to the
landing tick's click, and the next jump starts the tick after landing: one layer per jump, at least 4 ticks between two
placements and 8 more for each further layer. The chain fails when its last 2, 3 or 4 placements took fewer ticks
(exact, `margin` ticks are subtracted from the requirement). Jump Boost I peaks under 2 blocks with a longer arc, so the
limit holds; Jump Boost II+ is not judged. Climbing and swimming only rise slower. Ticks are counted, not time: lag
means nothing.

**Higher than the tower.** A jump from the top of the block below the new one lifts the feet at most 0.2522 above the
new block's top (Jump Boost I: the top of its arc). If the player is higher at the chain's first click, it came from a
higher block (a staircase it is building up), not from the tower. Then only the rest of the rise (`layers - surplus`) is
required, as fast as a jump from the start gives (0.42 / 0.7532 / 1.0013 / ... per tick, +8 ticks per block beyond one
arc); if the rest is 0, the chain is not judged.

**Why.** PredictionA does not judge ticks while a block the client placed itself is not confirmed by the server. In a
fast tower that is every tick. TowerA closes that gap.

**Not judged (the chain starts over):** teleport, server velocity/explosion until 40 ticks after the client got it, a
rise of more than a jump in one tick (slime bounce), riding, creative/spectator, flight allowed (S39), Jump Boost II+.

**Buffer.** A failure weighs 2, threshold 3.5: the second too-fast layer is confirmed. Ban-vl 0.

**False positives.** Fixed 2026-11-29: sprint bridging up a staircase on mc-test (`alfa`, ping 24-87 ms, unstable
network): jumped from the step, clicked the top of the block below the next step in the 2nd air tick and the new step
in the 3rd. 11 flags ("1 block in 1 ticks"); the feet were already 0.75-1.42 above the first new block. Both replays are
now tests (`TowerTraceTest`, 0 failures). Simulated legit tower with real jump arcs (earliest and latest possible
clicks) 0 failures over 30 layers; a tower module (jumping again in the air every 3rd tick) is caught. None of the 257
traces towers, so legit traces (the fastest possible manual tower, also with Jump Boost I) and Tower cheat traces are
missing.

## Scaffold otherwise

ScaffoldA-C (`scaffold.md`) judge every block click geometrically (face behind the eye, no ray hits, reach) and
FastPlaceA-C the click rhythm. From 2026-12-08 ScaffoldD judges silent rotations (turning to the block only in the click
tick's look and straight back) and ScaffoldE computed aim (the same 1/16 point on every new block, also in a tower,
where the eye stands differently in the jump arc). Both apply to tower clicks. Scaffold/Tower traces to measure them
are still missing. From 2026-12-21 ScaffoldI judges silent rotations at any turn speed (the camera's exact look handed
back after the click), also in a tower.

## Bridging simulator (2026-12-21, #126)

`BridgeSimulation` towers like a 1.8.9 player: jump held or pressed, pitch 89-91, held button or presses, 6-15 layers
per column, then a teleport to a new column. 60 seeds of 5 minutes (35,665 clicks): 0 TowerA, 0 PredictionA, 0 flags
in the building scope. Red team `tower-motion` (a jump again from the block just placed, on a share of the
placements): caught from the first extra jump in 5 seeds of 2.5 minutes (PredictionA and TowerA); the simulator
scenario `sim-tower-motion` gives TowerA 1,379 in 5 minutes.
