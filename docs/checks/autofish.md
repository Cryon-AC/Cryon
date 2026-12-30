# AutoFish

## AutoFishA: reaction to a bite

**Rule.** In 1.8 the hook plays the sound `random.splash` in the tick the fish bites (`EntityFishHook.onUpdate`), and
the bite can then be caught for 10-30 server ticks. The platform recognises that sound at the player's own hook
(position within 1.5 blocks of the hook from `PlayerFishEvent` FISHING) and writes `serverFishBite` (trace record 49)
plus a transaction right after. The client hears the bite when it answers that transaction. The mouse is read in
`runTick`, which sends `C08` (use item) before the tick's flying packet, so the number of client ticks from the answer
to `C08` is the reaction time: 0 = the next tick, 1 = the tick after.

A human reacts to a sound in 150 ms or more (plus the sound card's delay). Reeling in the rod at most 1 tick after the
answer, where the tick packet also came at most 110 ms after the answer, is a bot reading the sound packet or the hook's
movement.

**Buffer.** Every fast reel-in adds 1, every slower one subtracts `decay` (1.0). Threshold 2.5: the third fast one in a
row is confirmed.

**Not judged:** reeling in before the client answered (the click before the bite was heard), slot switch (the hook
disappears), another item in use (sword, bow, food), and bites not reeled in within 40 ticks.

**1.9+ clients (from 2026-12-22).** The bite, the hook and the order of the use packet are the same, but a player who
stands still sends no flying packets, so ticks cannot be counted. The reaction took at most `arrival of the C08 - writing
of the bite - fastest recent round trip`; up to 110 ms fails. Late packets only make it longer. A bite not answered
within 2 s is dropped.

**Freezes.** A client that freezes
right after the bite runs several ticks at once; the time requirement (≤ 110 ms) keeps it out.

**False positives.** None known. No traces with fishing yet, so the check is only simulated (`AutoFishChecksTest`):
human reactions 3-8 ticks, freezes, slot switches and clicks before the bite pass. 0 failures on all corpus and project
traces (none of them have bites). Alerts only (ban-vl 0) until legit and cheat traces with fishing exist.

**Trace tip.** `/ac trace <player>` while fishing with and without AutoFish gives the traces that can tighten or
validate the limit.

## AutoFishB: bait (a silent fake bite)

**Rule.** 2-5 s after a cast (at most every 20-40 s, random), when the hook lies still in water and the player holds
the rod, the server writes, to that player only, a bite no human can perceive:

- `S29 random.splash` at the hook with **volume 0**. 1.8.9's `SoundManager.playSound` skips a sound with normalised
  volume 0 ("Skipped playing sound ..., volume was zero"), so nothing is heard. An AutoFish listening for the splash
  packet sees it as a bite.
- `S12` for the hook with velocity **(0; -1/8000; 0)**, the smallest step the packet can carry. It moves the hook less
  than a tenth of a pixel. An AutoFish watching the hook's movement (e.g. "horizontal velocity 0 and vertical velocity
  not 0") sees a bite.

Afterwards a transaction: when the client answers it, it has processed the bait. If the rod is reeled in (`C08` with the
rod) at most 10 client ticks after, it fails (+1). If it is left alone for 10 ticks, `decay` (1.0) is subtracted.
Threshold 2.5: three taken in a row are confirmed.

**Why it is safe for legit players.** A human reels in because of something they see or hear. The bait is neither seen
nor heard, so a human can only hit the window by chance (e.g. an impatient recast). With a recast every ~30 s the chance
is ~1-2 % per bait, and three in a row without an unanswered one in between is ~1 in 100,000+. No bait is sent while a
real bite is pending, and a real bite after the bait cancels it (the reel-in may answer the real one). The player loses
nothing: a reel-in without a bite just gives no fish.

**Not judged:** reeling in before the client answered the transaction, slot switch, another item in use and a real bite
before the reel-in.

**1.9+ clients (from 2026-12-22).** The bait is the hook's motion alone: these clients show the subtitle of a sound they do
not play for its volume, so a player with subtitles on would see "Bobber splashes". The window is 500 ms by the same
bound as for AutoFishA; a reel-in that may have come later says nothing.

**Known false positive.** A fishing "notifier" mod that reacts to the
splash packet and shows a bite itself also bites, and the player clicks on it: that is a helper mod, not vanilla.

**False positives.** None known; only simulated (`AutoFishChecksTest`, and `sim-legit-fish-baits` at 40 and 150 ms:
0 of the baits taken by hand; `sim-autofish-baits`: every bait taken). No real trace contains a bait yet; a replay
judges a recorded bait (`FISH_BAIT` record) as the plugin did. On by default (the owner, 2026-12-20), alerts and ban-vl 0.

**Live test.** Fish with and without AutoFish. `/ac info <player> verbose` shows the failures.

**Staff test.** `/ac probe <player> autofish` sends one bait at once (when the hook lies still in water) or 2-5 s after
the player's next cast (waits 120 s), also when AutoFishB is off. The result comes in chat: TAKEN (with the reaction in
ticks), NOT taken or void (real bite, slot switch and the like). At most one per player every 15 seconds. A forced bait
only gives a flag if AutoFishB is on.

**Which signal does AutoFish use?** Closed clients (Vape, Drip, Slinky) cannot be read; hence the bait sends both
signals. The open 1.8 bases (Wurst style, LiquidBounce legacy) check the hook's velocity: horizontal exactly 0 and
vertical not 0, which the 1/8000 nudge hits. Forge AutoFish mods typically listen for `random.splash`. A client with a
threshold on the hook's vertical velocity (e.g. below -0.02) does not bite; a live test with `/ac probe` must show it.

**Variants (from 2026-11-24).** Vape V4's AutoFish did not take the first bait (sound at volume 0 + 1/8000 nudge). The
automatic bait (`silent`) now also sends a dip (velocity -0.12), which is overwritten by the nudge in the same flush: the
client processes both packets in the same frame, so no tick sees the dip, but an AutoFish reading the `S12` packet
directly sees it. Staff can test which signal a client reacts to with `/ac probe <player> autofish <variant>`:

| Variant | Sends | Visible | Counts in AutoFishB |
|---|---|---|---|
| `silent` | splash vol. 0 + dip of 0.06 held for one tick + 1/8000 nudge (before the evening of 2026-11-24: dip -0.12 corrected in the same flush) | no | yes |
| `move` | the hook 1/32 block down and back up in the same flush (`S15`) | no | yes |
| `dip` | the hook's velocity -0.12 (stays) | yes | no, answer only |
| `splash` | splash at volume 0.25 | yes (sound) | no, answer only |
| `particles` | bubbles and wake (6 + 6) | yes | no, answer only |
| `real` | splash + particles + dip | yes | no, answer only |
| `pulse [size]` | the hook's velocity -size for one server tick, then the 1/8000 nudge | barely (depends on the size) | no, answer only |

**Trace.** Traces from 2026-11-24 contain record 60 (`serverFishSignal`): all sounds and particles within 3 blocks of
the own hook, the hook's `S12` and every bait. With the hook's movements (entity moves) and `C08`, a trace shows which
packet came right before an AutoFish reeled in.

**Measured 2026-11-24 with Vape V4 AutoFish** (`/ac probe`, live): `silent` TAKEN (0 ticks), `dip` TAKEN (0 ticks),
`real` TAKEN (0 ticks), `move` and `particles` NOT taken. The first bait (only sound at volume 0 + 1/8000 nudge) was not
taken. So Vape V4 reacts to the `S12` dip of the hook itself, not to sound, particles or the hook's position. The dip
corrected in the same flush (`silent`) is not seen by a human, but Vape reads the packet and bites. The automatic bait is
`silent`, so AutoFishB catches Vape V4.

**Level test (default).** `/ac probe <player> autofish` (or `... autofish levels`) tries the variants in the order
`silent`, `move`, `pulse 0.08`, `pulse 0.06 for 2 ticks`, `pulse 0.10`, `splash`, `particles`, `dip`, `real` (from the
evening of 2026-11-24; before, only six levels without pulse) with a 2 s pause and stops at the first one taken. The
answer is "caught at level N (variant, visible/invisible)", i.e. the weakest signal the client's AutoFish bites on. A
void bait (real bite, slot switch) is retried up to 2 times. A legit player gets through all levels; the last four can
be seen or heard. Only the invisible levels (`silent`, `move`) count in AutoFishB. `/ac probe <player> autofish silent`
sends only the invisible bait.

**Silent is a race (measured 2026-11-24).** With Vape V4, `silent` was taken in some attempts and not in others: in one
level test it got through `silent` and was only caught at `dip`, in the next it was caught at `silent`, and AutoFishB
showed "1 of 7 baits taken". Dip and nudge are sent in the same flush, but the client's netty thread queues the packets
one at a time; if the render thread empties the queue between the two, a tick runs with the dip. So Vape checks the
hook's velocity per tick (not the packet), and `silent` is only seen when the race goes to the dip.

**Pulse (from 2026-11-24).** `/ac probe <player> autofish pulse 0.03` sets the hook's vertical velocity to -0.03, and
one server tick later the 1/8000 nudge: about one client tick sees the dip, without a race. `... autofish pulse` without
a size tries 0.01, 0.02, 0.04, 0.05, 0.06, 0.08 and 0.12 (smallest first) and stops at the first one taken. The smallest
size Vape bites on decides whether a one-tick dip can go into the automatic bait without being visible. Pulse does not
count in AutoFishB.

**Other clients.** LiquidBounce legacy and FDPClient (read in the source 2026-11-24) reel in when the hook's horizontal
velocity is exactly 0 and the vertical not 0, checked every tick (`UpdateEvent`). Both `silent` and `pulse` end with the
1/8000 nudge (`S12` with x = z = 0), which satisfies that in all following ticks. A future `silent` with pulse keeps the
nudge, so the open clients keep biting.

**Vape's limit and the new `silent` (measured 2026-11-24).** With Vape V4 and `pulse`: 0.04 and 0.045 NOT taken; 0.05 and
0.08 TAKEN (0.08 twice, 0 ticks). So Vape reels in when the hook's vertical velocity in a tick is below about -0.05. A dip
of 0.05 for one tick was "almost impossible to spot" (the owner, live). `silent` therefore now sends a splash at volume 0
and a dip of 0.06 (a bit above the limit), held for one server tick, and then the 1/8000 nudge. Without a race every
client tick sees the dip, so Vape is caught every time; the dip's `S12` and the nudge both have x = z = 0, so
LiquidBounce legacy and FDPClient still bite.

**Pulse over several ticks (from 2026-11-24).** `/ac probe <player> autofish pulse 0.08 2` holds the dip for 2 server
ticks (1-5): the dip is sent again every tick, then the 1/8000 nudge comes. Used to find how big and long a dip can be
before a player can see it, so the automatic bait can go up in strength within that limit and catch clients with a
higher limit than Vape.

**Staff test without values (from 2026-11-24).** One command covers it all:
- `/ac probe <player> autofish` (level test): nine levels from invisible (`silent`, `move`), via stronger one- and
  two-tick dips, to a fully real bite. The answer is the first level the client's AutoFish bites on.
The visibility test (`... autofish synlig`) was removed again the same day: the owner could not see any of its dips (up to
0.08 for 3 ticks).

## On a modern server (2026-12-30)

1.20+ clients on servers from 1.20.5 on, judged by time as every 1.9+ client.

- **A**: the same splash (`entity.fishing_bobber.splash`, volume 0.25) at the hook that `PlayerFishEvent` names. The bite
  itself is a field of the hook there (`FishingHook.DATA_BITING`), but the server sends that a tick after the sound.
- **B**: two baits, one or the other. `silent` is the hook's dip of 0.06 for one tick, for an AutoFish that watches its motion.
  `flag` is that field, on for one tick, for one that asks the hook whether a fish bites. The client pulls the hook down by
  itself when the field turns on, so the hook's motion is set back in the same bundle: no tick runs in between, and what
  is left is a dip of 0.025 on average and 0.1 at most, smaller than a real bite's 0.24-0.4. A bait left alone is followed by
  one of the other kind, a taken one by the same: three taken in a row are confirmed for either kind of AutoFish.
- `/cryon probe` is not there yet.

Measured on Paper 1.20.6, 1.21.11 and 26.4.1 (`LiveModernFishTest`, 1.21.11 clients): a hand that reels 7-9 bites in 0
flags and leaves both baits alone; a module that reels on the splash is AutoFishA's at every bite; one that watches the
hook's motion and one that reads the field are AutoFishB's on every server.
