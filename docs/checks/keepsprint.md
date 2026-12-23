# KeepSprint: KeepSprintA and KeepSprintB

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
to 1.0 does (the detail line names it: "kept x0.94"), and the previous move itself followed from the one before it
(see KeepSprintB: a move that did not says a block, a push or the packets are off there). It **passes** when 0.6 explains it and 1.0 does not. Everything
else is unclear and not counted. A hit that fits both a kept and a lost factor (but not 0.6) is unclear for both checks.
A hit counts as sprinting when the client's sprint state after the previous tick's
`C0B`s was on (the client sends `C0B` after its clicks).

## KeepSprintB: losing more than vanilla

Slinky's "Retained speed" below 60 % slows the attacker more than vanilla (it helps keep distance in combos). KeepSprintB
is the mirror of A on the same hits and the same move model: a hit **fails** when no vanilla factor explains the move,
some factor from 0 to 0.58 does and no kept factor (0.62-1.0) does; it **passes** when 0.6 explains it and 0 does not.

A lower factor is also what a block looks like, so B adds two guards on top of A's:
- the previous move must itself follow from the one before (friction, input, 0.6 per hit): a wall that cut it also
  zeroed that axis' motion, which looks like a lost factor in the next move;
- no partial stop on one axis may explain the move (one axis follows 0.6, the other moved between 0 and its vanilla
  displacement: a wall corner).

An echo of the server's sprint flag can only leave a hit unslowed, never slowed more, so B also judges hits in echo
windows. Same buffer and defaults as A (threshold 2.5, decay 0.25, margin 0 since 2026-12-20; the old 0.02 hid factors
above about x0.4).

## The sprint echo (why some hits are skipped)

The server sends the player's own entity flags back to it (`S1C`, `sendToTrackingAndSelf`) whenever they change, and
the client takes the server's sprint flag. The server stops the sprint itself on a damaging sprint hit, so the echo of
that hit, or of the next sneak, block or item switch, can say "not sprinting". A client holding the sprint key starts
sprinting again in the same tick after its click and sends nothing, but a hit in the first tick after such an echo is
unslowed. Measured on the corpus: of 454 legit sprinting hits that fell inside such a window, 73 (16 %) were unslowed.

So a hit is skipped while an echo may have been processed right before its tick. The plugin reports every own flag byte
it sends (`serverSelfFlags`, since 2026-12-19) between two transactions, so since 2026-12-22 that is exactly the tick that
answered the transaction before a sprint-off echo and not yet the one after it (`SprintEchoes`). Simulated
KeepSprint x1.00 at 30 ms jitter: 279 of 392 hits judged instead of 78, and hits on two players in turn at 10 CPS are
judged like hits on one (400+ of 600); legit with the echo applied by the client, one and two targets, 4 networks, 320
runs of 60 s: 0 failures.

Since 2026-12-23 1.9+ clients are judged by the reports too. The guess below also missed a real one there: the live
test's busy server wrote the echo of a hit four transactions after it (1.12.2, 300 ms), and the next hit, unslowed,
counted as KeepSprint (#467).

Traces from before the reports keep the guess: from the client's answer to the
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
- (Not excluded: players and mobs close by. The 1.8.9 client never pushes its own player away from them,
  `collideWithNearbyEntities` runs only on the server, so close combat is judged since 2026-11-19.)
- Previous move times friction under 0.1 blocks (not enough motion to tell 0.6 from 1.0).
- Attacks after a `C0B` in the same tick (KillAuraA's order) or on players not yet shown on the client.
- Death: from the transaction before `S19` status 3 / `S06` health 0 until one after the respawn (input blocked,
  motion set by `EntityPlayer.onDeath`).

The ground acceleration follows the movement speed attribute the server sent (`S20`, `SpeedFollower`, since 2026-12-22).
Only while that is not known (a trace started mid-session) are Speed levels learned from plain ground moves without hits
(up to Speed V, forgotten after 60 s without need).

## Buffer

Per judged hit: a failure adds `1 + min(1, kept blocks / 0.1)`, a pass removes `decay`. Defaults: threshold 2.5, decay
0.25, margin 0 blocks for A (2026-10-25, was 0.02) and for B (2026-12-20, was 0.02: the margin audit found the
strictest clean value at 0 on every legit/pending trace; the only trace 0.02 kept clean was Slinky Retained 50,
`keepsprint-slinky-trace4`, a cheat labelled pending; vanilla slows by exactly 0.6, `EntityPlayer.attackTargetEntityWithCurrentItem`). The only tolerance left in A is the position
rounding (`EPSILON` 0.002 plus the radius of omitted positions). Margin 0 with the free-previous-move guard catches
Vape x0.65 on 41 of 48 judged hits and fails nothing on the corpus; margin 0.02 hid factors below about x0.75, 0.005
caught x0.65 on 25 of 32.

## Measured

`CorpusTest`, every corpus trace, as if in open air on a plain floor (traces carry no blocks): **0 failures**.

| Traces | Sprinting hits | Judged (passed) | Failed |
|--------|----------------|-----------------|--------|
| 12 legit + Slinky Trace6 (16-340 ms, Clumsy lag and drop) | 2,141 | 881 | 0 |
| Cheat/pending traces of other checks + Vape x0.6 control | 5,289 | 1,506 | 0 |

(Measured with margin 0 and the free-move guard.)

Vape v4 KeepSprint traces (2026-10-25, ~15 ms, Reset sprint ON unless named). The best-fitting factor per judged hit
gives the setting back exactly (median of hits whose fitting range is at most 0.2 wide); legit traces all give x0.60.

| Trace | Retain factor | Measured | Sprinting hits | Judged | Failed | Confirmed |
|-------|---------------|----------|----------------|--------|--------|-----------|
| 1 | 1.0 | x1.00 | 32 | 24 | 24 | 23 |
| 2 | 0.8 | x0.80 | 68 | 38 | 36 | 34 |
| 3 | 0.7 | x0.70 | 148 | 79 | 68 | 66 |
| 4 | 0.65 | x0.66 | 89 | 48 | 41 | 39 |
| 5 (control) | 0.6 | x0.60 | 54 | 31 | 0 | 0 |
| 6 | 1.0, Reset sprint OFF | x1.00 | 36 | 31 | 25 | 24 |
| 7 | 0.7, Reset sprint OFF | x0.70 | 51 | 47 | 46 | 44 |

The rest of the sprinting hits are not judged (echo windows, too little motion, jumps that are not clean, pushes).
Reset sprint OFF left no mark: two hits in one tick would show it (both slow and knock back), but neither OFF trace has
one. Vape's two-hit ticks with ON (Trace3 and 4) slow once, like vanilla.

Slinky KeepSprint traces (2026-10-24, ~15 ms, run as above; settings confirmed by the owner):

| Trace | Setting | Sprinting hits | Judged | Failed | Confirmed |
|-------|-----------------|----------------|--------|--------|-----------|
| 1 (corpus) | Chance 100, Retained 100, Allow reducing NO | 120 | 81 | 81 | 80 |
| 2 (corpus) | Allow reducing YES | 106 | 70 | 56 | 55 |
| 3 (corpus) | Chance 50 | 85 | 27 | 19 | 18 |
| 4 (corpus, pending) | Retained 50 | 191 | 22 | 0 | 0 |
| 5 (corpus, cheat) | Retained 0 | 178 | 7 | 0 | 0 |
| 6 (corpus, legit) | legit, sprint key held | 154 | 72 | 0 | 0 |

Retained 50 and 0 slow the player as much as vanilla or more (factor at or below 0.6), so they give A no speed to
detect. KeepSprintB on the same run:

| Traces | Judged | Passed | Failed | Confirmed |
|--------|--------|--------|--------|-----------|
| 12 legit + Trace6 | 1,625 | 1,625 | 0 | 0 |
| Trace4 (Retained 50) | 139 | 139 | 0 | 0 |
| Trace5 (Retained 0) | 28 | 24 | 4 (all x0.10) | 3 |

Retained 50 (x0.5) is within the margin of x0.6. Retained 0 fails at a steady x0.10, but only on 4 of 28 judged hits:
most of its hits move like vanilla, so Slinky seems not to apply it on every hit. Before the two block guards the
legit traces had 5 B failures at x0.16-0.24, all next to a cut axis or a direction change (offline every move counts as
open air; live `clear` would also have caught them). Synthetic (`KeepSprintChecksTest`, flat ground, chasing and hitting with
sprint jumps, key-held sprint and W-tapping, 4 networks up to 150 ms + 250 ms jitter, 20 seeds x 60 s each): legit
**0 failures**. KeepSprint clients over 60 s, 40 ms + 30 ms jitter:

| Chance | Kept factor | Judged | Failed | Confirmed |
|--------|-------------|--------|--------|-----------|
| 100 % | x1.00 | 103 | 103 | 102 |
| 100 % | x0.80 | 80 | 80 | 78 |
| 50 % | x1.00 | 50-99 | 24-58 | 23-57 |
| 30 % | x1.00 | 54-93 | 16-36 | 15-35 |
| 100 % | x0.70 | 7 | 6 | 4 |

KeepSprintB, same runs (KeepSprintA confirms none of them):

| Chance | Kept factor | Judged | Failed | Confirmed |
|--------|-------------|--------|--------|-----------|
| 100 % | x0.00 | 33-39 | 33-39 | 32-38 |
| 100 % | x0.20 | 28-38 | 26-34 | 25-33 |
| 100 % | x0.40 | 27-35 | 2-8 | 0-6 |
| 50 % | x0.00 | 75-105 | 20-32 | 19-30 |

The simulator is written from the same facts, so this proves consistency, not real-world accuracy.

### Against PredictionA (2026-12-23)

PredictionA now holds a tick with a hit to the same rule (`input-rules.md`): one of the tick's sprinting hits has to have
slowed the client. The traces above hold no blocks, so there almost none of their ticks can be judged. On a flat floor
as high as the one the player last stood on (`./gradlew :replay:consolidation`, `flat.tsv`; wrong at walls and steps) most
can. Failed ticks with a hit, and the others, which show how well the floor fits:

| Trace | Ticks with a hit failed | Other ticks failed | KeepSprintA / B |
|---|---|---|---|
| Vape retain 0.65, live | 40 of 54 | 2 of 727 | 20 |
| Vape retain 0.65, reset off | 93 of 111 | 12 of 689 | 76 |
| Vape retain 0.7, reset off | 80 of 94 | 0 of 450 | 73 |
| Vape retain 1.0, reset off | 32 of 49 | 0 of 396 | 31 |
| Slinky 4 (not flagged before) | 231 of 280 | 9 of 500 | 0 / 1 |
| Slinky 5 | 181 of 235 | 14 of 323 | 0 / 5 |
| Slinky 6, legit | 6 of 239 | 11 of 307 | 0 |

The other KeepSprint traces were played on uneven ground (other ticks fail as well) and fail 58 to 91 % of their hits.
On a server the blocks are known, so PredictionA needs no flat floor there.

## 1.9+ clients (from 2026-12-22)

A 1.9+ client slows x0.6 and ends its sprint on a sprint hit on a player only when its attack charge was above 0.9
(`Player.attack`; facts in `docs/CLIENT-1.9.md`, "The attack charge"). `AttackCharge` follows the charge from the packets
and marks each attack `FULL`, `LOW` or `UNKNOWN`; a tick is judged only when its first attack was `FULL` (an attack on a
mob or an entity only the client has resets the charge, so a player hit after it is not judged). From 1.21 a later hit
in the same tick never slows (no enchantment counts on the client), before 1.21 it may with Knockback, which the
factors already allow. The rest is the 1.8 model with the release's motion cutoff (0.003, by length from 1.21.5) and
sneak rule (held back at edges in the air from 1.16.2). Only through this server's ViaVersion (the attack speed it
gives is read at startup); flags only (`CheckService.viaFlagOnly`).

**Ticks without a packet** (since 2026-12-23). Up to 1.18.1 a client leaves out a position less than 0.03 from the last
one. A hit's 0.6 and the back key together can leave that little, so the next move the server sees is two ticks': seen
in the live test (1.16.5, an S-tap with the hit: 0.018 unseen, then 0.108), where KeepSprintB read it as a motion lost
at the hit. A tick is therefore not judged where the client may have run one more on the ground without a packet
(`PlayerContext.tickGap`) and its move is no longer than one from that near standstill. A chasing hit moves farther.

Measured (`ModernKeepSprintTest`: a 1.9+ client with the decompiled charge, ViaVersion's own `S20` processed as late as
possible, hotbar switches between two swords, an axe and an empty hand, misses, two clicks in a tick, S-taps from the
hit on, ticks without a packet, `C02` before `C0A`, the server's durability `S2F` after each hit and its sprint echo up
to 5 transactions late; 1.9, 1.16.2, 1.21, 1.21.5 and 1.21.11):

| Client | Speed | Judged | Failed | Confirmed |
|---|---|---|---|---|
| Legit, 4 networks (10+0 to 150+250 ms), 6 seeds, key held / W-tap, 60 s each | 20 or 15.9 | 4,137-4,697 per release (of 9,500 charged and 623 uncharged sprint hits) | 0 | 0 |
| Legit, same runs | none (4) | 1,522-1,717 per release (of 2,423 charged and 10,206 uncharged) | 0 | 0 |
| KeepSprint 100 % x1.00 | 20 | 131-132 | 131-132 | 130-131 |
| KeepSprint 100 % x0.80 | 20 | 100-102 | 92-94 | 90-92 |
| KeepSprint 50 % x1.00 | 20 | 91-119 | 40-50 | 39-47 |
| KeepSprint 100 % x1.00, 120 s | none (4) | 67-68 | 67-68 | 66-67 |

Before, with the guess, 46 hits of the 100 % x1.00 client were judged. Without either rule of 2026-12-23 the legit runs
fail.

**Hits made to look uncharged** (`spoofedChargesAreConfirmed`, 100 % x1.00, speed 20, 60 s). In one client tick nothing
but a drop swings before an attack, no item is used and no dig aborted before it, and a stack that changes in the
attack's tick resets the charge only at the tick's end (`AttackCharge`, "What a span of one tick proves"). So such a packet
in front of a hit resets nothing, and the hit is judged as the client's own charge would be:

| Added to every hit | Confirmed |
|---|---|
| an arm swing, an aborted dig, the packets 40 ms late, or an axe "used" every tick | 124 and more |
| an arm swing and 40 ms late | 38 (1.9, 1.16.2), 83 and more (1.21+) |
| another hotbar slot (a new item does reset the charge) | 303 and more by AutoToolB (`autotool.md`) |

KeepSprintB confirms x0.00 in each release; KeepSprintA confirms no stronger slowdown. With the charge ignored the same
legit runs fail (the uncharged sprint hits do not slow), so the test needs the model.

Real trace: `via/reach-via-foxtrotplayer` (a 1.21.9+ reach client through ViaVersion, recorded before records 78 and 79:
judged with the speed-4 rule and an unknown hotbar): 528 attacks, 74 `FULL`, 2 `LOW`, 452 `UNKNOWN`; 6 sprint hits
judged, all kept x1.00 of the motion (moved 0.35-0.39 blocks; slowed, the previous motion leaves 0.10-0.13 plus the
input): KeepSprintA confirmed from the
second (`ViaTraceTest`). Whether its reach sends attacks without the client's attack code or it has a KeepSprint module
is not known; a vanilla client slows on each of them. No legit 1.9+ PvP trace yet (wish list N1-N6).

## Known false-positive risks

- Server-side flag echoes from causes the plugin cannot see (being set on fire, invisibility from another plugin):
  their echo can stop a key-held sprint unseen. Rare; the buffer absorbs single hits.
- Movement changes not modelled (soul sand is caught by `clear`, and by `soulSandUnder` where it slows a 1.15+ client
  from up to half a block below the feet, but custom movement plugins are not).
- Requires more testing next to walls: offline every move counts as open air. KeepSprintB is the more exposed of the two
  (a block always slows, never speeds up).

## Still needed

- Legit 1.9+ PvP traces through ViaVersion (1.21.x and 1.12.2/1.16.5), sprint key held and W-tap, with this build
  (records 78 and 79).

- Vape Reset sprint OFF with two hits in one tick (high CPS), and a Drip KeepSprint.
- Slinky Retained 0-30 % in a longer fight, and legit fights along walls and in corners (for KeepSprintB).
- Legit traces with block-hitting, W-tapping and sprint-key holding, and fights on ice and next to walls.
