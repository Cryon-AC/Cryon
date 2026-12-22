# FastBow

## FastBowA: bow drawn with ticks beyond real time

**Why timer.** The 1.8 server takes the bow's draw from its own use counter (`ItemBow.onPlayerStoppedUsing`: 72000
minus the remainder), which counts down once per flying packet. FastBow on 1.8 sends extra flying packets between `C08`
and `C07 RELEASE_USE_ITEM` to shoot a fully drawn arrow at once: a timer burst.

**Rule.** A bow release (`USE_BOW`) fails if at least one tick during the draw failed TimerA (plus `margin`). Requires
TimerA. `mitigation.timer-drop` drops the extra ticks, so the arrow gets vanilla power.

**Buffer.** Like FastEatA: a failure weighs 2, a clean release −0.5, threshold 3.5. Ban-vl 0.

**False positives.** 0 failures on 37 shots in all project traces. No FastBow traces; simulated in `FastBowChecksTest`.

## FastBowB: silent bow aimbot

**Why it is exact.** In 1.8.9, `Minecraft.runTick` sends `C07 RELEASE_USE_ITEM` before the tick's flying packet. The
server therefore shoots the arrow with the rotation from the previous flying packet. A silent bow aimbot (BowAimbot/
Silent in Vape, Drip, Raven etc.) sends one tick with the aim on the target and releases the bow while the camera stays
where it was: the next tick's rotation is back where it was the tick before.

**Rule.** A bow release (`USE_BOW`) fails when the rotation in the tick before the release jumped at least 20° (the
larger of the yaw and pitch change, yaw wrapped) from the tick before that, and the rotation in the release tick is at
most `margin` (2°) from the original. The way back is measured on raw yaw (the client's yaw is never wrapped), so a
camera spin of 180° per tick lands 360° away and not "back". Same rule as AutoPotB, just for the release. Not judged
while the camera may be on another entity, after a server rotation (S08) or in creative/spectator.

**Buffer.** A failure weighs 2, threshold 2.5, so the second failure is confirmed; a release with a jump ≥20° without
failure gives −0.5. Ban-vl 0.

**Measured.** 49 different bow releases in all project traces and the corpus (alfa water/fall, bow switch, blink eat,
legit bow switch): none of them had a 20° jump in the tick before, so 0 failures. Over the whole trace collection (146
traces) there are 5,099 ticks with a jump ≥20°; two human ones came back within 2° the tick after (0.33° in
`legit-highping-200ms-25min`, 1.30° in `backtrack-drip-delay100`), four were a 180°/tick spin in
`autoclicker-held-alfa-01`, which raw yaw rules out. A legit flick-and-back must therefore land exactly on the tick
before a release, and twice, before it is confirmed.

**False positives.** A human flicking ≥20° and back within 2° in exactly the tick before the release (rare, see
above). No silent bow traces yet; simulated in `FastBowAimTest`. Non-silent bow aim (the camera follows the target) is
not caught here.

## 1.9+ clients (2026-12-22)

A reads TimerA's extra ticks, which judges every 1.9+ client. B judges a release only when its span and the jump's span
are proven one tick for a client that skips idle ticks (1.9-1.21.1), as AutoPotB.
Details and sources: `docs/CLIENT-1.9.md`, "Inventory checks". Only flags for 1.9+ (`CheckService.viaFlagOnly`).
