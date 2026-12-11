# Mini-spec — [F-292 / SF-292-04] Écran : corbeille du poste, liens vers un sujet rangé, historiques repris

## Identifiant
`F-292 / SF-292-04`

## Feature parente
`F-292` — Gérer les sujets depuis le terminal

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-292-04-ecran-corbeille-liens`

---

## Objectif
L'écran sait ce que sont devenus les sujets rangés : un lien profond vers un sujet fusionné ouvre sa cible, un lien
vers un sujet à la corbeille le dit avec [Restaurer], et `/corbeille` montre la corbeille du poste et les historiques
repris du sujet affiché.

## Comportement attendu
### Cas nominal
- **Endpoints** (`SubjectArchiveController`, droit Forge, `requireOwned`) :
  `GET /api/workspaces/{id}/devenir` → `{state: LIVE|TRASHED|MERGED, restoreUntil, mergedIntoId, mergedIntoName}` ;
  `GET /api/workspaces/corbeille?hostId=` ; `POST /api/workspaces/{id}/restaurer` ;
  `GET /api/workspaces/{id}/historiques-repris`.
- **Lien profond** `/atelier/:id` absent de la liste : le devenir est lu. `MERGED` → navigation vers la cible +
  message « fusionné dans « X » » ; `TRASHED` → message « à la corbeille (restaurable jusqu'au …) » avec l'action
  [Restaurer] (restaure puis ouvre) ; 404 → « Projet introuvable. » (inchangé).
- **`/corbeille`** (panneau du fil, aucun tour) : historiques repris du sujet affiché (lecture, renvoi vers
  `/rappel`) ; corbeille du poste avec [Restaurer] (puis [Ouvrir]) ; la liste des sujets se relit après restauration.
- Supprimer et fusionner ne sont **pas** dans l'écran : ils se demandent à l'agent au terminal du poste
  (confirmation explicite, D5). La suppression définitive F-69 depuis la liste reste inchangée.
### Cas d'erreur
| Situation | Comportement |
|---|---|
| Restauration refusée (dossier repris) | Message du serveur (409), le sujet reste à la corbeille |
| Corbeille illisible | Message d'échec, aucune action |
| Sujet d'un autre compte | 404 → « Projet introuvable. » |

## Critères d'acceptation
- [ ] Lien vers un sujet fusionné → ouverture de la cible et message.
- [ ] Lien vers un sujet à la corbeille → message + [Restaurer].
- [ ] `/corbeille` liste corbeille et historiques repris ; [Restaurer] restaure et relit la liste.
- [ ] Endpoints isolés `user_id` (404 pour autrui, corbeille vide pour autrui).
- [ ] Jetons `--cg-*` uniquement (design system), cibles ≥ 44 px, `aria-label` sur les gestes.

## Plan de test
- Backend : `SubjectArchiveApiIntegrationTest` (TRASHED, liste, restauration, MERGED, historiques, 404 autrui).
- Frontend : `atelier-slash-corbeille.component.spec.ts` (liste, restaurer, refus 409) ;
  `atelier.component.spec.ts` (lien inconnu → 404, lien fusionné → navigation, lien corbeille → [Restaurer]).

## Impacts
- Endpoints : 4 nouveaux sous `/api/workspaces`. Aucune table.
- Composants : `SubjectArchiveController`, `SubjectArchiveService` (front), `AtelierSlashCorbeilleComponent`,
  `slash-panel-commands.ts` (`/corbeille`), `atelier-terminal` (cas du panneau, sortie `subjectsChanged`),
  `atelier.component` (`explainMissing`, `onSubjectsChanged`).
### Préoccupations transversales
- **Navigation / routing** (coché) : chemins examinés — `/atelier/:id` à l'ouverture (`applyRequestedWorkspace`),
  changement d'adresse sur le même écran (`followRouteWorkspace` → même chemin), passation (`openHandoff`, inchangée :
  elle ne vise que des sujets vivants), liens du fil Jarvis (`?chantier=&message=` : même chemin), action [Ouvrir] du
  panneau. Aucune route ni garde ajoutée.
- **Contexte tenant** (coché) : les 4 endpoints passent par `requireOwned` / requêtes `user_id`.

## Hors périmètre
Supprimer / fusionner depuis l'écran ; lecture intégrale d'un historique repris dans un volet dédié (le rappel le
couvre).
