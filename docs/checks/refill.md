# Refill / InventoryFill

Refill-moduler flytter potions eller suppe fra inventory til hotbaren (shift-klik eller hotbar-swap, `C0E` i vindue 0),
enten uden at åbne inventory eller lynhurtigt efter det åbnede.

## RefillA: klik i inventory uden at åbne det

**Regel.** `Minecraft.runTick` sender `C16 OPEN_INVENTORY_ACHIEVEMENT` lige før `displayGuiScreen(new GuiInventory)`
(også i creative; på hest åbnes hestens vindue via `C0B` i stedet, som er et andet vindue-id). Et klik (`C0E`) i vindue 0
uden `C16` siden inventory sidst blev lukket (`C0D`, serverens `S2E`, et andet vindue åbnet med `S2D`) kan derfor ikke
komme fra en 1.8.9-klient.

En lukning fra serveren tæller først, når klienten har svaret på transaktionen skrevet efter den: et klik, der krydser
`S2E` på vejen, dømmes ikke.

**Buffer.** Én fejl pr. lukket periode, vægt 2. Tærskel 2,5: anden periode bekræftes.

**Ikke dømt:** før den første `C16` eller lukning i sessionen (en trace eller en reload kan starte med inventory åbent),
creative.

## RefillB: første klik for hurtigt efter åbning

**Regel.** Første klik højst 1 klient-tick og højst 110 ms efter `C16` (som ChestStealerA): skærmen åbner i C16-tick'et,
musen starter i midten, og et menneske skal bruge 150 ms+ på at se og ramme et felt.

**Buffer.** En fejl lægger 1 til, et langsommere første klik trækker 1 fra. Tærskel 2,5: tredje hurtige åbning i træk
bekræftes. Ét klik trykket lige før skærmen kom frem lander én gang.

## Navn i alerten (AutoArmor, Refill, InvManager)

Fra 2026-11-23 sender broen det item, `C0E` bærer (i 1.8 stakken i det klikkede felt), som 1.8-item-id før klikket
(`clientClickedItem`, trace-record 56). Alerten for RefillA og RefillB starter med modulet:

| Klik | Navn |
|---|---|
| Rustning (id 298-317) eller et rustningsfelt (5-8) | `AutoArmor` (fx `AutoArmor: shift-click on iron chestplate in slot 15`) |
| Potion (373) eller suppe (282) | `Refill` |
| Andet item | `InvManager` |
| Intet item kendt (traces før 2026-11-23) | `Refill/AutoArmor` |

Dømningen er uændret; kun teksten er ny. AutoArmor-moduler (Vape, Drip, Slinky) shift-klikker rustningen fra inventory
uden at åbne det eller lynhurtigt efter `C16`, præcis som Refill.

## Falske positiver og traces

Ingen kendte. Kørt mod alle corpus-traces (`CorpusTest`): RefillA 0 fejl på 27 klik i vindue 0. RefillB 0 fejl på
legit-traces; 2 fejl (ubekræftet) på 8 åbninger i alt, begge i `backtrack-peterpleb-...` (live cheater): shift-klik på
fortløbende felter 14-16 og 17-20, første klik 51-52 ms efter `C16`, to klik i samme tick. Det ligner en Refill/InvManager
og er netop, hvad RefillB skal fange; tredje åbning var langsom, så bufferen nåede ikke tærsklen. Corpus kræver 0
RefillB-fejl på alle traces, der ikke er cheat.
Unit-tests: `RefillChecksTest`. Kun alerts (ban-vl 0).

**Mangler:** cheat-traces med Refill/InventoryFill (Vape "Refill", Drip "AutoRefill") og en legit-trace med hurtig
manuel refill (E + shift-klik så hurtigt som muligt).

**Kendte huller.** En Refill, der sender `C16` først og venter 150 ms+, fanges kun af InventoryWalk (bevægelse og
rotation mens inventory er åbent), ikke her.
