# BlockHit

## BlockHitA: block held on the server through held-back packets

**The cheat.** The server halves the damage on a player blocking with a sword, and decides it when the hit lands. A
client that blocks and then holds back its own packets (Blink/FakeLag timed to the block) stands as "blocking" on the
server for the whole hold, while it keeps hitting on its own screen. When the packets come out, release and hit come in
one burst. A vanilla 1.8.9 client cannot hit while blocking (the attack key is ignored while the use key is held), so it
must always release first.

**Episode.**
1. The server's view: the client is blocking (`C08` with a sword, no release yet) when its flying packets stop for
   150 ms-2 s.
2. The server's knockback for at least one hit on the player was written in that gap.
3. The transaction answers in the burst are more than 150 ms above the fastest recent round trip, and that is at most
   80 ms (a stable connection, otherwise not judged).
4. Within 3 ticks after the gap come a release and then a hit.

Each episode adds 1; every tick subtracts 0.002 (0.04 per second). Threshold 2.5: the third episode within about 25 s
is confirmed.

**Measured (2026-11-17).** 0 failures on all 136 project traces and the corpus. Only a few traces have blocks with a
known item (`traceItemUse`), and none cheat, so the check is only simulated (`BlockHitChecksTest`: a block held through
hits is confirmed; a lag spike without release+hit and vanilla blockhitting pass).

**Known false positives (theoretical).** A legit blockhitter on a connection that stops both ways for 150 ms+ three
times within ~25 s, right while blocking and getting hit, who releases and hits right after. The demand for a stable
floor (≤ 80 ms) and three episodes makes it rare; hence alerts only (ban-vl 0, `mitigate: false`).

**Trace tip.** A trace with a client doing it (`/ac trace <player>` while you get hit and block) can validate the
limits and decide whether the check can stand alone.

## 1.9+ clients (from 2026-12-22)

They block with what ViaVersion gives them (a shield up to 1.21.3, the sword from 1.21.4; `docs/checks/autoblock.md`) and
cannot attack while they do either. Only flags. A 1.9-1.21.1 client that stands and blocks sends no flying packet, so a
gap between those is no hold. For a client that skips idle ticks the hold is a silence of everything: it answers the
server's transaction every tick, moving or not. ViaVersion's idle packets are not the client's and do not end one.

`ModernBlockHitTest`, 9 releases, pings of 10, 25 and 40 ms, walking and standing still: six held blocks are flagged
everywhere; six ordinary blocks through a hit with 30 ms of jitter never fail. No real 1.9+ trace with blocks yet.
