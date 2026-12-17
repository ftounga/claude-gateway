# Mini-spec — F-293 / SF-293-05 Le bandeau se vide quand le travail est fini

## Identifiant
`F-293 / SF-293-05`

## Feature parente
`F-293` — Suivre les process qui tournent en arrière-plan

## Statut
`in-review`

## Date de création
2026-12-17

## Branche Git
`feat/SF-293-05-bandeau-travaux-finis`

---

## Objectif
Dans la bande du terminal, un travail **réussi** s'efface au bout de 2 minutes et toute ligne **finie** peut être
retirée d'une croix. (Retour PO du 17/12 : un `aws sso login` de 1 min 19 restait affiché « Terminé » 30 minutes.)

## Comportement attendu

### Cas nominal
1. `DONE` : montré 2 min après sa fin, puis retiré seul (horloge partagée, sans recharger la page).
2. `FAILED`, `KILLED`, `LOST` : montrés 30 min après leur fin (inchangé) — un problème ne doit pas passer inaperçu.
3. `RUNNING`, même silencieux : toujours montré, **sans croix**.
4. Ligne finie : croix « Retirer <nom> du bandeau », à droite, hors du bouton de dépliage. Un clic la retire tout de
   suite ; le choix est retenu sur l'appareil (autres terminaux du poste, rechargement).
5. `Voir travailler` (panneau) : inchangé — 24 h, aucune croix, les travaux retirés y restent.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Stockage local indisponible ou altéré | La croix marche pour la session ; aucun plantage | — |
| Travail retiré qui repasse `RUNNING` | De nouveau montré : on ne masque jamais un travail en cours | — |
| Date de fin absente | Repli sur le dernier signe, puis le début (inchangé) | — |

## Critères d'acceptation
- [x] Un `DONE` est montré à 1 min, absent à 3 min ; un `FAILED` / `KILLED` / `LOST` est montré à 10 min, absent à 45 min.
- [x] La ligne réussie s'efface quand l'horloge avance, sans nouvel appel.
- [x] Croix sur les lignes finies seulement, nommée (`aria-label`), cible ≥ 44 px ; son clic ne déplie pas la ligne.
- [x] La ligne retirée le reste après reconstruction de l'écran ; la bande disparaît si elle était la dernière.
- [x] Panneau « Voir travailler » : aucune croix, un travail retiré du terminal y est toujours.
- [x] Stockage en panne ou altéré : rien ne casse.

## Périmètre
### Hors scope (explicite)
- Suppression en base, synchronisation du retrait entre appareils, arrêt d'un travail depuis l'écran.
- Backend, runner, notifications.

## Valeurs initiales
Aucun travail retiré.

## Contraintes de validation
| Champ | Obligatoire | Longueur max | Format | Unicité | Normalisation |
|-------|-------------|--------------|--------|---------|---------------|
| `cg.processes.dismissed` (stockage local) | Non | 200 identifiants (les plus récents) | tableau JSON de chaînes | Oui | entrées d'un autre type ignorées |

## Technique
### Endpoint(s)
Aucun nouveau (`GET /api/processes` inchangé).
### Tables impactées
Aucune.
### Migration Liquibase
- [x] Non applicable
### Composants Angular
- `core/models/background-process.models.ts` — durée d'affichage selon l'état
- `core/services/background-process.service.ts` — travaux retirés (signal + stockage local)
- `shared/background-processes/background-processes.component.{ts,scss}` — croix
- `docs/DESIGN_SYSTEM.md` §26

## Plan de test
### Tests unitaires
- [x] `background-process.models.spec.ts` — fenêtres 2 min / 30 min selon l'état.
- [x] `background-process.service.spec.ts` — retrait retenu, borne de 200, stockage altéré ou en panne.
### Tests de composant
- [x] `background-processes.component.spec.ts` — croix sur les finis seulement, retrait sans dépliage, effacement à
  l'horloge, panneau inchangé, travail relancé de nouveau montré.
### Intégration / isolation
- [x] Aucun accès aux données nouveau : portée serveur inchangée (`BackgroundProcessApiIntegrationTest`). Seuls des
  identifiants opaques vont au stockage local ; ils ne font que masquer, jamais montrer.

## Dépendances
- SF-293-04 (livrée).

## Préoccupations transversales
| Préoccupation | Cochée | Composants impactés |
|---|---|---|
| Auth / Principal | Non | — |
| Contexte tenant | Non | — |
| Plans / limites | Non | — |
| Navigation / routing | Non | — |

## Notes et décisions
- Règle d'affichage validée par le PO le 17/12 (2 min si réussi, 30 min sinon, croix).
- Une réussite survenue pendant une absence de plus de 2 min n'est plus dans le bandeau : elle reste 24 h dans « Voir
  travailler », et la notification de fin (travaux de 2 min et plus) est inchangée.
