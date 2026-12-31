# Arrow path blocker

Experimental, off by default (`arrow-path-blocker.enabled`). Not a check: it flags nobody. Mods that draw where a drawn bow
will hit show a line that ends a few blocks ahead.

**How.** Such a mod flies the arrow on the client and stops at the first entity in the way. While a player draws a bow, the
server tells that one client of an invisible magma cube (4.1 blocks wide) across its look. The server itself has none, and
nobody else hears of it.

**Why an honest player never notices.**

- *Clicks and blocks.* The client picks entities up to 3 blocks away and blocks up to 4.5, and refuses to build a block into
  a mob. The nearest side of the cube is at least 6.3 blocks from the eye, plus what the player could run during a round trip
  (`PathCube`), so none of them meets it. Above about 700 ms of ping, on a ride and in creative there is none.
- *Arrows.* A client's own copy of an arrow bounces off any mob. The cube goes the moment the release arrives, before the
  server shoots, and whenever an arrow the client knows of would meet it (`ArrowFlights`).
  They fly by the client's own ticks, so a game that stands still for a moment keeps it away. In a duel between two archers it is
  therefore there for about half of the time a bow is drawn. Switched on, it waits 3 seconds for the arrows already in the air.
- *Being thrown.* It goes before a knockback, an explosion or a teleport.
- *Seeing it.* An invisible mob has no body, shadow or hitbox (F3+B). A magma cube, because it never burns: any other mob
  in lava shows flames. F3 counts one entity more.
- *The other checks* never hear of it, so it is no target for Reach, Hitbox or KillAura. A click on it is dropped, and
  movement checks count it as the hit it was to the client.

1.8 clients and newer on a 1.8.8 server. Not for 1.7 clients (there mobs push each other), and not on modern servers yet. Off in
watch-only mode and for `cryon.bypass`. A player without a drawn bow costs a volatile read a tick.

| Measured | |
|---|---|
| Mojang's code (`ArrowPathOracleTest`) | 3,000 of 3,000 full-draw paths end at it; it stands still and shows nothing in air, stone, water, lava and fire; of more than 50,000 clicks and blocks at the edge of reach none meets it |
| Real 1.8.8 server, two archers shooting at each other for 40 s (`LiveArrowPathTest`), one of whose games stands still for up to half a second about once a second | 64 shots, 0 arrows turned back, 0 flags, never nearer than 8.2 blocks |

Code: `ArrowPathBlocker` in the plugin, `PathCube` and `ArrowFlights` in `core/.../sight`. Requires more testing with real players.
