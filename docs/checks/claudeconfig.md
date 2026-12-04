# ClaudeConfig

Preset med de strikseste indstillinger, corpus tillader. Anvendes med `/ac preset ClaudeConfig` eller stjernen under
"Alle detections" i `/ac menu` (shift-klik). Skriver alt i `config.yml` (én save) og genindlæser. Auto-ban til/fra
røres ikke. Kode: `core/.../check/ClaudeConfig.java`.

| Del | ClaudeConfig | Standard |
|---|---|---|
| ReachA/B, HitboxA/B | threshold 2,01 (2 fejlede slag), decay 0,01 (en fejl huskes ~100 slag), margin 0 | samme (standard fra 2026-12-04) |
| Andre checks | threshold 2,1, decay 40 % af standard, margin = standard | 2,5 / standard |
| NoSlowA, SpeedB, FastBreakA | threshold beholdes (6 / 4 / 2,05), decay 40 % | |
| Log-only (KnockbackDisplace, BlinkA, Step) | uændret | |
| Auto-ban | avanceret: score 100, halveringstid 15 min, flag-factor 0,1, combo 0,25, hukommelse 60 min | simpel, ban-vl 20 |
| Eskalering | 1 t, 1 dag, 7 dage, permanent | 15 min hver gang |
| ban-vl (hvis man skifter til simpel) | Reach/Hitbox 10, andre 20, log-only 0 | 20 |
| Annullér umulige slag / lag-slag | til | fra |

Margins er ikke strammet: de står allerede på vanilla-grænsen (Reach 3,0 præcist) eller på det målte legit-maksimum.
Klikgrænser (AutoClicker) er ikke strammet, fordi corpus ikke har butterfly-/jitter-klikkere (legit-maks 18,6 cps
mod grænsen 22).

## Test

`CorpusTest.corpusClaudeConfig` afspiller hele corpus under ClaudeConfig ved hvert build: 0 fejlede legit-angreb/-ticks
og alle cheat-traces rejst. Eksempler (bekræftede ReachA, standard → ClaudeConfig): Vape 3.25 15 → 16, Vape 3.25 lag75
20 → 24; HitboxB Vape 0.07 32 → 33.

## Reach 3,01 (målt 2026-11-09)

Reach kan ikke gå tættere på 3,0: grænsen er allerede præcis 3,0 (margin 0). Legit-maksimum over alle 21 legit-traces
(0-340 ms ping, Clumsy, packet loss): favourable ray 2,9917, nærmeste punkt 2,9924 (backtrack/fakelag-traces samme
niveau). Modellen tolker hvert slag så gunstigt som en legit klient kunne have set det (interpolation, rotation,
latency), så et slag på præcis 3,0 måles ofte 0,005-0,008 kortere.

Simulator (`VanillaCombatSimulation`, 16 kørsler à 3.000 ticks, ping 0-150 ms):

| Cheat-reach | Slag i alt | Slag reelt > 3,0 | Målt > 3,0 (flag) | Max målt |
|---|---|---|---|---|
| 3,000 (legit) | 23.904 | 0 | 0 | 2,9928 |
| 3,005 | 23.959 | 43 | 0 | 2,9991 |
| 3,01 | 23.982 | 80 | 4 | 3,0038 |
| 3,02 | 23.953 | 150 | 28 | 3,0135 |
| 3,05 | 24.420 | 347 | 147 | 3,0433 |

Så Reach 3,01 giver ca. ét flag pr. 6.000 slag: det kan ikke fanges pålideligt af denne eller nogen anden
server-side model uden falske flag. En grænse på 2,995 ville give 14 flag pr. 24.000 slag ved 3,01 og kun 0,003
blok luft over legit-maksimum, så det er ikke gjort. Simulatoren slår fra alle afstande; en spiller, der bevidst
slår fra max-afstand, flagges oftere (3,05: 130 af 349 slag). Med ClaudeConfig bekræftes et check, når to flag
kommer inden for ca. 100 slag, så 3,05+ fra max-afstand bekræftes i løbet af en kamp, mens 3,01-3,02 kun giver
enkelte flag (alerts og `violations.log`).
