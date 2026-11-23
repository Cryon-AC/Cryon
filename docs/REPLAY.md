# Auto-replay ved flag

Når en spiller flagger **bekræftet** (rød `!`) og spillerens snyd-vurdering er mindst `replay.min-rating` (standard
50 %), gemmer pluginnet automatisk en trace af tiden før og efter flagget. Filen er en helt almindelig `.actrace`, så
den kan afspilles i corpus og sendes til Claude ligesom `/ac trace`.

## Hvor og hvordan
- Mappe: `plugins/AntiCheat189/replays/<nr>_<spiller>-<tidspunkt>-<checks>.actrace`, fx
  `0012_alfa-20261117-201500-ReachA+HitboxA.actrace`.
- Staff med `anticheat.alerts` får en chatbesked, når en replay er gemt.
- `/ac replays [spiller]`: de 10 nyeste. `/ac replays gem <nr>`: flytter den til `replays/gemt/`, som aldrig ryddes.
- Til/fra: `/ac` → Indstillinger → *Auto-replay ved flag*, eller `replay.enabled` i `config.yml`.

## Testtilstand (`/ac test`)
Til jagt på falske positiver: en flok legit spillere laver tilfældige ting (PvP, vand, Clumsy-lag), og **hvert** flag fra
**hver** spiller gemmes som replay, også ubekræftede og uanset snyd-vurdering.
- `/ac test on` / `/ac test off` (eller højreklik på *Auto-replay ved flag* i Indstillinger). Gemmes i `config.yml`
  (`replay.test-mode`), så den overlever genstart. Virker også, når almindelig auto-replay er slået fra.
- Mappe: `plugins/AntiCheat189/replays/test/<nr>_<spiller>-<tidspunkt>-<checks>.actrace`. Normale replays blandes
  ikke med testfilerne.
- Samme vindue som ellers (`before-seconds`/`after-seconds`); flere checks i vinduet kommer med i navnet. Derefter
  `test-cooldown-seconds` (5) før næste replay for samme spiller. Højst `test-max-files` (1000), ældste slettes.
- Blokke samples for alle spillere (højst 32 ad gangen), da et flag kan komme uden varsel.
- `/ac test`: status og antal. `/ac test list [spiller]`: de 10 nyeste. `/ac test zip`: pakker alle i
  `replays/test-<tidspunkt>.zip` til upload. `/ac test ryd`: sletter dem. `/ac replays gem <nr>` virker også på
  test-replays.

## Indhold
- `before-seconds` (20) til 1,5 gange så meget før flagget, og `after-seconds` (10) efter. Flere checks i samme
  vindue kommer med i navnet. Derefter `cooldown-seconds` (60) før næste replay for samme spiller.
- Blokke omkring spilleren (som `/ac trace`) er med, så længe spilleren har flagget inden for de sidste 30 s
  (højst 16 spillere ad gangen). Flagger nogen bekræftet uden et tidligere flag, mangler blokkene i starten.

## Ydelse
- Hver spiller har en ringbuffer på 3 segmenter (`max-kb-per-player`, standard 512 KB i alt). Hvert segment starter
  med et keyframe (egen position, effekter, synlige spillere, game mode osv.), så et udklip afspilles præcis som en trace
  startet midt i en session. Bufferne genbruges; optagelsen allokerer intet pr. pakke.
- Filer skrives på én baggrundstråd (kø på 16); oprydning (`max-files` 200, `max-age-days` 14) samme sted.
- Blok-scanning kører kun for spillere med flag de sidste 30 s.
