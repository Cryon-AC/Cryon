# Other anticheats: what they do, what we took (2026-11-17, updated 2026-12-31)

Sources: public docs and pages (Intave docs, Polar docs, Vulcan/Karhu/Verus/Spartan/Matrix resource pages), the GPL
source of Grim, and general knowledge of open-source bases (Kauri/Anticheat-base). Premium anticheats keep their
combat methods secret; where a page names no method, that is said.

**Code rule (since 2026-11-22, replaces "ideas only, never code").** Code from GPL-compatible anticheats (Grim,
Updated-NoCheatPlus, Hawk: all GPL-3.0) may be copied as a base and improved: stricter, faster or more exact for
1.8.9. Check the project's `LICENSE` first. Files with copied code keep only the original one-line copyright notice;
what was taken and what was changed is written in [`CREDITS.md`](../../CREDITS.md), nowhere else. Never copy from
closed or unlicensed code: Open-Karhu is a decompiled leak with no license and was not read. Copied so far: Grim's two
OptiFine Fast Math tables (`FastMath`, `ModernFastMath`).

## Per anticheat

| Anticheat | What it does better or differently | Adopted here |
|---|---|---|
| Grim (GPL, open) | Full movement prediction for every version, Sprint/NoSlow packet rules, Inventory checks (actions with a window open), many BadPackets/post checks, transaction-based entity tracking | Transaction-based reach (ReachA/B), PredictionA, BadPacketsA-K, post (BadPacketsK), PacketOrderA/B, AutoBlockA/B, BadPacketsG (sprint while blocking), BadPacketsH (world actions with a window open). Code copied: the Fast Math tables. Candidates for more code: see below |
| Intave (closed) | AttackRaytrace with the observer's entity position (claims 0.001 blocks), Timer that skips movement packets instead of only flagging, ClickSpeedLimiter, ClickPatterns ("unstable", not to ban on), a secret combat "Heuristics" engine run every 30-60 s, Physics cross-checking rotation and movement | Reach model is the same idea (transactions, ray to the hitbox). CPS cap (`mitigation.cps-cap`) is the ClickSpeedLimiter idea. Timer mitigation by skipping packets: adopted 2026-11-18 (`mitigation.timer-drop`, on by default) |
| Polar (closed, cloud/ML) | Hides all lag-abuse handling ("silently compensates"), mitigates combat (damage/range reduction) instead of banning, cloud checks with delayed bans; no method published | Mitigation over bans matches our `cancel-lagged-hits`/cancel-hits. Nothing technical to adopt (no method public) |
| TotemGuard (GPL, open) | Everything a 1.21 client cannot do around a screen, by its tick ends; how fast and how evenly a totem is replaced; names of mods from an anvil | The screen rules in BadPacketsH, PacketOrderD, InventoryWalk and Refill, ClientJ (`CREDITS.md`). Totems: AutoTotemA weighs the same times in the client's own ticks, AutoTotemB and C use look-alikes instead, which no delay hides from |
| RedoxGuard (MIT, open) | One check each for crystals, anchors and totems: fewer than 50-300 ms between two actions, less half the ping, three times in a row | Nothing: CrystalAuraA, AnchorAuraA and AutoTotemA judge the same steps in client ticks, which no lag shortens |
| LinoAC (MIT, open) | Many statistics of swings and turns | Not used as a source: its documentation calls it a reconstruction of a closed anticheat |
| Vulcan (closed) | Very many small checks (Aim A-Z style rotation statistics, AutoClicker statistics, BadPackets, Inventory), each a simple rule with a buffer | Inventory idea (BadPacketsH). Aim statistics: AimA-J (`docs/checks/aim.md`) |
| Karhu (closed) | Strong aim/rotation statistics and AutoClicker statistics; leaked source exists but has no license | Nothing (no lawful source; statistics tested below) |
| Verus, Spartan, Matrix, AGC, Themis | Mostly classic rules (reach, timer balance, CPS + std-dev clickers); Matrix/AGC lean on rotation heuristics; Themis on movement for 1.17+ (not relevant) | Covered by existing checks |
| Kauri / Anticheat-base (open) | Statistics helpers: std-dev, kurtosis, skewness, outliers, distinct values, GCD of rotations | GCD: KillAuraD/KnockbackDisplaceC. Click statistics: reduced to what separates at tick resolution (AutoClickerD-H, `docs/checks/autoclicker.md`) |

## Tested and rejected (2026-11-17; later work in the check docs)

**AutoClicker statistics (Kauri/Vulcan/Karhu style).** All 327 traces were reduced to click intervals in client ticks
(the 1.8.9 client handles clicks once per tick, so a tick is the true resolution). Over windows of 100 and 200
intervals: mean, std-dev, skewness, kurtosis, distinct values, outliers (>= 4 ticks), lag-1 autocorrelation and the
dispersion of 20-interval means (tempo drift). The 9 clicker traces AutoClickerB/D do not catch (autoclicker-cheat-06/-07/-09,
autoclicker-cheat-17/-18/-20/-21, autoclicker-cheat-13 to -15) overlap human references (delta002, Charli, alfa, hotel) on
every feature: a steady human at 10-14 CPS also gives 2-3 distinct values, std-dev ~0.5 and no outliers. Lowest
human lag-1 autocorrelation -0.30, clickers -0.25 to -0.75. No rule with 0 legit failures; not built. The CPS
cap (17, opt-in) is the practical answer for these clickers. Since then AutoClickerD-H judge what does separate (one-tick
gap share, outlier count, fixed-delay variance, fixed bounds), and AutoClickerF judges near-tight windows over many
sessions.

**Aim statistics (Vulcan/Karhu Aim).** On 2026-11-17 no KillAura trace turned the camera (silent rotations), so no
aim statistic could be measured against a cheat. AimA-J were built from 2026-11-22 on, with limits just above the
human maximum in the corpus; AimAssist traces since then calibrate F-J (`docs/checks/aim.md`).

## Grim code that could replace our own approximations (2026-12-16)

Read against Grim `main` (a5e8a5d, 2026-12-16). Our 1.8.9 movement model is already more exact than Grim's for 1.8
(1.8.9-only floats, every trig table, `ySize`, 1.8 block boxes), so the gaps are not in the physics but in what we
leave unjudged. Each row names where we skip or approximate today and the Grim code that handles it.

| Our approximation today | Grim code | What copying would give | Fit for 1.8.9 |
|---|---|---|---|
| Blocks not settled on the client are unknown for up to 3 s (`BlockSync`); PredictionA, WallA, InteractA and Phase read the server's world on the main thread; chunks the client has not received use the server's blocks (`prediction.md`, "Known risks") | `utils/latency/CompensatedWorld` + `LatencyUtils` (843 + 89 lines): the client's world built from chunk and block packets, every change applied when its transaction is answered | Base for B1 in the improvement list (own client world per player, off the main thread). Removes most unknown-block windows, which a cheat can keep open on purpose | Good: drop the 1.13+ block-state and height code, keep the 1.8 chunk format (PacketEvents decodes it) |
| Piston pushes are not judged; every cell a piston move touches is unknown until 3 ticks after the answer (`prediction.md`, "Not judged") | `utils/data/PistonData`, `nmsutil/PistonPushReaction`, `movable/PistonStructure` and the piston bounds in `UncertaintyHandler` | Judge the push ticks with a bound instead of skipping them | Medium: 1.8 pushes are 0.25 per tick along the facing (no slime launch); take the structure and the bound, not the 1.9+ entity push |
| A tick whose move may touch a boat or minecart is not judged (their collision boxes) | `utils/latency/CompensatedEntities` + `utils/data/packetentity` (object entities tracked by transaction, with their boxes) | Track `S0E` objects like players and mobs, and collide with their boxes in the prediction | Good for the tracking; we already track players and `S0F` mobs, so this extends `TrackedPlayer` |
| Riding is not judged (horses, boats, pigs) | `predictionengine/movementtick/MovementTickerHorse`, `PredictionEngineBoat` | A vehicle prediction | Research first: Grim's vehicle physics follow modern versions; check each against the 1.8.9 client's own vehicle code before copying |

Not candidates: entity pushing between players (`MovementTicker` already skips it for clients older than 1.9, as
1.8.9 does), Grim's 0.03 handling (`PointThreeEstimator`: ours bounds each omitted position
exactly, `prediction.md` "Prediction"), and its combat checks (ours are stricter, see `CREDITS.md`).

## Still wanted (traces)

- NoSlow with sword block and sprint on (BadPacketsG).
- KillAura with inventory open, AutoArmor/InvManager during a fight (BadPacketsH).
- A KillAura/AimAssist that rotates the camera (aim statistics).
