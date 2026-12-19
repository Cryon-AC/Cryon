# Crasher

Packets that only exist to lag or crash the server. Unlike the other families every failing packet is **dropped**
before the server handles it when `mitigate` is on (default), because the damage is done the moment the server
processes it. No kick and no ban (ban-vl 0); alerts are rate-limited (a flood reports at most once a second).
Checked in `InboundBridge` on the network thread, O(1) per packet, no allocation unless a failure is reported. Only
native 1.8 clients (like every other check except Reach/Hitbox).

## CrasherA: packet flood

Every client packet takes a token from a bucket of 2,000 that refills at 200 a second (`margin` adds packets a second).
A 1.8.9 client sends at most ~150 a second: 20 flying, the answers to the server's transactions and keep-alives, clicks.
Measured on all uploaded traces: legit maximum **148** packets in any second; the largest burst at all is 604 in a
second, Vape FakeLag Dynamic releasing what it held. After a stall of the uplink the client delivers what it held at
once; at ~65 packets a second the burst covers a stall of ~30 s, the server's read timeout. A packet with no token
fails and is dropped (neither the checks nor the server see it).

## CrasherB: window click a client cannot send

`GuiContainer` sends modes 0/1/4 with buttons 0-1, mode 2 with a hotbar index 0-8, mode 3 (pick block) with a mouse
button 0-15, mode 5 with the drag stages 0-2, 4-6, 8-10, mode 6 with button 0. Slots are 0-89 (a double chest with the
inventory) or -999 outside the window, which only modes 0, 4 and 5 use. A mode-2 click with button 9+ throws an
`ArrayIndexOutOfBoundsException` on the 1.8.8 main thread, which is how click crashers lag it (each throw is logged with
a stack trace). Exact. Not judged in creative (the creative inventory clicks on its own terms).
Measured: every window click in all traces (modes 1/0, 2/1, 2/2, 4/0, 4/1; slots 5-42) passes.

## CrasherC: books, signs and plugin messages

- Book edits (`MC|BEdit`, `MC|BSign`) and sign updates (`C12`) are sent once per closed editor, which needs a right
  click (4 ticks apart): a bucket of 6 refilling 5 a second.
- Other plugin messages: a bucket of 64 refilling 20 a second (an anvil sends `MC|ItemName` per key; Forge's login
  handshake sends a few dozen at once).
- The book itself is read with PacketEvents (1.8 item format, at most 32,767 bytes, the server's own payload limit):
  more than 50 pages, a page over 256 characters or a title over 16 characters fails (`GuiScreenBook` limits).
  A payload that is not a readable item is left to the server.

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
pass; 100 commands at once and 500 tab completions at once fail). Wanted: live test with a legit player spamming a
clickable chat command and holding Tab.

## Measured

All 145 uploaded traces and the corpus (incl. Clumsy lag, packet loss, Blink/FakeLag bursts): **0 failures** in A, B
and D. `CrasherChecksTest`: 150 packets a second for 10 minutes and a 25 s stall burst pass, a 20,000-a-second flood
fails (one report), every vanilla click shape passes, out-of-range buttons/slots/modes fail, book and sign spam and
oversized books fail, anvil typing passes, NaN/infinite/out-of-world numbers fail.

No crasher traces exist (a trace of a crash client would need a test server that may go down). Wanted: live test with
a known crasher (book, window click, payload flood) on a test server.
