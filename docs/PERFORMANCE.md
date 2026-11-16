# Performance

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
