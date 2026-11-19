# AutoPot / AutoSoup

AutoPot, AutoSoup og AutoPearl skifter til itemet, bruger det og skifter tilbage (eller smider skålen) uden at
spilleren ser det, ofte med et kort "silent" kig ned eller væk. To regler, begge eksakte for en 1.8.9-klient.

## AutoPotA: slot-skift eller drop efter en brug i samme tick

**Regel.** `Minecraft.runTick` læser hotbar-tasterne, scrollhjulet og drop-tasten (`Q`), før den kører angreb- og
brug-løkkerne, og `syncCurrentPlayItem` sender `C09` før den `C08`/`C02`, der skal bruge slottet. Et slot valgt senere i
tick'et (pick block) sendes først af næste ticks `updateController`, efter flying-pakken. En vanilla-klient sender derfor
aldrig `C09` eller `C07 DROP_ITEM/DROP_ALL_ITEMS` efter en `C08` (item-brug eller blok-klik) eller `C02` (angreb) i samme
tick. AutoPot/AutoSoup gør netop: `C09 pot` → `C08` → `C09 sværd` (eller `C08 suppe` → `C07 drop skål`) i ét tick.

**Buffer.** Én fejl pr. tick, vægt 2. Tærskel 2,5: anden fejl bekræftes.

**Ikke dømt:** ticks hvor kameraet kan være på en anden entity (ticks er ikke afgrænsede), creative/spectator.

## AutoPotB: silent rotation for en item-brug

**Regel.** En item-brug (`C08` face 255) efter et tick, hvor rotationen sprang 20° eller mere fra tick'et før, og næste
ticks rotation er tilbage inden for `margin` (2°) af den gamle. Serveren bruger sidste flying-pakkes rotation til kastet,
så potten ryger, hvor cheaten kiggede, mens kameraet aldrig var der. En hånd, der flikker ned og op igen på to ticks,
lander et andet sted end den startede (mere end 2° fra).

**Buffer.** En fejl vejer 2, en dømt brug uden fejl (spring ≥ 20°, men ikke tilbage) trækker 0,5. Tærskel 2,5: anden
fejl bekræftes.

**Ikke dømt:** når serveren tvang en rotation (teleport) i dette eller forrige tick, kamera væk, creative/spectator.

## Falske positiver og traces

Ingen kendte. Kørt mod alle corpus-traces (`CorpusTest`, ping 0-300 ms, jitter og packet loss fra de eksisterende
legit-traces): AutoPotA 0 fejl på 18.368 ticks med brug, blok-klik eller angreb; AutoPotB 0 fejl på 1.111 item-brug
(ingen udflugt med præcis tilbagevenden). Unit-tests: `AutoPotChecksTest`. Kun alerts (ban-vl 0).

**Mangler:** cheat-traces med AutoPot/AutoSoup (Vape, Drip, Slinky) med og uden "silent rotation", og en legit-trace med
hurtig manuel pot-PvP (scroll + højreklik så hurtigt som muligt).

**Kendte huller.** En AutoPot, der fordeler skift, brug og skift tilbage over tre ticks og drejer synligt (eller slet
ikke), ligner en hurtig spiller og fanges ikke her. Den kan fanges af den langsigtede profil (reaktionstid fra skade til
pot) senere.
