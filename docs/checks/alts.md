# Alt-konti (kobling til bannede spillere)

Ikke et check: en staff-alarm. Hver kontos fingeraftryk gemmes i `plugins/AntiCheat189/alts.dat`, og en ny eller
ændret konto sammenlignes med alle bannede konti. Når en konto bannes, sammenlignes den omvendt med alle konti, der
ikke er bannet. Et match på `alts.alert-score` point (standard 60) giver en besked til staff (chat med
`anticheat.alerts`, konsol, `violations.log` med `ALT`/`ALT-SCAN`, Discord). Ingen bliver bannet for et match.

## Fingeraftrykket

| Spor | Kilde | Point |
|---|---|---|
| Samme IP (en af de 4 seneste) | Bukkit `getAddress()` (rigtig IP bag BungeeCord med ip-forward), HMAC-SHA256 med `alts.key` | +60 |
| Samme /24 (IPv4) eller /48 (IPv6), ellers | samme | +20 |
| Samme sensitivity (museskridt inden for 0,3 %) | `MouseStep` fra pitch-ændringer uden for kamp (KillAuraD's estimat) | +25 (100 %: +6); over 2 % forskel: -20 |
| Samme Forge-modliste | `FML\|HS` ModList, sorteret | +15 |
| Samme brand | `MC\|Brand` | +8 (`vanilla`: +1) |
| Samme sprog | `C15` locale | +8 (`en_us`/`en_gb`: +2); forskelligt: -10 |
| Samme ping (±5 ms / ±15 ms) | median transaction-RTT | +6 / +3 |
| Samme protokol, ikke 1.8 | ViaVersion | +4 |
| Samme skin-dele | `C15` | +4 (alle dele: +1) |
| Samme view distance | `C15` | +3 |
| Samme chat-indstillinger (ikke standard) | `C15` | +3 |

Fra `alts.strong-score` (85) står der "meget sandsynlig": typisk samme IP plus samme mus eller indstillinger. En
spiller fra en adresse på serverens IP-ban-liste får sin egen besked.

## Bannede konti

- AntiCheats egne auto-bans (straks ved ban).
- Serverens ban-liste (`/ban`, `banned-players.json`) og IP-ban-liste, læst hvert 2. minut. En konto fjernet fra
  ban-listen er ikke længere bannet her. Bans fra andre plugins (fx LiteBans) ses kun, hvis de også står i Bukkits
  ban-liste.
- Kun konti, der har spillet efter opdateringen, har et fingeraftryk.

## Privatliv

- IP'er gemmes aldrig, kun 64-bit HMAC-hashes med en tilfældig nøgle (`alts.key`, laves én gang). Uden nøglen kan en
  hash ikke laves tilbage til en IP, heller ikke ved at prøve alle IPv4-adresser. Slettes nøglen, matcher gamle hashes
  ikke længere.
- Konti glemmes efter `alts.retention-days` (90) uden at være set, bannede efter `alts.banned-retention-days` (365).

## Falske positiver

- Søskende og venner på samme net deler IP (60 point = alarm). Beskeden viser sporene; tjek selv sensitivity, sprog og
  ping, før du handler.
- En adresse brugt af mere end 10 konti (proxy uden ip-forward, skole, café) eller et /24 med mere end 30 tæller ikke.
  Private og loopback-adresser (proxy på samme maskine, LAN) hashes slet ikke.
- Sensitivity kendes først efter et stykke tid med musebevægelse uden for kamp; indtil da vurderes kontoen uden den.

## Ydelse

Main thread: hvert 10. sekund nogle feltlæsninger pr. spiller; kun ændrede fingeraftryk sendes videre. Hashing,
sammenligning (kun mod bannede konti, O(1) pr. par) og filen ligger på egen tråd. Højst 50.000 konti i hukommelsen.

## Kommando

`/ac alts <spiller>`: de 8 konti, der ligner mest (fra 25 point), med point, fælles spor og om de er bannet.

## Test

Unit-tests: `AltStoreTest` (hash, match, genstart, IP-ban, delt adresse). Mangler live-test med rigtige alts.
