# Mini-spec — F-290 / SF-290-01 « Go », c'est go : le go écrit vaut validation du premier plan

## Identifiant
`F-290 / SF-290-01`

## Feature parente
`F-290` — « Go », c'est go (besoin `24c83dba-f11f-4c4b-b18a-dc404912cf6f`, BUG)

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-290-01-go-vaut-validation`

---

## Objectif
Un go explicite de l'utilisateur dans son message (« Tu as le go. Faisons le », « Livre les besoins… ») valide le
premier plan du chantier dans le même tour : l'exécution enchaîne sans nouveau clic.

## Cause structurelle (constatée dans le code)
- La gateway acceptait déjà la validation dans le même tour (`valider_plan`, F-222 / SF-222-04) : elle vérifie
  seulement que la citation figure dans ce que l'utilisateur a écrit **pendant ce tour**.
- Mais **chaque point d'arrêt disait au modèle de s'arrêter**, sans exception pour un go donné AVANT le plan :
  - `propose_guided_mode` (ouverture sur les mots de l'utilisateur, F-271) : « set_subject_plan, et arrête-toi là » ;
  - `submit_diagnosis` : « attends son choix avant de poser le plan » ;
  - `set_subject_plan` (premier plan) : « Il attend la VALIDATION de l'utilisateur, d'un clic… puis termine ton
    tour » ;
  - la doctrine (`JourneyToolCatalog.GUIDE`) et la définition de `valider_plan` : « la version **qu'il a lue** » —
    un go écrit avant le plan ne pouvait pas, par définition, porter sur une version lue.
- Le résultat le plus récent (celui de `set_subject_plan`) gagne : le modèle termine son tour. Chantiers 14 et 15
  d'agenor (01/12, 08/12) : plan posé puis arrêt, un nouveau « go » nécessaire.

Pourquoi la porte existe : F-176 (Q2/Q3, le premier plan d'un chantier se valide avant toute modification),
F-222 (le go écrit vaut le clic ; amendement dans l'objectif sans clic ; une étape EXTERNE nouvelle ou modifiée
jamais sans validation). Le risque couvert : exécuter un plan que l'utilisateur n'a pas voulu. Un go explicite
**pour faire ou livrer** couvre ce risque pour le premier plan — c'est le même consentement, donné plus tôt.

## Règle mise en place
1. **Le go est cité, la gateway vérifie** (option retenue). Pas de détection par mots-clés ni d'IA maison : le
   modèle juge l'intention et cite les mots EXACTS dans `valider_plan.user_words` ; la gateway vérifie (inchangé)
   que la citation figure mot pour mot dans un texte écrit par l'utilisateur pendant ce tour (message d'ouverture
   ou précision), jamais dans une course autonome ou une routine. Plus robuste qu'un marqueur à mots-clés : « Livre
   les besoins », « Faisons le » ou « GO » n'ont pas de forme fixe, et un lexique ouvrirait la porte sur « pas de
   go » ; la citation vérifiée garantit l'origine (l'utilisateur) sans deviner.
2. **Premier plan** : un go explicite écrit dans CE tour, y compris AVANT le plan (message qui ouvre le chantier),
   vaut validation : `set_subject_plan` puis `valider_plan` dans le même tour, puis exécution.
3. **Go donné pendant que le plan attend** (tour suivant) : comportement F-222 conservé, `valider_plan` sans clic.
4. **Amendement à revalider** (objectif changé, ou étape EXTERNE nouvelle/modifiée) : le go donné AVANT
   l'amendement **ne le couvre pas** — vérifié par la gateway : un amendement posé dans ce tour n'est validable que
   par des mots écrits après lui (une précision), ou au tour suivant, ou d'un clic. Justification : le go portait
   sur le plan d'avant ; une étape externe modifiée (ex. `atlantis apply` après échec) est exactement le garde-fou
   F-222 / SF-222-04 des actions irréversibles, qu'on n'affaiblit pas. Les amendements dans l'objectif **sans**
   externe s'appliquent déjà sans clic (F-222) : la reprise ordinaire après échec ne redemande rien.
5. **Journal** : l'événement `PLAN_VALIDATED` garde « écrit « citation » » et nomme le message qui porte le go
   (« message d'ouverture du tour » ou « précision n du tour »).
6. **Préfixe stable** : la doctrine (consigne système) reçoit un texte **stable** ; ce qui dépend du tour (« il y a
   un tour d'utilisateur, donc un go possible ») est dit dans les **résultats d'outils** (le message).

## Comportement attendu

### Cas nominal
- Message d'ouverture « Livre les besoins…, tu as le go » → `propose_guided_mode` (ouvre) → diagnostic →
  `confirmer_diagnostic` → `set_subject_plan` (résultat : « ce go vaut validation du premier plan… valider_plan ») →
  `valider_plan` (citation vérifiée) → EXÉCUTION → étapes.
- Sans go : `set_subject_plan` dit « Sans ce go : … termine ton tour » ; la porte reste fermée.

### Cas d'erreur
| Situation | Comportement attendu |
|---|---|
| Citation absente des textes de l'utilisateur du tour | refus « ne figurent pas », plan en attente |
| Course autonome / routine | refus, texte d'arrêt inchangé |
| Amendement posé dans ce tour, go écrit avant lui | refus « posé APRÈS ces mots », porte fermée |
| Autre utilisateur (Bob) sur le terminal d'Alice | erreur, rien ne bouge (`requireOwned`) |

## Critères d'acceptation
- [ ] Go dans le message d'ouverture → plan v1 validé et étape exécutée dans le même tour ; journal nomme le message.
- [ ] Pas de go → le plan attend (texte d'arrêt, porte fermée, citation inventée refusée).
- [ ] Go au tour suivant → validation sans clic.
- [ ] Amendement externe / objectif changé posé dans le tour → le go d'avant refusé ; go écrit après → accepté.
- [ ] Course autonome : aucune validation écrite possible (inchangé).
- [ ] Isolation : Bob ne valide pas le plan d'Alice.

## Plan de test minimal
- Intégration (`SubjectJourneyChantiersIntegrationTest`) : `goInOpeningMessageValidatesFirstPlan`,
  `withoutGoThePlanWaits`, `goWhilePlanWaits`, `amendmentNeedsAGoWrittenAfterIt`, `goIsolatedByUser`.
- Unitaire (`JourneyToolCatalogGuideTest`) : doctrine stable contient la règle.
- Non-régression : `validatePlanTool`, `planToolAsksForShortPresentation`, tests de la porte.

## Impact
- Tables : aucune. Endpoints : aucun. Front : aucun (le clic [Valider] reste le chemin sans go).
- Code : `JourneyToolExecutor` (textes, `TurnContext` + identité du tour, mémoire bornée des amendements du tour),
  `JourneyToolCatalog` (doctrine + description de `valider_plan`), `JourneyGate` (indice dans le refus),
  `AtelierChatService` (passe l'identité du tour).

## Préoccupations transversales
- Auth / Principal : non. Contexte tenant : non (`user_id` du tour, inchangé). Plans / limites : non.
  Navigation : non.

## Hors périmètre
- Garde-fous des actions sensibles (porte du parcours, `RunnerConfirmationGate`, `agent_ask_before_bash`, policies
  client) : inchangés.
- `confirmer_diagnostic` ne vérifie pas sa citation (comportement antérieur, non touché).
- Jarvis (SF-271-03, PR ouverte distincte).
