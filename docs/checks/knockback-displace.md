# KnockbackDisplace: KnockbackDisplaceA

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
| The net turn over the two ticks is at most half of that | it came back (a fast turn onto the target does not) |
| The ray along the flicked yaw misses the target, another legitimate ray (the yaw after) hits | a vanilla client aims along the flicked yaw, so it could not have hit with it |

Ticks in which the server may have set the rotation (`S08`, respawn) or the camera was on another entity are skipped.
A Displace that sends its turned yaw as an extra `C05` inside the tick shows the same pattern (that packet counts as a
tick here). Every other evaluated hit on a player passes.

## Buffer

A failure adds `1 + min(1, (flick - margin) / 45)`, a passed hit removes `decay`. Defaults: threshold 2.5, decay 0.05,
margin 40 degrees. With cooldown 1000 ms and 10 hits/s about every 10th hit is displaced: two in a row confirm.

## Measured

`CorpusTest` and every trace in `/mnt/project-files/traces` (2026-10-24): **0 failures**.

| Traces | Judged hits | Largest returned flick | ... with the flicked ray missing |
|--------|-------------|------------------------|----------------------------------|
| 13 legit corpus traces (16-340 ms, Clumsy) | 4,459 | 37.7 deg | 37.7 deg (Clumsy Lag 150) |
| all corpus traces | 14,066 | 56.2 deg (ray hit) | 37.7 deg |
| velocity traces 2026-10-22 | 7,879 | 3.8 deg | 1.8 deg |

The one legit flick of 37.7 deg away and 44.6 deg back (net 6.9) is why `margin` is 40, not 30.

Synthetic (`KnockbackDisplaceChecksTest`, target 2 blocks ahead): angles 45, 60, 90 and 180 on every hit fail every
hit; 70 deg on every 4th hit is confirmed; vanilla aiming jitter, a fast 60 deg/tick turn onto the target and a 35 deg
flick pass.

## Known false-positive risks

- A legit flick of 40+ deg away and back within two ticks around a hit while the flicked ray misses (the closest seen
  is 37.7 deg, under 330 ms Clumsy lag). Single hits never confirm.

## Not detected

- Angles under `margin` (Slinky's minimum is 45).
- A displaced yaw whose ray still hits the target (very close targets with small angles); its knockback barely
  changes.

## Still needed

Slinky Knockback Displace traces per direction and angle, and Vape v4 Knockback Displace (settings to follow).
