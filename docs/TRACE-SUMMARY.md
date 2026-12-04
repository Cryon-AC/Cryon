# Trace-summary (læs traces billigt)

Fix-threads læser **altid summaryen først** og åbner kun den fulde trace (dumps, egne tests, rå records), hvis
summaryen ikke svarer på spørgsmålet. En summary er typisk 15-25 KB og laves på under et sekund; at afspille og
analysere hele traces fra bunden i hver thread koster langt mere.

## Kør
```
./gradlew :replay:traceSummary -Dsummary=<fil.actrace eller mappe> [-Dsummary.check=ReachA,Timer] \
    [-Dsummary.window=10] [-Dsummary.windows=6] [-Dsummary.out=<fil eller mappe>]
```
- Uden `summary.out` skrives `<trace>.actrace.summary.txt` ved siden af tracen. En mappe (fx en udpakket
  `/ac test zip` eller `replays/`) giver én summary pr. `.actrace`.
- `summary.check`: kun flag fra checks, hvis ID starter med en af værdierne (`Reach` = ReachA+ReachB). Uden filter
  vises alle.
- Brug absolutte stier (Gradle kører i `replay/`).

## Indhold
1. Header: spiller, kommentar, varighed, ticks, angreb, transactions ud/ind, om tracen har blokke, median-RTT.
2. `stats:` corpus-linjen for tracen (samme afspilning som `CorpusTest`, standardindstillinger), kun checks med
   noget at sige (`ID fejl/violations (detaljer)`), plus cheat-rating.
3. `flags:` antal flag pr. check (og bekræftede). PredictionA springes over uden blokke.
4. `## flags`: op til 40 flag med tick, sekunder, buffer, magnitude, ping og checkets egen detalje.
5. `## ticks around flags`: kun tickene ±`window` om hvert flag (overlappende vinduer slås sammen, højst
   `windows`). Én linje pr. Flying: tick, ms siden sidste, `P`/`L` (position/look sendt), position, delta, yaw/pitch,
   `G` (onGround) og pakkerne siden sidste tick (`A<id>` slag, `S` swing, `tx>4` 4 transactions ud, `vel(...)` egen
   velocity, `TP(...)` server-teleport, `ea3` sprint start, ...). `FLAG <ID>` står på det tick, checket flaggede.

## Grænser
- Afspilningen er corpus-afspilningen: checks, der kræver serverens verden (InteractA, SpeedB), dømmes ikke. WallA, WallC
  og hit-validerings væg-regel dømmes kun på traces med blokke (`walls (blocks recorded): ...` i stats-linjen).
- Der er ingen klientversion/brand i traces; den står i filnavnet/kommentaren.
