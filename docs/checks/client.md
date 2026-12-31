# Client (ClientA-J)

What the client itself says about itself in plugin messages (`C17 CustomPayload`), and when it is asked (ClientJ). Everything can be forged by a cheat,
so a finding is **a hint, not proof**: each finding is reported once (alert + `violations.log`), nothing is confirmed
alone, no ban (`ban-vl 0`), no mitigation.

| Check | What | Source |
|---|---|---|
| ClientA | The brand contains a banned name (`client.forbidden-brands`). | `MC\|Brand`, sent once by `NetHandlerPlayClient.handleJoinGame`. Vanilla/OptiFine: `vanilla`, Forge: `fml,forge`. |
| ClientB | The Forge mod list has a banned mod (`client.forbidden-mods`, part of the mod id). | `FML\|HS` ModList (discriminator 2), an answer to our probe. |
| ClientC | A banned channel registered (`REGISTER`) or used (`client.forbidden-channels`). | `REGISTER` (NUL-separated) and the channel name of every message. |
| ClientD | The brand does not match the client. | See below. |
| ClientE | The client joined with a protocol other than 1.8 (47) through ViaVersion/ViaRewind. Reported once per join. | PacketEvents' client version at login. |
| ClientF | The Forge version in the mod list belongs to another Minecraft version than the protocol the client joined with. | `Forge <version>` in the `FML\|HS` ModList against the protocol. |
| ClientG | The settings packet is not written by 1.8.9, or never came. | `C15 ClientSettings`, see below. |
| ClientH | The brand names a client (Lunar) whose own channel never came: a borrowed brand. | `client.brand-channels` against `REGISTER`. |
| ClientI | Findings A-H together reach `client.score-threshold` points: one alert with every reason. | Sum of points. |
| ClientJ | The client has a text or a key binding that only a forbidden mod brings (`client.mod-texts`). 1.19.4+ clients on a modern server. | An answer to our question, see "Asking for mods". |

ClientD reasons (each at most once per session):
- `vanilla` as the brand, but `FML|HS` registered (Forge hiding itself).
- `fml,...` as the brand, but `FML|HS` never registered 100 ticks after the brand (fake Forge brand, e.g.
  ClientSpoofer). Forge 1.8.9 registers the channel at login success, i.e. before the brand.
- Vanilla spelled differently (`Vanilla`, `vanilla `): vanilla sends exactly `vanilla`.
- Two different brands in the same connection. The client sends the brand on every JoinGame; a proxy (Velocity) sends
  JoinGame again on server switch, so the same brand repeated is legit and not judged (fixed 2026-11-28, Lunar behind a
  proxy).
- Empty, over 128 characters, control or colour characters (`§`), or not a valid 1.8 string.
- No brand 100 ticks after the first tick, native 1.8 clients only (Via clients are not judged).
- Broken Forge mod list (VarInt/strings do not fit, over 512 mods).

## Hidden and forged clients (ClientG, ClientH, ClientI)
A cheat that wants to hide from staff sends a legit brand (`vanilla`, `lunarclient:...`) and no banned channels. What
it rarely gets exactly right is the rest of what the real client sends on join. Only 1.8 clients (protocol 47) are
judged by G and H; a Via translation writes its own values.

ClientG reasons (each at most once per session):
- The locale is not a language code: 2-3 letters, `_`, 2-3 letters (`en_US`, `fil_PH`, `qya_AA`; case does not
  matter). 1.8.9 sends the code from the language list; empty or free text only comes from a packet the client did not
  build itself.
- View distance outside the slider 2-32 (`GameSettings.Options.RENDER_DISTANCE`, 32 on 64-bit Java and OptiFine).
- Skin parts with bit 7 set: `EnumPlayerModelParts` has 7 parts (bits 0-6). The plugin now stores the raw byte.
- No `C15` 100 ticks after join: `NetHandlerPlayClient.handleJoinGame` always sends the settings right before the
  brand. Packets before the session exists are stored like the plugin messages.

ClientH: the brand contains the left side of a pair in `client.brand-channels` (default `lunarclient=lunar`), but no
registered channel contains the right side 100 ticks after the brand. Lunar registers `lunar:apollo` (older
`Lunar-Client`/`lunarclient:pm`) on every join; a cheat borrowing Lunar's brand to look legit does not.

ClientI: points per finding (A/B/C/F/J 3, H 2, each D and G reason 1, E 0). At `client.score-threshold` (default 3) one
alert per session with every reason so far (at most 8).  No ban, no mitigation. `score-threshold: 0` turns ClientI off.

Not included: GCD/sensitivity as a fingerprint of specific cheat clients (no measured data to compare with; the Aim
checks cover the rotations themselves), and anything that requires seeing the client's screen or process. Injected
cheats in a legit client send exactly the legit client's packets and are only caught by the behaviour checks.

## Version (ClientE, ClientF, `client-version.kick`)
1.9+ clients through ViaVersion are judged with their own release's rules ([`docs/CLIENT-1.9.md`](../CLIENT-1.9.md)) and
stopped like a 1.8.9 client (from 2026-12-26; `mitigation.newer-clients: false` only flags them); 1.7 clients through
ViaRewind get every check with 1.7.10's rules ([`docs/CLIENT-1.7.md`](../CLIENT-1.7.md)). So a cheat client with a
built-in version switcher (ViaMCP in e.g. Rise, LiquidBounce and Raven forks) gains nothing by joining as 1.9+.
- **ClientE** writes every such join to `violations.log`. No chat alert (from 2026-12-26) and no share in the cheat
  rating: a newer version is no sign of cheating.
- **ClientF** catches the version switcher on Forge clients: Forge sends its own version in the mod list (10.12/10.13 =
  1.7, 11.14/11.15 = 1.8, 12-14 = 1.9-1.12). A 1.8.9 Forge (11.15) on a 1.7 or 1.9+ connection is a 1.8.9 client
  posing as another version. An unknown or missing Forge version is not judged. Requires
  `client.forge-mod-list: true`.
- **`client-version.kick`** (default off from 2026-12-26): kicks every 1.9+ client (known protocol above 47) a tick
  after it joins, with `client-version.kick-message` (`%version%` = the version it joined with; `cryon.bypass`
  exempt). 1.8.x, 1.7 (ViaRewind, every check judges it) and clients whose version PacketEvents does not know pass.
  An existing `config.yml` with `kick: true` (the default from 2026-12-16) is set to `false` once
  (`migrations.client-version-let-in`); set it to `true` afterwards to keep 1.9+ out.
- **`client-version.kick-unknown`** (default on from 2026-12-20): kicks a client whose version PacketEvents does not
  know (protocol -1: a snapshot, a number it has no entry for); it has no rules to be judged by. ClientE logs it either way
  ("joined with an unknown version"); let in, only ReachA/B and HitboxA/B judge it.

### ViaVersion on the proxy (from 2026-12-20)
With ViaVersion on BungeeCord/Velocity instead of this server, the server only sees the proxy's 1.8 connection
(protocol 47 for everyone), so a 1.21 client would be judged by the 1.8.9 rules. `ClientVersions` reads what the proxy says:
- **ViaVersion's player details** (`vv:proxy_details`): ViaVersion on Velocity sends them to the backend after each
  server join (`send-player-details: true`, the default), a JSON object with the client's `version` (protocol) and
  `versionName` (`ViaDetails`). Read only behind a proxy (`bungeecord: true` in spigot.yml, `proxies.velocity.enabled` in
  Paper's config/paper-global.yml), only while the version is pending; not passed to the Client checks (it is the
  proxy's word, not the client's).

Until that arrives, at most 2 s after the session's first tick, the session's violations are held (at most 64,
`VersionHold`). Then:
- 1.8 (or no answer): the held violations are judged as they would have been.
- 1.7 (ViaRewind on the proxy): judged too; every check uses 1.7.10's rules from then on (`PlayerContext.clientVersion`,
  recorded in traces).
- 1.9+: the held violations are dropped except ClientA-C (forbidden brand, mod, channel), ClientE names the version,
  and with `client-version.kick: true` it is kicked a tick later. Otherwise its checks keep running. Those that read the
  release with every packet judge it by its own rules from then on (`LateVersion`); their reports count from a second
  after the naming, so nothing read as 1.8 does. Reach, Hitbox, Misplace, BacktrackE, KillAura, Aim and AutoClicker come
  from a second set (`LateViaCombat`) that is idle until then, as for ViaVersion on this server (`docs/CLIENT-1.9.md`).
  Not judged: KeepSprint (the attack speed ViaVersion writes on the proxy is not known here).
- Unknown: kicked by `kick-unknown`.

On a modern server the client is first taken for one of the server's own release, and any other release from 1.16.2 on is
judged by its own rules a second after the naming (`docs/design/multi-server-version.md`, 3.5).

The startup log names the setup it found (`Client versions: ...`: ViaVersion on this server, behind a proxy, or no
ViaVersion), and the first client the proxy's ViaVersion names. `/ac info <player>` shows the version and where it
came from (the login, ViaVersion on the proxy).

Known gaps: with ViaVersion on the proxy, `send-player-details: false`, the server cannot
learn the version and judges every client as 1.8. ViaVersion 5 has no BungeeCord build.

Known false positives: ClientE is not cheating in itself (a legit 1.20 player also gives ClientE); hence log
only and ban-vl 0. ClientF requires a mod list from another version than the connection, which a legit client does not
send.

## On a modern server (2026-12-30)

A 1.20.2+ client says its brand (`minecraft:brand`) and its settings right after the login, before it joins
(`ClientHandshakePacketListenerImpl.handleLoginFinished`), and never again on that connection. `ClientMessages` keeps what it
said until it leaves, also for the session after a server configured it again.

- **A and C** as on 1.8.8. World Downloader's channels are `wdl:...` from 1.13 on.
- **D**: another spelling of `vanilla`, two brands, unprintable ones, and none at all from a 1.20.2+ client. `vanilla` with a channel
  that only a mod loader registers by itself: `fabric:`, `fabric-...:`, `forge:`, `neoforge:`, `fml:` or `c:`. A mod's own channel
  says nothing, and neither does `fabric` without channels: Fabric's loader alone has none.
- **G**: no settings, or a skin part no release has. Languages come from resource packs and longer views from mods, so they
  are not judged.
- **B**: a 26.4.1 client sends a mod list by itself after its brand (`minecraft:mod_list`, `ModListPayload`: each mod's id with
  up to 32 properties). The game without mods sends an empty one; what mod loaders write there requires more testing. Ids are
  matched against `client.forbidden-mods`, and a list with mods beside the brand `vanilla` is ClientD.
- **I** as on 1.8.8. **F** has no Forge version to read, **E** is no news there, and **H** waits for what Lunar registers on newer releases.

`LiveModernClientTest` on Paper 1.20.6, 1.21.11 and 26.4.1, and behind Velocity: the game without mods and with Fabric
0 flags, on 1.21.11 also after the server configured them again; the four others are reported.

## Asking for mods (ClientJ)
A mod brings its texts in a language file of its own (`assets/<mod>/lang/en_us.json`), and a client writes out a text it is
sent by its key. An anvil's window sends the name of the item in it back to the server as the client reads it
(`AnvilScreen.slotChanged`). So the server opens an anvil, puts in an item whose name is the keys of the forbidden mods' texts,
each with an empty fallback, and closes it. A client without any of them answers with nothing after our mark. Only one
that answers something is asked again, once for each text and once for a text that nobody has.

- **The player sees nothing.** All of it is one bundle, which a client goes through at once, so no frame shows the window.
  A window would still close another screen, let go of the mouse buttons and lose a click. So the question waits for a player
  who has done nothing for 10 ticks (no step, click, dig, used item or open window) and then turns the mouse two ticks in a
  row, which nobody can with a screen open. Asked once per join.
- **The server and its plugins see nothing.** The window has a number no server uses, and the answers never reach the server.
- **Not asked:** clients before 1.19.4 (no bundles, no fallback), Bedrock players through Geyser (it would show the window),
  servers newer than 26.4 (their windows may be counted otherwise), 1.8.8 servers (an item's name there is plain text), and
  anyone while `watch-only` is on.
- **A hint, not proof:** a client can hide its texts, and many cheats have none. No answer, the bare key or a text for the one
  that nobody has is no finding; `/ac info` shows `forbidden mods: not answered`, `none` or their names.
- **Mods without texts** (`bind:`) are asked for by the name of their key binding. A client writes out the key that a binding
  is on, or the bare name if it has no such binding. The key itself is not stored or shown.
- `client.mod-texts` is a list of `name=key` or `name=bind:key`; `[]` asks nobody.

Known false positives: a resource pack that translates other people's mods brings their texts without the mod (the large
Chinese one has none of the default list's for 1.19.4+). Forks that took a forbidden feature out may keep its texts
(Freecam's do).

`LiveGameTest` plays the real game with and without such a text: one is told by ClientJ, the other is not, and neither
shows the window in any frame.

Played with the real game: 1.20.1, 1.20.6, 1.21.4, 1.21.8, 1.21.11 and 26.4.1 on their own servers, 1.20.1 and 26.4.1 on
1.21.11, and 1.21.11 on 26.4.1. Other releases require more testing.

## The Forge mod list
The server never starts the Forge handshake, so the Forge client runs in vanilla mode. After the client's first tick
(join game is handled) the plugin sends `HandshakeReset` (-2) and `ServerHello` (0, protocol 2, dimension 0) on
`FML|HS`, only to clients that registered `FML|HS`. Forge answers with `ClientHello` and `ModList`. No server mod list
is sent afterwards, so FML never compares mods and does not kick; the client just waits for a handshake that does not
continue. Turned off with `client.forge-mod-list: false`. Only the message format from Forge 1.8.9
`FMLHandshakeMessage` (protocol facts), no code copied.

Messages that arrive before the player's session exists (Forge `REGISTER` at login) are stored (at most 16 and 64 KB per
connection) and handed to the check with the first packet.

## Display
- `/ac info <player>`: the `client:` line with a guess (Vanilla/OptiFine, Forge, Lunar Client, LabyMod, Badlion, 5zig,
  Hyperium), brand, number of Forge mods, channels and number of findings per check.
- The console: `<player> client: ...` when the brand and when the mod list arrive.
- Alerts: every finding carries the whole client line.

## Default lists
Brands and mods are names of known 1.8 cheat clients/mods (wurst, liquidbounce, sigma, vape, xray, freecam, ...).
Channels: `wdl|` and `wdl:` (World Downloader) and the same cheat names. Injected cheats change neither brand,
mods nor channels, so they are caught by the other checks, not here. The lists are a start; add what the server wants
to ban.

## Known false positives
- ClientG view distance: a hand-edited `options.txt` with `renderDistance:64` (the client does not clamp the value on
  load). ClientG locale: a client mod sending its own language format. Not seen.
- ClientH: a Lunar version that does not register a channel with "lunar", or a proxy that swallows `REGISTER`. Fix
  `client.brand-channels` or remove the pair.
- A legit client with a brand/mod id containing a pattern (e.g. a mod with "cheat" in its name). Fix the list.
- ClientD "no brand": if a proxy (BungeeCord) swallows the brand. Not seen; turn ClientD off if it happens.
- Behind BungeeCord with `forge_support` the proxy handles the Forge handshake itself; the probe answer may not come (no
  verdict, only "Forge mod list not answered" in info).

## Tested
- `ClientChecksTest`: ClientE (a Via client once, 1.8 and unknown versions never), ClientF (1.8.9 Forge as 1.7 and
  1.9.4, 1.7 Forge on 1.8, Forge of its own version 1.7/1.8/1.12 and unknown versions give 0), vanilla, Forge with a
  mod list, banned mod/channel/brand, the spoof reasons, a Via client without a brand, a broken mod list, the Lunar
  label.
- `ClientChecksTest` (2026-12-04): real language codes, 2 and 32 chunks and all 7 skin parts give 0; empty/free locale,
  0/64 chunks and bit 7 each give one ClientG; missing C15 only for 1.8 clients; Lunar with `lunar:apollo` 0, without
  it ClientH after exactly 100 ticks; score (G+H, three G reasons, banned brand) gives one ClientI, never two; a Via
  version alone gives 0 points; `score-threshold: 0` turns it off.
- Traces do not store plugin messages, so the corpus cannot replay the check. **Requires more testing** with vanilla,
  OptiFine, Forge (with and without mods), Lunar and Badlion: especially that the Forge probe gives the mod list and
  does not disturb the client.
