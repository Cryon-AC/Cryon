# Other anticheats: what they do, what we took (2026-11-17)

Sources: public docs and pages (Intave docs, Polar docs, Vulcan/Karhu/Verus/Spartan/Matrix resource pages), the GPL
source of Grim, and general knowledge of open-source bases (Kauri/Anticheat-base). Premium anticheats keep their
combat methods secret; where a page names no method, that is said. **Ideas only, never code**: Open-Karhu is a
decompiled leak with no license and was not read; Grim is GPL and only its ideas are used.

## Per anticheat

| Anticheat | What it does better or differently | Adopted here |
|---|---|---|
| Grim (GPL, open) | Full movement prediction for every version, Sprint/NoSlow packet rules, Inventory checks (actions with a window open), many BadPackets/post checks, transaction-based entity tracking | Already: transaction-based reach (ReachA/B), PredictionA, BadPacketsA-F, post (KillAuraA). **New: BadPacketsG (sprint while blocking), BadPacketsH (world actions with a window open)** |
| Intave (closed) | AttackRaytrace with the observer's entity position (claims 0.001 blocks), Timer that skips movement packets instead of only flagging, ClickSpeedLimiter, ClickPatterns ("unstable", not to ban on), a secret combat "Heuristics" engine run every 30-60 s, Physics cross-checking rotation and movement | Reach model is the same idea (transactions, ray to the hitbox). CPS cap (`mitigation.cps-cap`) is the ClickSpeedLimiter idea. Timer mitigation by skipping packets: not adopted (TimerA flags; setback exists) |
| Polar (closed, cloud/ML) | Hides all lag-abuse handling ("silently compensates"), mitigates combat (damage/range reduction) instead of banning, cloud checks with delayed bans; no method published | Mitigation over bans matches our `cancel-lagged-hits`/cancel-hits. Nothing technical to adopt (no method public) |
| Vulcan (closed) | Very many small checks (Aim A-Z style rotation statistics, AutoClicker statistics, BadPackets, Inventory), each a simple rule with a buffer | Inventory idea (H). Aim statistics: see KillAura below |
| Karhu (closed) | Strong aim/rotation statistics and AutoClicker statistics; leaked source exists but has no license | Nothing (no lawful source; statistics tested below) |
| Verus, Spartan, Matrix, AGC, Themis | Mostly classic rules (reach, timer balance, CPS + std-dev clickers); Matrix/AGC lean on rotation heuristics; Themis on movement for 1.17+ (not relevant) | Covered by existing checks |
| Kauri / Anticheat-base (open) | Statistics helpers: std-dev, kurtosis, skewness, outliers, distinct values, GCD of rotations | GCD: KillAuraD/KnockbackDisplaceC already. Click statistics tested, rejected (below) |

## Tested and rejected

**AutoClicker statistics (Kauri/Vulcan/Karhu style).** All 327 traces were reduced to click intervals in client ticks
(the 1.8.9 client handles clicks once per tick, so a tick is the true resolution). Over windows of 100 and 200
intervals: mean, std-dev, skewness, kurtosis, distinct values, outliers (>= 4 ticks), lag-1 autocorrelation and the
dispersion of 20-interval means (tempo drift). The 9 clicker traces AutoClickerB/D do not catch (Drip 003/004/007,
Vape Extra 003/004/006/007, Slinky jitter/butterfly 14) overlap human references (delta002, Charli, alfa, hotel) on
every feature: a steady human at 10-14 CPS also gives 2-3 distinct values, std-dev ~0.5 and no outliers. Lowest
human lag-1 autocorrelation -0.30, Slinky jitter -0.25 to -0.75. No rule with 0 legit failures; not built. The CPS
cap (17, opt-in) is the practical answer for these clickers.

**Aim statistics (Vulcan/Karhu Aim).** No KillAura trace turns the camera (Vape silent rotations), so no aim
statistic can be measured against a cheat. KillAuraD (GCD) stays the only rotation check until a rotating aura or
AimAssist trace with visible rotations exists.

## Still wanted (traces)

- Vape/Slinky NoSlow with sword block and sprint on (BadPacketsG).
- KillAura with inventory open, AutoArmor/InvManager during a fight (BadPacketsH).
- A KillAura/AimAssist that rotates the camera (aim statistics).
