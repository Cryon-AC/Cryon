# Sådan tester du et check og sender en trace

En **trace** er en optagelse af alt, hvad én spiller sender og modtager. Claude kan afspille den og se præcis, hvad
checket ville have gjort. Du behøver ikke kunne Java eller GitHub.

## 1. Hent den nyeste plugin-fil

1. Gå til <https://github.com/RajoZOst/anticheat-189/actions>.
2. Klik på det øverste byg med **grønt flueben**. Har Claude givet dig en bestemt branch, så vælg den i listen
   "Branch" til venstre først.
3. Rul ned til **Artifacts**. Hvert byg har sit eget nummer, fx **AntiCheat189-build42-1a2b3c4** (42 = byg-nummeret,
   1a2b3c4 = commit). Klik på det, og du får `AntiCheat189-build42-1a2b3c4.zip`.
4. Pak zip-filen ud. Indeni ligger `AntiCheat189-0.1.0-build42-1a2b3c4.jar` med samme nummer.

## 2. Installér på testserveren

1. Stop serveren.
2. Tjek, at **PacketEvents** (2.14.0 eller nyere) ligger i mappen `plugins/`.
3. Slet den gamle `AntiCheat189-...jar` i `plugins/`, og læg den nye ind. Der må kun ligge **én**.
4. Start serveren. Konsollen skriver `Build: 0.1.0-build42-1a2b3c4` og `Checks active: ...`. Tjek, at nummeret
   passer med filen, du downloadede. I spillet viser `/ac version` (og "Version" i `/ac`-menuen) det samme.

## 3. Gør klar i spillet

1. Log ind som op (du skal have `anticheat.admin`).
2. Skriv `/ac alerts`, så du ser alarmer i chatten.
3. Skriv `/ac` (eller `/ac menu`), og tjek at det check, du vil teste, er slået til (grøn).
4. Stil dig, hvor testen siger. Fra 2026-11-17 gemmer traces blokkene omkring spilleren (ca. 4 blokke til hver
   side, hvert tick), så movement-checks kan afspilles med vægge, trapper, vand og stiger. Ældre traces har ingen
   blokke: dér er fladt, åbent terræn bedst.

## 4. Optag traces

1. Skriv `/ac trace <spillernavn>` for den spiller, der tester (fx dig selv). Chatten bekræfter, at optagelsen kører.
2. Spil legit i ca. 10 sekunder først, så checket kender spilleren.
3. Slå hacket til i hack-klienten med **én** indstilling, og spil 1-2 minutter (kamp, klik, bevæg dig, alt efter check).
4. Skriv `/ac trace <spillernavn>` igen. Chatten skriver `Trace stopped for ...: 62 s, 1240 ticks, 310 swings, 95 digging, ...`.
   Tjek tallene: viser de 0 swings eller 0 digging, selvom du har klikket eller minet, er optagelsen tom. Det sker,
   hvis du har skrevet kommandoen to gange (så blev den stoppet) eller har optaget den forkerte spiller.
5. Vil du teste en anden indstilling, så start en ny trace. Én indstilling pr. trace.

**Trace fra join:** Er spilleren ikke online, så arm tracen med `/ac trace <spillernavn>`. Den starter med
spillerens næste join, fra den første pakke (login-teleport, chunks og de første ticks). Stop den som normalt med
`/ac trace <spillernavn>`, eller når spilleren logger ud. Kommandoen igen, før spilleren joiner, annullerer den.

Legit-traces (uden hack) er lige så vigtige: de viser, om checket giver **falske flag**. Brug kun spillere, du ved
spiller legit, og gerne med høj ping (Clumsy lag 150-300 ms, lidt packet drop).

Tag gerne et skærmbillede af alarmerne i chatten, eller skriv ned hvad du så.

## 5. Find filen

Filerne ligger på serveren i:

```
plugins/AntiCheat189/traces/
```

De hedder fx `012_Bravo1-20261024-183000.actrace`. Hent dem med din FTP/filhåndtering fra hosten.

## 6. Omdøb filen

Sæt en kort forklaring foran navnet, så Claude ved, hvad der skete:

```
(cheat-vape-reach-3.25)012_Bravo1-20261024-183000.actrace
(legit-delta002-lag150)013_delta002-20261024-184500.actrace
```

Skriv altid: **legit** eller **cheat**, klientens navn, modulet og indstillingerne. Uden indstillinger kan Claude ikke
vide, hvad der måles.

## 7. Send til Claude

1. Markér filerne, højreklik og vælg **Komprimér til ZIP** (Windows: "Send til > Komprimeret mappe").
2. Åbn projektet **AntiCheat 1.8.9** i Claude, og træk zip-filen ind i chatten.
3. Skriv i samme besked, hvilket check det gjaldt, og hvad du så (fx "ReachA gav 3 røde alarmer, Vape reach 3.25").

Claude svarer med, hvad checket fangede, og om der var falske flag.

## Hvis noget går galt

- **Filen er 0 KB:** traceen blev ikke stoppet. Stop den altid med `/ac trace <spiller>` før serveren lukkes.
- **"No anti-cheat session for ...":** spilleren er ikke online, eller navnet er stavet forkert.
- **Ingen alarmer:** tjek `/ac alerts` og `/ac menu`. Send traceen alligevel; den viser, hvorfor checket ikke slog til.

## For Claude
Læs en trace med summaryen først: `docs/TRACE-SUMMARY.md`.
