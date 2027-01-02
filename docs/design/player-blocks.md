# The blocks each client has

A client's world is not the server's: its packets are on their way, and what it digs or places itself changes at once,
before the server agrees. `core/blocks/` keeps that per player without a world per player: one copy of the blocks as the
server has sent them, shared by everyone in the world, and per player only the cells where the client may hold something
else.

| Class | What it does |
|---|---|
| `WorldBlocks` | The shared copy: the sections within 12 blocks beside a player, 16 below and 8 above. Once a tick it is compared with the world's own; what changed goes to `TickChanges`, kept for 40 ticks. |
| `PlayerBlocks` | One player: takes over what the network thread noted, answers `state` and `decidedBy` for a client tick. |
| `BlockLog` | The notes, in the client's order: packets, digs, clicks. |
| `CellHistory` | One cell: what it may have been, and the packets and own actions since, played up to a tick. |
| `OwnClicks` | What a dig, a click or a placed item leaves of a block. |
| `ShapedItems` | The exact block the 1.8.9 client sets for an item whose block has a shape (stairs, gates, anvils, fences), and for items that are no block themselves (redstone, seeds, flint and steel). An item it leaves to the server (a sign, a minecart) sets nothing. |
| `OwnBody` | The cells the player stands in itself: no block goes there. |
| `SentSections`, `LostSections` | Whole sections sent, noted once each and not per block (a cell gets its own history only from its own packet or action); and those the server changed so much after that it no longer knows what it sent. |
| `SentColumns` | Which chunk columns the client has: a column it has yet to be sent, or that was taken from it, is air to it. |
| `Unanswered` | Blocks a click may have changed that the server's answer leaves out: sent once it has handled the click. |
| `UsedItems` | Buckets and lily pads used in the air: the blocks along the look, each changed only as that item can. |
| `WaitingClicks` | Clicks and used items until the flying packet that says where the client looked. |

## Rules

- A packet written after transaction `n` is handled once a later one is answered (certain), and may be once exactly `n`
  is (both states). An own action comes after the packets that had been handled when it was sent.
- An own action may not have happened (a block refused by the client itself, a dig cancelled), so the state before it
  stays possible until the server answers. A finished dig has.
- A click changes only what its item can change there: no click on air, no block where the player's own body is (its box,
  less what it may have moved untold; not while it may ride or a piston may push it), a slab on its own kind becomes the
  double one, TNT lit with flint and steel or a fire charge is gone at once. The packet has the height of the hit in
  sixteenths, cut off, and the client goes by the height itself: told as half is above half, or just half, which is
  the lower part. Both stay possible until the server answers.
- Two states whose data gives one shape (a fence gate's two sides, a chest's four) are one.
- More than 16 events at one block: what the oldest may have left becomes the state before the others.
- Up to two states go to the movement engine, the older first. `decidedBy` says which cells change together: the same
  packet, the same action. More than two states: not known, and the tick is not judged.
- A block changed on the server but not sent yet is not in the copy. If 64 or more are waiting in a chunk, the server
  only remembers that there are many: the copy waits for the next tick.
- Sand, gravel and the like: the client takes the block away itself in the first tick of the falling block's entity
  (`S0E`), after its player has moved and before the server sends the change. From the entity on the block may be gone;
  if a plugin keeps it, until the block is sent again.
- A missing column is vanilla's one empty chunk, shared by all of them: what the client sets in one shows in every
  other. In the one tick that may have the column or not, the engine plays both.
- For a session that began after its client's chunks were sent (a reload), a column nothing was told of counts as there.
  Its first load shows it was not: not known until that is answered.
- A block click is played with the item its packet names. The server answers a click for two blocks only, so a guess at
  any item would leave the ones around them unknown.
- Where a click may reach further (the top of a door or a tall plant, a snow layer behind the next block, a bucket),
  `Unanswered` has the server send that block too, two ticks later, if the client may still hold another. That also takes a refused
  door's top off the client's screen.
- A reader may keep a block for the other ticks with the same answer only if `timed()` says it is the same in them.
- `state` is what the movement engine reads (data only where it shapes the collision); `exact` is the one block with its
  data, for the ray traces, or not known.
- A cell is forgotten when every tick still to be read is after its last event and it holds what the world holds.

## Order in a server tick

1. `WorldBlocks.harvest(T - 1)`: before anything changes in tick `T`, so it holds what tick `T - 1` sent.
2. `PlayerBlocks.drain()`, then the checks read, then `answer`, `settle` and `near`.
3. The tick's transaction is written, then `tickBegins(T, its sequence)` on the network thread.

A player whose packets are written late reads the shared copy as it was at its own last finished tick.

## In the plugin

`OwnBlocks` holds one 1.8 client's blocks from tick to tick and `WorldCopies` the shared copies. Other clients (1.7, 1.9+)
place and open blocks by other rules and still read `BlockSync`.

## Status

On by default for 1.8 clients: PredictionA, Phase, Wall and Interact read it. `client-blocks: false` in
`config.yml` and a restart turn it off. `-Dcryon.blocks.shadow=true` also compares it with `BlockSync` and logs every
block the two disagree on. Tested against the vanilla client (`docs/PHYSICS-ORACLE.md`, "Blocks changing on the client's
time"), and on real traces: `ReplayBlocks` feeds it a trace's blocks (`BlockScript` finds the tick each changed in), in
`ReplayBlocksTest` and the load test.
