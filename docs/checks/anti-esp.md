# Anti-ESP / anti-Nametags (packet spoofing)

Code: pure decisions in `core/.../shield` (`MetadataSpoof`, `EquipmentSpoof`, `Pseudonyms`, `PlayerEntities`,
`ShieldSettings`), packet rewriting in `platform-spigot18/.../EspShield`, called by `OutboundBridge`.

This is not a check: nothing is detected or alerted. Every client is told less about **other players**, so ESP,
Nametags, ArmorHUD and health-display modules of cheat clients have nothing useful to show. Vanilla clients look the
same, except where noted below.

## What is rewritten

Only packets about entities this client was sent as players (`S0C SpawnPlayer`, Citizens NPCs included), and never
the client's own entity. Mobs, horses, armor stands and the client's own health (`S06 UpdateHealth`) are never
touched.

| Option (`anti-esp.`) | Default | Packets | What the client gets |
|---|---|---|---|
| `health` | on | `S1C EntityMetadata`, metadata in `S0C` | Health (index 6) is always 20.0. A player at or below 0 keeps the real value, so the death animation plays. Absorption (17) is 0. |
| `effects` | on | `S1D EntityEffect`, `S1E RemoveEntityEffect`, metadata | Effect packets are dropped; potion particle color (7) and ambient flag (8) are 0. Index 0 (flags, invisibility) is untouched. |
| `equipment` | on | `S04 EntityEquipment` | Armor and held item keep their type. Items with durability are sent undamaged; for other items the damage value is the variant (wool color, potion type, notch apple, skull type) and is kept. All NBT goes, enchantments included, except an empty `ench` list on enchanted gear (glint only, no enchantment or level), `display.color` (dyed leather, so team armor still looks right), `SkullOwner` (worn heads) and `BlockEntityTag` (banner patterns). |
| `names` | off | `S38 PlayerInfo` (add), `S3E Teams` (modes 0, 3, 4), `S3C UpdateScore` | Other connected players are added under a pseudonym (8-12 letters and digits, no shared prefix): same UUID and skin. Team member lists and score holders that name an online player are rewritten to the same pseudonym, so team colors, prefixes, hidden nametags and below-name scores keep working. |
| `show-real-name-in-tab` | off | with `names` | The tab entry's display name is set to the real name (only when the server set none). |

Defaults: health, effects and equipment change nothing a vanilla player can see on another player, except that
other players' potion particles disappear. Names change what legitimate players see, so they are off.

### Pseudonyms

- Derived, not random: HMAC-SHA256 of the server's secret (`plugins/AntiCheat189/pseudonym.key`, created on first
  start), the viewer's UUID and the target's UUID. One viewer always sees one player under the same name, across
  rejoins and restarts, so friend lists, target filters and middle-click friends keep working (the friend is saved
  under the pseudonym, which never changes for that viewer). Deleting the key file gives everyone new names.
- Per viewer: two clients see the same player under different names, so colluding cheaters cannot share a table, and
  the real name cannot be derived without the key.
- Team filters: team member lists are rewritten to the same pseudonyms, so team colors and prefixes (and filters that
  read them) stay as the server set them.
- Friend lists made under the real name (before `names` was turned on) do not match the pseudonym; the player has to
  add the friend again once.
- At most 16 characters, unique per viewer, never the name of a player online when it is assigned.
- The viewer's own entry, NPCs and fake tab entries (UUIDs without a connection) keep their names.
- `names` is read when a client logs in and kept for the whole connection: switching it only affects players who
  join afterwards. A client that mixed real names and pseudonyms would lose its team colors.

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

- **Positions are not hidden.** Box/tracer ESP still works: every tracked player's position is sent. Hiding it would
  need server-side visibility culling (not sending players the client cannot see), which this does not do.
- **Below-name / tab health objectives.** A scoreboard objective showing health (`/scoreboard objectives add hp health`,
  display slot `belowName` or `list`) sends the real health as a score. Remove such objectives if health matters.
- **Enchanted or not** is visible through the glint (empty `ench` list), like for a vanilla player. Which
  enchantments and levels are never sent.
- **Max health** (`S20 UpdateAttributes`, `generic.maxHealth`) is still sent.
- **Names leak through chat, death and kill messages, `/msg`, tab-complete** (`S3A`) and any plugin message that
  contains them. The shield does not touch chat. Players typing a pseudonym into a command get "player not found".
- **The name spoof is all or nothing**: legitimate players see pseudonyms too, in nametags and the tab list. The tab
  list sorts by team then name, so players inside a team appear in random order.
- **`show-real-name-in-tab` defeats the spoof**: the tab list maps UUID to the real name, and a cheat can read it (or
  look the UUID up at Mojang). The tab entry also loses its team color when a display name is set.
- Tab plugins that set display names containing the real name leak it the same way.
- A team packet that names a player before that player is online (some plugins pre-create teams) is not rewritten.
  NPC names are never spoofed, so plugins that hide NPC nametags through teams keep working.
- **Item and armor types are not hidden**: the client renders the same equipment packet a cheat reads, so a
  diamond chestplate must be sent as one.
- Damage values of non-damageable items are kept: a held potion still shows its type (needed for rendering).
- Equipment is only rewritten for players; armor stands holding gear are untouched.
- Clients joining through ViaVersion get the same rewrite (the shield works on the 1.8 packet). Not yet tested live.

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
