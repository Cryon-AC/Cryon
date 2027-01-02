# The movement engine

`core/.../movement/` plays the client's own movement code from what the server knows and compares the end with the
position the client sent. `PredictionChecks` (`core/.../check/prediction/`) fills a `ClientTick`, calls
`MovementPredictor.tick` and turns the result into PredictionA. What it judges and what was measured:
[checks/prediction.md](checks/prediction.md); how the physics is held to vanilla: [PHYSICS-ORACLE.md](PHYSICS-ORACLE.md).

## One tick

`MovementPredictor.run`, in order:

| Step | Class | What it does |
|---|---|---|
| 1 | `TeleportStart` | Where the tick starts after the server moved the client: the answer of a teleport, one that may have been, a setback. |
| 1 | `WordStarts` | On a modern server: the sprint, swim, glide and pose the server may just have told the client it has, as further starts. |
| 1 | `FlightStarts` | On a modern server: a Riptide throw before the tick; after it, the rockets that carry a glide and the end of a spin on somebody. Each that may or may not have been is a start. `Gliding` plays the glide itself. |
| 2 | `StartSearch` | Goes through everything the tick may start from: each state the last tick may have left (`ClientState`), each place of a moving piston (`PistonHypotheses`), after idle ticks no packet told of (`IdleTicks`), and a start inside the slack left by a position the client did not send (`ShiftedStart`; `StartsAround`: which places it tries). `SharedSearch`: the other shapes its chests and anvils may have. |
| 3 | `InputSearch` | From one start, plays every input the client may have made (`Input`: keys, jump, item, sprint hit, knockback, sine table) with `PlayerPhysics` (`InputRun`) and keeps the closest (`Choice`). `TieEnds`: other states that end in the same place; `FlightEnds`: flying or not both possible. `MoveReach`: how far the inputs get, and so whether the rest can matter. |
| 4 | `TickJudge` | Whether the distance of the closest one proves anything, and how large a legit one may be. The result is the `Verdict`. |
| 5 | `InputJudge` | The position was reached, but only by an input the client's code never makes (`InputRule`). |
| 6 | `TickFollower` | The chosen tick becomes the client's state for the next one, with what is not certain of its motion. `VerticalRetry`: the same tick once more where a floor, a step or a ceiling took part of its motion. `TiedStarts`: other inputs or boots that end in the same place with another motion. `LeftOutFollower`: a tick whose position the client left out; `KnockbackStates`: every state a knockback may have left where the start was not known; `LeftOutStates`: every state it may have left (1.8), so that the next one is judged as exactly; `WebHold`: a tick that certainly started in a cobweb left no motion (1.8). |
| 7 | `KnockbackShare` | A tick nothing explains beside a knockback: how much of it was taken (VelocityD). |

The checks read what came of it in `PredictedTick`, which `MovementPredictor` extends.

What is known for certain is judged to `Margins.EPSILON`; what is not is a list of starts or a slack, never a wider limit
for everyone. Where a tick is not judged that exactly, `OpenJudge` still asks two things of it alone: its height
(`OpenHeight`; `RiseEnd`: what may end a rise early; `OpenHang`: that gravity ends a time without positions) and its way
sideways (`OpenWay`: every place and motion the client may have as ranges; `OpenPlace` and `OpenSide`: what the blocks do
to them).

## One input

`PlayerPhysics.tick` is the client's tick for one input. Its parts:

| Question | Class |
|---|---|
| What motion do the keys give? | `KeyMotion` |
| Which box does the player have, and which pose? | `PlayerBox`, `Body`, `PoseFit` |
| What do the blocks at the start do? Looked up once for all inputs. | `StartScan`, `ModernStart` |
| Where do the blocks stop the move? | `BoxClip` with `LegacyMove` (1.8 to 1.13) or `ModernMove` (1.14+) |
| When is a move not played to its end? | `MoveLimit` |
| What is it standing on, and in? | `Footing`, `InsideBlocks`, `InsideWalk` (1.14+: what the blocks on its way do to it), `PushOut` (out of a block) |
| How far has it fallen? | `FallCount` |
| What do its attributes, effects and boots change (modern servers)? | `OwnTraits` |
| Water and lava | `WaterFlow` (1.8), `FluidTravel` and `ModernFluid` (1.14+) |
| Does a geyser throw it up (26.2+)? | `Geysers` with `Thrown`; `GeyserStarts`: where it may or may not have |
| What do pistons move, and whom do they push? | `PistonMotion` with `MovingBlocks` and `MovedCells` |
| Is there a wall, a ceiling, open space? Plays no tick. | `WallProbe`, `Surroundings` |

## The world it reads

`BlockStates` is the world as the client sees it: `PredictionWorld` on 1.8.8, `ModernBlocks` and `LegacyBlocks` for a client
of another release, `BlockTable` on a modern server. A block that may be one of two is read through `DigView`, which
answers with one of them at a time; `EitherBlocks` decides whether the tick can be judged when neither needs to be right (blocks that
change in packets of their own, `BlockStates.decidedBy`) or the position does not show which one is. On a modern server
`CellStates` says which change together (those of one packet), and two that do not are also played with one of them alone.
What a tick begins with (`ModernStart`: liquids, pose) is made anew for each of these worlds. The boats of a 1.8
client, and those at rest on a modern server (`RestingBoats`), are boxes on top of the blocks (`BlockStates.solids`), given with each tick by `BoatTicks`. The shapes are in `BlockShapes` (`PlayerShapes`: those that hang on the player), what a block is made of in `Materials`,
and `BlockEffects` answers for both kinds of world what a block does to a player.

## The check around it

`PredictionChecks` (`core/.../check/prediction/`) listens on the network thread, notes what each tick may have been and
hands it to the main thread, where `drain` judges it. The parts share `PredictionState`, none knows the check itself:

| Class | What it does |
|---|---|
| `TickWriter` | Network thread: writes what is known of a tick into the ring. |
| `TickQueue` | The ring between the two threads, and what the flags of a tick mean. Full (the server hung for 13 s), it loses the newest ticks: only the main thread moves its reading end. |
| `GivenState` | What the server gave the client to move with: food, effects, the speed attribute, flight. |
| `GivenTraits` | The same for what 1.8 does not have (modern servers): step height, gravity, Levitation and so on, as `OwnTraits`. |
| `WornGear` | The armor a modern client reads for itself (`Worn`): leather boots, and up to 1.20.6 Soul Speed, Depth Strider and Swift Sneak. |
| `SprintFacts`, `SprintKeys` | Whether a hit slowed the client, and whether a sprint start or stop can be its own; the keys a 1.21.2+ client reports. |
| `HeldUse` | Whether an item is in use, and whether a window is surely open. |
| `VelocityQueue` | The server's velocities: in which ticks each may have arrived, and when it must have. |
| `TickReader` | Fills the `ClientTick` from the ring and the server's world (boots, vehicles, a Knockback item). |
| `PredictionJudge`, `KnockbackMisses` | PredictionA's verdict on the tick, and its failure. |
| `RuleJudge`, `JumpRun` | Which `InputRule` a tick broke, and its failure. |
| `SetbackTarget`, `TargetRun`, `Target` | Where a failed move is set back to; after a knockback the target is run on to where the client will be, from one of the `RecentEnds`. |
| `MoveFixCheck` | KillAuraH: keys that turn with rotations the camera does not show. |
| `GroundTicks` | GroundSpoofA/B and the fall damage a tick owes, from the predicted on-ground. |

## Where a change goes

- A fact of the client's code (friction, a shape, an order): the class of the second table. Add a scenario to the physics
  oracle first and see it fail (1.8: `Scenario.java`; 1.20.5+: `Scenes.java` of the client oracle).
- Something the server cannot know for certain: another start (`StartSearch`) or a slack (`TickFollower`). A slack loosens
  every tick it covers, another start does not.
- A legit tick that should not be judged: `TickJudge`.
- A cheat that reaches its position with a key the client would not have pressed: `InputRule` and `InputJudge`.

Nothing here may allocate in a tick or read without a bound: `InputRun.MAX_READS` and `MAX_RUNS` end a search, and
`HugeMethodTest` fails on a method the JIT would leave interpreted.
