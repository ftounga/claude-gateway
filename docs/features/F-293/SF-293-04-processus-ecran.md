# Mini-spec — F-293 / SF-293-04 Voir les travaux de fond d'un coup d'œil

## Identifiant
`F-293 / SF-293-04`

## Feature parente
`F-293` — Suivre les process qui tournent en arrière-plan

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-293-04-processus-ecran`

---

## Objectif
En arrivant dans le terminal d'un poste, on voit les travaux de fond en cours et leur avancement ; « Voir
travailler » montre ceux de tous les postes et de tous les sujets.

## Comportement attendu

### Cas nominal
1. Terminal d'un poste : bande `app-background-processes` au-dessus du fil (hors défilement, ≤ 38 vh) — travaux
   du poste en cours ou finis depuis 30 min, 3 lignes puis « + N autres » ; absente s'il n'y a rien.
2. Une ligne : icône + **état en mot** (En cours, Silencieux depuis N min, Terminé, Échec (code N), Arrêté, Perdu
   de vue), nom, %, barre (indéterminée sans total), compte, débit, fin estimée, durée, sujet s'il diffère, étape ou
   message de fin ; clic → dernières lignes du journal.
3. `/forge/voir` : même composant en panneau clair, tous postes, 24 h, poste et sujet affichés, message d'attente.
4. Relevé `GET /api/processes` : 10 s si un travail tourne, 60 s sinon, suspendu onglet caché (relu au retour),
   relu à chaque fin de tour. Horloge partagée (`HostPresenceService`), corrigée de l'écart avec la gateway.
5. Les deux peaux du terminal (sombre §21, Teams §15) ; DESIGN_SYSTEM §26 ; AA.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Gateway sans la route / accès refusé | Bande absente, réessai au relevé suivant | 404/403 |
| Terminal sans poste (cloud) | Aucun appel, aucune bande | — |
| Horloge du navigateur décalée | Durées corrigées par `now` de la réponse | — |

## Critères d'acceptation
- [ ] Bande absente sans travail récent ; présente et complète avec un travail en cours.
- [ ] « Silencieux depuis N min » au-delà de 5 min sans signe ; barre indéterminée sans total.
- [ ] 3 lignes puis « + N » ; dépliage des dernières lignes (`aria-expanded`).
- [ ] Panneau « Voir travailler » : tous postes, poste + sujet, message vide.
- [ ] Aucune minuterie nouvelle hors relevé ; rien onglet caché.
- [ ] Charte : aucune couleur nouvelle, état en mot, mouvement réduit respecté.

## Périmètre
### Hors scope (explicite)
- Arrêter un travail depuis l'écran. Flux poussé (SSE) : relevé espacé suffisant (cadrage D9).
- Notifications (déjà portées par SF-293-01 via F-185).

## Valeurs initiales
Non applicable.

## Contraintes de validation
Non applicable (lecture seule).

## Technique
### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---------|-----|------|-------------|
| GET (appelé) | `/api/processes?hostId=` | JWT | accès runner (SF-293-01) |

### Tables impactées
Aucune.
### Migration Liquibase
- [x] Non applicable
### Composants Angular
- `shared/background-processes/background-processes.component.{ts,scss}` (nouveau)
- `core/services/background-process.service.ts`, `core/models/background-process.models.ts` (nouveaux)
- `atelier/terminal/atelier-terminal.component.{html,ts,scss}` (bande)
- `forge-voir/voir-travailler.component.{html,ts,scss}` (panneau)

## Plan de test
### Tests unitaires
- [ ] `background-process.models.spec.ts` — %, compte, débit, fin estimée, silence, états, fenêtre 30 min, durées.
### Tests de composant
- [ ] `background-processes.component.spec.ts` — absent / sans poste / ligne complète / silencieux / +N et
  dépliage / panneau / 404.
- [ ] `voir-travailler.component.spec.ts` — panneau entre barre et écran.
- [ ] `atelier-terminal.component.spec.ts` — non-régression.
### Isolation
- [x] Portée serveur (SF-293-01, `BackgroundProcessApiIntegrationTest`) : l'écran ne lit que ses propres travaux.

## Dépendances
- SF-293-01 (route), SF-293-02 (runner à jour sur le poste).

## Préoccupations transversales
| Préoccupation | Cochée | Composants impactés |
|---|---|---|
| Auth / Principal | Non | — |
| Contexte tenant | Non | — |
| Plans / limites | Non | — |
| Navigation / routing | Non (aucune route nouvelle ; `/forge/voir` existe, sous la garde du mode privé) | — |

## Notes et décisions
- Composant partagé unique, deux variantes : une seule présentation à tenir.
