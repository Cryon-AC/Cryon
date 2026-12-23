# Fly: FlyA, FlyB

Code: `core/.../check/fly/FlyChecks`, platform half in `platform-spigot18/.../BukkitMotionView` (`clear`,
`plainFloor`, `unsupported`), judged on the main thread from `WallService`. Horizontal speed is not part of Fly.

Idea borrowed (not code) from prediction anticheats such as Grim: follow the client's own vertical physics tick by
tick instead of guessing limits. The implementation is our own and only models the 1.8.9 vertical axis.

## Facts (1.8.9 client)

| # | Fact | Source |
|---|------|--------|
| G1 | `onLivingUpdate` zeroes `motionY` under 0.005, then `moveEntity` moves by it | `EntityLivingBase` |
| G2 | After the move: `motionY = (motionY - 0.08) * 0.98F`, in double | `moveEntityWithHeading` |
| G3 | A vertical collision sets `motionY = 0` before G2, so the next motion is -0.0784 | `Entity.moveEntity` |
| G4 | `onGround = isCollidedVertically && motionY < 0`: only a move down can land | `Entity.moveEntity` |
| G5 | A jump sets `motionY = 0.42F (+ level * 0.1F with jump boost)`; on the ground the motion is otherwise -0.0784 | `EntityLivingBase.jump` |
| G6 | Step height 0.6F: a move stopped by a wall while on or landing on the ground may step up to 0.6 | measured: landings with +0.5971 and +0.5774 |
| G7 | In a chunk the client has not loaded: `motionY = -0.1`, then the drag (falls 0.098 per tick) | `moveEntityWithHeading` |
| M2 | The position is left out while within 0.03 of the last one sent (every 20 ticks it is sent anyway) | `onUpdateWalkingPlayer` |

Measured on every trace in `/mnt/project-files/traces` (120 traces, 2026-10-29): a move that started and ended in the
air followed G2 to at most **1.3E-14** blocks. Everything else was a ceiling (G3) or a step (G6).

## FlyA: gravity

The model is a short list of hypotheses, each a height range plus the motion the next move starts with:

- **Air → air:** every hypothesis moves by its motion (G1, G2). A move up may also be cut short by a ceiling (any
  height from 0 up to the motion, then -0.0784, G3). In the 10 s after a teleport or respawn the next motion may also
  be the unloaded-chunk -0.098 (G7), also for the first move judged after a join or teleport (fixed 2026-12-09: a
  client joining into an unloaded chunk falls 0.098 from its first tick, which FlyA confirmed after 2 ticks).
- **Ground → air (takeoff):** walk-off (-0.0784) or a jump of any jump boost level the client may have, or cut short by
  a ceiling or a step (0 up to the jump or 0.6).
- **Air → ground (landing):** only a hypothesis moving down may land (G4), stopped short of its free fall (a landing
  at exactly the free-fall height had nothing to land on), and at most 0.6 up (G6).
- **Ground → ground:** not judged by FlyA (see FlyB).

An exact position keeps the hypotheses that reach it to 1E-7; an omitted one keeps those that stay within 0.03 of the
last position sent (M2). When none survive, the tick fails with the distance to the nearest one. That covers:

| Cheat | What fails |
|-------|------------|
| Hover / Vanilla fly (`dy = 0`) | every tick: gravity says -0.08 or more |
| Hover standing still (no positions sent) | every tick: the omission claims it stayed within 0.03 while gravity moved it further |
| Glide / slow fall (`dy = -0.05`) | every tick the fall is slower than gravity |
| Fly up / jetpack (`dy > 0` in the air) | every tick |
| Air jump (0.42 in the air) | the jump tick |
| Ground spoof for one tick to jump in the air | the "landing": moving up, or landing exactly at the free-fall height |

A failure only counts when `MotionView.clear` proves the space both moves swept (plus the 0.03 an omitted position
hides) had no liquid, cobweb, ladder, vine, collision box or unsettled block, and the player may not fly. A takeoff
also needs a plain floor (a slime block bounces).

### When it does not judge

- Until the connection's own entity id is known (`S01 JoinGame`): its own `S12` cannot be told apart. Traces recorded
  before 2026-10-21 lack it, so FlyA does not judge them.
- The tick in which an `S12` or `S27` may have been applied (written after transaction s: s in [acked at the previous
  tick, acked now]); the next tick follows from the knockback tick's own move.
- A pending teleport, the tick after a teleport answer, riding, creative or spectator (possibly), allowed to fly or
  flying, and **5 s after the server last allowed flight** (the client keeps flying until it has processed the
  abilities change).
- The death: from the transaction before `S19` status 3 / `S06` health 0 until one after the respawn (`EntityPlayer.onDeath` sets the motion to 0.1 up and 0.1 sideways, input is blocked, the box is 0.2).

1.9+ clients (ViaVersion) follow their release's rules as version branches, flag only (cutoff 0.003, move threshold,
idle ticks without a packet, beds that bounce): `docs/CLIENT-1.9.md`, "Speed, Fly and Step". After a move the check does
not follow (the top of a ladder), the motion starts again from every height the idle ticks before it allow.

## FlyB: ground without ground

A flying packet with `onGround=true` claims the move ended on a collision box. FlyB fails when every block whose
collision box could have its top at that height (layers `floor(y) - 1` to `floor(y)`, with the 0.03 of an omitted
position) under the 0.6-wide feet is passable and settled on the client (`BlockSync`, no recent block event), the chunk
is loaded and no boat or minecart is within 2 blocks. `moveEntity` moves y before x and z, so the block that stopped
the fall lies under the box where the tick started, and the feet may slide past its edge with `onGround` still true:
the feet span from the previous position to this one (fixed 2026-10-30 after a false FlyB while jumping around).
Judged on every landing and every 4th tick on the ground, only when the previous position is known.
Replays judge it from 2026-12-22 where the trace knows the cells around the feet (`TraceBlockView.unsupported`: every
one read as air at least 3 s before, no block event since); elsewhere a tick passes, as in a chunk the plugin cannot
read. In the 15 legit traces with recorded blocks, 2,823 ground ticks all have a block at the feet: 0 failures.
`sim-nofall` (`docs/SIMULATOR.md`) flags 100 times.

The replay follows the trace's `S39` abilities like the plugin's `MotionView` (no judgement while the player may fly).
A trace without any `S39` (an auto-replay whose session missed the join packets, e.g. `mc-test-join-timer`, a creative
player flying) falls back to the client's own `C13`, which a vanilla client sends only when it starts or stops flying:
FlyA 85 -> 0 there.

## Buffer

A failed tick adds `1 + min(1, miss / 0.2)` (FlyB 1.39), a passed tick removes `decay`. Defaults for both: threshold
2.5, decay 0.05, margin 0.0 (no slack beyond the model's 1E-7 rounding). Alerts only, nothing is punished.

## Measured

**Legit (real traces):** every trace in `/mnt/project-files/traces` except `unusable/`: 36,223 FlyA ticks judged as if
in open air on a plain floor (stricter than the plugin), **0 failures**. `CorpusTest` asserts 0 FlyA failures on every
corpus trace (none used fly). Includes Clumsy lag/drop traces (75-340 ms, 3-4 % drop), Blink/FakeLag/Backtrack/Timer
cheat traces (held and bursted packets still follow gravity tick by tick), knockback, ceilings and stairs.

**Synthetic (`FlyChecksTest`):** a simulated 1.8.9 client with jumps, walk-offs, jump boost changes, knockback (with
the transaction after it), ceilings 1.8, 2.0 and 2.3 above the floor, position omission, 12 seeds x 60 s x 3 networks
(up to 120 ms + 120 ms jitter): 0 failures in over 50,000 judged ticks. Cheats over 30 s at 40 + 30 ms:

| Cheat | FlyA failed / confirmed | FlyB failed / confirmed |
|-------|-------------------------|-------------------------|
| Hover | 596 / 594 | |
| Glide (-0.05) | 432 / 431 | |
| Air jump | 63 / 62 | |
| Fly up (+0.1) | 229 / 228 | |
| Hover standing still | 594 / 592 | |
| Hover with ground spoof | 0 | 298 / 297 |
| Air jump with ground spoof | 0 | 54 / 53 |

The simulator is written from the same facts, so it proves consistency, not real-world accuracy.

## Known false positives / limits

- 2026-11-24 (fixed, the owner live, now a `VanillaMovementTest` scenario): FlyA `moved +0.3254 in the air where gravity
  gives -0.0784` after a Punch bow shot at oneself in water. The knockback tick is skipped; the next move started from
  water (drag 0.8, not 0.98), rose less than air physics gives and was explained only as a ceiling stop, whose reset
  motion -0.0784 then failed the first air tick. A move up that only a stop explains now also keeps the motion that
  follows from the move itself (a liquid's drag). No new failures in the corpus or the simulators.
- 2026-11-23 (fixed, found by `VanillaMovementTest` (core)): FlyA `moved +0.2745 in the air where gravity gives -0.0784` the tick after a
  slime bounce: the takeoff was explained as a jump stopped by a ceiling, the next air tick then failed. Every FlyA
  failure of a flight now needs the floor it took off from to be plain (not slime or ice), not only the takeoff tick.
- Fixed 2026-11-22 (alfa, `legit-water-fall-alfa-01`, 5 FlyA failures of +0.06 to +0.33 from the ground): climbing out
  of water onto a block. The swim up or the 0.3 climb against a wall comes from the previous tick's water test, which
  ran where that tick started, outside the judged box. The box of a failure now also holds that position. The corpus
  replays traces with blocks with views that refuse recorded water, webs and walls, as the plugin's do.

- FlyB, 2026-10-30 (fixed): a landing or a walk-off whose feet slid past a block edge in the same tick (the owner,
  jumping around, `y=69.0000`).
- None else seen on legit traces. Theoretical: a block change the server did not report as an event and the client did
  not get as a packet (FlyB, `BlockSync` covers packets); a plugin that moves the player without `S08`/`S12`.
- VelocityChecks uses a step height of 0.5 for its boxes; the corpus shows 0.6 (G6).
- Fly cheats that obey gravity on every tick (e.g. a "damage fly" riding real knockback) are not FlyA's business.

## Still needed

- Real Fly cheat traces (Vape, Drip, Slinky: every mode, incl. ground spoof and AirJump).
- A live test of FlyB on the server (needs blocks).
