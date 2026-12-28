# Evidence of small holds (BacktrackI, BacktrackJ, FakeLagE)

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

- **Keep-alives.** The client answers them on its network thread, so its frames have no part in them. One in 225 ms
  counts. The plugin writes more while the client is silent, which is when a busy line is slowest, and a player with long
  frames in fights is silent more often there.
- **Transactions.** Twenty a second, but they wait for the client's next frame. Its ticks wait for the same frame, so
  what the ticks were later by is taken off. They do not count where the keep-alives clearly show no lift (a slow
  computer), nor the keep-alives where the answers clearly show none. Around own hits they count only when the
  keep-alives are above the limit themselves, because 1.9+ ticks are often not known there.
- **The client's ticks**, by its own clock. They tell whose packets were held: its own (FakeLagE) or the server's
  (BacktrackI). A 1.9-1.21.1 client sends nothing while it stands still, and the clock goes on over such a gap
  (`OwnClock`).
- **Slow frames or a held batch?** Frames as long as a tick make the ticks late too, and so does a FakeLag that lets go of
  everything at once: in both, every answer comes with a tick. The keep-alives tell the two apart (`Batches`): only the
  FakeLag brings them with the ticks as well.

Where the ticks are not known, or the keep-alives do not say, it is BacktrackI, and the flag says "own ticks not known: may
be FakeLag".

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
- **What the line does by itself is learnt from the calm play** (`Moods`): how often 5 s of it are slower than the rest, and
  how far one calm play stands from the ones before and after it, compared just as a fight is. A line that is slower now
  and then without any fight needs more fights to fail. Calm play only measures the line and never fails by itself, and
  a line that swings does not hide a hold smaller than its swings.
- One fight weighs at most a little more than another, no lift counts for more than 60 ms, and more of the fights must be
  later than the line's own moods explain (5 of 5, 9 of 12, 13 of 24 on a quiet line). That holds back a line with a download half
  of the time, which the first fights show no other way.
- A fight has at least 30 keep-alives (7.5 s), longer than the 5 s by which the calm play shows the line. The next chunk of
  a stream makes all of a shorter one slower, and never all of a calm play. Short fights are taken together, for up to
  three minutes, until there are enough.

## Each fight by itself

A mean over all fights says little about a hold that is on in some of them only, and a cheater can pull it down with
fights that are earlier than a calm play it holds. So the fights with calm play around them are judged one by one as
well (`FightOdds`): was this one later by 8, 16 or 32 ms, and how often is the line that by itself?

- Later means both the fastest and the middle packets. A hold moves the whole fight; Wi-Fi bursts, lost packets and
  streams move the middle and leave the fastest where they were.
- How often the line does it is counted in the calm play (`Moods.moved`), in stretches of 5 s and from one calm play to the
  next, for a line that changes more slowly than that. Both show about half of what a fight gets: a stretch is part of the
  calm play it is held against, and a fight is shorter than the calm play around it. So a fight that is later by 32 ms is
  held against calm play that is later by 16. In 720 simulated hours on 60 kinds of line, honest fights were never later
  more often than the calm play was, and on most lines not once in 1,250 fights.
- Each fight makes a hold that is on in all, half or a quarter of the fights so many times as likely or unlikely. The
  logarithms are added up and never go below 0, so honest fights first are no credit. It fails at one in ten million
  for each of the nine that are looked at.

## What it remembers

| When | What happens |
|---|---|
| The fights so far speak against a hold | they are left out, and only what they say of the line is kept. The next fight starts from nothing, so an hour of honest play is no credit for a cheat that is turned on after it |
| The evidence is enough | it fails once and all of it is cleared, what is there of a fight still on included. The next failure takes new fights, so a player that turns the cheat off is not reported for it again |
| Every fight | the last hundred or so count. Each time the evidence starts again is one more chance for the moods, so it then takes a little more |

`FightHistoryTest` holds it to that: a cheat turned off, on after 10 and 40 honest minutes, and on and off again; a new
world for every fight; a line whose ping steps at any time; and short fights on a line with a stream.

## Between sessions

BacktrackJ goes on where the player's last session ended. What is kept per player (`Suspicion`, in `profiles.dat`) is
two numbers and a time: how many times as likely its fights are with a hold as without, as a logarithm, for the last
session and for those before it. A normal ping is not kept for this: it is wrong on another line, and whoever cheats from
the first day would teach it.

| When | What happens |
|---|---|
| A session ends | its fights are added. A cheat may be on in three of ten sessions, so an honest one takes off at most 0.15, and it never goes below 0 |
| The player comes back within ten minutes | the same session goes on, so a relog does not start it over |
| Time passes | half is left after 14 days, nothing after 35 |
| A check fails for the fights | all of it is used up, here and in the store |
| It is judged | the session itself has to show a hold (one in 10^3), and at most 10^6 comes from earlier ones, so old suspicion alone never fails |

Within a session `SessionOdds` expects a cheat to be turned on and off now and then. The start over at 0 that `FightOdds`
does is not right here: over many sessions it would add up chances. Whoever comes back again and again is on
a line that is not known yet each time, so until a minute of its calm play is seen it counts as one that a download makes
slower in three of ten fights (`Moods.movedOverSessions`).

It fails at one in 10^9 and only logs until real players have shown that this holds. `FightSessionsTest` has a cheat too
seldom for one session, relogs, honest players over many sessions and one that stopped.

The smaller a hold is, the more fights it takes. Requires more testing.
