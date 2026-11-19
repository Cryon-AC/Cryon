# Velocity (anti-knockback): VelocityA, VelocityB

Code: `core/.../check/velocity/VelocityChecks`, platform half in `platform-spigot18/.../BukkitMotionView` (judged on the
main thread from `WallService`). Client facts: `docs/reference/client-1.8.9.md` V1-V8.

## Idea

When the client handles `S12 EntityVelocity` for itself it replaces its motion (V1). In the next tick it moves by exactly
that motion before friction or gravity touch it (V3). The only legitimate changes in open air are:

| Change | Bound | Fact |
|--------|-------|------|
| Components under 0.005 are zeroed | exact | V3 |
| Every attack the client makes in that tick while it can knock back multiplies x/z by 0.6 | 0.6^attacks | V5 |
| A jump sets y to 0.42 (+0.1 per jump boost level) and, sprinting, adds 0.2 along the yaw | exact | V4 |
| One input acceleration (`moveFlying`) along one of the 8 key directions relative to the yaw | 0.13 x (1 + 0.2 x speed level) on ground, 0.026 in air | V4 |

So the check knows the displacement it must see within the client's position precision (exact, or 0.03 when the client
omitted a position, M2), and a client that keeps only part of the knockback cannot hide behind input: holding S
(back) only removes up to 0.13 blocks, and only along a key direction.

- **VelocityA** (vertical): the first tick moved up less than the vertical velocity. A jump only raises it.
- **VelocityB** (horizontal): no combination of the rows above explains the horizontal move.

Velocities under 0.1 blocks/tick on an axis are not judged on that axis.

## Timing

A velocity written after transaction s is applied once s is answered at the earliest, and certainly once a later
transaction is answered (the plugin sends one right after every `S12` for the player). Every tick in that window is
tried and the closest one counts. It is settled at the first tick at which it was certainly applied. If a later
velocity may have replaced it before any tick ran (combos), it is dropped unless it matched on every judged axis.

## VelocityC: the ticks after

For 10 ticks after a knockback, every tick whose move and the move before it started in the air must follow from the
previous displacement: x/z times 0.91 (friction is chosen from onGround *before* the move), times 0.6 per sprinting
attack, plus at most one air input of 0.026. Catches cheats that keep the first tick and cut the knockback a few
ticks later (Vape `Ticks`, Drip `Delay Ticks`). Judged only when the space around both moves is clear.

## A jump in the knockback tick

`EntityLivingBase.jump` sets `motionY` to 0.42 (+0.1 per jump boost level), so it replaces a higher knockback
(0.435 is common with KB plugins). VelocityA accepts exactly that motion when the player was on the ground.

## When it does not judge

- Blocks, per axis (`moveEntity` moves y, then x, then z, each clipped on its own):
  - VelocityA: the column above the player in the air; on the ground also every horizontal sweep (stepping up
    changes y).
  - VelocityB: x is judged when the box can sweep along x to every motion the client may have intended (knockback
    after attack slowdowns, plus input and sprint jump) without touching a block, on the side that motion points
    to; z likewise after the observed x move. A wall behind a player knocked away from it does not hide the
    knockback, and a wall on one axis still leaves the other judged.
  - Walls, ceilings, liquids, cobwebs, ladders, vines, snow layers, carpets and anything else with a collision box or
    a movement effect count; fences and walls in the layer below too. Blocks must also be settled on the client
    (`BlockSync`) and unchanged recently. Unclear boxes are neither a pass nor a failure.
- Sneaking on the ground (edge clamping), flying or allowed to fly, riding, creative or spectator, pending teleports.
- Explosions (`S27` adds to a motion the check does not know): velocities around one are not judged.
- The death: from the transaction before `S19` status 3 / `S06` health 0 until one after the respawn (`EntityPlayer.onDeath` sets the motion to 0.1 up and 0.1 sideways, input is blocked, the box is 0.2); VelocityC stops following the knockback there.

## Velocity probe (`velocity-probe`, default off, 2026-11-19)

`VelocityProbe` (platform): every `interval-seconds` (60, randomised ±50 %) a player standing on the ground in open
air (air in the two blocks above the head at all four box corners; no liquid, ladder, vine or web at the feet), out
of combat for 5 s (no damage dealt or taken), not sneaking, flying, allowed to fly, riding or dead, in survival or
adventure, gets `setVelocity(0, vertical, 0)` (0.15, a hop of about 0.2 blocks). It is an ordinary own S12, so the
transaction after it and VelocityA's whole model apply unchanged; nothing in the check knows it is a probe. An
anti-knockback that drops or scales every own velocity packet fails VelocityA outside fights, where no wall, combo or
hit back blurs it. A cheat that only cancels velocity while hurt (hurt time > 0) is not caught by it. Toggle in
`/ac menu` > Indstillinger. Native 1.8 clients only, never players with `anticheat.bypass`. Needs a live test with
an AntiKB at vertical 0 and with legit players.

## Buffer

Per judged velocity: a failure adds `1 + min(1, missing blocks / 0.2)`, a pass removes `decay`. Defaults: threshold
2.5, decay 0.05, margin 0.0 (blocks of missing movement still accepted).

## Measured (synthetic, provisional)

`VelocityChecksTest`: a simulated 1.8.9 client on flat open ground (random keys, sprint jumps, sneaking, hits back in
the knockback tick, combos, one frame per tick) through 4 network profiles up to 150 ms + 250 ms jitter, 30 seeds x 120 s
each: **0 failures**. Clients keeping part of the knockback (60 s, 100 hits, 40 ms + 30 ms jitter):

| Horizontal / vertical kept | VelocityA failed / confirmed | VelocityB failed / confirmed |
|----------------------------|------------------------------|------------------------------|
| 0% / 0%                    | 92 / 91                      | 75 / 74                      |
| 50% / 100%                 | 0 / 0                        | 93 / 92                      |
| 80% / 100%                 | 0 / 0                        | 92 / 91                      |
| 100% / 50%                 | 95 / 94                      | 0 / 0                        |
| 90% / 90%                  | 97 / 95                      | 86 / 84                      |

The simulator is written from the same facts, so this proves consistency, not real-world accuracy. Traces carry no
blocks, so `CorpusTest` replays velocity as if in open air (stricter than the plugin).

## Still needed

- A live check of VelocityB/C next to walls (traces carry no blocks: offline every wall hit is a failure).
- Live check that the open-air test exempts enough on the HCF map (slabs and stairs under the feet are treated as
  unclear).
