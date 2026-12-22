# AntiFireballA and AntiFireballB

Code: `core/.../check/antifireball/AntiFireballChecks` (`PlayerContext.TickListener`), the fireballs in
`core/.../tracking/Fireballs`, the hits in `AttackQueue.judgeFireball`. New checks: alerts and `violations.log` only,
nothing is punished (ban-vl 0).

| Check | Fails | Targets |
|---|---|---|
| AntiFireballA | a hit on a large fireball (a ghast's, or a Bedwars fireball) that no crosshair of the tick could have picked: not looked at, or out of reach | AntiFireball / ProjectilePuncher modules |
| AntiFireballB | a hit on a small fireball (a blaze's, a dispenser's) or a wither skull, which no crosshair can ever pick | the same modules, when they hit every fireball |

## The client's side

- `EntityRenderer.getMouseOver` only picks entities whose `canBeCollidedWith()` is true: `EntityFireball` says true,
  `EntitySmallFireball` and `EntityWitherSkull` say false. B needs nothing more.
- A large fireball is 1 x 1 and `getCollisionBorderSize()` is 1.0 (a player's is 0.1), so the look has to meet a 3 x 3 x
  3 box within 3.0 blocks of the eye (6.0 in creative). A is Reach's and Hitbox's geometry with that box: the same
  looks, eye heights and reach limit, no extra slack (`margin` 0).
- `C02` is sent whether or not the server's fireball is still there; the client deflects its **own** copy as soon as
  it hits it (`EntityFireball.attackEntityFrom` has no client check). After the first hit of a fireball its position
  on the client is unknown, so only the first is judged.

## Where the client shows the fireball

No interpolation: `EntityFireball.onUpdate` adds the motion, then sets motion = (motion + acceleration) * 0.95F. The
acceleration comes from the speed shorts of `S0E`, normalised to 0.1. `S12` replaces the motion, `S15`/`S17` move it to
the server's position at once, `S16` puts it back at the last position the server sent, and `S18` moves it too, unless
it is within 1/32 block (1/64 in height) already.

`Fireballs` runs that code per fireball. A packet between two transactions is certainly applied, possibly applied or not
applied yet; every combination the acknowledged transactions allow is kept as a branch (at most 8, equal ones merged)
and the hit only fails when no branch can be picked. More branches than fit: that fireball is not judged. At most 16
fireballs per player, each slot allocated when it is first used. A player who has seen no fireball costs one integer
comparison per tick.

`Entity.setPositionAndRotation2` lifts a fireball out of a block it was moved into (at most 2.5 blocks up). The blocks
are not known on the netty thread, so after a move or teleport the box reaches 2.5 blocks higher.

## Not judged

A hit is skipped while the view is uncertain: no position or look yet, a teleport in flight, riding, spectating through
another entity, a client that holds its answers beyond the window, 1.9+ idle ticks. Also a 1.7 client (AntiFireballA
only: its fireball positions are not modelled) and a fireball spawned without a shooter (no speed in `S0E`; the 1.8.9
client gets NaN). Water (factor 0.8 and currents) is not modelled. 1.9+ clients (ViaVersion) are not judged yet: their
fireball code differs by version and has not been read.

A failure adds 2 to a buffer with threshold 2.5 (decay 0.25 per legit hit): the second is confirmed.

## Results

- `FireballOracleTest` (`docs/PHYSICS-ORACLE.md`): 200 flights of 80 ticks with `S12`, `S15`, `S17` and `S18` against
  Mojang's `EntityFireball`, largest box difference 0.0.
- Simulator, 36 runs of 5 minutes per row (ping 20 / 150 / 300 ms, 30 / 60 / 144 fps, 4 seeds, a fireball every 3-6 s,
  one teleport in five lifted out of a block):

| Pattern | Hits judged | AntiFireballA failures |
|---|---|---|
| by hand: turns to it, clicks when it seems close | 1,784 | 0 |
| AntiFireball, range 4.5, silent rotation | 2,353 | 1,920 |
| AntiFireball, range 4.5, rotations off | 2,348 | 2,275 |
| AntiFireball, range 3.0, rotations off | 2,343 | 1,474 |

- Small fireballs by hand (swings at them): 0 failures. A module that hits them: every hit fails AntiFireballB.
- Unit tests: `AntiFireballChecksTest`, `FireballsTest`.
- Corpus and archive: no trace has a fireball spawn record (traces before 2026-12-22 do not record `S0E`), so the checks
  judge nothing in them. **Wanted:** a legit trace of hitting ghast or Bedwars fireballs back, at normal and high ping,
  and one with an AntiFireball module.

## Known false positives

None in the model or the simulator. Servers that send a fireball's motion only once, or a plugin that moves fireballs
with teleports every tick, follow the same packets and are covered by the branches; not yet confirmed on a live server.
