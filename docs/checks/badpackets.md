# BadPacketsA, BadPacketsB, BadPacketsC, BadPacketsD, BadPacketsE, BadPacketsF, BadPacketsG, BadPacketsH

Code: `core/.../check/badpackets/BadPacketsChecks` (`PlayerContext.TransactionListener`), from the anomalies
`LatencyTracker` already counted. Native 1.8.x clients only. New check: alerts and `violations.log` only, nothing is
punished.

| Check | Fails | Targets |
|---|---|---|
| BadPacketsA | an answer to an own transaction that skips older pending ones, or answers one that is not pending (never sent, or answered before) | Cheats that drop or cancel transaction answers (disablers, "transaction" Velocity/Backtrack modes that only cancel the confirmations, broken packet-cancel modules) |

| BadPacketsB | an own transaction left unanswered more than 10 s (+ `margin`) beyond the fastest recent round trip, while the client sent a flying packet at least every 110 ms the whole time | Clients that stop answering transactions but keep playing ("transaction disablers", which blind Velocity, KnockbackDelay, Backtrack and Reach's entity model), and inbound holds over a second |

## Model

The 1.8.9 client answers every `S32` for window 0 that is not accepted (`NetHandlerPlayClient.handleConfirmTransaction`),
in a game frame, in the order it read them; the anti-cheat writes one every server tick. So the answers come back one
by one, oldest first. Every check that reads transactions (Reach's entity model, Velocity, KnockbackDelay, the lag
checks, Timer's clock) relies on that. A cheat that drops some answers (so the server thinks it has not seen a
velocity or an entity move yet) or makes one up breaks the order; a cheat that holds the whole stream does not (that
is the lag checks' job).

No timing: lag, jitter and loss delay answers, TCP keeps their order. Not judged after more than 1024 transactions
went unanswered (the oldest are dropped and their late answers would look unknown), nor before the first matched
answer (a trace started mid-session receives answers to transactions written before it began).

Several big anticheats have a transaction-order check; this is our own
implementation on top of `LatencyTracker`, no code copied.

## BadPacketsB: unanswered while ticking

A 1.8.9 client that keeps ticking keeps processing what it receives, and answers each transaction in the next frame.
So while its flying packets keep arriving (no gap over 110 ms since the oldest unanswered transaction was sent), that
transaction can only stay unanswered as long as the downlink delays it. Grim uses the same idea as a hard limit (it
kicks after a long time); here it is a flag with a limit taken from the corpus.

The limit is the age of the oldest unanswered transaction minus the fastest of the last 64 round trips (the floor),
checked each tick. Legit worst case on all traces (with ticks smooth the whole time): 689 ms above the floor
(Clumsy Lag 75 + Drop 3%, floor 162 ms), 428 ms on low-ping bad wifi (legit-player-02). The limit is 1000 ms: a lower
one catches no further cheat trace, and a cheat that never answers grows without bound. A frozen client (no ticks)
and a held uplink (ticks and answers held together, answers first in the burst) do not fail; a client that hitches
resets the smooth run.

Fails once per unanswered transaction: a failure adds `1 + min(1, excess / 2 s)`, each tick removes `decay` (0.002),
threshold 2.5, so a second hold within a few minutes is confirmed.

## BadPacketsB on bad connections (2026-11-09)

The limit was 1000 ms. The owner saw BadPackets flag legit players with bad internet live. A slow downlink queues the
transactions behind chunk data (teleport, join, flying into new chunks) for seconds, and a lossy one holds them for
TCP retransmission timeouts (200 ms doubling), while the uplink and the ticks stay smooth. Neither shows in our
traces, which were recorded with Clumsy on a fast line. Grim does not flag a late transaction at all; it only kicks
after 60 s without an answer. The limit is now 10 s: a client that stops answering (a disabler) still fails, holds of
a few seconds are left to BacktrackB (Slinky Blink In 2.0 s: BacktrackB 9/8; BadPacketsB 0, was 11/10).

## Buffer and cost

A failure adds 2, each answer in order removes `decay` (0.05, so 20 answers or one second). Threshold 2.5: the second
failure within a few seconds is confirmed. `margin` is unused. Cost: O(1) per answer, no memory beyond the existing
pending ring, nothing allocated unless a failure is reported.

## Measured BadPacketsB (2026-10-29)

All 131 traces in `/mnt/project-files/traces` and the corpus: 0 failures, except Slinky Blink In 2.0 s (holds
inbound packets 2 s at a time while ticking): 11 failures, 10 confirmed. `BadPacketsChecksTest`: a client that stops
answering while ticking fails once; a 3 s freeze does not.

## Measured BadPacketsA (2026-10-29)

All 224 traces in `/mnt/project-files/traces` and the corpus (legit, Clumsy lag 75-340 ms and drop, the 25-minute
200 ms trace, Backtrack, FakeLag, LagRange, Blink, Knockback Delay, Velocity, timer cheats): **578,465 transaction
answers, 0 failures**. `CorpusTest` asserts 0 failures on every corpus trace.

Synthetic (`BadPacketsChecksTest`): skipped answers, a repeated answer and a made-up id fail; the second failure is
confirmed.

## Known false positives and gaps

- None measured. In theory: a proxy that reorders one connection, or a client mod that answers transactions off the
  game thread out of order (none known).
- No cheat trace that drops transaction answers yet; Vape/Drip/Slinky Velocity or Disabler modes in a "transaction"
  mode are wanted.

## BadPacketsC, D and E: packets the client never sends (2026-11-17)

Exact rules of the 1.8.9 client, judged on tick-ending flying packets (teleport answers come from the packet handler
and follow none of them) and on `C09`. No timing, no margin; each failure adds 2, so the second within a few seconds
is confirmed.

| Check | Fails | Client rule |
|---|---|---|
| BadPacketsC | a pitch beyond +-90 (only judged when the last one was within), a `C09` slot outside 0-8, an attack on its own entity | `setAngles` clamps the pitch; `currentItem` is 0-8; `getMouseOver` never returns the camera entity |
| BadPacketsD | a `C05`/`C06` rotation equal to the last one sent, or a `C09` to the slot of the last `C09` | `onUpdateWalkingPlayer` sends a rotation only when it differs from `lastReportedYaw/Pitch`; `syncCurrentPlayItem` sends a slot only when it differs from `currentPlayerItem` |
| BadPacketsE | 21 tick-ending flying packets in a row without a position | `positionUpdateTicks >= 20` forces a position |
| BadPacketsF | Two sprint or two sneak actions before one tick-ending flying packet (NoStop) | `onUpdateWalkingPlayer` sends at most one of each per tick; 0 on all traces, see `wtap.md` |

Not judged: riding (a `C06` every tick), a tick in which a server teleport or respawn may have applied (a new player
entity reports from 0/0 and from position 0), an attack on itself while the camera may be on another entity or
spectator mode is possible, and a pitch already out of range (a server teleport can set one; the next mouse move
clamps it). A server `S09` changes the client's slot but not `currentPlayerItem`, so its echo is a change. The first
`C09` after a join is not judged (traces write a join mid-session).

Targets: Freecam and packet modes that send only `C03` (E), Derp/headless and some aura rotations (C, D), silent
slot switchers that resend a slot (D), broken target selection (C).

Measured: all 103 corpus traces and all 136 traces in `/mnt/project-files/traces`: **0 failures**. A first version
assumed the slot after a join is 0 (a new `PlayerControllerMP`): 3 legit traces failed, because a trace writes the
join when it starts mid-session. Sprint/sneak repeats (`C0B` start while started) are not judged: a legit trace
(`legit-stuck-in-block-setbacks`) sends a second START_SPRINTING without a STOP in between.

Cost: O(1) per tick and per `C09`, no allocation unless a failure is reported. New checks: alerts and `violations.log`,
ban-vl 0. Idea source: Grim's BadPackets/duplicate-rotation checks (GPL, ideas only, own implementation).

## BadPacketsG and H: sprint while blocking, actions with a window open (2026-11-17)

Two more exact client rules. Ideas from Grim's Sprint/NoSlow and Inventory checks and Vulcan's Inventory checks (GPL
and closed source: ideas only, own implementation from the 1.8.9 client code).

| Check | Fails | Client rule |
|---|---|---|
| BadPacketsG | sprinting at the end of a tick while blocking with a sword (`C08`, no release since), unless the next tick brings a `C09` or a window click | `onLivingUpdate` scales `moveForward` by 0.2 while an item is used; sprinting needs 0.8, so `setSprinting(false)` runs in the tick the block starts and `C0B STOP_SPRINTING` goes out before that tick's flying packet. A slot change ends the use in the client's tick, but its `C09` is only sent by `updateController` at the start of the next tick |
| BadPacketsH | an attack, arm swing, `C07 START_DESTROY_BLOCK` or `C08` while a window is proven open | `displayGuiScreen` calls `KeyBinding.unPressAllKeys()` and mouse input goes to the screen until `closeScreen` sends `C0D` |

BadPacketsG judges swords only: a bow is drawn only when the client has arrows, and an arrow pickup may reach the
client after the server. Not judged while riding (no 0.2 scaling there), and a block whose `C08` was sent before the
client processed a server packet that ends it (slot set, `S09`, respawn) does not count. One failure per block, so a
NoSlow that keeps sprint fails once per block-hit.

BadPacketsH: the window is open from `C16` (own inventory) or the first click in it, and closed by `C0D`, `S2E` or a
respawn. A click sent before the client processed the server's `S2E` (still in flight) does not prove the window:
the proof must come with a transaction answered that was written after the last close. A screen closed without a
packet (a nether portal closes it) could give one failure; after every failure the window must be proven again
(another click or `C16`), so that case is never confirmed. Targets: KillAura with inventory open (AutoArmor,
InvManager, ChestStealer while fighting), Inventory Move cheats that keep clicking the world.

Measured: all 191 uploaded traces (incl. 250 sword/bow uses with item records and 1,738 ticks with a proven open
window) and all corpus traces: **0 failures** for G and H. `BadPacketsChecksTest` covers block stops sprint, the
silent slot change, kept sprint (once per block), the attack after `C16`, re-proof, and a click in flight after `S2E`.
No cheat trace has either yet: wanted are Vape/Slinky NoSlow (sword, sprint on) and an inventory KillAura/AutoArmor.

Cost: O(1) per tick, no allocation unless a failure is reported. Alerts and `violations.log`, ban-vl 0.

## BadPacketsI: release without use (2026-11-21)

**Rule.** A `C07 RELEASE_USE_ITEM` with no `C08` item use (face 255) since the last release. `PlayerControllerMP.onStoppedUsingItem`
is the only sender of the release and runs only while `isUsingItem()`; `itemInUse` is set only by `sendUseItem`, right
after its `C08`, and cleared by the release. Until the first `C08` or `C07` of a session (a trace started mid-use) the
state is unknown and nothing is judged. Targets: auras whose AutoBlock sends an unblock before every hit without having
blocked, and NoSlow modes that spam releases.

Measured: all uploaded traces and the corpus, 2,157 releases judged, **0 failures**. `BadPacketsChecksTest` covers a
second release and the mid-session start. No cheat trace yet. A failure weighs 2, the second is confirmed. Alerts only,
ban-vl 0.

## BadPacketsJ: NoRotate (2026-11-22)

`NetHandlerPlayClient.handlePlayerPosLook` sets the position and rotation from the `S08` with
`Entity.setPositionAndRotation`, which stores `yaw % 360` and `pitch % 360` (a relative axis adds the client's own
rotation), and answers at once with a `C06` carrying exactly that rotation. NoRotate keeps the client's camera and
answers with its own yaw and pitch, so the answer differs from the server's to the bit.

- Judged: every teleport answer (`PlayerContext` matches it to the `S08` by its exact position, after the client
  acknowledged the transaction written before the teleport) whose `S08` set yaw or pitch absolutely. A relative axis
  is not judged: the client's rotation at that moment is not known to the bit.
- Repeated `S08`s to one position before an answer (a plugin setting back in a burst) are merged; their answers may
  carry any of up to 4 distinct rotations, and more than 4 or mixed relative flags leave the teleport unjudged.
- Teleport to where the client already stands (2026-11-23): a `C06` at the teleport position with another rotation,
  sent from the client's last reported position, is held back. With no movement and no ground (the first tick after
  the chunk loads at join, or hovering) a tick's `C06` is identical in position and flag to an answer, and the client
  can send it in the frame that processed the transaction before the `S08` but not yet the `S08` itself. The real
  answer then follows; only if no answer with the server's rotation comes before the next transaction's answer is the
  held-back `C06` judged as the answer (the client answers at once, TCP keeps the order). Found live: the owner at join
  after a server start, "answered a teleport to yaw 152.12 pitch 15.73 with yaw 152.12 pitch 15.69" at 98 ms.
- Exact, margin 0. Each failure adds 2 (threshold 2.5): the second within a few judged teleports is confirmed.
  Alerts only, ban-vl 0.

Corpus: 50 teleports in all 144 traces (all absolute), 50 answers with the server's rotation, 0 failures. The two
`S08`s the Drip timer trace got 0.2 ms apart at one position, with different yaws, are answered in order with each
yaw. No NoRotate trace yet: wanted is Vape/Drip/Slinky "NoRotate"/"No rotate set" on, then get set back (fly up or run
into a setback) a few times.

## BadPacketsK: post (2026-11-22)

The 1.8.9 client answers server packets (transactions, teleports) only in the scheduled tasks at the start of a frame,
before its ticks. Inside a tick, `runTick` handles keys, mouse and the open screen (C0A swing, C07 dig/release/drop,
C08 block/item click, C09 slot via `syncCurrentPlayItem`, C0E window click, and from 2026-11-22 C02 INTERACT/INTERACT_AT
right clicks on an entity), and `onUpdateWalkingPlayer` then sends the
tick's sprint/sneak C0B and its flying packet. So no action packet can be followed by a transaction or teleport answer
before the flying packet that closes its span. A cheat acting in the "post" motion event sends its action after the
flying packet; the next frame's answer then lands between the action and the next flying packet.

- `PlayerContext` stores, for the first action of each span, the acknowledged transaction and teleport answer count at
  its arrival; when the span's flying packet arrives with either changed, the action was post (`postActionThisTick`).
- Not judged in a tick where a teleport or respawn may have applied (`rotationForcedThisTick`: a fresh player can skip
  a flying packet) or while the camera may be on another entity. Attacks are KillAuraA's. C0D, C16, chat, C0C and
  abilities are not judged (sent from places that are not tick-bound, or no event in our model).
- Exact, margin 0, each failure adds 2 (threshold 2.5). Alerts only, ban-vl 0.

Same idea as GrimAC's `Post` check (see `CREDITS.md`), restricted to the 1.8.9 client.

Measured: 0 failures on all corpus traces and all 146 project traces (every cheat trace too: Vape, Drip and Slinky send
their actions in the pre event). Wanted: a post-event cheat trace (Scaffold/AutoBlock/AutoPot set to "Post", e.g.
Raven/Rise-style clients) to confirm it on real traffic. Several ticks in one frame (low FPS catching up) pass: no
answer falls between them.


## BadPacketsL: a position the client would have left out (2026-11-22)

`EntityPlayerSP.onUpdateWalkingPlayer` sends the position only when

```
++positionUpdateTicks;
boolean flag2 = dx * dx + dy * dy + dz * dz > 9.0E-4D || positionUpdateTicks >= 20;
```

with `dx/dy/dz` measured from `lastReportedPosX/Y/Z`, the position it last sent (Y is the box's `minY` in both places,
which is also what goes on the wire). After sending, it stores the position and resets the counter. So a tick-ending
`C04`/`C06` within 0.03 of the last one, fewer than 20 ticks after it, cannot come from a 1.8.9 client. Cheats that
send it:

- NoFall and GroundSpoof modes that resend the current position with `onGround = true`.
- Packet Criticals, Step and Phase modes with small offsets (1.0E-5, 0.0625 then 0.0625 + 1.1E-5, and so on).
- Regen/FastHeal modes that spam position packets.

CriticalsA judges the same rule only next to attacks; L judges every tick.

- A teleport answer (`C06` sent from `handlePlayerPosLook`) does not change `lastReportedPos` on the client. It is not
  a tick-ending packet and is not judged. The history restarts in a tick where a teleport or respawn may have applied
  (a respawn gives a new player that reports from 0, 0, 0), and while riding (no `onUpdateWalkingPlayer`).
- A tick the client skips because its chunk is not loaded sends nothing and counts nothing, on both sides.
- The comparison is the same double arithmetic as the client: exact, margin unused. Each failure adds 2 (threshold
  2.5). Alerts only, ban-vl 0.

Measured on all corpus traces and the 146 project traces (legit and cheat, ping up to 300 ms, jitter and loss): 142,087
judged positions, 0 failures. 3,496 of them were heartbeats (moved 0.03 or less, sent at exactly the 20th tick) and
1,823 moved just over 0.03 (squared distance between 9.0E-4 and 1.5E-3), so both sides of the rule occur in legit
play and hold exactly. No cheat trace has a packet NoFall or packet Criticals mode yet. Wanted: `cheat-nofall-<client>`
(NoFall in packet/spoof mode, jump from 10 blocks 5 times) and `cheat-criticals-packet-<client>`.

## BadPacketsM: ignored teleport (2026-11-22)

`NetHandlerPlayClient.handlePlayerPosLook` applies every `S08` and answers it at once with a `C06` at the new
position, from the packet handler, before it handles the next packet. So once the client answers a transaction
written after an `S08` and has not answered the `S08`, it dropped the teleport. `PlayerContext` already removed such
teleports from its queue and counted them (`unansweredTeleports`); BadPacketsM now judges each one on the next
tick-ending flying packet.

Cheats: AntiSetback/NoTeleport, disablers that cancel `S08`, and Phase or Fly modes that keep moving after a setback.
Our setbacks (and every check that waits for a teleport answer) rely on the client taking the teleport, so this also
protects mitigation.

- Exact, margin unused. One failure per ignored teleport; each adds 2 (threshold 2.5). A matched answer decays the
  buffer. Alerts only, ban-vl 0.
- An answer is matched by position, the same way the other teleport-based checks match it. If the matching ever misses a
  real answer, this check fails it: the corpus shows no such miss.

Measured on all corpus traces and the 146 project traces: 52 teleports answered, 0 ignored. Wanted: `legit-teleport`
(`/tp` and `/spawn` 10 times, also with Clumsy lag) and a trace with an AntiSetback/NoTeleport module, if a client has
one.

## BadPacketsN: actions while dead (2026-11-22)

A dead 1.8.9 client cannot touch the world. `Minecraft.runTick` opens `GuiGameOver` in the first tick after the
health reached 0 (from `S06` health 0, or `S19` status 3, which sets the health to 0). The check runs before the
key and mouse handling, and with a screen open no click or key reaches the world: no `clickMouse`, no
`rightClickMouse`, no digging. The screen stays (or reopens) until the respawn `S07` gives a new player.

BadPacketsN fails an attack (`C02` ATTACK), arm swing (`C0A`), dig start (`C07` START), block or item click (`C08`) or
entity right click (`C02` INTERACT) sent while the client is certainly dead
(`PlayerContext.certainlyDead()`):

- it answered a transaction written after the death packet, so it processed the death; and
- it has not answered the transaction written just before the respawn, so it has not processed the respawn.

KillAura and other modules that keep acting on the death screen (reported for Vape V4 KillAura) send exactly that.

- Sprint/sneak (`C0B`), slot changes (`C09`) and item releases are not judged: releasing keys when the screen opens
  can legitimately send them.
- Exact; one failure per tick, each adds 2 (threshold 2.5). Alerts only, ban-vl 0.

Measured: 0 failures on all corpus traces. Few traces hold a death, so a `legit-death` trace (die 5 times while
fighting, clicking fast as you die) and the Vape KillAura case are wanted.

## BadPacketsO: flying abilities without flight (2026-11-22)

The 1.8.9 client sends `C13 PlayerAbilities` only from `EntityPlayerSP.sendPlayerAbilities`, which runs when it:

- toggles flying with a double jump, which needs `capabilities.allowFlying`;
- enters spectator flight; or
- lands while flying (`onGround && isFlying`).

The client only flies when the server allowed it or set it flying (`S39` flags 4 or 2, also for creative and
spectator). So a `C13` while every `S39` the client may have processed denied both (`possiblyMayFly()` false) comes
from a Fly module that set `isFlying` itself. Such a module sends the packet when it lands, or when it toggles with
`allowFlying` set on its own.

- Judged only once an `S39` was seen. The server sends one at join, so this means from the start of a session. A
  trace started mid-session waits for the next one.
- An `S39` that grants flight counts from the moment it is written. One that takes flight away counts only once the
  client has answered a transaction written after it.
- Exact; one failure per tick, each adds 2 (threshold 2.5). Alerts only, ban-vl 0.

Traces record `C13` from 2026-11-22 (record 54); older traces have none. Wanted: `cheat-fly-<client>` (Fly in vanilla
or creative mode, take off and land 5 times) and a legit trace using `/fly` on and off.

## BadPacketsP: styring, ingen taster kan give (2026-11-22)

**Hul den lukker.** Mens spilleren rider (hest, gris, båd), sender 1.8.9 `C0C` hvert tick med `moveStrafing` og
`moveForward`. En vehicle-speed- eller boat-fly-modul, der skalerer input, eller en klient, der sender NaN/∞, var ikke
dømt.

**Beviset.** `MovementInputFromOptions` sætter hver akse til 0 eller ±1 (to taster samtidig giver 0), ved sneak
`(float) (v * 0.3D)`. `EntityLivingBase.onLivingUpdate` ganger med `0.98F`, før `EntityPlayerSP.onUpdate` sender
pakken. Tilladte værdier er altså 0, ±0,98 og ±0,294 i klientens float-regning. Item-brug (`×0.2F`) gælder ikke under
ridning i 1.8.9, men er tilladt alligevel, så reglen kun er strengere end nødvendigt i spillerens favør. Alt andet
fejler. Sammenligningen er eksakt (bit for bit), og der er ingen margin.

**Buffer.** Hver fejl lægger 2 til (threshold 2,5: anden fejl bekræftes), hver gyldig pakke trækker 0,05 fra. Kun
alerts, ban-vl 0.

**Kendte falske positiver.** Ingen kendte i vanilla, Lunar eller Badlion (samme input-kode). En mod med analog
controller-input ville fejle. Det er ikke 1.8.9-vanilla.

**Målt.** Unit-tests (`BadPacketsChecksTest`: alle tastekombinationer passerer; ×2, NaN og 0,5 fejler). Corpus: traces
før 2026-11-22 har ingen `C0C`, så intet dømt. Mangler en legit ride-trace (hest, gris med gulerod, båd) og en med
vehicle speed / boat fly.

## BadPacketsQ: lokke-transaktion, klienten laver selv sine svar (2026-11-23)

**Hul den lukker.** Hele lag-kompensationen (Reach, Velocity, KnockbackDelay, lag-checks) stoler på, at klienten
svarer på transaktioner, når den har læst dem. En klient, der selv laver svarene (disabler, ping spoof, backtrack/blink,
der svarer straks og holder resten tilbage), gør transaktionerne blinde. Det svar, den laver, ser ud som et rigtigt svar.

**Beviset.** `NetHandlerPlayClient.handleConfirmTransaction` svarer kun på en `S32` med `accepted = false` for vindue 0
eller det åbne vindue, og svaret har altid `accepted = true`. Pluginnet skriver hvert 2.-6. sekund (tilfældigt) en
*lokke-transaktion*: vindue 0 og det næste id i pluginnets egen id-række (umulig at skelne fra en ping), men med
`accepted = true`. En 1.8.9-klient læser og ignorerer den. En klient, der svarer på alt, svarer også på den. Det samme
gælder serverens egne bekræftelser af vindues-klik (`accepted = true`). Fejler også:
- et svar med `accepted = false` (1.8.9 sender altid `true`),
- et svar på en server-transaktion, der var accepteret eller aldrig skrevet.

En lokke-transaktion dømmes kun, så længe klienten ikke har læst forbi den (en senere egen transaktion er ikke
besvaret endnu), så et svar på den kan aldrig være et sent svar på noget andet. Svar på serverens afviste klik
(`accepted = false`) matches på vindue og id. Et ukendt svar før det første svar på en egen transaktion dømmes ikke
(trace startet midt i en session). Lokke-transaktioner sendes kun til 1.8-klienter (ViaVersion laver `S32` om til ping
for 1.17+), og kun når `BadPacketsQ` er slået til. Svaret droppes, før serveren ser det.

**Buffer.** Hver fejl lægger 2 til (threshold 2,5: anden fejl bekræftes). En auto-svarer svarer på hver lokke-transaktion,
så den bekræftes efter 4-12 s. Kun alerts, ban-vl 0.

**Kendte falske positiver.** Ingen i vanilla, Lunar, Badlion eller Forge (samme handler). En anden plugin, der selv
sender `S32` med vindue 0 og negativt id og `accepted = true`, ville blive talt som lokkemad. Det gør ingen kendte.

**Målt.** 258 traces (corpus og alle project-traces, inkl. Clumsy, backtrack, fakelag og blink): 0 fejl. De legit
klienter ignorerede alle 671 af serverens accepterede klik-bekræftelser og svarede korrekt på alle 4 afviste klik. Unit
tests i `BadPacketsChecksTest`. Lokke-transaktionerne findes ikke i ældre traces, så de mangler en live-test (fx Vape
Disabler eller en ping spoof, der svarer selv).

## BadPacketsR: ride-pakker uden at ride (2026-11-23)

**Hul den lukker.** Disablers sender `C0C` (styring), hestehop eller hesteinventory for at forvirre andre anticheats,
uden at spilleren sidder på noget.

**Beviset.** `EntityPlayerSP.onUpdate` sender `C0C` kun mens `isRiding()`, og `C0B RIDING_JUMP`/`OPEN_INVENTORY` kun
mens `isRidingHorse()`. Klienten sætter sig kun op, når serveren sender `S1B` med dens entity (en klient-side
`interactFirst` sætter sig aldrig op i `isRemote`). Så klientens ridning er en delmængde af serverens. En ride-pakke,
mens alle `S1B` og respawns skrevet til spilleren er behandlet (en senere transaktion er besvaret) og ingen af dem
efterlod den på et dyr/køretøj, fejler. Eksakt; dømmes først, når spillerens egen entity er kendt.

**Buffer.** Som P. Kun alerts, ban-vl 0.

**Kendte falske positiver.** Ingen kendte. Spillere, der rider ved joinet, får deres `S1B` efter loginnet, som pluginnet
ser. Ved respawn er tilstanden usikker, til respawnen er behandlet.

**Målt.** Unit-tests (pakker før en attach/dismount er behandlet, respawn mens den rider). Ingen traces har `C0C` endnu
(optages fra 2026-11-22). `C0B OPEN_INVENTORY` optages fra nu af (entity action 6). Mangler en legit ride-trace og en
disabler-trace.

## BadPacketsS: klik-nummer, klientens tæller ikke kan give (2026-11-23)

**Hul den lukker.** InvManager, ChestStealer og AutoArmor, der bygger deres egne `C0E`-pakker i stedet for at klikke
gennem `PlayerControllerMP`, var kun dømt på timing (ChestStealerA/B, RefillA/B).

**Beviset.** `PlayerControllerMP.windowClick` tager klik-nummeret fra `openContainer.getNextTransactionID()`, som er
`++transactionID` på en `short` i containeren. En ny container starter på 0. Vindue 0 (spillerens egen container) lever
lige så længe som spiller-entityen, altså til næste respawn (`S07`). Hvert `S2D` laver en ny container til sit vindue.
Hvert klik har derfor nummeret fra det forrige klik i samme container + 1, og det første har nummer 1. Indtil klienten
har læst en respawn eller et `S2D` (en transaktion skrevet efter er besvaret), er den gamle containers næste nummer
også tilladt. Tælleren går rundt ved 32767 som i klienten.

**Ikke dømt.**
- Første klik efter et join eller en trace-start. Det lærer bare tælleren.
- Et vindue, hvis `S2D` ikke blev set.
- Når creative er mulig: `GuiContainerCreative` klikker vindue 0 med sin egen containers tæller.

**Buffer.** Som P. Et indskudt klik giver to fejl (sit eget nummer og det næste rigtige), så det bekræftes med det samme.
Kun alerts, ban-vl 0.

**Kendte falske positiver.** Ingen i vanilla, Forge, Lunar eller Badlion. Mods som Inventory Tweaks og Mouse Tweaks
klikker gennem `windowClick`. En mod, der sender `C0E` direkte, fejler, men det er automatisering.

**Målt.** Unit-tests (`BadPacketsChecksTest`: kiste, eget inventory, respawn med klik før og efter den er læst,
overløb, creative og håndbyggede klik). Traces gemte ikke klik-nummeret før nu (ny record 58), så checket er ikke målt
på traces. Mangler en legit inventory-trace (kister, crafting, respawn, Inventory Tweaks) og en trace med InvManager
eller ChestStealer.

## BadPacketsT: felter 1.8.9 altid udfylder ens (2026-11-23)

**Hul den lukker.** Moduler, der bygger `C07`, `C08` og `C0B` selv (NoSlow, AutoBlock, AutoPot, disablers), udfylder
ofte felter, som vanilla-klienten sætter til faste værdier, anderledes. Typisk sender de `RELEASE_USE_ITEM` ved
-1, -1, -1.

**Beviset (1.8.9-kilden).**
- `C07` drop og drop-alle (`EntityPlayerSP.dropOneItem`) og release (`PlayerControllerMP.onStoppedUsingItem`) sendes
  altid med `BlockPos.ORIGIN` (0, 0, 0) og `EnumFacing.DOWN`. Start, abort og stop har en side 0-5.
- `C08` brug af item (`new C08PacketPlayerBlockPlacement(stack)`) sendes altid ved -1, -1, -1 med cursor 0. Et
  blokklik har side 0-5 og cursor `(int) (f * 16)` for et punkt inde i blokkens kasse, altså højst 16.
- `C0B` sendes altid for spillerens egen entity. Kun hestehop har en værdi (`aux`), alle andre har 0.

Eksakt, ingen margin.

**Buffer.** Som P. Kun alerts, ban-vl 0.

**Kendte falske positiver.** Ingen kendte (Forge, Lunar og Badlion bruger samme pakke-konstruktører).

**Målt.** Unit-tests. Rå felter gemmes i traces fra nu (record 59), så checket er ikke målt på traces endnu. Mangler
legit-traces (spis, bue, sværd-block, drop, byg) og NoSlow/AutoBlock-traces.

## BadPacketsU: slag på en spiller, klienten har fjernet (2026-11-23)

**Hul den lukker.** En aura, der gemmer sit mål-id, eller en backtrack, der holder fjernede entities i live, kan slå
en spiller, som klienten ikke længere har.

**Beviset.** `handleDestroyEntities` fjerner entityen fra verdenen. Pakker behandles før tick'ets `getMouseOver`, og
entity-id'er genbruges aldrig i 1.8. Når en transaktion skrevet efter `S13` er besvaret, og der ikke er kommet en ny
spawn (`S0C`), kan intet klik ramme spilleren. Kun spillere, pluginnet har set spawne, tælles. Op til 64 fjernede
spillere huskes ad gangen. Eksakt.

**Buffer.** Som P. Kun alerts, ban-vl 0.

**Kendte falske positiver.** Ingen.

**Målt.** 263 traces (corpus og project-traces) med 46.342 slag og 64.494 fjernede entities gav 0 fejl. Unit-tests.
Mangler en cheat-trace.

## BadPacketsV: yaw rundet til ±180 (2026-11-28)

**Hul den lukker.** En aura eller silent rotation, der regner sin yaw med `atan2` (-180 til 180) og sender den uden at
lægge den oven på klientens egen yaw. Klientens yaw er typisk 3.000+ efter lidt spil, så den sendte yaw springer hele
omgange. Samme idé som Grims AimModulo360 (kun idé, egen kode), her med kravet om, at springet lander inden for 30° af
en hel omgang.

**Beviset.** `EntityPlayerSP.setAngles` lægger musens drej til `rotationYaw` uden grænse, og kun en teleport (`S08`)
sætter den til `yaw % 360`. Checket fejler, når én tick-afsluttende rotation drejer mere end 320° og højst 30° fra et
helt antal omgange (fx 179 til -179, eller 3.000 til 120), tikket før drejede under 30°, og den nye yaw ligger inden for
±360. Ikke dømt under ridning, i et teleport- eller respawn-tick eller mens kameraet kan være et andet sted.

**Buffer.** Vægt 2, threshold 2,5, decay 0,05: anden fejl bekræfter. Kun alerts, ban-vl 0.

**Kendte falske positiver.** Ingen. En hånd kan dreje 320°+ på ét tick med meget høj sensitivity, men ikke fra et roligt
tick og præcis til en hel omgang.

**Målt (2026-11-28).** 266 traces (121 corpus, 145 project-traces, legit og cheat): 0 fejl. Største drej på ét tick
nogensinde: 178° (180°-flicks, 182 drej over 150°, ingen over 210°). Ingen af vores aura-traces (Vape, Drip, alfa)
runder yaw, så ingen cheat-trace fanges endnu: checket tager klienter, der gør (typisk hjemmelavede/billige auras og
rotations-moduler uden "yaw fix"). Unit-tests i `BadPacketsChecksTest`.
