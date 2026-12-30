# How to test a check and send a trace

A **trace** is a recording of everything one player sends and receives. Claude can replay it and see exactly what the
check would have done. You do not need to know Java or GitHub.

Testers with the permission `cryon.report` can also send the last minutes of their own trace themselves with
`/cryon report [reason]` ([REPORT.md](REPORT.md)).

## 1. Get the newest plugin file

1. Go to <https://github.com/Cryon-AC/Cryon/actions>.
2. Click the top build with a **green tick**. If Claude has given you a specific branch, pick it in the "Branch" list
   on the left first.
3. Scroll down to **Artifacts**. Each build has its own number, e.g. **Cryon-build42-1a2b3c4** (42 = the build
   number, 1a2b3c4 = commit). Click it, and you get `Cryon-build42-1a2b3c4.zip`.
4. Unpack the zip file. Inside is `Cryon-0.1.0-build42-1a2b3c4.jar` with the same number.

## 2. Install on the test server

1. Stop the server.
2. Delete the old `Cryon-...jar` in `plugins/` and put the new one in. There must be only **one**.
   PacketEvents is built into the jar: no separate PacketEvents plugin is needed.
3. Start the server. The console writes `Build: 0.1.0-build42-1a2b3c4` and `Checks active: ...`. Check that the number
   matches the file you downloaded. In game, `/ac version` (and "Version" in the `/ac` menu) shows the same.

## 3. Get ready in game

1. Log in as op (you need `cryon.admin`).
2. Type `/ac alerts`, so you see alerts in chat.
3. Type `/ac` (or `/ac menu`) and check that the check you want to test is on (green).
4. Stand where the test says. From 2026-11-17 traces store the blocks around the player (about 4 blocks to each side,
   every tick), so movement checks can be replayed with walls, stairs, water and ladders. From 2026-12-22 they also mark
   the box that was read, so air there is known too (ScaffoldF/H and NukerB can be replayed). Older traces have no blocks:
   there, flat open ground is best. On a modern server from 2026-12-30: its blocks as the player's client is shown them,
   each new one with its shape and what it does (`traceBlockState`).

## 4. Record traces

1. Type `/ac trace <playername>` for the player who is testing (e.g. yourself). Chat confirms that the recording runs.
2. Play legit for about 10 seconds first, so the check knows the player.
3. Turn the hack on in the hack client with **one** setting, and play 1-2 minutes (combat, clicking, moving, depending
   on the check).
4. Type `/ac trace <playername>` again. Chat writes `Trace stopped for ...: 62 s, 1240 ticks, 310 swings, 95 digging, ...`.
   Check the numbers: if they show 0 swings or 0 digging although you clicked or mined, the recording is empty. That
   happens if you typed the command twice (so it was stopped) or recorded the wrong player.
5. To test another setting, start a new trace. One setting per trace.

**Trace from join:** if the player is not online, arm the trace with `/ac trace <playername>`. It starts with the
player's next join, from the first packet (login teleport, chunks and the first ticks). Stop it as usual with
`/ac trace <playername>`, or when the player logs out. The command again before the player joins cancels it.

Legit traces (without hacks) are just as important: they show whether the check gives **false flags**. Only use
players you know play legit, preferably with high ping (Clumsy lag 150-300 ms, a little packet drop).

Feel free to take a screenshot of the alerts in chat, or write down what you saw.

## 5. Find the file

The files are on the server in:

```
plugins/Cryon/traces/
```

They are named e.g. `012_Bravo1-20261024-183000.actrace`. Fetch them with your FTP/file manager from the host.

**Automatic upload:** when `upload` is set up in `config.yml` (see `docs/TELEMETRY.md`), every stopped trace is sent
to the private data repository by itself within a few minutes (`/ac upload` shows it). Then skip steps 6 and 7 and just
write in the project chat which trace number it was and what happened (legit/cheat, client, module, settings).

## 6. Rename the file

Put a short explanation in front of the name, so Claude knows what happened:

```
(cheat-vape-reach-3.25)012_Bravo1-20261024-183000.actrace
(legit-delta002-lag150)013_delta002-20261024-184500.actrace
```

Always write: **legit** or **cheat**, the client's name, the module and the settings. Without settings Claude cannot
know what is being measured.

## 7. Send to Claude

1. Select the files, right-click and choose **Compress to ZIP** (Windows: "Send to > Compressed folder").
2. Open the project **AntiCheat 1.8.9** in Claude and drag the zip file into the chat.
3. Write in the same message which check it was about and what you saw (e.g. "ReachA gave 3 red alerts, Vape reach
   3.25").

Claude answers with what the check caught and whether there were false flags.

## If something goes wrong

- **The file is 0 KB:** the trace was not stopped. Always stop it with `/ac trace <player>` before the server shuts
  down.
- **"No anti-cheat session for ...":** the player is not online, or the name is misspelled.
- **No alerts:** check `/ac alerts` and `/ac menu`. Send the trace anyway; it shows why the check did not trigger.

## For Claude
Read a trace with the summary first: `docs/TRACE-SUMMARY.md`. Many at once: `docs/RECORDING.md`, "Report".

**Before a trace goes into the repository** (corpus, archive or any other folder under `replay/src/test/resources`):
the repository is public, so the header names the player by a pseudonym and carries no account UUID. Give a new
player a new NATO pseudonym in `TracePrivacyTest.PSEUDONYMS` (never the account name), rename the file if it names the
player, and rewrite the header:
`./gradlew :replay:test --tests '*TracePrivacyTest*' -Dtraces.pseudonymize=true -Dtraces.rename=<name>=<pseudonym>`.
That sets the name (also in a `recorded by` comment) and a UUID derived from the pseudonym; the records stay byte for
byte. `TracePrivacyTest` fails on any trace that is not pseudonymized that way. Raw traces stay in the private data
repository.
