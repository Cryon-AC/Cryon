# External aim review (2026-12-20): verdicts

An external model reviewed nine aim files (without `MouseStep`, `MouseFloat`, `GcdFixCheck`, `KillAuraChecks`). Each
finding checked against the code, the corpus, the archive and the simulator's legit profiles (21 profiles + 8-25 FPS
with and without stutters, 10 seeds). Fixed in the same PR: 2. Everything else is wrong or a measured design choice.

| Finding | Verdict |
|---|---|
| KillAuraF: any attack in the snap window counted, also on another entity | **Fixed**: the attack must be on the snap's player. No flag moved on corpus, archive or simulator. |
| RotationCheck: 41-tick attack scan before the zero-turn return | **Fixed**: zero turns return first (same verdicts, less work per idle tick). |
| RotationCheck learns the step only from calm ticks, so AimK/AimL are dead too | Design: a step learnt from fight rotations is the step of what is judged. AimK/AimL use `MouseFloat`, not `MouseStep`. |
| AMBIGUOUS starves `armed()` when the estimate is half the step | Wrong: a half estimate makes every real step whole (ON). Only a 2x/3x estimate gives AMBIGUOUS, and its even counts stay ON. |
| SnapCheck ignores pitch in the landing | Not a gap: ignoring pitch can only fail more turns, and a click with the pitch 30 degrees off attacks nothing. |
| AimA/AimB skip constant-velocity turns | Design: a hand moving the same count each tick is common; exact repeats are AimD. |
| AimF: an approach dropped on a target change; fail clears the window; LIMIT 4 too tight | Design: LIMIT and window were chosen by bootstrap on 83 traces (`docs/checks/aim.md`, 4 of 150: 0.020 legit failures per 1,000 approaches, 5: 0.065). |
| AimI pools targets and never resets | Pooling only widens legit spread; an aura at the centre of every target stays under 0.4 degrees. |
| KillAuraG: a second jump during a hold is never evaluated | Wrong mechanism: the jump is evaluated the next tick. A chain onto two players in consecutive ticks is judged against the first one; left open (two-target silent switch in consecutive ticks). |
| No resets on death/respawn/teleport | Server rotations are `forced` in every check; windows spanning a respawn hold human or aura turns either way. Respawn state: combat-review PR. |
| MIN_DISTANCE 1.0 excludes hugging range | Design: under 1 block the centre angle swings with every centimetre; an aura cannot stay that close. |
| AimD's REPEAT_MIN 0.5 blind at low sensitivity | Design: single counts repeat for every human; an aura's turns are not tied to the sensitivity. |
| AimJ consumes untracked windows without a verdict | Design: no tracking, no evidence either way. |
| High ping: aim checks use the current target position | Wrong: they use the tracker's client-side branches (transaction-acked). |
| Low FPS: a one-tick flick looks like a snap (KillAuraF) | 8-25 FPS with stutters, 10 seeds x 2 min: 1 unconfirmed KillAuraF at 8 FPS, 0 at 12-25. |
| Lost C03 doubles `dYaw` | Wrong for 1.8: TCP, and the client sends a flying packet every tick. |
| 1.7 mouse step is 1.67x the 1.8 one | Wrong: 1.7.10 `EntityRenderer` uses the same `(s * 0.6 + 0.2)^3 * 8 * 0.15`. |
| Client smoothing (cinematic) false flags | Not reproduced: cinematic camera on all the time gives no failure of any aim check in the simulator (calm turns off-step disarm KillAuraD). Switching it on in the middle of fights (a stress profile, not how anyone plays) gives AimH on the simulated hand; no trace has it. |
| No duplicate-rotation check | Wrong: BadPacketsD flags a rotation sent again unchanged. |
| `cfg.get` per tick | An array index (`settings[type.ordinal()]`). |
| Run arrays grow during fights | They grow at most twice per session (64 -> 128 -> 200) and never shrink. |
| `String.format` without `Locale.ROOT` | True project-wide (157 calls in `core`): a Danish JVM writes `0,15` in alerts. Cosmetic in aim; separate task. |
