# PacketOrderA, PacketOrderB

What one 1.8.9 client tick can hold. Exact rules from `Minecraft.runTick`, judged at each tick-ending flying packet.
Code: `core/.../check/packetorder/PacketOrderChecks.java`; unit tests `PacketOrderChecksTest`. Alerts and
`violations.log` only (ban-vl 0, no mitigation). Ideas from Grim's `MultiActionsF` and `NoSwingBreak` (see
`CREDITS.md`).

| Check | Fails when | Targets |
|---|---|---|
| PacketOrderA | one tick names two different things the crosshair can point at: an entity (attack, `C02` right click) and a block (`C07` START/FINISH, `C08` with a position), or two different entities across attack and right click, or two different blocks across dig and block click | multi-aura, aura + Scaffold/Nuker/ChestAura in the same tick, AutoBlock that clicks a block while hitting |
| PacketOrderB | a `C07` START or FINISH in a tick without a `C0A` arm swing | packet Nuker/FastBreak/GhostHand that send digs without the click |

## Rules

**A.** `runTick` picks the crosshair target once (`objectMouseOver`) and every click of the tick uses that pick:
`clickMouse` attacks the picked entity or digs the picked block, `rightClickMouse` sends `C02` INTERACT(_AT) for the
picked entity or `C08` with the picked block's position, and the held button (`sendClickBlockToController`) digs the
picked block. Nothing re-picks inside a tick. Legit combinations that stay one target: attack and right click on the
same player (blockhit), dig and block click on the same block (instant break leaves a stale pick), block click and
`C08` use item (face 255, no target), ABORT naming the old block (not counted). Same-kind pairs are left to their own
checks: two attacks KillAuraB, two digs NukerA, two block clicks FastPlaceB. Without a `digTarget`/`placeTarget`
record (older traces) only entity-vs-block is judged.

**B.** `clickMouse` swings (`EntityPlayerSP.swingItem` always sends `C0A`) before `clickBlock` sends START; the held
button sends START (new block) or FINISH from `onPlayerDamageBlock`, which returns true, and `runTick` swings right
after. So every START/FINISH tick holds a swing, before or after it. Adventure mode without `CanDestroy` and
spectators send no START at all. ABORT and RELEASE are not judged.

Not judged: ticks where the camera may have been another entity (no flying packets then) and ticks where spectator
mode is possible. A failure weighs 2, a judged tick removes 0.05, threshold 3.5: the second failure within ~30 judged
ticks is confirmed.

## Measured (2026-12-04)

| Set | A judged ticks | A failures | B judged ticks | B failures |
|---|---|---|---|---|
| Corpus (`CorpusTest`, 120 traces) | 44,206 | 0 | 2,960 | 0 |
| `/mnt/project-files/traces` (175 traces, `PacketOrderStatsTest`) | 26,738 | 0 | 1,910 | 0 |

No trace holds a cheat that does either, so the cheat side is unit tests only.

## Known false positives and risks

None in the traces. Risks: a client mod that clicks outside `runTick` (none known for 1.8.9); a lossy uplink cannot
cause either, since TCP keeps the order and a tick's packets stay between its two flying packets. Wanted: Nuker and
FastBreak (packet mode) traces, and an aura + Scaffold trace (Vape/Slinky).

## Researched and dropped (2026-12-04)

- **Attack position in the tick** (`AttackTimingStatsTest`): time from an attack to its tick's flying packet. Vanilla
  is mostly 0-7 ms (median 0-0.1 ms); Vape KeepSprint traces show medians of 3-7 ms, but legit players under jitter
  reach the same, so it cannot be judged without false positives.
- **Aim reaction lag** (cross-correlation of yaw turns with the target's own angular motion, lags 0-8 ticks): legit
  players peak anywhere from lag 1 to 6 and so do the aim traces; no separation.
