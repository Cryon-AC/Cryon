# XRay: XRayA

Players who dig to ores they cannot see: X-ray modules, resource packs and other ways to look through rock. Code:
`core/.../check/xray/` (`XrayChecks`, `OreDraw`); the ores in `platform-spigot18/.../OreBaitService` and `OrePlaces`, the
rock in `engine/HiddenRock` (`RockBlocks` on a modern server). Alerts only, ban-vl 0, nothing cancelled. Modern servers
(1.20+), 1.16.2+ clients that see the depth they dig at.

## The rule

1. A player mines: 10 or more digs with at most 10 s between them, at the depth of diamonds (below y 23, in the Nether
   below y 49), in survival mode.
2. Up to 20 **places** are searched around it, 8-24 blocks away and at most 8 up or down, each in plain rock on every
   side for 3 blocks: no cave, no real ore. Fewer than 8, and there is no draw.
3. One of them is **drawn at random**. Every place becomes a hole of one block on this client alone; over the drawn one lie
   two diamond ores (ancient debris in the Nether), over the others the rock that is really there.
4. A place is **reached** with the first dig within 3 blocks of it. Two or more layers of rock still cover it then. At once the client
   gets the rock back, before anybody could see the ore by digging.
5. Reaching the ore speaks against the player, reaching another place for it. After the ore, or 5 minutes, or 40 blocks
   away, all places go, and a new draw follows 10-30 s later while the player goes on mining.

**Why an honest miner is not reported.** Nothing in the game tells it which place was drawn, so however it digs (strip
mining, along a cave, down a vein, by luck), the place it comes to has the ore once in as many times as there are places
left. This is all the rule assumes. `OreDraw` adds the logarithm of how much likelier a player who sees the ore is to
find it (60 %), and its exponential has a mean of 1 for everybody else. A report needs `Evidence.FIRST`, one in a million: six draws in
a row out of 20, a few more with other places between. Finding many real ores says nothing here.

**What does not count.** A place that somebody else, an explosion or a piston opens (any block within 3 that is not whole
any more) is taken out, and so is one whose chunk is sent again; if it was the drawn one, the draw ends. Neither depends on
what the player knows.

**Map mods** that draw caves under the ground see 20 holes that look the same from above; the ore is in the ceiling.

## The server's world

Never changes. A dig at a place is a dig at the rock that is there, with its own drops: there is no ore to get. What the client was
shown is taken back when a place is reached or opened, and when the player leaves survival mode, the world or the area,
when the check or [`watch-only`](../CONFIG.md#watch-only) is switched, and when the plugin stops. No places for players with
`cryon.bypass`, or with a ping above 300 ms.

## With Paper's own anti-xray

[Paper's anti-xray](https://docs.papermc.io/paper/anti-xray/) changes the chunks on their way out, and a block change
sent afterwards stays. What an X-ray module makes of the ores within 20 blocks of a cave with one ore in its wall and one
buried (Paper 1.21.11):

| `engine-mode` | Diamond ores it has | Of them with an open side | With a place as well |
|---|---|---|---|
| off | 2 | 1 | 4 and 2 |
| 1 | 1 | 1 | 3 and 2 |
| 2 | 9,757 | 1 | 9,759 and 2 |
| 3 | 11,432 | 1 | 11,434 and 2 |
| 2, `air` in `hidden-blocks` | 9,036 | 3,007 | no difference |

- **Off and 1:** the drawn ore is one of the few the client has.
- **2 and 3:** the rock is full of made-up ores, so X-ray modules show only those with an open side, as in a cave's wall. The drawn
  ore has one: the hole. The other blocks around each hole are sent as they are.
- **2 or 3 with `air` in `hidden-blocks`:** made-up holes too, so there is nothing to tell apart: no places are sent.

The settings are read from the world at each draw.

## Cost

The search tries at most 8 spots a tick for all players together (most fail at their first blocks), and stops after 15 s. A
player with places costs two reads a tick; a block change on its way to it a comparison with at most 20 places, and only if
the block is not whole. One draw is 22 block changes, 160 with modes 2 and 3, in one flush.

## On 1.8.8

The rule, the draw and the trace record are the same for every server; `ServerEngine.rock()` is what a 1.8.8 engine would have to give. It gives none, so nothing runs there.

## Tests

`XrayChecksTest` (400,000 places reached without knowing the draw: no report), `OreBaitRecordTest`, and
`LiveModernXrayTest` (`-Dlive.scenario=modern`), on Paper 1.21.11 and 1.20.4 (2026-12-31): a player who digs tunnels to random spots and an X-ray module that
digs to the nearest ore its client has.

| Paper's anti-xray | Player | X-ray module |
|---|---|---|
| off | 496 blocks, 0 flags | reported at 6 of 7 places, confirmed at 7 of 8 |
| mode 2 | 412 blocks, 0 flags | reported at 6 of 6, confirmed at 7 of 7 |
| mode 2 with air | 1,110 blocks, 0 flags | not judged: no places are sent |
| mode 1 (1.20.4) | 521 blocks, 0 flags | reported at 6 of 6, confirmed at 7 of 7 |
| mode 3 (1.20.4) | 716 blocks, 0 flags | reported at 7 of 9, confirmed at 8 of 10 |

No client kept an ore or a hole.
