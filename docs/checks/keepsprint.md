# KeepSprint: KeepSprintA

Code: `core/.../check/keepsprint/KeepSprintChecks`; judged on the main thread from `WallService` through
`BukkitMotionView` (`clear` for the space around the moves, `plainFloor` for the block under the feet). Flag packets
come from `PlayerContext.FlagListener`.

## Idea

`EntityPlayer.attackTargetEntityWithCurrentItem` counts sprinting as one knockback level. When the hit lands and the
level is above 0 it multiplies the attacker's own x/z motion by 0.6 and stops its sprint. On the client a hit on a
player always lands (`EntityOtherPlayerMP.attackEntityFrom` returns true); a hit on a mob never slows
(`attackEntityFrom` returns false on the client). The attack runs in `clickMouse`, before `onLivingUpdate` moves the
player, so the slowdown is in the move of the flying packet that ends the same tick. KeepSprint (Slinky: Chance,
Retained speed, Allow reducing) skips the 0.6 or keeps more than it.

The tick's horizontal displacement must be:

| Part | Value |
|------|-------|
| Previous displacement times friction (chosen from onGround *before* that move) | 0.91 in the air, 0.6 x 0.91 on a plain floor |
| Times 0.6 per slowing hit (a 2nd hit in the tick only with Knockback) | 0.6 to 0.6^hits |
| Components under 0.005 zeroed | exact |
| Sprint jump in this tick | 0.2 along the yaw |
| One input acceleration along one of the 8 key directions | 0.026 in the air, 0.13 x (1 + 0.2 x Speed) on the ground |

A sprinting hit **fails** when no vanilla factor explains the move by more than `margin` and some factor from 0.62
to 1.0 does (the detail line names it: "kept x0.94"). It **passes** when 0.6 explains it and 1.0 does not. Everything
else is unclear and not counted. A hit counts as sprinting when the client's sprint state after the previous tick's
`C0B`s was on (the client sends `C0B` after its clicks).

## The sprint echo (why some hits are skipped)

The server sends the player's own entity flags back to it (`S1C`, `sendToTrackingAndSelf`) whenever they change, and
the client takes the server's sprint flag. The server stops the sprint itself on a damaging sprint hit, so the echo of
that hit, or of the next sneak, block or item switch, can say "not sprinting". A client holding the sprint key starts
sprinting again in the same tick after its click and sends nothing, but a hit in the first tick after such an echo is
unslowed. Measured on the corpus: of 454 legit sprinting hits that fell inside such a window, 73 (16 %) were unslowed.

So a hit is skipped while an echo may have been processed right before its tick: from the client's answer to the
transaction written before the flag packet until it answered 3 more before its previous tick ended. Narrowed by:
- the client must have been sprinting after the flag packet (no `STOP_SPRINTING` by the end of that tick, or a
  `START_SPRINTING` before the echo); a W-tapper stops its sprint at the hit itself and is unaffected;
- a hit only counts while the server may still be sprinting: after `START_SPRINTING`, until a hit on the same target
  12+ server ticks after an earlier one (past the 10-tick invulnerability, so it surely stopped the sprint);
- after a catch-up burst (more than 4 transactions answered between two client ticks, e.g. a frozen client) the order
  of echo and hit is unknown and the hit is skipped.

## When it does not judge

- Blocks around the three positions (`clear`), ice, packed ice and slime under the feet (`plainFloor`), an axis that
  did not move at all (a wall), rises off the ground that are not a free jump (0.42/0.52/0.62: steps, slabs,
  ceilings).
- Sneaking on the ground, creative, spectator, riding, pending teleports, Weakness, a velocity or explosion applied in
  this or the previous tick.
- Another player within push range after the previous move (`collideWithNearbyEntities`, centres closer than 0.85 on
  both axes).
- Previous move times friction under 0.1 blocks (not enough motion to tell 0.6 from 1.0).
- Attacks after a `C0B` in the same tick (KillAuraA's order) or on players not yet shown on the client.

Speed levels the session did not see (trace started mid-session, plugins changing the speed attribute) are learned from
plain ground moves without hits (up to Speed V, forgotten after 60 s without need).

## Buffer

Per judged hit: a failure adds `1 + min(1, kept blocks / 0.1)`, a pass removes `decay`. Defaults: threshold 2.5, decay
0.25, margin 0.02 blocks. With margin 0.02 a retained factor below about x0.75 rarely fails (too close to 0.6).

## Measured

`CorpusTest`, every corpus trace, as if in open air on a plain floor (traces carry no blocks): **0 failures**.

| Traces | Sprinting hits | Judged (passed) | Failed |
|--------|----------------|-----------------|--------|
| 12 legit (16-340 ms, Clumsy lag and drop) | 2,254 | 883 | 0 |
| 28 cheat/pending traces with hits (no KeepSprint) | 5,143 | 1,475 | 0 |

Slinky KeepSprint traces (2026-10-24, ~15 ms, run as above; settings per trace as the owner's test list, to be confirmed):

| Trace | Assumed setting | Sprinting hits | Judged | Failed | Confirmed |
|-------|-----------------|----------------|--------|--------|-----------|
| 1 (corpus) | Chance 100, Retained 100, Allow reducing NO | 120 | 82 | 82 | 81 |
| 2 (corpus) | Allow reducing YES | 106 | 73 | 59 | 58 |
| 3 (corpus) | Chance 50 | 85 | 27 | 19 | 18 |
| 4 | Retained 50 | 191 | 22 | 0 | 0 |
| 5 | Retained 0 | 178 | 11 | 4 | 3 |
| 6 | legit, sprint key held? | 154 | 72 | 0 | 0 |

Retained 50 and 0 slow the player as much as vanilla or more (factor at or below 0.6), so they give no speed to
detect. Synthetic (`KeepSprintChecksTest`, flat ground, chasing and hitting with
sprint jumps, key-held sprint and W-tapping, 4 networks up to 150 ms + 250 ms jitter, 20 seeds x 60 s each): legit
**0 failures**. KeepSprint clients over 60 s, 40 ms + 30 ms jitter:

| Chance | Kept factor | Judged | Failed | Confirmed |
|--------|-------------|--------|--------|-----------|
| 100 % | x1.00 | 103 | 103 | 102 |
| 100 % | x0.80 | 80 | 80 | 78 |
| 50 % | x1.00 | 50-99 | 24-58 | 23-57 |
| 30 % | x1.00 | 54-93 | 16-36 | 15-35 |
| 100 % | x0.70 | 7 | 6 | 4 |

The simulator is written from the same facts, so this proves consistency, not real-world accuracy.

## Known false-positive risks

- Server-side flag echoes from causes the plugin cannot see (being set on fire, invisibility from another plugin):
  their echo can stop a key-held sprint unseen. Rare; the buffer absorbs single hits.
- Movement changes not modelled (soul sand is caught by `clear`, but custom movement plugins are not).
- Not live-tested next to walls yet: offline every move counts as open air.

## Still needed

- Confirmed settings for Slinky traces 4-6; a Vape/Drip KeepSprint if available.
- Legit traces with block-hitting, W-tapping and sprint-key holding, and fights on ice and next to walls.
