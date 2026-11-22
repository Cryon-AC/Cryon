# Performance

## Live på serveren: `/ac perf`
- `/ac perf`: anticheatets eget forbrug siden sidste nulstilling: pakker ind og ud på netværkstrådene (antal/s,
  gennemsnit i µs, maks, andel af én CPU-kerne) og main-thread-arbejdet pr. server-tick (gennemsnit i ms, andel af
  50 ms-tickket, maks). Altid slået til: ét `System.nanoTime`-par pr. pakke og pr. tick i stribede tællere
  (`LongAdder`), ingen allokering, ingen lås.
- `/ac perf reset`: starter et nyt målevindue.
- `/ac perf detail [sekunder]` (standard 30, 5-300): tager tid på hvert check (tick- og slag-listeners på
  netværkstrådene, drains på main thread) i den periode og viser de 15 dyreste med ms, andel, antal kald og µs pr.
  kald. Kun slået til i perioden; ellers koster det én volatile læsning pr. tick.

## CI-vagt: `PerfGuardTest`
Kører ved hvert build (`./gradlew build`) og afspiller hele corpus med checksene og PredictionA. Buildet fejler, hvis
en omkostning pr. klient-tick stiger mere end tolerancen over `replay/src/test/resources/perf-baseline.properties`:

| Nøgle | Hvad | Tolerance |
|---|---|---|
| `alloc.checks` | bytes checksene allokerer pr. tick | 25 % + 16 B |
| `alloc.prediction` | bytes PredictionA allokerer pr. tick | 25 % + 16 B |
| `sims.prediction` | fysik-simuleringer pr. tick (eksakt tal) | 15 % |
| `cpu.ratio` | CPU for checks + PredictionA divideret med CPU for kun at læse tracen | kun rapporteret: svingede 15-40 mellem to CI-kørsler af samme kode |

Baseline gemmes pr. Java-version (`17.*` er CI's JDK 17, `21.*` lokalt JDK 21): JIT'en allokerer forskelligt (CI: 806
B/tick, JDK 21: 447), og CPU-forholdet afhænger af maskinen. Allokering og simuleringer var ens til sidste byte mellem CI-kørsler. En version uden baseline bliver kun rapporteret.
Et fald er altid i orden. Efter en bevidst ændring: `PERF_GUARD_UPDATE=1 ./gradlew :replay:test --tests
'*PerfGuardTest*' --rerun` skriver en ny baseline for den kørende JDK, som committes med ændringen. Tallene står i
`replay/build/perf-guard.txt` og i CI-loggen. Målt 2026-11-22 (JDK 21): checks 447 B/tick, PredictionA 8 B/tick og
38 simuleringer pr. tick. `TraceWorld` bruger nu et primitivt hash-map, så testverdenen ikke allokerer ved opslag.

## Corpus-bench (opt-in)

Målt med `CorpusBench` (opt-in test): hele corpus afspilles gennem alle checks, som pluginet kobler dem.

```
CORPUS_BENCH=1 ./gradlew :replay:test --tests '*CorpusBench*'
```

Skriver i `replay/build/`:
- `corpus-bench.txt`: CPU-tid og heap-allokering pr. klient-tick (læser alene, kontekst uden checks, alle checks).
- `corpus-memory.txt`: heap pr. forbindelse (kontekst + alle checks) efter den tungeste trace.
- `corpus-fingerprint.txt`: hver violation i hver trace, i rækkefølge. En ren performance-ændring skal give en
  byte-identisk fil før og efter (`cmp`).

`CORPUS_BENCH_ROUNDS=<n>` styrer antal målerunder (standard 5). `CORPUS_BENCH_HISTO=<fil>` gemmer et heap-histogram
(`jcmd GC.class_histogram`) fra hukommelsesmålingen. Profilering: tilføj
`-XX:StartFlightRecording=filename=rec.jfr,settings=profile` til `JAVA_TOOL_OPTIONS` og læs med `jfr print`.

## Målinger (101 traces, 178.405 ticks, JDK 21)

| | CPU pr. tick | Allokering pr. tick | Heap pr. forbindelse |
|---|---|---|---|
| Før (main @ cece596) | 4,0 µs | 722 B | 106 KB |
| Efter PR 1 | 3,3 µs | 443 B | 97 KB |

Pr. synlig anden spiller (`TrackedPlayer`, én pr. seer og synlig spiller, altså N² på en fuld server): ca. 10 KB før,
ca. 1 KB efter.
