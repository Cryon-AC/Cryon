# Anti-ESP / anti-Nametags (packet spoofing)

Code: pure decisions in `core/.../shield` (`MetadataSpoof`, `AttributeSpoof`, `EquipmentSpoof`, `HiddenScores`, `DrawnScores`, `NameTags`, `AliasCodes`, `SortTeams`,
`PlayerEntities`, `ShownPlayer`, `ShieldSettings`), packet rewriting in `platform-spigot18/.../EspShield` (names: `NameShield`, `NameStands`, `ScoreShield`), called by
`OutboundBridge`. What one client was sent of the others is its `ShieldView`.

This is not a check: nothing is detected or alerted. Every client is told less about **other players**, so ESP,
Nametags, ArmorHUD and health-display modules of cheat clients have nothing useful to show. Vanilla clients look the
same, except where noted below.

## What is rewritten

Only packets about entities this client was sent as players (`S0C SpawnPlayer`, Citizens NPCs included), and never
the client's own entity. Mobs, horses, armor stands and the client's own health (`S06 UpdateHealth`) are never
touched.

| Option (`anti-esp.`) | Default | Packets | What the client gets |
|---|---|---|---|
| `health` | on | `S1C EntityMetadata`, metadata in `S0C`, `S20 UpdateAttributes`; with `names` also `S3C UpdateScore` | Health (index 6) is always 20.0. A player at or below 0 keeps the real value, so the death animation plays. Absorption (17) is 0. The maximum health is not sent. Scores that tell a health are 20 (below). |
| `effects` | on | `S1D EntityEffect`, `S1E RemoveEntityEffect`, metadata, `S20` | Effect packets are dropped; potion particle color (7) and ambient flag (8) are 0. Index 0 (flags, invisibility) is untouched. The movement speed is not sent: its modifiers name Speed and Slowness. |
| `equipment` | off | `S04 EntityEquipment` | Armor and held item keep their type. Items with durability are sent undamaged; for other items the damage value is the variant (wool color, potion type, notch apple, skull type) and is kept. A stack is sent as one item: vanilla draws no number on it. All NBT goes, enchantments included, except an empty `ench` list on enchanted gear (glint only, no enchantment or level), `display.color` (dyed leather, so team armor still looks right), `SkullOwner` (worn heads) and `BlockEntityTag` (banner patterns). |
| `names` | on | `S38 PlayerInfo` (add, display name, remove), `S0C`, `S13`, `S15`, `S17`, `S18`, `S1B`, `S1C`, `S3E` (read only), `S3B`, `S3C`, `S3D` | Other connected players are added under made-up names (`#K3X0QZANTICHEAT`), same UUID and skin; the nametag of each is hidden by a client-only team. The real name is drawn at vanilla's height by an invisible armor stand that follows the player, and is the tab entry's display name. |
| `behind-walls` | `sneaking` | Every packet that names the player | A player the client cannot see behind full blocks is not sent at all: `sneaking` only those who sneak, `all` everyone, `off` nobody ([below](#players-behind-walls)). |
| `fake-name` | `ANTICHEAT` | | What the made-up names end in: 1-16 of `A-Z a-z 0-9 _`, of which the first 9 are used; anything else falls back to `ANTICHEAT` (logged). |

Defaults (the owner, 2026-12-20): health, effects and names on, equipment off. Health and effects change nothing a
vanilla player can see on another player, except that other players' potion particles disappear.

### When a value changes

The server sends a health, an absorption or a potion color each time the real one changes, and the replaced value is the
same every time. It is therefore sent once: an entry the client holds already is left out, and a packet with nothing else
in it is not sent (`ShownPlayer`). A new entity (`S0C`) starts from nothing, and after a death (`S19` status 3, where the
client sets the health to 0 itself) the next health is sent.

### Scores

A server can show health on the scoreboard: hearts (criterion `health`) or a number, below the name or in the tab list.
Vanilla looks that number up under the profile name. With `names`, `DrawnScores` keeps what the server sends and gives it to
the client where vanilla would draw it: in the tab list as a score of the made-up name, below the name on a stand of its own
(below). What the server shows itself is no secret, so both are the real values; the health of the entity stays 20.

The score under the real name only serves a client that reads the packet. `HiddenScores` sends it once as 20 (0
or less stays), for players who are on the server. Not touched: the viewer's own score, NPCs, lines of text, and every objective
in a sidebar, which vanilla draws with all its names. If an objective moves to a sidebar, the real scores follow at once.
Without `names`, and for 1.7 clients, every score stays as the server sends it.

### Names

What a Nametags or Teams module reads is the entity's name: the profile name from `PlayerInfo` and the scoreboard
team of that name. Every other player is therefore sent under a made-up name, new at each join and for each viewer: `#`, six
letters or digits, and `fake-name`. So:

- **Nametags** draws something like `#K3X0QZANTICHEAT` over every player. Health is fake (`health`).
- **Teams** (scoreboard or name color) finds no teammate: the made-up names are in client-only teams, which the
  viewer is never in and which carry no color.
- **Friend lists and target filters keyed by name** match no one.

Legit players still see who is who:

- **Over the head, at vanilla's height**: the client-only teams (nametag visibility `never`) stop vanilla from drawing the
  made-up name; Nametags modules ignore
  team visibility. An invisible marker armor stand carries the label vanilla would draw: team prefix, real name,
  suffix. The 1.8.9 client sizes a marker 0 x 0 (`EntityArmorStand`, checked in the 1.8.9 client jar) and draws its
  label 0.5 above its feet; vanilla draws a player's at 1.8 + 0.5. The stand therefore stands 58/32 above the
  player (1.8125, 0.4 mm higher than vanilla) and gets the same relative moves and teleports (+58/32), so the
  client's `serverPos` of both stay that far apart and both interpolate in 3 steps. No gravity flag: the client never
  moves it by itself. While the player sneaks the stand drops 4/32 with it (`RenderPlayer` draws a sneaking player
  0.125 lower) and its label is dimmed, not through walls, as vanilla. The label follows the team's nametag
  visibility (`never`, `hideForOtherTeams`, `hideForOwnTeam`) and is hidden while the player is invisible (unless a
  teammate may see friendly invisibles). Team changes update it at once.
- **On a vehicle**: the server stops moving a riding player, so the stand rides the player meanwhile (label about
  0.45 lower than vanilla) and gets off with it.
- **The line below the name** (`belowName` objective): score and title on a second stand at the name's height, and the name
  0.28 higher, as `RenderPlayer.renderOffsetLivingLabel` draws them: to viewers nearer than 10 blocks (gone again at 10.5),
  not while the player sneaks or its name is hidden. The distance is looked at once per tick, when the client answers it.
- **Tab list**: the entry's display name is the same label (unless the server set its own display name), its score is the
  server's, and its place is the one the real name has. The client sorts by the name of the team, then that of the
  profile (`GuiPlayerTabOverlay`). Each real team therefore has a client-only one whose name sorts right behind it (the name and
  U+0001); who shares the viewer's own team is right before or behind it, by name. Within a team the six letters sort as
  the real names do: each lies somewhere between its two neighbours', and tells nothing else. Names that begin with `#`
  are left out of a sidebar by the client.
- Chat, kill messages, `/msg` and tab-complete are not touched.

Stands use negative entity ids (`Integer.MIN_VALUE + player id`), are sent silently after the player's packet and
go in the same `S13` that destroys the player. Cost per viewer: one extra relative move per relative move of a
renamed player (one reused packet object per stand, no allocation in the shield), one teleport per teleport.
Scoreboard teams are read, never rewritten.

- `names` is read when a client logs in and kept for the whole connection: switching it only affects players who
  join afterwards.
- The server sends its teams, objectives and scores with the login, before the session starts in the join event.
  `EspShield.beforeSession` reads them from the first packet on.
- 1.7 clients (ViaRewind) keep real names: ViaRewind turns armor stands into holograms of other entities, whose
  label height differs.
- The viewer's own entry, NPCs and fake tab entries (UUIDs without a connection) keep their names.

## Modern servers (1.20 and newer, 2026-12-30)

`ModernShield` does the same there with `health`, `effects` and `equipment`, by the same rules (`MetadataSpoof`,
`ShownPlayer`); every other player's name and score stays as the server sends it. A 1.8 client there is shown the
others as on a 1.8 server, names and scores too.

| Option | What differs from a 1.8 server |
|---|---|
| `health` | The health is metadata index 9, the absorption 15 (17 from 1.21.9 on). The server tells only what differs from a new player's, so an absorption is never told at all. The attributes `max_health` and `max_absorption` are not sent. |
| `effects` | Index 10 is a color up to 1.20.4 and the list of particles from 1.20.5 on, 11 whether they are ambient. Not sent: `movement_speed`, `attack_speed`, `attack_damage`, `luck`, `jump_strength` and `safe_fall_distance`. |
| `equipment` | `ModernGearStrip`: from 1.20.5 on the components that never show go (damage, enchantments, name, lore, attributes, contents of a shulker box, bundle or book, a plugin's data) and `enchantment_glint_override` keeps the glint; up to 1.20.4 only the tags that show stay, with one empty enchantment for the glint. Trim, dye, potion, patterns and models stay. Not sent: the attributes of armor and enchantments (`armor`, `sneaking_speed`, `water_movement_efficiency`, ...). |

The scale and how far a name tag shows are attributes a client draws other players by: they always stay. What Cryon
itself needs of the others it reads before the packet is changed.

## Players behind walls

What the client is never told, ESP, tracers and radars cannot draw. Code: `SightService` (each tick), `ViewerSight` (one
player), `HiddenPackets` (the packets), and in the core `SightLine` and `EyeReach`.

**When.** A player is hidden only while full opaque blocks stop *every* line from *every* point the viewer's eye can be
at when the next packet arrives to every point of the body, arms and weapon included. How far the eye can get follows from
its speed, vanilla's acceleration, effects and the round trip, and ends at walls. So a player is sent before a line to it can
open, and one whose arm shows at a corner stays. Glass, leaves, slabs, stairs, doors and chests hide nobody. In a simulated town at 150 ms
one ray from eye to body hides 59 % of the players out of sight and shows 12 % of the others late; the proof hides 88 %
and shows none late (`SightLineTest`).

**What the client does first** (`ViewerActs`). A block it digs is gone on its screen a trip before the server takes it away: that
block counts as open from the START of the dig until the client lets go. Nobody is hidden from a viewer who was pushed harder
than a hit does (launch pads, blasts) until its next moves are in the server's world. Shown about a round trip late is still who
stands behind a block that breaks at once.

**Whom.** `sneaking` (default) keeps vanilla's rules: the name of a standing player shows through walls anyway, that of a
sneaking one does not. With `all` names no longer show through walls. Nobody is hidden from a viewer who is dead, flying,
riding or a spectator, and nobody who rides, sleeps, is dead or has a fishing hook out is hidden (a client makes a hook only if it has the
player, so the hook is sent again with it). The line starts at the eye: in third person the camera, 4 blocks behind it, may
look round a corner or over a wall where vanilla would show a player and this does not.

**How.** The server's tracker goes on as before; what it writes about a hidden player is kept back before the core reads it, so to the
checks the client does not have that player either. Hiding sends the client one `S13 DestroyEntities`, half a second after
the player was last in sight. To show it again the server itself sends the player anew (spawn, metadata, equipment), at the place its
later relative moves count from, so the client's copy stands exactly where it should.

**Modern servers** do the same for their own clients and for 1.8 clients on them (`ServerTracker`, `ModernOutboundBridge`). What hides
is the server's own list of whole opaque blocks (`BlockState.isSolidRender`); for a 1.8 client also what ViaVersion shows it
must be one. Nobody is hidden from or while being a player who glides, swims, levitates or is larger or jumps higher than usual.

**Cost.** Main thread at the end of the tick, shared with the drain threads; `/cryon perf` shows it as `players behind
walls`. With 80 fighting players in range of each other: 0.4 ms per tick with `sneaking`, 1.0-1.7 ms with `all`. Hidden
players are judged every tick, the others every fourth.

## Ordering and threads

`OutboundBridge` runs at PacketEvents MONITOR priority (after every other plugin) and feeds the core first; the shield
runs at the end of the same call. Checks, traces and `/ac debug` therefore always see the real values.

PacketEvents decodes the bytes being sent to one connection, so every connection rewrites its own copy: a packet the
server broadcasts to many trackers is never shared, and the server's packet object is never modified. A packet is
re-encoded only when something actually changed; metadata, equipment and effect packets are skipped after reading
just their entity id when it is not a player. All state (player entity ids, pseudonyms) belongs to the viewer's
network thread; the name lookup (`SessionRegistry.onlineUuid`) is a concurrent map. No Bukkit API is used. If a packet
cannot be rewritten it is sent unchanged and the error is logged once.

## Known leaks and gotchas

- **Positions** are hidden only as far as `behind-walls` goes: a box or tracer still finds everyone the setting leaves
  out (with `sneaking`, those who do not sneak), and everyone in the open.
- **Enchanted or not** is visible through the glint (empty `ench` list), like for a vanilla player. Which
  enchantments and levels are never sent.
- **The real name is still sent**, on purpose: in the stand's custom name, the tab display name, chat and kill
  messages. A cheat written against this shield can match a stand to the player under it. What the name spoof breaks is
  the standard Nametags and Teams modules, which read the entity's own name.
- **Health the server shows itself** can be read by a cheat as well: in the tab list at any distance, below the name
  within 10 blocks.
- **The line below the name** is not drawn while the player is on a vehicle: a player carries one stand.
- **Teams whose names have 16 letters and differ in the last only** keep their order, but the viewer and NPCs among them
  come first in the tab list.
- **Scores of players who are away** are kept for the first 512 per objective and viewer; anyone beyond them has 0 after
  joining until the server sends the score again.
- A player whose `PlayerInfo` arrives after its spawn packet (some vanish or NPC plugins) gets no stand and shows the
  fake name over its head until it is spawned again.
- **Item and armor types are not hidden**: the client renders the same equipment packet a cheat reads, so a
  diamond chestplate must be sent as one.
- Damage values of non-damageable items are kept: a held potion still shows its type (needed for rendering).
- Equipment is only rewritten for players; armor stands holding gear are untouched.
- Clients joining through ViaVersion get the same rewrite (the shield works on the 1.8 packet).

## Fixed after the first live test (2026-10-21)

- Effects were still visible: `OutboundBridge` decodes effect packets first, which consumes the buffer, so the
  entity-id peek read past the end and the shield gave up. Effect packets now reuse the decoded wrapper.
- Armor tier was still visible by design; a `leather-armor` disguise was tried and removed (legit players saw
  leather too).

## Changed after the second live test (2026-10-22)

- The dummy glint enchantment (shown as Protection I by ArmorHUD) is gone: enchanted gear is sent without any
  enchantment, so cheats cannot tell enchanted gear apart. `keep-glint` and `leather-armor` were removed.

## Changed after live play (2026-10-26)

- Legit players missed the glint on others' gear. Enchanted gear now gets an empty `ench` list: the 1.8.9 client
  draws the glint for any list under `ench`, and ArmorHUD/ESP read zero enchantments. What leaks is only "enchanted
  or not", which a vanilla player sees anyway.

## Fixed 2026-12-26 (#242)

Real values that still reached other clients, each with a test (`EspShieldTest` plays the server's bytes through the
bridge, `LiveShieldTest` a second client on a real server):

- `health`: the maximum health (`S20`), health scores below the name and in the tab list, and the moment a health or an
  absorption changes.
- `effects`: Speed and Slowness as modifiers of the movement speed (`S20`), and the moment an effect comes or goes.
- `equipment`: how many of an item are left in the hand.
- `names`: teams the server sends with the login were not read, so a prefix was missing and a name tag the server hides
  was drawn until the team changed.
- A metadata or equipment packet that the bridge had decoded before went out as it was.
