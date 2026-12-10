# Alt accounts (link to banned players)

Not a check: a staff alert. Every account's fingerprint is stored in `plugins/AntiCheat189/alts.dat`, and a new or
changed account is compared with all banned accounts. When an account is banned, it is compared the other way with all
accounts that are not banned. A match of `alts.alert-score` points (default 60) gives a message to staff (chat with
`anticheat.alerts`, console, `violations.log` with `ALT`/`ALT-SCAN`, Discord). Nobody is banned for a match.

## The fingerprint

| Trace | Source | Points |
|---|---|---|
| Same IP (one of the 4 latest) | Bukkit `getAddress()` (real IP behind BungeeCord with ip-forward), HMAC-SHA256 with `alts.key` | +60 |
| Same /24 (IPv4) or /48 (IPv6), otherwise | same | +20 |
| Same sensitivity (mouse step within 0.3 %) | `MouseStep` from pitch changes out of combat (KillAuraD's estimate) | +25 (100 %: +6); over 2 % difference: -20 |
| Same Forge mod list | `FML\|HS` ModList, sorted | +15 |
| Same brand | `MC\|Brand` | +8 (`vanilla`: +1) |
| Same language | `C15` locale | +8 (`en_us`/`en_gb`: +2); different: -10 |
| Same ping (±5 ms / ±15 ms) | median transaction RTT | +6 / +3 |
| Same protocol, not 1.8 | ViaVersion | +4 |
| Same skin parts | `C15` | +4 (all parts: +1) |
| Same view distance | `C15` | +3 |
| Same chat settings (not default) | `C15` | +3 |

From `alts.strong-score` (85) it says "very likely": typically the same IP plus the same mouse or settings. A player
from an address on the server's IP ban list gets a message of its own.

## Banned accounts

- AntiCheat's own auto-bans (at once on ban).
- The server's ban list (`/ban`, `banned-players.json`) and IP ban list, read every 2 minutes. An account removed from
  the ban list is no longer banned here. Bans from other plugins (e.g. LiteBans) are only seen if they are also in
  Bukkit's ban list.
- Only accounts that have played after the update have a fingerprint.

## Privacy

- IPs are never stored, only 64-bit HMAC hashes with a random key (`alts.key`, made once). Without the key a hash
  cannot be turned back into an IP, not even by trying all IPv4 addresses. If the key is deleted, old hashes no longer
  match.
- Accounts are forgotten after `alts.retention-days` (90) without being seen, banned ones after
  `alts.banned-retention-days` (365).

## False positives

- Siblings and friends on the same network share an IP (60 points = alert). The message shows the traces; check
  sensitivity, language and ping yourself before acting.
- An address used by more than 10 accounts (proxy without ip-forward, school, café) or a /24 with more than 30 does not
  count. Private and loopback addresses (proxy on the same machine, LAN) are not hashed at all.
- Sensitivity is only known after a while of mouse movement out of combat; until then the account is assessed without
  it.

## Performance

Main thread: every 10 seconds a few field reads per player; only changed fingerprints are passed on. Hashing,
comparison (only against banned accounts, O(1) per pair) and the file are on their own thread. At most 50,000 accounts
in memory.

## Command

`/ac alts <player>`: the 8 most similar accounts (from 25 points), with points, shared traces and whether they are
banned.

## Test

Unit tests: `AltStoreTest` (hash, match, restart, IP ban, shared address). A live test with real alts is missing.
