# Contributing to Cryon

Thanks for helping. This project targets one thing only: **Minecraft 1.8.9 clients (protocol 47) on a 1.8.8 server**.
Every check models the exact 1.8.9 client, so contributions follow a few strict rules.

## Ways to help

- **False flag:** open a [false flag issue](https://github.com/Cryon-AC/Cryon/issues/new?template=false_positive.yml).
  A trace is by far the most useful thing you can attach: preferably a pseudonymized `/cryon report <reason>`
  ([docs/REPORT.md](docs/REPORT.md)), otherwise `/ac trace <player>` ([docs/TRACING.md](docs/TRACING.md)).
- **Bypass / undetected cheat:** do **not** open a public issue. Follow [SECURITY.md](SECURITY.md).
- **Bug or crash:** open a [bug report](../../issues/new?template=bug_report.yml) with the build (`/ac version`) and
  the stack trace.
- **Code:** open a pull request (see below).

## Traces

A trace (`.actrace`) records the normalized packet stream of one player. It contains that player's **name and UUID**
and the positions of players they could see. Only send traces of your own account or of players who agreed to it.
Name the file `legit-...` or `cheat-<client>-<module>-<settings>-...` so it can be sorted into the corpus.

## Building and testing

```
./gradlew build
```

JDK 17 is required (everything compiles to Java 8 bytecode). The build runs all tests, including:

- `CorpusTest`: replays every real trace in `replay/src/test/resources/corpus/`.
- `SimulatorTest`: replays corpus, archive and synthetic legit/cheat patterns and fails on any new false flag or lost
  detection against `replay/src/test/resources/simulator/baseline.tsv`. If your change is meant to move flags, run
  `./gradlew :replay:test --tests '*SimulatorTest*' -Dsimulator.update=true` and commit the new baseline; explain the
  difference in the PR. CI posts the moved flags on every PR.
- `RegistrationConsistencyTest`: every check must be registered consistently (see below).
- `CodeRulesTest`: at most 500 lines per file and 60 per method, and a check family's classes are used by that family
  alone. `code-rules.tsv` lists the old exceptions; it may only shrink.

`./gradlew :replay:traceSummary -Dsummary=<trace or folder>` prints every flag with the ticks around it
([docs/TRACE-SUMMARY.md](docs/TRACE-SUMMARY.md)).

## Rules for checks

1. **1.8.9 only.** Only 1.8.9 packets and physics (Flying, Position, Look, Transaction, KeepAlive, ...). No logic from
   newer versions.
2. **Strict by default.** Margins as close to vanilla as the corpus allows with zero legit failures, no "safety" slack.
   Loosen only when a legit trace shows a false positive, and add that trace.
3. **New checks only alert and log.** No automatic kick or ban until the check is proven on live servers.
4. **Performance first.** No allocations per packet or per tick in hot paths, bounded buffers, cheap math, nothing
   blocking the main thread. `PerfGuardTest` watches the CPU cost.
5. **IDs never change meaning.** A check ID is family + letter (`ReachA`, `TimerB`). A new algorithm gets a new letter.
6. **Changing a released default** needs a migration in `ConfigMigrations.RETIRED_DEFAULTS`, or existing servers keep the
   old value.

### Adding a check

1. Add a constant to `core/.../check/CheckType.java`: texts, default settings and what it may do (`Rule`).
2. Implement it in `core/.../check/<family>/<Family>Checks.java` using `SubCheck` (`pass`/`fail`/`failWeighted`, no
   own buffer code). Tests in `core/src/test/java/.../check/<family>/`.
3. Register it in `CheckSet` (`native18` for 1.8 and 1.7 clients, `via` for 1.9+ ones) with `host.add(...)`, and for
   modern servers in `ModernCheckSet`. The load test, the fuzzer and the recording report run the same sets.
4. New family: add it to one `Check` (`docs/CHECKS.md`) and a tile to `menu/Category.CATEGORIES`. `config.yml` ships no
   check values.
5. Document it in `docs/checks/<family>.md` (including known false positives and which legit traces were run) and
   update `STATUS.md`.

## Code from other projects

The project is GPL-3.0. Code may be copied from GPL-3.0-compatible projects only; check the license first and never
copy from unlicensed, leaked or decompiled code. A file with copied code keeps only the original project's one-line
copyright notice; all other credit (what was copied, what was only an idea) goes in [CREDITS.md](CREDITS.md).

## Pull requests

- One check or one fix per PR, branched from an up-to-date `main`.
- The build must be green, and simulator baseline changes must be explained.
- By contributing you agree that your contribution is licensed under GPL-3.0.
