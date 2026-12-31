# CryonRecorder: a plugin that only records

A small jar of its own for a PaperSpigot 1.8.8 server that does not run Cryon. It writes fights down for anticheat
development, beside whatever anticheat the server uses, and does nothing else. The code is the module
[`recorder/`](../recorder/src/main/java/com/rajozost/anticheat/recorder): start with `Taps` (how it listens),
`ClientPackets`, `ServerPackets` and `EntityPackets` (every packet it reads) and `Players` (names and numbers).

## What it does to the server

- It has no checks: no flags, alerts, kicks, bans, setbacks or messages to players.
- It sends no packet, changes none and holds none back. Two listeners in each connection pass every packet on as it came
  (`RecorderJarTest` holds the code to it). When something cannot be read, that recording ends and the player notices nothing.
- The jar holds no checks and no engine of Cryon's, only the recorder and the trace format.
- It opens no connection to the internet and uploads nothing. The owner hands files over, or does not.
- Off until `/recorder on`. `/recorder off` ends everything at once.
- It needs no other plugin. ViaVersion, ProtocolLib and other anticheats see the same packets as without it.

## When it records

- A recording starts when a player hits another player, and is written for both. It begins 30-60 seconds before that hit
  and ends 15 seconds after the last one. A fight longer than 10 minutes goes on in the next file.
- The time before the first hit is kept in memory only, and overwritten when no fight comes. The lag checks need it: a
  delay that begins with the fight is told apart from a slow line by the calm before it.
- Players who are online at `/recorder on` are recorded from their next join.

## What a recording holds

| In it | Not in it |
|---|---|
| The player's moves, looks, sprint and sneak, clicks, hits, digging, placing and window clicks (as slot numbers) | Name, UUID, IP address, skin, language, client brand |
| Where the entities around the player were, as numbers | Names, UUIDs and equipment of the other players |
| Health, food, effects, knockback, teleports, held item as a number | Chat, commands, private messages, tab completion |
| Ping answers and the moment of every packet | Item names and lore, books, signs, scoreboards, window titles |
| The client's Minecraft version | Blocks and chunks |

The date and time are in the file name, and the places in the world are the server's own. Whoever also has the server's logs
could work out who a recording is of, so keep the files private.

## Names and numbers

- Each player gets a number at the first join (`player-17`) and a made-up UUID. Neither is computed from the real one.
- `private/players.yml` is the only list of who is who. It stays on the server: never pass it on.
- Only the folder `recordings/` is meant to be passed on.

## Commands (`cryonrecorder.admin`, default op)

| Command | What it does |
|---|---|
| `/recorder` | On or off, players, stored fights and space used. |
| `/recorder on`, `/recorder off` | Starts and stops it. Kept over restarts. |
| `/recorder mark <player> cheat\|legit\|unknown` | What staff know of the player: banned for cheating, or known to play fair. By name or number, also when offline. It goes into `recordings/labels.csv` with the number and the date, without the name. |
| `/recorder forget <player>` | Deletes every recording of the player and their line in the list, and never records them again. |
| `/recorder allow <player>` | Takes that back. |

Files that were already passed on must be deleted by whoever has them: note the number before `forget`.

## Space and time limits (`plugins/CryonRecorder/config.yml`, read at start)

- `max-disk-mb` (2048): the folder never grows past it; the oldest files go first. Nothing is written while the disk has less
  than 1 GB free.
- `max-age-days` (30, at most 90): older recordings are deleted by themselves, also while it is off. A player who has not
  joined for that long leaves the list too.

## Cost

Measured with 40 players who all fight at once on a PaperSpigot 1.8.8 server (`LiveRecorderTest`, phase `perf`), on against off:

| | Off | On |
|---|---|---|
| Tick time, mean | 1.8-2.0 ms | 1.7-1.8 ms (no difference) |
| Main thread | 28-30 ms/s | 25-27 ms/s (no difference) |
| Network threads, all four | 260-263 ms/s | 267-270 ms/s |
| Its own thread, which packs and writes | 0 | 17 ms/s |

Together about 2.5% of one core. Nothing of it runs on the main thread but a join and a command. It keeps what the server
last said of each entity and works nothing out (`SeenState`), so a client that holds its answers back costs no more. A minute of
fighting takes 0.1-0.3 MB per player: 2 GB hold more than 100 hours of it.

## Reading the recordings

They are ordinary traces ([TRACING.md](TRACING.md)). The [report](RECORDING.md#report) runs a whole folder through every
rule and reads `labels.csv` by itself:
```
./gradlew :replay:recordings -Drecordings=<the recordings folder>
```
- The lag checks measure with the transactions the server's own anticheat sends. Without one there are only keep-alives, and
  they judge less.
- No blocks are recorded, so the movement, phase and wall rules are not judged, as with `/cryon record`.
- Behind a proxy a client's version is known only if the proxy's ViaVersion tells the server; otherwise the file's comment
  says `client version unknown`.

## Other server versions

Only 1.8.8. On any other server the plugin says so and turns itself off. Clients of other versions are fine.
