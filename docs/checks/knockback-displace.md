# KnockbackDisplace: KnockbackDisplaceA, KnockbackDisplaceB

Code: `core/.../check/knockbackdisplace/KnockbackDisplaceChecks`; judged on the network thread from `AttackListener`
and `TickListener`.

## Idea

`EntityHuman.attack` pushes the target along the attacker's yaw for every knockback level (sprinting counts as one):
`-sin(yaw) * level * 0.5, 0.1, cos(yaw) * level * 0.5`. The server takes that yaw from the last flying packet before
the `C02`. Knockback Displace (Slinky: Right, Left, Random, Strafe, Strafe inverted; Cooldown 0-1000 ms; Angle
45-180) sends a yaw turned by the angle just before the hit and the real yaw after it, so the hit still lands where the
player looks while the target flies sideways.

The 1.8.9 client aims with that same server-side yaw (`rotationYawHead`, client reference T6); clients with a mouse
delay fix aim with the yaw sent at the end of the attack's tick. HitboxA accepts both, so a displaced yaw alone does
not fail it.

A hit **fails** when:

| Condition | Why |
|---|---|
| The yaw at the hit turned at least `margin` degrees away from the tick before **and** at least as far back in the hit's tick | a one-packet flick around the hit |
| The net turn over the two ticks is at most 3/4 of that | it came back (a fast turn onto the target does not) |
| The ray along the flicked yaw misses the target, another legitimate ray (the yaw after) hits | a vanilla client aims along the flicked yaw, so it could not have hit with it |

Ticks in which the server may have set the rotation (`S08`, respawn) or the camera was on another entity are skipped.
A Displace that sends its turned yaw as an extra `C05` inside the tick shows the same pattern (that packet counts as a
tick here). Every other evaluated hit on a player passes.

## KnockbackDisplaceB: a held flick

Vape v4 HitFlick (Angle 0-360, Flick delay 0-2000 ms, Randomize offset, Strafe invert, Blink) does not flick in the
hit's tick: it turns the yaw 2-3 ticks before the hit (with a sprint reset in between), holds it and returns in the
hit's tick. KnockbackDisplaceA compares with the tick before, which already has the turned yaw, so it never fired.

KnockbackDisplaceB walks back from the hit while the yaw stays within 20 deg of the hit's yaw (at most 5 ticks) and
takes the first yaw further back as the yaw before the flick. The three conditions above then apply unchanged. A
flick held 1 tick is KnockbackDisplaceA's, one held 2-5 ticks KnockbackDisplaceB's. Same buffer and defaults
(threshold 2.5, decay 0.05, margin 38).

## Buffer

A failure adds `1 + min(1, (flick - margin) / 45)`, a passed hit removes `decay`. Defaults: threshold 2.5, decay 0.05,
margin 38 degrees. With cooldown 1000 ms and 10 hits/s about every 10th hit is displaced: two in a row confirm.

## Measured

`CorpusTest` and every trace in `/mnt/project-files/traces` (2026-10-24): **0 failures**.

| Traces | Judged hits | Largest returned flick | ... with the flicked ray missing |
|--------|-------------|------------------------|----------------------------------|
| 13 legit corpus traces (16-340 ms, Clumsy) | 4,459 | 37.7 deg | 37.7 deg (Clumsy Lag 150) |
| all corpus traces | 14,066 | 56.2 deg (ray hit) | 37.7 deg |
| velocity traces 2026-10-22 | 7,879 | 3.8 deg | 1.8 deg |

The one legit flick of 37.7 deg away and 44.6 deg back (net 6.9) is why `margin` is 38 (strict default, 2026-10-25;
was 40). The same day the return share went from 1/2 to 3/4 and the longest hold from 10 to 5 ticks (see below): the legit
maximum stayed 37.7 deg over all 43 legit traces. An existing `config.yml` with margin 40 is migrated to 38.

Synthetic (`KnockbackDisplaceChecksTest`, target 2 blocks ahead): angles 45, 60, 90 and 180 on every hit fail every
hit; 70 deg on every 4th hit is confirmed; vanilla aiming jitter, a fast 60 deg/tick turn onto the target and a 35 deg
flick pass.

Vape v4 HitFlick (Bravo1, 2026-10-25, corpus), failures / confirmed:

| Trace | Hits | Largest flick | KnockbackDisplaceA | KnockbackDisplaceB |
|-------|-----:|--------------:|-------------------:|-------------------:|
| hitflick-vape-angle90 | 39 | 86.1 deg | 0 / 0 | 34 / 33 |
| hitflick-vape-angle90-delay200 | 38 | 88.0 deg | 0 / 0 | 37 / 36 |
| hitflick-vape-angle90-blink | 65 | 86.3 deg | 0 / 0 | 50 / 49 |
| hitflick-vape-angle180 | 43 | 177.2 deg | 0 / 0 | 28 / 27 |

KnockbackDisplaceB has 0 failures on every legit trace in the corpus and in `/mnt/project-files/traces`.

## Legit hitflick (2026-10-26)

A legit player can do the same by hand: look away, then snap onto the target and click within one tick. The 1.8.9
client picks the target from the crosshair of the current frame, while the server knocks back along the yaw of the last
flying packet. delta002 doing this on purpose (`legit-hitflick-delta002`, 15 judged hits) failed KnockbackDisplaceB 4
times with the yaw held away 6, 8, 6 and 6 ticks (55-89 deg). Vape holds 2-5 ticks (2-3 almost always, 5 at most in
159 failed hits), so the longest hold is now 5 ticks: 0 failures on that trace, the Vape traces unchanged.

## Log only by default (2026-10-30)

The owner reports that a legit hitflick done by hand flags every time on the server, and that no other anticheat flags it.
None of the legit traces we have reproduce that (0 failures on all of them, delta002's hitflick included), so the
false flags come from play we have not recorded. Until they are told apart, both checks are log only by default:
`alerts: false`, `mitigate: false`, `ban-vl: 0`. Failures still go to `violations.log` and `/ac lookup`. An existing
`config.yml` with the old `alerts: true`, `mitigate: true` and `ban-vl: 20` is migrated.

## Known false-positive risks

- A legit flick of 40+ deg away and back within two ticks around a hit while the flicked ray misses (the closest seen
  is 37.7 deg, under 330 ms Clumsy lag). Single hits never confirm.

## Not detected

- Angles under `margin` (Slinky's minimum is 45; Vape Angle under ~40 or near 360).
- A flick held more than 5 ticks before the hit.
- A legit hitflick that looks away only 2-5 ticks before snapping back onto the target by 38+ deg and clicking in
  the same tick (delta002 held 6-8 ticks).
- A displaced yaw whose ray still hits the target (very close targets with small angles); its knockback barely
  changes.

## Still needed

Slinky Knockback Displace traces per direction and angle; Vape HitFlick with Randomize offset, Strafe invert and
Angle 270.
