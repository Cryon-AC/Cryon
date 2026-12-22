# KnockbackDisplace: KnockbackDisplaceB, KnockbackDisplaceC

Some checks named in the measurements below are gone since 2026-12-22: [removed.md](removed.md).

**A and B off by default (2026-11-17), C on again from 2026-12-19.** the owner: KnockbackDisplace stays off until it
works properly live. A and B have `enabled: false`; an existing `config.yml` was switched off once
(`migrations.knockback-displace-off`), after which an owner can turn one on again. C cannot fail a legit hitflick (see
"C on again" below): its old `enabled: false` is a retired default, so it follows the new one. `CorpusTest` still
measures all three.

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

## KnockbackDisplaceC: a flick no mouse made (2026-11-16)

### Can a displace be told from a legit hitflick at all?

Not from the yaws alone. With a mouse delay fix (Lunar, Badlion, Feather and most PvP mods) a legit hitflick sends
exactly what HitFlick sends: yaw away for some ticks, `C02` with that yaw, the real yaw in the hit's tick. Hold length,
angle and how often it happens differ only statistically, which is why A and B are log only. That is the false flag
The owner sees on the server.

What a hand cannot do is turn by anything but whole mouse steps. Every frame the 1.8.9 client adds
`0.15 * (float) (counts * f1)` (`f1 = f^3 * 8`, `f = sensitivity * 0.6 + 0.2`) to the float yaw and pitch, so every turn
between two flying packets is a whole number of steps, up to float rounding. HitFlick adds its angle (88-90, 177 deg)
to the real yaw, so the jump away and/or the jump back are not whole steps:

| Traces | Turns of 20+ deg in one tick | Off the steps (residual > 0.0015 deg) | Largest residual |
|--------|----------------------------:|--------------------------------------:|-----------------:|
| 14 legit traces (corpus `legit/`, suspects, velocity legit, keepsprint legit) | 1,300+ | 0 | 0.0015 deg at yaw 4,600 (float rounding, 3 ulps) |
| Vape HitFlick angle 90 / delay200 / blink / 180 | 527 | 363 | 0.021 deg (half a step) |

Bypass: a client that rounds its angle to the player's mouse step ("GCD fix") passes C. Then only A/B's statistics
are left.

### Rule

The mouse step comes from calm pitch changes (no attack in the 10 ticks before) as for KillAuraD (`MouseStep`), then
refined by least squares over every sample since the last sensitivity change (16+ samples needed). A hit **fails** when:

| Condition | Why |
|---|---|
| A returned flick of at least `margin` deg as in A/B, held up to 10 ticks, the flicked ray missing | the displace pattern |
| The jump away or the jump back (each one tick) is not whole steps: residual above `max(0.001, 16 ulps of the yaw) + turn/step * (3 * fit RMS + the rounding of the calm turns)` | no mouse made it |
| Every turn under 15 deg in the 10 ticks before the jump away was whole steps | a cinematic camera, OptiFine zoom or aim assist is off the steps on small turns too |

Tolerances that reach a quarter step (very large yaw values, the estimate still poor) are not judged. Buffer as A/B,
defaults threshold 2.5, decay 0.05, margin 15. Alerts on, mitigate on, ban-vl 0 (new check).

### Measured

| Trace | Hits | KnockbackDisplaceB | KnockbackDisplaceC |
|-------|-----:|-------------------:|-------------------:|
| hitflick-vape-angle90 | 39 | 34 / 33 | 29 / 28 |
| hitflick-vape-angle90-delay200 | 38 | 37 / 36 | 36 / 35 |
| hitflick-vape-angle90-blink | 65 | 51 / 50 | 16 / 15 |
| hitflick-vape-angle180 | 43 | 29 / 28 | 25 / 24 |

0 failures on every other trace in the corpus and `/mnt/project-files/traces` (132 traces, legit hitflick delta002
and 200-340 ms Clumsy lag included). Synthetic (`KnockbackDisplaceChecksTest`, 50 % sensitivity): 88 deg added and
held 2 ticks fails all 30 hits; the same flick made with the mouse fails B but passes C; a smoothed camera disarms C.

### C on again (2026-12-19)

The false flags on the server came from legit hitflicks, which only A and B judge. A hand turns by whole mouse steps:
on all 178 traces (corpus + archive, ping up to 340 ms, loss) the float of every turn lies within 14 ulps of one
frame of whole steps (`RotationFloatStatsTest`), under C's tolerance (16 ulps plus the fit error, at least 0.001 deg).
The simulator (251 traces and patterns, 62 legit) has C flags only on the four Vape HitFlick traces. Alerts on,
mitigate on, ban-vl 0. A HitFlick with GCD fix still passes C.

### The learnt step's own rounding (2026-12-22)

Simulated hands at a sensitivity under about 50 % failed C on 1.8.9, 1.12.2 and 1.20.5+ (18 of 6,000 on 1.21.1 at one
frame per tick, 405 at seven). Slow calm turns of the same few counts all round the same way, so the learnt step was off
by more than its scatter showed, and a flick there is a thousand counts and more. The step's error now includes the most
the calm turns' rounding can have moved it (half an ulp per count, up to 50 frames a tick). 15 runs of 6,000 hands (five
releases at 1, 7 and 30 frames per tick, any sensitivity, yaws up to 5,400): 0 failures. The four Vape HitFlick traces
keep their flags.

### Known false-positive risks

- A sensitivity change right before a flick (the step is re-estimated after 24 calm samples).
- A client mod that turns the camera by fractions of a step only during a flick (none known).

## Known false-positive risks (A, B)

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

## 1.9+ clients (2026-12-22)

The server knocks back with the yaw of the last flying packet before the attack, for every client. Up to 1.10 the client
aims with that yaw too (the head yaw, MC-67665), so A-C judge 1.9-1.10 as 1.8.9. From 1.11 it aims with the yaw it sends
after the attack (`Protocols.picksWithHeadYaw`): a hand that looks away for a tick and snaps back to hit sends exactly a
displacing client's yaws, so A and B do not judge 1.11+, and C judges the added angle without the flicked ray, once the
attack's tick is proven to be the one that sent the yaw after it (`tickGap` 0). 1.13-1.20.4 round on every cursor event,
and with one count per event always the same way, so C allows half an ulp for each event a mouse can have sent since the
packet before the previous one (8 per millisecond, an 8000 Hz mouse). Without that allowance more than half of 6,000
simulated hands failed. Holds count the most ticks they may span (an idle 1.9-1.21.1 tick sends nothing), and
ViaVersion's idle packet is no tick. Only flags. `KnockbackDisplaceChecksTest`: 1.9, 1.11.2 and 1.12.2: an added angle
fails C 30 of 30, a hand's hitflick and a smoothed camera 0. Ten releases from 1.8.9 to 1.21.1 with their own mouse
arithmetic, 1-40 counts per event, six sensitivities, stalled frames: a hand's flick 0 failures, 90-98 % of the added
angles fail (sensitivity 35 % and up, yaw within a turn). A fails a look-away-and-back on 1.8.9 and 1.9, not on 1.11.2,
1.12.2 or 1.16.5; a 6-tick hold in 3 packets is not B.
