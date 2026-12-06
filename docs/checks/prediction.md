# PredictionA

Code: `core/.../movement/` (the engine: `PlayerPhysics`, `BlockShapes`, `MovementPredictor`, `MoveSpeed`, `FastMath`)
and `core/.../check/prediction/PredictionChecks` (the check: ticks recorded on the network thread, predicted on the
main thread by `WallService` against `BukkitPredictionWorld`). Native 1.8.x clients only. No ban (`ban-vl: 0`) until
live play has measured it.

**Setback** (`mitigate`, on from 2026-12-04; toggle per check in `/ac menu`, globally with "Setback ved snyd" /
`mitigation.setback`, and "Setback ved første fejl" / `mitigation.setback-first-fail`): every failure (or only a
confirmed one, with setback-first-fail off) teleports the player to where the closest 1.8.9 input ends that tick, and
the motion that input leaves is sent as `S12` right after the `S08`. Ticks the prediction is unsure of (positions not
sent, knockback that may not have arrived, blocks not settled on the client, pushing, flight) are not judged, so lag and
velocity do not set a player back. See "Setback ved forkert bevægelse" below.

The approach is Grim's (predict every input, follow the client); the code is written from the 1.8.9 client, except the
OptiFine Fast Math tables, which follow GrimAC's `LegacyFastMath` and `OptifineFastMath` (GPL-3.0, see CREDITS.md).

| Check | Fails | Targets |
|---|---|---|
| PredictionA | a sent position farther than the tolerance from every position the 1.8.9 movement code reaches from the last one with any input the client could have had | Speed, Bhop, Strafe, Fly/Glide/AirJump, Step/HighJump, Spider, Jesus, FastLadder, NoWeb, NoSlow on soul sand, Velocity (reduced or ignored knockback), SafeWalk (stopping at edges without sneaking), any movement a cheat makes that the client code cannot |

## Engine

`PlayerPhysics.tick` is one client tick, written from `EntityPlayerSP`, `EntityPlayer`, `EntityLivingBase` and `Entity`
of 1.8.9 with the client's float and double arithmetic:

| # | Fact | Source |
|---|------|--------|
| E1 | Order: water test and flow push, `jumpTicks`, motion components under 0.005 zeroed, keys (sneak x0.3, item in use x0.2), jump, keys x0.98, `moveEntityWithHeading` | `onEntityUpdate`, `onLivingUpdate` |
| E2 | Water: `moveFlying` 0.02 (Depth Strider), x0.8 / x0.800000011920929 - 0.02, climb out 0.30000001192092896 against a wall; lava x0.5. A flying player takes neither branch (fly in water or lava moves as in the air; the water push and the 0.04 jump still apply) | `moveEntityWithHeading` |
| E3 | Ground: input = `getAIMoveSpeed` x 0.16277136 / f^3 with f = slipperiness x 0.91 (0.6, ice 0.98, slime 0.8); air: `jumpMovementFactor` 0.02, 0.026 if sprinting **in the previous tick** (`EntityPlayer.onLivingUpdate` sets it after the move); then gravity -0.08, x0.98 | `moveEntityWithHeading`, `EntityPlayer.onLivingUpdate` |
| E4 | Ladder/vine: x/z clamped to 0.15, y at least -0.15, 0 when sneaking; 0.2 up against a wall | `moveEntityWithHeading` |
| E5 | `moveEntity`: cobweb (x0.25 / x0.05), sneaking at an edge (0.05 steps), y-x-z clipping against every collision box, step (two lift variants, 0.6), out of water the water test and flow push again on the moved box before the collided axes stop (`EntityLivingBase.updateFallState`), `onLanded` (slime bounce), slime walk (x(0.4 + abs(y) x 0.2)), `doBlockCollisions` (soul sand x0.4, cobweb) | `Entity.moveEntity` |
| E6 | Collision boxes of every 1.8.9 block, with the neighbour-dependent ones (stairs, fences, panes, walls, gates, doors, chests), cocoa pods by age and piston heads (plate + arm, including 1.8.9's west arm on the wrong axes); cactus, cake and fence gates in the client's float arithmetic on the position; shapes it cannot know (moving pistons, a piston head without a facing, unknown ids) make the tick uncertain | `Block.addCollisionBoxesToList` and subclasses |
| E6b | What fences and walls join: `Material.isOpaque() && isFullCube()`, not gourd or barrier (so soul sand, slime, packed ice, spawners and end portal frames, but not glass, ice, glowstone or pistons). Panes join `isFullBlock()` (`isOpaqueCube` when the block was constructed: leaves, glowstone, TNT, pumpkins, soul sand, but not ice, slime, spawners or barriers), glass and panes | `BlockFence/BlockWall.canConnectTo`, `BlockPane.canPaneConnectToBlock` |
| E10 | Pushed out of blocks: at four points 0.21 from the centre, feet + 0.5, a normal cube there or above sets the motion towards the nearest open side to 0.1 (modelled; before 2026-11-19 such ticks were not judged) | `EntityPlayerSP.pushOutOfBlocks` |
| E11 | In a chunk the client has not loaded at `((int) posX, (int) posZ)` it falls at 0.1: a column the moves read nowhere else that is not known makes the tick uncertain | `moveEntityWithHeading` |
| E7 | Jump 0.42 + 0.1 x (amplifier + 1) of Jump Boost; the `S1D` amplifier is a signed byte, so 128-255 jump lower or not at all (the sprint boost still applies); sprinting adds 0.2 along the yaw | `EntityLivingBase.jump` |
| E8 | Movement speed attribute exactly as the client holds it (`ClientSpeed`): base and every modifier from the last `S20` it processed (Speed and Slowness included: the client never applies potion modifiers itself), its own sprint modifier after it changed sprint, the default 0.1 without modifiers after `S07`/`S01` (new entity, sprint flag copied without the modifier); clamped to 0 (Slowness VII+) | `ModifiableAttributeInstance.computeValue`, `onNewPotionEffect`, `handleEntityProperties`, `setDimensionAndSpawnPlayer` |
| E9 | Sine table: vanilla (65536), OptiFine 1.8 Fast Math (4096, half a step in, right angles exact; Badlion, OptiFine) or the newer OptiFine Fast Math (4096, `sin(i * 2pi / 4096)` rounded to 8 decimals, cosine a quarter table on; Lunar). The two likeliest are tried every tick, the third only when they explain nothing and the tick is settled or within 1E-3 | `MathHelper` |

`PlayerPhysicsTest` checks known values: sprint 0.2806 and walk 0.21585 per tick, the jump arc (0.42, 0.3332, ... and
0 in the 6th tick: 1.8 zeroes motion under 0.005), the slab step, sneaking at an edge, the water sink speed and cobweb.

## Navn på fejlen i alerten (2026-11-22)

PredictionA's alert og log begynder nu med, hvad fejlen ligner (`MovementPredictor.missKind`, kun i det tick der
fejler, så det koster intet ellers):

| Navn | Når |
|---|---|
| NoWeb | tickket startede i spindelvæv |
| Jesus / WaterSpeed / Liquid | i vand eller lava: højere end muligt / hurtigere / andet |
| FastLadder | på stige, højere end muligt |
| Spider | mod en væg, i luften, højere end muligt |
| Step / HighJump / Fly | højere end muligt: på jorden / i hoppets første tick / ellers i luften (også Glide) |
| LowHop / FastFall | lavere end muligt: inden for 12 ticks efter et hop fra jorden (LowHop, Y-port) / ellers |
| Bhop / Speed | længere vandret end muligt: i et hop eller inden for 12 ticks efter (Bhop, Strafe-speed) / ellers |
| Slow / Velocity | kortere vandret end muligt / kortere efter knockback (AntiKB) |
| FlyUp / FlySpeed / FlyMove | tilladt flyvning (fra 2026-12-04): højere / hurtigere / andet end fly speed tillader |
| Movement | positionen var ikke sendt (ingen præcis afvigelse) |

Det er kun et navn til staff. Dommen, bufferen og indstillingerne er PredictionA's. Simulator
(`missesAreNamed`): Speed-cheat mest "Speed" (3.728 af 4.451), Fly mest "Fly" (5.110 af 5.516), Step mest "Step"
(312 af 381). Fra 2026-11-22 også Bhop (hopper hele tiden og får 8 % fart i hvert luft-tick): 11.391 fejl af
26.704 ticks, mest "Bhop" (9.515 af 11.391); LowHop (70 % af hoppets højde): 2.163 fejl, mest "LowHop" (1.430). At
holde mellemrum nede og hoppe hele tiden er vanilla og fejler aldrig: kun fart eller højde ud over 1.8.9-hoppet gør.
Ticks lige efter et miss kan få et andet navn, fordi motoren følger klienten videre.

## Prediction

Per client tick the predictor tries every combination of: keys (9), jump, item in use (when one may be), up to two
sprinting-hit slowdowns (x0.6, when the tick had attacks), a pending velocity (when it may have arrived), the sprint
modifier the server's `S20` left (until the client sets sprint itself), the sine table, the on-ground of the start
(only while not settled), Depth Strider 0-3 (only in water when the boots are unknown). It stops at the first one that
lands on the sent position (1E-9), ordered so that the last keys come first: about 8-15 simulations per tick in
practice, a few microseconds.

**Following the client.** After each tick the chosen input is run again with the difference to the sent position added
to the motion before the move. A free move's post-move motion is the move times the friction, so this reproduces the
client's motion whatever the input was: each tick is judged from where the client really was.

**Uncertainty.** The state is *settled* after three sent positions in a row the prediction landed on (position, then
motion, then the on-ground the motion's friction came from). Settled ticks are judged at 1E-5. Before that a tick is
judged loosely (tolerance 0.01 + the slack) and not at all if its move touched a block. The slack comes from:

| Source | Slack |
|---|---|
| Position not sent (within 0.03 of the last sent one) | 0.03 + distance of the prediction from the last sent position; motion 0.06 + 0.08 + the move |
| Correction from a start that was not exact | friction gap 0.364 x the move + 0.08; 0.5 (not judged) if a jump may have been hidden |
| Sneaking held at an edge | 0.15 (the motion keeps growing behind a position that does not move) |
| Two inputs that end in the same place but leave different states (keys against a wall in water, a jump onto a step) | their difference; on-ground differs: not judged |

Of two inputs that end in the same place, the one whose on-ground matches the client's report is followed (1E-8
tie-break, or the slack while not settled). The report is never trusted otherwise.

## Audit against the client source (2026-11-19)

Every rule above was compared line by line with the 1.8.9 client source (MCP 9.19 decompile: `Entity.moveEntity`,
`EntityLivingBase.moveEntityWithHeading`/`onLivingUpdate`, `EntityPlayerSP.onLivingUpdate`, `World`'s collision and
liquid queries, and every block class with a collision box). Differences found and fixed:

| Was | Now | Effect |
|---|---|---|
| Fences/walls joined only blocks with `isOpaqueCube` | `Material.isOpaque() && isFullCube()` | a fence next to soul sand, slime, packed ice, a spawner or an end portal frame reaches out to it (0.375 wider box) |
| Panes joined the same set | `isFullBlock()` | panes reach out to leaves, glowstone, sea lanterns, TNT, pumpkins, melons and soul sand |
| Cactus, cake, gates in double arithmetic | float, as the client | exact beyond 2,097,152 blocks |
| Cocoa, piston head unknown (tick not judged) | modelled | judged |
| Push out of blocks not judged | modelled exactly | judged |
| `floor(minY - 1)` as the lowest collision layer | `floor(minY) - 1` | exact at every height |
| Water/lava test after a climb out of water: `floor(max + 1)` exclusive | `World.isAnyLiquid`'s inclusive `floor(max)` | exact |

## Audit 2 against the client source (2026-11-24)

The whole movement path compared again with the MCP 1.8.9 source, this time including what reaches the client from the
server (attributes, effects, respawn). Every case has a simulated legit client with 0-250 ms ping
(`ClientAttributeLagTest`); the first four failed on the old code.

| Was | Now | Effect |
|---|---|---|
| Speed/Slowness from `S1D`, potion modifiers stripped from `S20` | the `S20` decides (client: `onNewPotionEffect` is server-only) | no flag when `S20` and `S1D` reach the client in different ticks, or after a fake effect packet |
| An `S20` (walk speed, base) counted from the moment the server sent it | from when the client processed it (`acked > seq`; `acked == seq` not judged if the value differs) | no "Slow" flags after `setWalkSpeed` at any ping |
| Attribute and Jump Boost kept over `S07` | new entity: default attribute, no effects, the copied sprint flag without its modifier | no flags after a world change, a BungeeCord switch or death with Speed/Jump Boost |
| Slowness VII+ gave a negative speed | clamped to 0 | freeze plugins (Slowness 7-255) |
| Jump Boost amplifier `max(0, a + 1)` | signed (128-255 negative) | "no jump" plugins (Jump Boost 128/250) with sprint jumps |
| Depth Strider from the boots, the server's armor at once | the highest on any armor piece; every level tried for 40 ticks after a change | enchanted helmets; armor swaps in water |
| At most 2 hit slowdowns per tick | 8 | a Knockback sword clicked 3+ times in one tick |
| Ladder meta 6-15 read as north | `EnumFacing.getFront(meta % 6)` | invalid metas from world editors |
| SpeedA/SpeedC/VelocityB: Speed from `S1D`, walk speed unknown | the same `ClientSpeed` bound | plugin walk speeds no longer flag |

## Blocks the client changes itself

The client changes blocks before the server answers, and the server may refuse (WorldGuard, spawn protection) and
send the old block back. From 2026-11-19 every such block is unsettled (not judged, see `BlockSync`) from the moment
the packet arrives until the server's answer has been processed, whatever checks are on:

- Digging (`C07` start, cancel, finish): the client sets the block to air at the instant break or at the finish. A
  cobweb broken while standing in it is air on the client at once; if WorldGuard cancels, the server sends the web
  back and the client is caught again when it processes that. **From 2026-11-19 (second PR) these ticks are judged
  with both states** (`BlockSync.clientState`, `MovementPredictor.DigView`): as long as nothing but the player's own
  digs and the server's answers to them (the same block back, or air) changed the block since it was last settled,
  the client holds
  - before its first dig (by the flying packet's arrival time): the world's state, if nothing was sent since;
  - from the dig on, with the world holding a block and no air sent: that block or air (`OR_AIR`). Every input is
    tried with the block, and if none lands exactly, again with air; the closer one counts and the prediction follows
    it;
  - from the dig on, with the world holding air and no block sent: air.

  Anything else (a click, a different block sent, air sent while the world holds a block again, another player's
  break, a ghost) leaves the block unknown, as before. Two such blocks in one tick are tried all-block and all-air
  only; a tick neither explains is not judged then. `MovementPredictor`'s `DugBlockTest`: a web broken in the walk and
  restored after 8 ticks, or kept broken, is judged with 0 failures; a NoWeb client walking through a web it never dug
  fails.
- Right click on a block (`C08`): the clicked block, its upper and lower neighbour (doors toggle both halves, also
  trapdoors, fence gates, cake), the block next to the clicked face and the one above it (placing, doors, tall
  plants), and for a bed the four blocks around it.

  From 2026-12-05 a click whose item places nothing, both in the server's inventory and in the packet's item
  (`ClickEffects.inert`: empty hand, swords, tools, food, bow, armour; not blocks, seeds, hoes, buckets, dye, flint
  and steel, spawn eggs and the like), does not make these blocks unknown. The server echoes the clicked block and
  the one next to it on its next tick (`NetHandlerPlayServer`), so the client holds the world's state all along;
  `BlockSync.clientState` returns it as long as every echo carries that state, arrives within 250 ms of the click
  (`ECHO_NANOS`; a later change is something else, such as a plugin setting blocks) and the block is not one a click
  toggles (`ClickEffects.activatable`: doors, trapdoors, fence gates, cake, bed, dragon egg, redstone ore). Before,
  every block hit with a sword at the floor (blockhit, right click at the ground) left the floor and the air above
  it unknown for 3 seconds: the prediction did not judge there, which a cheat could keep up on purpose.
  `PlayerInteractEvent` likewise only marks the block for other players when the click may change it.

  From 2026-12-05 also own placements of one block with a fixed shape (`ClickEffects.simplePlace`: full blocks,
  glass, wool, logs, soul sand, ...; no slabs, stairs, snow, chests, fences, panes, walls or falling blocks), when
  the server's inventory and the packet name the same item (`BlockSync.blockPlaced` on the clicked block and the one
  next to the face). `BlockPlaceEvent` (not cancelled) confirms where the server put it and what it replaced
  (`placeConfirmed`). A block placed over air (or tall grass, dead bush, fire) is air before the click, the block
  `OR_AIR` from the click until the client has answered a transaction after the echo, then the block. The clicked
  block is its world state if it is not replaceable. Unknown as before: refused placements (air echoed: the client
  may stand on its own block until then, tower with lag), placements into water or snow, no echo yet, a dig in the
  same block before it settled. Bridging and towering are judged now; before, every placed block and the block
  clicked were unknown for 3 seconds, so Scaffold/Tower with extra speed was not judged at all. `OwnPlacementTest`:
  legit towering at echo delay 0-12 ticks, 0 failures, over 300 of 400 ticks judged; a tower that jumps again from the
  air at each placement fails.

  From 2026-12-05 also blocks another player placed or broke once in the last 3 seconds (`BlockPlaceEvent` over an
  air-like block, `BlockBreakEvent` to air, neither cancelled): before, every such block was unknown for 3 seconds
  for every player near it, so a BedWars or bridge fight was hardly judged. The event keeps the other state the
  client may still hold (air under the placed block, the block before the break); `BlockSync.otherChange` gives the
  block `OR_AIR` (whichever is not air) until the client has answered a transaction after the block change sent to it,
  then the world's state. Unknown as before: a second change in the window, a change between two non-air states
  (ice to water), a different state sent, a ghost, any own click, dig or placement on the block, explosions, pistons
  and other block events.
- A bucket used in the air: every block along the look ray within 5 blocks (both eye heights).
- On the server: a right click on a block (`PlayerInteractEvent`, also cancelled) and bucket events mark the blocks
  for every player near them, because the door or water changes in the world at once while the block change packet
  only goes out at the end of the server tick.

## Flyvning (2026-12-04)

Før: PredictionA dømte intet, så længe serveren tillod flyvning (`/fly`, creative-lignende lobbyer, double-jump-plugins
med `setAllowFlight(true)`) og 5 s efter. På en server med double jump var hele spawnen fritaget. Nu forudsiges
flyvningen og dømmes som al anden bevægelse.

| Del | Hvordan (1.8.9-klienten) |
|---|---|
| Flyver klienten? (`ClientFlight`) | `isFlying` ændres kun af `S39` (når klienten har behandlet den: sikkert efter transaktionen efter den, måske ved den før), en ny entity (`S01`/`S07`: survival flyver ikke) og klientens egen `C13`, som kommer før tickets flying-pakke. En `C13` der starter flyvningen: tikket fløj (double jump før flytningen). En der stopper den: double jump (gik) eller landing (fløj og endte på jorden, `EntityPlayerSP.onLivingUpdate` efter flytningen); en flyvende flytning i det tick tæller kun, hvis den landede. En Fly-modul, der sætter `isFlying` uden `C13`, forudsiges gående og fejler. |
| Fysik (`PlayerPhysics.flying`) | Før `super.onLivingUpdate` (altså før 0,005-afskæringen): sneak -flySpeed x 3, hop +flySpeed x 3. `EntityPlayer.moveEntityWithHeading`: `jumpMovementFactor` = flySpeed (x 2 ved sprint i dette tick), og den lodrette fart efter flytningen er farten før x 0,6, uanset hvad flytningen, væsken, spindelvævet eller tyngdekraften gjorde. Fly speed fra `S39` (standard 0,05). |
| Vand og lava | En flyvende spiller bruger hverken vand- eller lava-grenen i `moveEntityWithHeading` (begge er `|| isFlying` i 1.8.9); før 2026-12-06 tog modellen vandgrenen og fejlede ved flyvning over vand. |
| Kendte tal | Svæv står stille; hop holdt: 0,15 / 0,24 / ... mod 0,375 blok pr. tick (7,5 blok/s); vandret 10,9 og med sprint 21,8 blok/s (`FlightPhysicsTest`). |
| Usikkerhed | Flyvende mod et loft (ved start eller slut) viser positionen ikke den lodrette fart, som fortsætter: motion-slack. I spindelvæv er flytningen 0,05 af farten: rettelsen sigtes gennem vævet, og en udeladt position skjuler op til hele løftet. Begge tilstande mulige (`S39` måske behandlet, eller stop i luften med hop+sneak, hvor gang og flyvning ender samme sted): den nærmeste af hver prøves, og forskellen i fart bliver slack. En fly speed, klienten måske ikke har fået endnu, dømmes ikke. |

Simulator (`FlightPredictionTest`, 1.8.9-klient bag 1-5 ticks lag med jitter, arenaen med trapper, slabs, hegn,
spindelvæv, is, vand og lave lofter, to servere: `/fly` og et double-jump-plugin der annullerer flyvningen med `S39`):

| Scenarie | Resultat |
|---|---|
| Legit, 800 kørsler x 3000 ticks (stresstest) | 0 fejl; 2.151.029 dømte ticks, heraf 453.220 flyvende |
| Legit, 80 kørsler (i hvert build) | 0 fejl; 212.784 dømte, 45.870 flyvende |
| Fly uden `C13` (isFlying sat lokalt) | 17.038 fejl af 29.025 flyvende ticks |
| Flyver 40 % hurtigere | 5.760 af 11.056 |
| Ignorerer serverens `S39`-stop (bliver ved med at flyve efter annulleret double jump) | 13.673 af 23.545 |
| Stiger 0,25 hurtigere pr. tick | 4.508 af 14.589 |

Stresstesten fandt også fire gamle kanttilfælde i gang-motoren, som nu giver slack i stedet for et falsk flag: i
spindelvæv kan en udeladt position være i eller uden for vævet (begge prøves); i vand kan et input mod en væg
klatre op (0,3) inden for de 0,03 en udeladt position må flytte sig; fra en udeladt start ved et trin kan et hop være
fulgt forkert (også når klienten sniger ved en kant). Corpus og alle andre tests uændrede, `sims.prediction` 45,50
(baseline 45,85).

VelocityD, SprintA/B og GroundSpoofA/B springer stadig over, mens flyvning er tilladt (de er ikke målt med flyvning).

## Not judged (followed, not compared)

Creative, spectator, riding, dead, a pending teleport (the answer restarts the
prediction at the teleport position with zero motion), a boat or minecart whose box may be where the move went (their collision boxes; from 2026-12-04 the box swept from the last sent position to this one, against each entity's box grown by 1 block plus 10 ticks of its speed for the client's interpolation; before, any within 4 blocks),
two velocities in one tick, an attribute snapshot and a Jump Boost change both maybe handled in the same tick (one alone is tried both ways from 2026-12-05: `Tick.effectAlt`; `ClientAttributeLagTest` judges 20-30 more ticks per scenario, 0 failures), a block that is not loaded or not
settled on the client (`BlockSync`, recent block events), unknown block ids and a piston's moving blocks while
the client may be moving them (3 ticks after it handled the `S24`, see below).

**The world border is a wall** (2026-11-21). `World.getCollidingBoundingBoxes` gives every block outside the border
a stone box for an entity inside it (`isInsideBorder`, one block of hysteresis), so the client walks into the border
as into a wall; the model walked through it and PredictionA failed at the edge of the map. Now cells outside the
border are stone while the player is inside a border that has not been resized for 3 s and was not outside it in the
last 10 s; otherwise unknown. The open-air tests of Velocity, Fly and Speed (`BukkitMotionView`) count cells outside
the border as not clear.

**Pistons are followed through their `S24`** (2026-12-05). Before, every cell a piston move touched (base, head,
moved blocks, their neighbours) was unknown for 3 seconds. Now `BlockPistonExtendEvent`/`BlockPistonRetractEvent`
(before `doMove`) keep each changed cell with its state before the move (`PistonCells`: base, head, each moved block's
source and destination; a block the move destroys sits in one of those), and the bridge records the `S24` each
client is sent (`BlockSync.pistonSent`, the sequence before it). Per tick (`BlockSync.pistonPhase`):

- transaction before the `S24` not answered past: the client has not moved anything, the cells are their old states;
- from then until `PISTON_TICKS` (3) client ticks after the first tick that answered past it: unknown (the moving
  block's box is `TileEntityPiston.lastProgress`-dependent and the pushes come after the player's move at progress
  0.5, 1 and the placing, so which tick handled the `S24` decides them);
- after that: the world's state, once the server's own move is done too (no id 36) and no moving block was sent to the
  client that it may have handled after placing the block itself (`BlockSync.pistonSettled`).

A cell two moves changed in the window, any other block event on it, or a client that was not sent the `S24` (out of
range) keeps the old 3-second rule. The pushes themselves (0.5625, 0.5625, 0.25 blocks along the facing, only to a
player overlapping the destination) stay unjudged: the pushed player always overlaps a moving cell in those ticks, and
the motion is learned again after (below). The wall checks keep all piston cells unsettled for 3 seconds.

**After an uncertain tick the motion is learned again** (2026-11-21). A piston moves the player between its ticks
(`TileEntityPiston.updatePushedObjects` calls `moveEntity`, the motion stays). The pushed tick touches the piston's
cells (marked unknown for 3 s: the piston, the head, two cells ahead, every moved block, the cells on both sides of
it and the cell beyond, where a player in front of it ends up), so it is not judged; but the correction learned the
push as motion, and the next tick, already outside those cells, failed by up to 0.2 blocks
(`MovementPredictorTest.pistonPushIsNotJudged`, 20 of 16 pushes failed). Now every tick whose prediction was uncertain
leaves the motion unknown (`settle` 0, full motion slack): the next ticks are judged only once three exact positions
have taught it again. Block traces unchanged; on traces without blocks (unknown cells everywhere) PredictionA's
failures fell from 134 to 65.

**Close combat is judged** (from 2026-11-19). The 1.8.9 client never pushes its own player away from other players or
mobs: `EntityLivingBase.onLivingUpdate` runs `collideWithNearbyEntities` only `if (!this.worldObj.isRemote)`, and the
server sends no velocity for its own push (`addVelocity` does not set `velocityChanged`). Players and mobs have no
collision box either (`getCollisionBox` is only overridden by boats and minecarts). Until then every tick with another
player within 1.85 blocks was skipped, which is most of a melee fight. An explosion alone is judged too: the client
adds `S27`'s motion exactly and only removes the blocks (`doExplosionB`), which `BlockSync` marks unsettled.

## Velocity

Two velocities in a row (with ping): the older one is certain, the newer maybe. The client then applied the older one,
or both (the newer set the motion after it); the predictor tries both (`Tick.velAlt`) and drops only what it used.
Before 2026-11-23 it tried the newer one or none and followed the wrong motion (found by `VanillaMovementTest` (core), knockback
at 50 ms ping: PredictionA `off 0.73617`).

`S12` and `S27` carry the transaction written before them. The velocity may have been applied in a tick whose flying
packet came after the client answered that transaction, and certainly was once it answered the next one: the predictor
tries it while it may have arrived and must use it in the first tick it certainly had. A velocity the chosen input used
is dropped with every older one.

**Flat open ground is judged while the start is loose** (from 2026-11-19). A tick that touched a block while the
start was only known to within the slack (positions the client left out, the first ticks after it sends them again)
was skipped, so that a step, a wall or a sneak edge could not turn a small difference into a large one. A player who
stood still and starts walking lost three ticks that way every time, and the floor itself counted: a fall stopped by
the floor sets `bumped`. Now such a tick is judged when only the floor stopped the fall (`PlayerPhysics.floorOnly`: no
wall, no step tried, no edge) and the swept box, grown by the slack on each side, stands on plain full cubes (default
slipperiness: not ice, packed ice or slime) with only air or plants without a box above, up to the head
(`MovementPredictor.openFloor`). Every start within the slack then lands on the same floor, which only clips.
`MovementPredictorTest`: 90,144 → 94,439 judged legit ticks, 0 failed. `autoclicker-held-alfa-01` 129 → 307 judged,
`legit-alfa-after-autoclicker-off` 195 → 244, 0 failed.

## Measured

| Data | Judged ticks | Strict | Failed | Largest legit offset |
|---|---|---|---|---|
| Simulated 1.8.9 client (`MovementPredictorTest`, 40 seeds x 3000 ticks: slabs, stairs, fences, cobweb, ice, soul sand, water, snow, low ceilings, knockback 1-3 ticks late, sprint hits, item use, Fast Math) | 94,439 (90,144 before open floor) | 73,093 | 0 | strict 5.0E-15, loose 0.41 (within its slack) |
| Real legit traces, floor inferred from where the player stood (traces before 2026-11-17 carry no blocks) | 98 | 97 | 0 | 1.4E-14 |
| Real legit traces with recorded blocks (5, incl. `legit-alfa-wall-corner-04`: walking in a corner between clay walls, RTT 15 ms, no jitter or loss) | 620 | 600 | 0 | 7.1E-15 |
| `legit-eat-jump-drop-alfa-01/-02` (2026-11-18, blocks): eating, jumping and dropping the food with Q, ~20 ms ping | 231 | 229 | 0 | 2.3E-13 |
| `legit-water-fall-alfa-01` (2026-11-22, blocks): falling and swimming into a stepped column of water sources over a pool, climbing out onto blocks | 957 | 925 | 0 (5 before the fix) | within loose slack (4.0E-3) |
| Close combat and explosions judged (2026-11-19), all 145 project traces | 8,983 (before 7,663) | 8,667 | legit: no new failure on a trace with blocks (`autoclicker-held-alfa-01` 37 → 129 judged, 0 failed; `blink-eat-alfa-03` 1,524 → 1,803, failures unchanged); KeepSprint cheats now fail often (Vape retain 0.65: 6 → 21) | |
| All corpus traces, inferred floor | 3,509 | 3,319 | 56 | (the failures are at walls the inferred world does not have, and cheats) |

Simulated cheats (10 seeds each): Speed x1.15 on the ground 5,629 failed ticks, Fly (no fall) 5,817, Step +1 block 505,
Strafe in the air 8,701.

Real legit traces judged so far are few, because older traces have no blocks and no own entity id. The inferred world
also explained a 1.8.9 detail live data showed at once: the air acceleration uses the previous tick's sprint state.

## Known risks

- Fixed 2026-11-18 (alfa 004, flagged live 14 times in 15 s): the client keeps its bounding box, so against a wall the
  box ends exactly on the block edge, while the box rebuilt from the sent position (+- 0.3F) can end an ulp inside the
  wall (50.69999998807908 + 0.3F = 51.00000000000001). Vanilla's offset code ignores a wall the box already overlaps,
  so the prediction walked through it. Boxes within 1E-9 of a block now count as touching.

- Fixed 2026-11-22 (alfa, "ud af vand / strømmende vand"): out of water, `moveEntity` tests the water again on the
  moved box (`EntityLivingBase.updateFallState` calls `handleWaterMovement`), so a fall into flowing water is pushed
  0.014 along the flow after the move, before the air friction, and again at the start of the next tick. Without it
  the tick after the entry missed by 0.014 x 0.91 along the flow (5 failures of 0.0018-0.0086 in
  `legit-water-fall-alfa-01`, now 0; `PlayerPhysicsTest.movingIntoWaterPushesAfterTheMove`).
  The same trace showed FlyA flagging the climb out of water (+0.06 to +0.33 from the ground): the motion came from
  the previous tick's water test, outside the judged box. FlyA's box now also holds where the previous tick started
  (`docs/checks/fly.md`).
- Traces with blocks (recorded from 2026-11-17) have not been replayed yet: the first ones decide the real-world
  numbers. Water, lava, ladders, soul sand and ice are modelled but measured only in the simulator.
- A plugin that changes the player's movement without a packet the core sees (custom velocity through NMS) would fail
  every tick it acts. Walk speeds and attribute modifiers arrive with `S20` and are modelled (2026-11-24).
- Chunks the client has not received yet: the server's blocks are used; the client collides with nothing there. Only
  a column next to the player's own (which must be loaded for the client to tick at all) can differ, right after a
  teleport into new terrain.
- Fixed 2026-11-18: a `C07` drop ended the item use at once, but the client keeps eating (slowed) until the server's
  `S2F` replaces the stack. The two eat-jump-drop traces failed 5 and 9 ticks (0.0039-0.028 blocks), now 0.
- Fixed 2026-11-24 (live flag while sprinting, eating and dropping the food, off 0.02772, keys 0/0): after a drop the
  server eats its first use on (same stack object) and finishes it while the client already eats again. A `C08` that
  reaches the server after that finish reads `traceItemUse` NONE (20 food there), but the client eats at its old food
  level until it processed the `S19`/`S2F` (and the `S06` sent from the next flying packet). A NONE use now counts as
  possible while a server end or an `S06` is in flight. `EatDropRunTest`: simulated client, 40 seeds x 1500 ticks,
  sprint, jumps, drops, downlink 0-2 ticks with spikes: 0 failures (1 per seed or so before the fix).
- Blocks the client predicts itself by clicking (placing under its feet, doors, buckets) are unknown until settled:
  not judged, not a false flag. A cheat could keep sending placing clicks at the blocks around it to keep them
  unsettled; clicks with an item that places nothing no longer do, nor simple block placements (2026-12-05). A cheat that claims a block item in
  the packet while holding a sword still gets the old behaviour (unknown), a legit client never does.
  Digs no longer hide anything but air, and a `C07` start only counts as a break if the block can break at once
  (`BlockHardness`: hardness from the 1.8.9 client, the best tool there is (golden, Efficiency V, 38) and the
  player's Haste; relative hardness of at least 1, `PlayerControllerMP.clickBlock`). A cobweb never breaks at the
  start in survival, so a NoWeb that keeps starting digs at the web it stands in is judged in the web until a
  finish (from 2026-11-19, third PR). A Haste the server removed or lowered counts until the client has
  processed it (the transaction after `S1E`/`S1D` answered; `PredictionWorld.clientHaste`, from 2026-11-21), so a dig
  in that window may still break at once (`ClientHasteTest`).
- A block the server marks unknown (`BlockSync`: resent after a click on it, a block event) only made the input that
  touched it uncertain; another input that stopped short of it could still be the closest, miss and be judged. Fixed
  2026-11-29: a miss is not judged when any input tried touched an unknown block, and the motion is followed with full
  slack (`MovementPredictorTest.wallNotKnownIsNoProof`; before: 4 of 24 walks into an unknown wall failed, now 0).
  Found in test-mode auto-replay #9 on mc-test (alfa sprinting into a birch log while placing dirt against it, ping
  23 ms): the forward input hit the log, the strafe that missed by 0.0207 was judged. Offline the trace passes either
  way (the trace's blocks are never unknown); it is not in the corpus (attacks without entity snapshot).
- Hits on entities only this client has (an aura bait, the KillAuraL guard clone, the `/ac probe lasthit` guard) are
  cancelled before the checks, but the client slows its sprint for them (x0.6) as for any hit. Before 2026-11-29 the
  prediction never tried that slowdown: test-mode replays #11-13 on mc-test (KillAura + AimAssist on the probe, ping
  23 ms) failed PredictionA 10, 6 and 2 times ("Slow", 0.035-0.06) and SpeedB with them. The bridge now records them as
  `clientHiddenAttack` (trace record 61), which PredictionA, SpeedA/B and NoSlow count as hits
  (`PlayerContext.movementAttacksThisTick`); no other check sees them. `HiddenAttackReplayTest`: replay #12 6 fails
  as recorded, 0 with the hidden attacks (11: 10 to 0, 13: 2 to 0).
- Two setbacks to the same place with a transaction between, the client lagging (join with 3.5 s ping, test-mode
  replay #26 on mc-test, 2026-11-29): the client answers the first, then sends its next tick at the same place in the
  same rotation (the S08 zeroed the motion, so that tick does not move), which `PlayerContext` took as the second
  answer; the real one came 45 ticks later and was judged as a 2.4-block move (PredictionA 4 fails, with SpeedA/B and
  FlyA). A C06 at the last answered teleport's position and rotation after the client moved away, before the
  transaction written after that teleport, is now that teleport's late answer (`TeleportHandlingTest`); #26: 0 of
  those 4 fails offline.
- Lunar's sine table (2026-11-29, Charli on the owner's server, PredictionA x318 and x432, off 0.00002-0.0001 on flat
  ground, keys 1/0, ping 18 ms): Lunar ships the newer OptiFine Fast Math table, not the 1.8 one. Walking almost
  straight along z, motionX stays under 0.005 and is zeroed every tick, so x is the input's `-sin(yaw)` share alone:
  0.0042986 per tick against 0.0041888 (vanilla) and 0.0042009 (1.8 Fast Math); the newer table gives 0.004298624
  exactly (index 4074 without the half step). Now tried as a third table (`ModernFastMath`), only after the two
  likeliest miss, so the cost is unchanged (corpus 45.5 simulations per tick, baseline 45.85). A tick that misses no
  longer changes the preferred table (a cheat's move fitting one by chance), which also lets VelocityD find more
  anti-knockback in the simulator (KB_IGNORE 167 to 228 of 464). `LunarFastMathReplayTest`: test-mode replay #6, 25
  fails, now 0 after the first 20 ticks (the replay starts mid-air sprinting, which no record says: ticks 5-8 miss by
  0.00588, the sprint's extra air speed, offline only).
- A plugin that changes blocks without a Bukkit event in the same server tick, before the anticheat's task runs, can
  have the world ahead of the client for that tick (doors opened by other plugins, WorldEdit).
- Measured on real block traces only on flat ground, walls, a ceiling and eating (9 traces). Water, lava, ladders,
  vines, cobwebs, slime, soul sand, ice, stairs, slabs, fences, doors and trapdoors are exact to the source but not yet
  measured live: setback stays off by default until legit traces of each have been replayed.

## Cost

Network thread: one ring write per tick. Main thread: 8-15 one-tick simulations per tick on clean movement (up to a few
hundred for a cheater or around unknown blocks), a block cache per player and tick (no allocation per lookup), one
entity scan per player per server tick.

## SafeWalk og Eagle

**SafeWalk** (stopper ved blokkanter uden at snige) fanges af PredictionA: serveren kender sneak-tilstanden fra `C0B`, og
uden sneak har 1.8.9's `moveEntity` ingen kant-stop, så en spiller, der står stille ved kanten med fart på, er ikke en
position nogen input når. `MovementPredictorTest.safeWalkIsSeen`: 40 gåture mod kanten af en 5x5-søjle, SafeWalk fejler
1.252 af 3.040 dømte ticks (alle 32 gåture, der nåede en kant), ægte sneak (rapporteret) 0 af 1.868. Intet eget check.

**Eagle** (trykker sneak automatisk ved kanten) laver bevægelse, en hånd også kan lave (ninja-bridge), så den er ikke en
fysikfejl. Et timing-check (sneak starter netop i det tick, hvor spilleren ellers ville gå ud over kanten, og slippes
lige efter blokken er sat) kræver legit-traces med ninja/speed-bridging og Eagle-traces for at sætte en grænse uden falske
positiver. Ikke bygget endnu.

## Setback ved forkert bevægelse (2026-12-04)

Før: kun en bekræftet fejl (buffer 3) satte tilbage, til sidste position på jorden uden fejl, med farten nulstillet
(en teleport nulstiller den), og PredictionA's `mitigate` var fra. Nu (`PredictionChecks.hold`, `WallService.predictionSetback`):

| Del | Hvordan |
|---|---|
| Hvornår | Hver PredictionA-fejl (`mitigation.setback-first-fail: true`), så snyd aldrig får et tick mere end ventetiden. Kræver `mitigation.setback` og `checks.PredictionA.mitigate` (nu `true`; en gammel `false` migreres én gang, `migrations.prediction-a-setback`). |
| Hvorhen | Der, hvor det nærmeste 1.8.9-input ender i det fejlede tick (motorens `best`). En legit spiller med de taster ville stå der, så setbacken tager præcis det, snyden vandt, og intet mere. Positionen er regnet gennem kollisionerne, så den er aldrig inde i en blok. |
| Fart | Inputtets fart efter flytningen sendes som `S12` lige efter `S08` (PacketEvents, ikke `setVelocity`), komponenter under 0,005 som 0. Et fald falder videre, knockback, klienten nægtede, skal tages. |
| Hold | Målet holdes fra første fejl, til klienten svarer på teleporten (højst 40 ticks): de ticks, klienten nåede at sende før `S08`, er regnet fra den snydte tilstand og må ikke flytte målet. Flere fejl imens sender ingen ny teleport. |
| Svaret | Tikket efter svaret på egen setback dømmes (før: aldrig). Positionen og farten er kendt; klientens on-ground er dens egen (en teleport rører den ikke): mål på jorden prøver begge (og hop), mål i luften kun luft, så en setback aldrig giver et luft-hop. |
| Andre checks | Speed, Fly, NoSlow, TimerA m.fl. bruger PredictionA's mål, når det holdes; ellers som før sidste sikre position. |

Simulator (`PredictionSetbackTest`, server der sætter tilbage og 1.8.9-klient med 0-5 ticks forsinkelse):

| Scenarie | Resultat |
|---|---|
| Legit med sprint, hop, drej og knockback hvert 3. s, forsinkelse 0-5 | 0 fejl, 0 setbacks (over 900 dømte ticks hver) |
| Speed 1,3x | uden setback 12-15 % længere end legit; med: 54-70 % af legit (aldrig længere) |
| Fly (glide) og HighJump (+0,3) | ingen højde over et legit hop (HighJump højst de ticks, der var på vej før setbacken) |
| AntiKB (ignorerer alle `S12`, også setbackens) | trækkes langs knockback-buen et tick pr. setback og kan ikke selv gå: 39-48 % af skubbet en klient uden taster får; resten er det, det nærmeste legit input (bremse med taster) forklarer |

Traces: 0 PredictionA-fejl på alle legit-traces (corpus og de 175 i projektmappen), altså 0 setbacks. Fejl findes kun på
cheat-traces og testserver-replays fra før de skjulte slag blev optaget. Kendt: en klient der ignorerer `S12` (AntiKB)
kan ikke tvinges til farten, kun trækkes; VelocityA-D fanger den samtidig. Mangler live-test med lag og teleports.

