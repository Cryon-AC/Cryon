# Evidence of small holds (BacktrackI, FakeLagE)

A lag cheat keeps packets for a while. A long hold shows in one packet; one of 10 or 20 ms drowns in what every line
does by itself. The other lag checks ask of each packet, or of a few in a row, whether a line can do that, so there is
always a hold small enough to pass. This model asks another question: **does it happen when the player fights?** A line
has its moods, but it does not know about the fights.

Code: `core/.../check/lag/lift/`. Checks and measurements: [backtrack-fakelag.md](../checks/backtrack-fakelag.md).

## What is compared

| Comparison | Its other side | What it finds |
|---|---|---|
| A fight | the calm play before and after it | whatever is on while fighting |
| Packets that reach the client up to 50 ms after an own hit | the other packets between hits in the same 20 s | Backtrack that holds from a hit on |
| Packets that reach it in the 100 ms before a hit that follows a pause | the same | FakeLag that lets go for its hits |
| Packets among own hits | the breaks of the same 20 s | either, in FFA, where no fight has calm play around it |

Seconds that differ in nothing but the player's own hits have the same line, the same server load and the same
computer, so these leave almost nothing to explain. Three signals are read for each:

- **Keep-alives.** The client answers them on its network thread, so its frames have no part in them.
- **Transactions.** Twenty a second, but they wait for the client's next frame. Its ticks wait for the same frame, so
  what the ticks were later by is taken off. They only count where the keep-alives show the lift as well, and
  keep-alives do not count where the answers clearly show none.
- **The client's ticks**, by its own clock. They tell whose packets were held: its own (FakeLagE) or the server's
  (BacktrackI).

When a packet reached the client is told by the client's own hits (sent + usual round trip - the hit's arrival), so it
does not matter how the round trip is split between the two ways.

## How it adds up

Each fight, or each 20 s, gives one number: how many ms later, with its own error. `LiftEvidence` keeps the weighted
mean of them and how far they stray. The error of a mean shrinks with every fight, so a hold that is always there gets
clearer, however small, and moods that come and go even out. It fails at 6 standard deviations above what an honest
player's computer may add: about one session in a billion if the errors are right.

What keeps the errors right:

- A line whose moods last as long as a fight shows them the other way too: fights that were *faster* than the calm play
  around them. No hold does that, so they set the least error.
- One fight weighs at most a little more than another, no lift counts for more than 60 ms, and at least four of four
  fights (8 of 12, 12 of 24) must have one of their own.
- The last hundred fights or so count.

## Limits

- Anything that is on all the time, in fights or not, is the player's ping and changes nothing here.
- An honest player may be 4 ms later in fights (2 ms around its hits): below that nothing is judged.
- A client whose frames take a tick or longer is judged by its keep-alives only.
