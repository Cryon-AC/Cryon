# AutoFish

## AutoFishA: reaktion på et bid

**Regel.** I 1.8 spiller krogen lyden `random.splash` i det tick, fisken bider (`EntityFishHook.onUpdate`), og biddet
kan derefter fanges i 10-30 server-ticks. Platformen genkender den lyd ved spillerens egen krog (position inden for 1,5
blok af krogen fra `PlayerFishEvent` FISHING) og skriver `serverFishBite` (trace-record 49) plus en transaktion lige
efter. Klienten hører biddet, når den svarer på den transaktion. Musen læses i `runTick`, som sender `C08` (brug item)
før tickets flying-pakke, så antallet af klient-ticks fra svaret til `C08` er reaktionstiden: 0 = næste tick, 1 = tick
derefter.

Et menneske reagerer på en lyd på 150 ms eller mere (plus lydkortets forsinkelse). At hive stangen ind højst 1 tick efter svaret,
og hvor tick-pakken også kom højst 110 ms efter svaret, er en bot, der læser lydpakken eller krogens bevægelse.

**Buffer.** Hver hurtig indhivning lægger 1 til, hver langsommere trækker `decay` (1,0) fra. Tærskel 2,5: den tredje
hurtige i træk bliver bekræftet.

**Ikke dømt:** indhivning før klienten svarede (klikket før biddet blev hørt), slot-skift (krogen forsvinder), et andet item
i brug (sværd, bue, mad), og bid der ikke hales ind inden 40 ticks.

**Kendte huller.** AutoFish med tilfældig forsinkelse på 150 ms+ ligner et menneske og fanges ikke. En klient, der
fryser lige efter biddet, kører flere ticks på én gang; tidskravet (≤ 110 ms) holder den ude.

**Falske positiver.** Ingen kendte. Ingen traces med fiskeri endnu, så checket er kun simuleret
(`AutoFishChecksTest`): menneskelige reaktioner 3-8 ticks, frysninger, slot-skift og klik før biddet passerer. 0 fejl på
alle corpus- og project-traces (ingen af dem har bid). Kun alerts (ban-vl 0), indtil der findes legit- og
cheat-traces med fiskeri.

**Trace-tip.** `/ac trace <spiller>` under fiskeri med og uden AutoFish giver de traces, der kan stramme eller
validere grænsen.
