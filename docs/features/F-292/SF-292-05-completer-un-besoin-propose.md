# Mini-spec — [F-292 / SF-292-05] Compléter un besoin dont la carte n'a jamais été enregistrée

## Identifiant
`F-292 / SF-292-05`

## Feature parente
`F-292` — Gérer les sujets depuis le terminal (constat annexe du besoin `04aa24ae`)

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-292-05-completer-un-besoin-propose`

---

## Objectif
`signaler_besoin(complete=…)` retrouve et complète un besoin dont la carte est restée `PROPOSE`, et l'enregistrement
du complément enregistre aussi la carte d'origine.

## Constat (tour 179 du 04/12, vérifié en base en lecture seule)
La carte `573dfa98` (« gérer les sujets ») a été posée `PROPOSE` le 02/12, en 3ᵉ section d'une réponse à plusieurs
suites ; le PO n'a jamais cliqué [Enregistrer]. Le 08/12, le complément a échoué : `resolveOrigin` refusait une
origine `PROPOSE` (« pas encore enregistré »), et sa liste de candidats (statuts complétables) ne la montrait pas.
L'agent a donc reposé un besoin neuf (`04aa24ae`). Défaut de l'outil des besoins, distinct de la gestion des sujets.

## Comportement attendu
### Cas nominal
- `resolveOrigin` accepte une origine `PROPOSE` (par id, titre exact ou fragment) ; les candidats proposés à l'agent
  incluent les cartes `PROPOSE`.
- [Enregistrer] sur le complément (`record`) : si l'origine est `PROPOSE`, elle passe `EN_ATTENTE` (date
  d'enregistrement posée, ses pièces copiées en arrière-plan, comme son propre [Enregistrer]) ; le complément passe
  `JOINT`.
- La description du paramètre `complete` le dit (« déjà signalé, enregistré ou carte pas encore enregistrée »).
### Cas d'erreur
| Situation | Comportement |
|---|---|
| Origine rejetée | Refus inchangé (« signale un nouveau besoin ») |
| Origine écartée entre-temps ([Non]) | `record` du complément → conflit inchangé |
| Besoin d'un autre compte | Introuvable (requêtes sous `user_id`) |

## Critères d'acceptation
- [ ] Un complément peut viser une carte `PROPOSE` (id ou titre).
- [ ] L'enregistrement du complément enregistre l'origine `PROPOSE` et copie ses pièces.
- [ ] Rejeté et autre compte : refus inchangés.

## Plan de test
- `AppRequestServiceTest` : origine `PROPOSE` acceptée par id ; scénario du 04/12 (fragment de titre → complément →
  record → origine `EN_ATTENTE`, pièce `PENDING`, copie lancée) ; rejeté refusé ; autre compte introuvable.
- Non-régression : `AppRequestApiIntegrationTest`.

## Impacts
`AppRequestService` (`ORIGIN_STATUSES`, `resolveOrigin`, `joinOrigin`), description de l'outil `signaler_besoin`
(une seule chaîne, littéral stable). Aucune table, aucun endpoint, aucune UI, aucun runner.
Préoccupations transversales : contexte tenant inchangé (toutes les lectures sous `user_id`).

## Hors périmètre
Afficher à l'écran les cartes `PROPOSE` oubliées.
