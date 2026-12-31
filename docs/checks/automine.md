# AutoMine: AutoMineA to AutoMineE

Bots that walk and dig by themselves, and macros. They dig as fast as vanilla, in reach and with their look turned to the
block, so that FastBreak, Nuker and Interact have nothing to say. Code: `core/.../check/automine/` (`AutoMineChecks`;
`BlockBait`, `BaitCell`, `MiddleAim`, `TurnRoute`, `ShakenLook`, `MiddleWalk`), the bait in
`platform-spigot18/.../MineBaitService`. Alerts only, ban-vl 0, nothing cancelled. 1.8, 1.7 and 1.9+ clients on a 1.8
server, 1.16.2+ clients on a modern one.

| Rule | Fails | Targets |
|---|---|---|
| AutoMineA | digs a block only its own client was shown, behind and above it | bots that search the world for the next block: Nuker, mining bots |
| AutoMineB | the look goes exactly through the middle of each new block | bots that work out a rotation to the block (Wurst's nukers, Baritone, most mining mods) |
| AutoMineC | turns end on exactly the same yaw and pitch over and over | macros on a fixed route |
| AutoMineD | the look shakes from side to side every tick and hardly moves up or down | bots that walk or dig with a random offset on their yaw (Baritone) |
| AutoMineE | walks with every new yaw exactly to the middle of a block beside it | bots that follow a path (Baritone without the offset) |

**What they cannot tell.** A mod that only holds the mouse button down on whatever is in the crosshair (AutoMine in Wurst
and ForgeHax) sends what a finger on the button sends, and so does a macro that never turns. Nothing in the packets differs.

## AutoMineA: the bait

**The block.** While a player starts 8 or more digs with at most 2 s between them, its client alone is sent one more of the
block it is digging (`S23`), every 30-60 s at random, and at most 80 server ticks later (time for a bot to dig six blocks of stone first) the air that is really there. The server's
world never changes, nobody else sees it, and digs at it stop in `InboundBridge`. A transaction follows both packets, so
the check knows when the client had the block.

**Where** (`BaitCell`): the nearest air to the eye that is

- wholly behind the plane through the eye across the look (0.4 blocks behind it): no field of view shows it;
- 3 or more blocks above the feet: a player who turns round while digging does not sweep the crosshair over it, and
  walking and jumping do not reach it. It goes at once when the player rises by 0.3, and 10 ticks after the player has
  turned to it: a bot has started on it by then, a person has hardly had time to see it, aim and dig;
- as near as it gets: one farther than 2.5 blocks waits for a better moment (about 8 s on average), because a bot digs
  the nearest block first;
- at most 4.3 blocks from the eye with nothing in between, since LiquidBounce's Nuker leaves out what it cannot see.

A two-high tunnel has no such place, so nobody is baited there. A nuker clears the space around it by itself. No bait for
players who fly, ride, stand in the air or have `cryon.bypass`, nor of sand, gravel or a block that is no full cube.

**Buffer.** A bait dug adds 1, one left alone while the client started on two other blocks takes 0.25 off (a bot digs nearer
blocks first and does not take them all), threshold 2.5: the third is confirmed. A bait says nothing if the player stopped
digging, was teleported, or something was built there.

**Staff test.** `/cryon probe <player> automine` sends one bait as soon as the player digs in the open (waits 60 s), also
with AutoMineA off, and tells the result. It never counts.

**Watch only.** With [`watch-only`](../CONFIG.md#watch-only) on, no bait is sent, by itself or by a probe, and one that is
out is taken back.

**Can be noticed.** In third person (F5) the block can be seen for up to four seconds, and under open sky the ground below it is a
shade darker.

## AutoMineB: the middle of the block

**Rule.** At each START on another block than the last, after a turn of 1+ degree, the look is compared with the angles to
seven points: the middle of the block and of its six faces, from the eye before and after the tick's movement. Within 0.005
degrees on both axes is exact (weight 2), within 0.1 close (weight 1; a rotation rounded to mouse steps), anything else
takes 0.5 off. A lone one counts only once another comes with it (a close one at the next block, an exact one within three),
since a hand has one now and then. From 2026-12-30 the next one must also fit in the same way (which eye height, before or
after the movement, sent before or after the dig): a bot works every look out alike, and a hand's second one by chance does
so in 1 of up to 9 ways (the packet fuzzer had two in a row). Threshold 4.5: three exact ones, or five close ones in a row.

**By hand** (all bundled traces, 734 newly dug blocks): 70 within half a degree, 0 within 0.1. That spread leaves about 1 in
250 within 0.1 degrees and 1 in 100,000 within 0.005 (the packet fuzzer had one in 300 sessions), and five close ones in a
row by chance 1 in 10^12. A look the server set (a teleport to the mine) is not aimed.

## AutoMineC: the same turns again

**Rule.** A turn is 30+ degrees of yaw between two rests of 5 ticks, at most 5 s after a dig. It fails if it ends within 0.001
degrees of the yaw (whole turns aside) and on the very pitch of one of the last 8 turns. Weight 1, any other turn takes 1 off,
threshold 3.5: the fourth in a row.

**By hand** (all bundled traces): 264 turns, 0 came back even to an earlier yaw. A mouse adds whole steps to wherever the
look was, on both axes. Rotations set by the server are no turns, so a mine reset that teleports players does not count.

## AutoMineD: the shaking look (2026-12-31)

**Why.** Software that walks or digs by itself works its yaw out again every tick, and adds a random offset of about a degree
so that no two ticks look alike. The offset is new each tick, so the yaw goes back and forth all the time. The pitch it leaves
alone until it needs another. A hand turns one way for several ticks, and moves the mouse up and down too.

**Rule.** The look is judged in windows of 40 ticks one after another, whatever the player does. A window fails if

- 20 or more of its ticks turned sideways alone, by at most 3 degrees, with the pitch the same to the last digit,
- 10 or more of those turned back from the tick before, and
- at most a third as many ticks moved up or down.

Weight 1, a window with 10 or more turns that does not fail takes 0.5 off, threshold 2.5: three windows, six seconds.

**What says nothing.** A window with more than four clicks: a hand that clicks as fast as it can shakes the mouse as well. A look
the server set, a vehicle's and a spectated entity's.

**Measured.** Recordings of a bot that walks, digs and tunnels: 60-100 % of the windows fail, and it is confirmed 6-25 s after it
starts. By hand: 0 of 17,083 windows in all bundled traces and 0 in five recordings of players who walk, dig and bridge; the
nearest had 8 ticks that turned back.

## AutoMineE: the middle of the next block (2026-12-31)

**Rule.** Of ten new yaws in a row while walking, eight or more go within 0.1 degrees to the middle of one of the eight blocks around
the player, from where the tick before ended. A yaw that already went to one before it turned is left out: a player put down in
the middle of a block has that. Weight 1, any other ten take 0.5 off, threshold 2.5: three times.

**Measured.** The same bot without the offset: more than nine in ten of its turns, confirmed after 11 s. By hand at most 3 of 167.

## On a modern server (2026-12-30)

- **B to E** judge as on 1.8.8, from the client's own eyes.
- **A** shows one more of the block last dug as the server itself numbers it (`ServerEngine.baitState`): any block that fills
  its cell and does not fall. It goes into plain, cave and void air down to the world's lowest layer.
- A dig at the bait is not stopped on its way in: the server owes every dig an answer, and finds air there.
- Only for eyes 1.2-1.7 blocks above the feet: a player of another scale, or one who swims or crawls, has the bait elsewhere
  on its screen.

Measured on Paper 1.20.6, 1.21.11 and 26.4.1 (`LiveModernMiningTest`, 1.21.11 clients): a hand that digs every block it
turns to, 89-107 blocks a run, 0 flags; a module that digs the ores in reach is confirmed by its second hidden block
every time (AutoMineA), and AutoMineB sees its rotations.

## Tests

`AutoMineChecksTest`, `BaitCellTest`; simulator: `sim-legit-mining-baits` (by hand, baits right behind it), `sim-automine-*`;
`-Dlive.scenario=automine`: a hand and a mining bot, both at the pickaxe's speed, on a real 1.8.8 server: no flag by hand,
the bot takes the baits. `BotLookTest`, simulator `sim-path-bot` and `sim-path-bot-exact`: a bot that walks from block to
block and digs, with the offset and without.
