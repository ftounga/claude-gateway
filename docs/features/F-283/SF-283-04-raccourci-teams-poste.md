# Mini-spec — F-283 / SF-283-04 Raccourci clavier du poste : envoyer la conversation Teams ouverte

## Identifiant
`F-283 / SF-283-04`

## Feature parente
`F-283` — Envoyer la conversation Teams ouverte au sujet (accessibilité Windows)

## Statut
`in-review`

## Date de création
2026-12-06

## Branche Git
`feat/SF-283-04-raccourci-teams-poste`

---

## Objectif
Un raccourci clavier global du poste (Ctrl+Alt+T par défaut, **désactivé par défaut**) envoie, sans ouvrir la
Forge, les messages nouveaux de la conversation Teams ouverte au sujet choisi dans la carte du poste.

## Comportement attendu

### Cas nominal
1. Carte du poste (`/postes`), sous « Teams lisible » : interrupteur **Raccourci Ctrl+Alt+T : envoyer la
   conversation Teams ouverte**, puis, activé, le **sujet** (sujets du poste) et la **combinaison**. Lecture
   `GET /api/runner-hosts/{id}/teams-uia/hotkey`, enregistrement `PUT` (même chemin).
2. Enregistrement ⇒ ligne `teams_uia_hotkeys` (une par poste, `user_id`), puis réglage **poussé** au runner
   connecté par l'outil `uia_teams_hotkey {enabled, combo}`. Runner hors ligne : il relit le réglage à son
   démarrage puis toutes les 10 min (`GET /api/runner/teams-uia/hotkey`, jeton du poste).
3. Runner : activé ⇒ lance un petit processus **Windows PowerShell** (`teams-uia-hotkey.ps1`, `RegisterHotKey`,
   `MOD_NOREPEAT`) — sous WSL, c'est `powershell.exe` de Windows, lancé et **supervisé** par le runner (relance
   5 s / 30 s / 60 s, arrêt après 5 échecs, arrêté avec le runner). Désactivé ⇒ processus arrêté.
4. Appui ⇒ le runner `POST /api/runner/teams-uia/hotkey` (jeton du poste) ⇒ la gateway fait **la même chose que
   le bouton du sujet** (SF-283-03 : messages nouveaux, mémoire, capture si image) et **envoie** le bloc au sujet
   (`AtelierMcpTurnLauncher` : nouveau tour, ou précision F-282 si un tour tourne). Le runner écrit le verdict
   dans sa console (« 2 message(s) de « David Martin » envoyé(s). »).
5. Deux appuis à moins de 2 s n'en font qu'un.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Combinaison incomprise / sans Ctrl, Alt ou Win | « Combinaison non comprise… » | 400 |
| Activé sans sujet / sujet d'un autre poste ou compte | « Choisissez le sujet… » / « Ce sujet n'est pas sur ce poste. » | 400 |
| Poste d'un autre compte | Introuvable | 404 |
| Runner ancien / poste non Windows | interrupteur grisé + « Mettez à jour le runner… » / « …pas sous Windows » | 200 |
| Combinaison déjà prise par une autre application | runner : « … est déjà pris par une autre application » (console), arrêt | — |
| Appui : raccourci désactivé, rien de nouveau, Teams fermé | rien n'est envoyé, raison dans la console du runner | 200 |
| Jeton runner invalide | refusé | 401 |

## Contraintes de validation
- Combinaison : `Ctrl|Alt|Shift|Win` (≥ 1 parmi Ctrl/Alt/Win) + lettre, chiffre ou F1–F12, ≤ 32 caractères.

## Critères d'acceptation
- [ ] Désactivé par défaut (aucune ligne = désactivé) ; le runner ne lance rien tant que non activé.
- [ ] Réglage enregistré, poussé au runner connecté, relu par le runner au démarrage.
- [ ] Un appui envoie au sujet choisi les messages nouveaux (bloc + captures en `[Image #N = chemin]`).
- [ ] Supervision : relance bornée, combinaison prise ⇒ arrêt dit.
- [ ] Isolation : le réglage et l'appui ne valent que pour le compte du poste (jeton / `user_id`).

## Plan de test
- Runner : `TeamsHotkeyTest` (combinaisons, appui relayé, script paramétré, combinaison prise, anti-rebond),
  `TeamsUiaToolsTest` (outil `uia_teams_hotkey`, capacité `teams-uia-hotkey`).
- Gateway : `TeamsUiaHotkeyServiceTest` (appui ⇒ envoi bloc + marqueurs, rien de nouveau, désactivé, Teams fermé,
  combinaisons), `TeamsUiaHotkeyApiIntegrationTest` (défaut, réglage, lecture runner, refus lisibles, 401,
  **isolation** 404).
- Front : spec de `HostTeamsUiaComponent` (interrupteur, enregistrement).

## Impact
- Table **`teams_uia_hotkeys`** (migration `283-04-teams-uia-hotkeys.xml`).
- Gateway : `TeamsUiaHotkey(+Repository)`, `TeamsUiaHotkeyService`, `HostTeamsUiaHotkeyController`,
  `RunnerTeamsUiaHotkeyController` (+ 2 entrées `permitAll` dans `RunnerSecurityConfig`, jeton vérifié par le
  contrôleur).
- Runner : `HotkeyCombo`, `TeamsHotkey`, `TeamsHotkeyLink`, `teams-uia-hotkey.ps1`, `TeamsUiaTools` (outil,
  capacité), `ToolRouter`, `ToolStack`.
- Front : `TeamsUiaService` (2 méthodes), `HostTeamsUiaComponent` (réglage).
- Préoccupations transversales **Auth / Principal** (nouvel endpoint au jeton runner : `RunnerSecurityConfig`,
  vérifié comme `/runner/departure`, `/runner/mail-deposit`) et **Contexte tenant** (poste et compte tirés du
  jeton, jamais du corps ; sujet vérifié `findByIdAndUserId` + même poste).

## Hors scope
- Outil de l'agent (SF-283-05). Raccourci sous macOS/Linux de bureau. Envoi d'un autre contenu que Teams.
