# Crasher

Packets that only exist to lag or crash the server. Unlike the other families every failing packet is **dropped**
before the server handles it when `mitigate` is on (default), because the damage is done the moment the server
processes it; CrasherH closes the connection. No ban (ban-vl 0); alerts are rate-limited (a flood reports at most once a second).
Checked in `InboundBridge` on the network thread, O(1) per packet, no allocation unless a failure is reported. Only
native 1.8 clients (like every other check except Reach/Hitbox).

## CrasherA: packet flood

Every client packet takes a token from a bucket of 2,000 that refills at 200 a second (`margin` adds packets a second).
A 1.8.9 client sends at most ~150 a second: 20 flying, the answers to the server's transactions and keep-alives, clicks.
Measured on all uploaded traces: legit maximum **148** packets in any second; the largest burst at all is 604 in a
second, fakelag-cheat-02 releasing what it held. After a stall of the uplink the client delivers what it held at
once; at ~65 packets a second the burst covers a stall of ~30 s, the server's read timeout. A packet with no token
fails and is dropped (neither the checks nor the server see it).

## CrasherB: window click a client cannot send

`GuiContainer` sends modes 0/1/4 with buttons 0-1, mode 2 with a hotbar index 0-8, mode 3 (pick block) with a mouse
button 0-15, mode 5 with the drag stages 0-2, 4-6, 8-10, mode 6 with button 0. Slots are 0-89 (a double chest with the
inventory) or -999 outside the window, which only modes 0, 4 and 5 use. A slot must also lie inside the window the click names (2026-12-20): 45 slots for the
player's inventory (window 0), and for the window of the server's last `S2D` its slot count + 36 (crafting table 46,
enchanting table 38, anvil 39: the server opens those with a count of 0). The 1.8.8 server looks every clicked slot up
in `Container.getSlot` (`ArrayList.get`), so a slot at or beyond the container's size throws on the main thread in every
mode, exactly like the mode-2 button; before this the whole 0-89 range passed in every window. A window id the session
did not see opened is judged on the 0-89 range only (the server ignores a click on a window that is not open). A mode-2 click with button 9+ throws an
`ArrayIndexOutOfBoundsException` on the 1.8.8 main thread, which is how click crashers lag it (each throw is logged with
a stack trace). Exact. Not judged in creative (the creative inventory clicks on its own terms).
Slot -1 (2026-12-20): `GuiContainer.mouseReleased` with a stack on the cursor over the window but on no slot sends
slot -1 in mode 0 (mode 1 with shift), button 0-1. It failed CrasherB in a legit trace (player inventory, mode 0,
button 0); the 1.8.8 server ignores it (`slotClick` returns at a negative slot, CraftBukkit makes it a window-border
click). Now allowed in modes 0 and 1 with button 0-1 only.
Mode 3 at -999 (2026-12-21): `GuiContainer.mouseClicked` sends a pick-block (middle) click before it looks at the slot,
so a middle click outside the window is mode 3 at -999. CraftBukkit treats -999 as nothing in mode 3; allowed. Mode 3
at -1 still fails (CraftBukkit looks slot -1 up there).
Drag stages (2026-12-22): `GuiContainer.mouseReleased` sends the start (stage 0) and the end (stage 2) at -999 and each
added slot (stage 1) on its slot. The 1.8.8 server looks the slot of stage 1 up (`Container.getSlot`), so stage 1 at
-999 threw on the main thread once a drag had begun, in every click, which CrasherB let through. Now stage 1 must name
a slot and stages 0 and 2 must be at -999.
Mode 2 with button 40 is the off-hand key over a slot (1.16+), which ViaVersion passes on unchanged: dropped, since the
1.8.8 server throws on it, but no evidence.
Measured: every window click in all traces (modes 1/0, 2/1, 2/2, 4/0, 4/1; slots 5-42) passes.

## CrasherC: books, signs and plugin messages

- Book edits (`MC|BEdit`, `MC|BSign`) and sign updates (`C12`) are sent once per closed editor, which needs a right
  click (4 ticks apart): a bucket of 6 refilling 5 a second.
- Other plugin messages: a bucket of 64 refilling 20 a second (an anvil sends `MC|ItemName` per key; Forge's login
  handshake sends a few dozen at once).
- The book itself is read with PacketEvents (1.8 item format, at most 32,767 bytes, the server's own payload limit):
  more than 50 pages, a page over 256 characters or a title over 16 characters fails (`GuiScreenBook` limits; 1.14+:
  100 pages of 1,023). A 1.8 client signs with every page as JSON, so the page's own text is counted, not the JSON.
  A payload PacketEvents cannot read fails too (2026-12-20): the client writes books with the server's own serializer,
  so a legit edit always reads, while the 1.8.8 reader accepts one more level of NBT nesting than PacketEvents (513
  against 512), which let a book of any length through unjudged.

Traces carry no plugin messages or signs, so C is covered by `CrasherChecksTest` only.

## CrasherD: numbers

A position or rotation that is NaN or infinite, or a position beyond 30,000,000 blocks horizontally or 1,000,000
vertically. Exact. Kept out of the checks' models either way (a NaN would poison the physics).
Measured: 0 failures on all traces.

## CrasherE: chat, commands and tab completion (2026-12-19)

- `C01` chat messages and commands: one per Enter in `GuiChat` (which closes it, so the next needs the chat key again)
  or per click on a chat or book component that runs a command. A bucket of 20 refilling 5 a second.
- `C14` tab completion: one per Tab key event while no completion is shown, so holding Tab sends at the system's key
  repeat rate (about 30 a second at most). A bucket of 60 refilling 40 a second.
- Spigot 1.8.8 limits plain chat itself (kick after ~10 in a burst), but neither commands nor tab completion, and both
  run on the main thread: a command or tab-complete flood is a known way to lag a 1.8 server.
- A failure reports at most once a second with the count; no decay per message (as CrasherA). Dropped with mitigation
  (on by default, like A-D). `margin` adds to both rates.

Traces carry no chat, so E is covered by `CrasherChecksTest` only (held Tab at 30/s and a command every 250 ms for 20 s
pass; 100 commands at once and 500 tab completions at once fail).

## CrasherF: creative and tab-complete packets outside their screen (2026-12-22, #268)

- `C10` creative inventory action while the client cannot be in creative (no applied or pending creative game mode,
  `GameModeTracker`; not judged until the game mode is known). The 1.8.9 client sends it only through
  `PlayerControllerMP.sendSlotPacket` and `sendPacketDropItem`, both gated on `isCreative()` (the creative inventory,
  creative pick-block, creative drops). The 1.8.8 server ignores the action outside creative, but only after it
  decoded the item's NBT, which is what item crashers send it for.
- `C14` tab completion longer than 100 characters outside creative from a 1.7-1.10 client: `GuiChat`'s field holds
  100 characters and the request carries the text up to the cursor; only a command block (edited in creative) holds
  more. 1.11+ clients (256-character chat, Brigadier commands) and clients whose version is still pending are not
  judged. Every tab completion runs on the main thread.
- Exact: each failure weighs 2, the second is confirmed. New check: alerts only (`mitigate` off and ban-vl 0); with
  `mitigate` on the packet is dropped like A-E.

Traces carry neither packet, so F is covered by `CrasherChecksTest` (creative action in and outside creative, a
100-character completion passes and 101 fails, a command block in creative and 1.11+ clients are not judged). Source:
GrimAC's CrashB and CrashH (idea only, no code copied; Grim's second CrashH rule, 64 characters without a space, is not
taken: a long link typed into chat and completed with Tab is legit on 1.8.9).

## CrasherG: item data a second (2026-12-27, #658)

CrasherA counts packets, not their size. CrasherG gives each connection a budget of unpacked item bytes and counts the
item data carried in block placements, window clicks and creative actions against it, measured before any wrapper reads
the item. A connection that sends far more item data a second than a hand ever does fails, reported at most once a
second. The budget sits well above the largest item a 1.8.9 hand sends (a full written book), so honest play stays under
it (measured; figures in the data repo).

New check: **alert only** (`noMitigation`, ban-vl 0). Not judged for 1.9+ clients (Crasher is 1.8/1.7 only).
`CrasherChecksTest` covers the budget; no trace carries a large item.

## CrasherH: more than the network thread has time for (2026-12-30, #845)

A dropped packet has already been unpacked, so dropping does not help against packets that are expensive to unpack: they
hold the network thread, and every other player on it waits. CrasherH **closes the connection** instead (no ban).
`PacketGuard` puts a handler right after the server has cut the stream into packets, before the server, ViaVersion or
PacketEvents unpack one, from the connection's first packet on (also before the login). It reads the unpacked size each
packet names in front and takes it from a budget (`UnpackBudget`): 2 MB at once, 512 KB a second, and at least 64 bytes a
packet, so a flood of tiny packets runs it out too. `margin` adds kilobytes a second.

- Four times CrasherG's budget. The largest book of the 1.8.9 editor (39 KB) placed ten times a second for ten minutes
  passes, and so do 30 s of held packets at 150 a second that arrive at once (`UnpackBudgetTest`).
- Alert only: `checks.Crasher.rules.H.mitigate: false`. In watch-only mode nothing is closed.
- 1.8.8 and 1.7.10 servers, every client version. On modern servers the family is not registered; see below.

`LiveCrashTest` (`-Dlive.scenario=crash`): one attacker at a time beside eight bystanders on a real server, the longest any
of them waited for an answer from the main thread (without an attack about 95 ms, two server ticks):

| Attack | PaperSpigot 1.8.8 alone | Cryon before | Cryon with CrasherH |
|---|---|---|---|
| large items, placed | 1,051 ms | 3,098 ms | 119 ms, closed |
| large items, in window clicks | 914 ms | 2,118 ms | 92 ms, closed |
| large items that are cheap to read | 99 ms | 96 ms | 98 ms, closed |
| 60,000 tiny packets a second | 926 ms | 98 ms | 111 ms, closed |
| nested items, books, 190 clicks a second, tab completions | 96 ms | 95 ms | 100 ms |

### On modern servers

The Crasher family is not registered on modern servers (`ModernCheckSet`). PaperSpigot from 1.20 on validates each of
these packets itself, so A–H would repeat work the server already does, add per-packet cost on the connections a flood
rides, and risk rejecting a packet an honest ViaVersion or creative client legitimately sends. Measured one attacker
beside eight bystanders on Paper 1.20.1, 1.21.4, 1.21.11, 26.2 and 26.3, each both plain and with the modern engine
(`-Dcryon.modernServer=true`):

- Malformed single packets are kicked or safely discarded by the server: window clicks with any slot, button or mode;
  negative action sequences; an invalid held or hotbar slot; a book edited too fast or too large; deeply nested NBT in a
  command or tab completion; an out-of-range view distance; an invalid bundle, trade, recipe or beacon; a config
  acknowledgement out of order; and the packets that exist only from 1.21.2 on (bundle selection, custom click action,
  slot-state and debug-subscription). Bystanders waited at most about 110 ms.
- A packet flood is cut off by Paper's own rate limiter (`exceeded_packet_rate`) within half a second; a single flooder
  kept the others waiting under half a second before the kick.
- A packet that declares a large unpacked size is rejected by the server's compression decoder before it is unpacked —
  the check CrasherH does — and a packet that unpacks near the protocol maximum is closed on decode, so a connection
  makes the server unpack one such packet, not a stream.

Across all of these the engine raised no Crasher alert and threw nothing. The one piece it keeps is the finite-number
filter (`CrasherChecks.invalidNumbers`), which the modern inbound bridge applies where it reads a position or rotation,
so a NaN or out-of-world value never enters a rotation- or position-based check even though the server itself only
rubber-bands it. `LiveCrashTest` with `-Dlive.crash.modern=true` runs the attacks against the modern engine.

## What Crasher does not do

Connection floods before the login (bots, DDoS) belong at the proxy or the host. Lag machines, book bans and chunk bans are
built in the world with legal packets, and belong in the server's own limits. Commands of other plugins that take long are
only slowed down by CrasherE.

## Before the join (2026-12-22)

The session starts in `PlayerJoinEvent`, but the server's PLAY handler takes packets as soon as the login ends, and a
client can have sent many by then (the packets wait in the socket while the server sends the join). Those were not
judged at all. Now, for a connection that logged in under the running plugin (not players online at a `/reload`,
who get no session), the bridge judges them without a session: at most 256 packets (chat 20, tab completion 60), no
window click CrasherB never allows, no book edit or sign update (the client is not in the world yet). The rest is
dropped with CrasherA's or CrasherB's mitigation and reported once, when the session sees its first packet. A 1.8.9
client sends a handful there (settings, brand, a Forge handshake of a few dozen, a keep-alive a second in the terrain
screen).

## Measured

All 145 uploaded traces and the corpus (incl. Clumsy lag, packet loss, Blink/FakeLag bursts): **0 failures** in A, B
and D. `CrasherChecksTest`: 150 packets a second for 10 minutes and a 25 s stall burst pass, a 20,000-a-second flood
fails (one report), every vanilla click shape passes, out-of-range buttons/slots/modes fail, book and sign spam and
oversized books fail, anvil typing passes, NaN/infinite/out-of-world numbers fail.

No crasher traces exist; `LiveCrashTest` runs the attacks on a real server.
