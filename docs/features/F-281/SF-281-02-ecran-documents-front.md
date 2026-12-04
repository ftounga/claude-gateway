# Mini-spec — [F-281 / SF-281-02] L'écran Documents du sujet (front)

## Identifiant
`F-281 / SF-281-02`

## Feature parente
`F-281` — L'espace Documents du sujet : PDF, Word, Excel générés, avec leur version

## Statut
`in-progress`

## Date de création
2026-12-04

## Branche Git
`feat/SF-281-02-ecran-documents`

---

## Objectif
Depuis le terminal d'un sujet, un bouton *Documents* ouvre l'écran qui liste les documents générés (PDF, Word, Excel)
avec type, titre, origine, version, date, aperçu (PDF), téléchargement et versions antérieures.

## Comportement attendu

### Cas nominal
1. Barre du terminal (mode complet) et menu replié : bouton **Documents** (`folder_special`) à côté de *Vidéos* ; ouvre
   `/atelier/:id/documents` dans un nouvel onglet (`noopener`), comme *Vidéos*.
2. Écran `SubjectDocumentsPageComponent` (route lazy) : titre « Documents » + nom du sujet ; une **carte par
   document** paginée (`mat-paginator`, 12 par page — même patron que l'onglet Pages `HostPagesComponent`) : icône et
   libellé du type, titre, version, date, taille, origine (PDF : « Version N de la page « titre » » lien vers
   `/pages/:id` ; Office : « Déposé dans le projet : fileName »), actions : **Aperçu** (PDF seulement),
   **Télécharger**, **N versions**, **Supprimer**.
3. **Aperçu** : `GET …/versions/{n}/file` en blob (JWT par l'intercepteur) → `URL.createObjectURL` → nouvel onglet.
4. **Télécharger** : `…?download=true` en blob → lien `download` avec le nom `{slug}-v{n}.{ext}`.
5. **Versions** : dépliant dans la carte listant les versions (vN, date, taille) avec Aperçu/Télécharger.
6. **Supprimer** : `ConfirmDialogComponent` (MatDialog) puis `DELETE`, `MatSnackBar` « Document supprimé ».
7. État vide : « Aucun document généré dans ce sujet. Les PDF imprimés et les fichiers Word/Excel construits par
   l'agent apparaîtront ici. »

### Cas d'erreur
| Situation | Comportement attendu |
|---|---|
| Liste en échec (404/500) | Message « Documents indisponibles. » |
| Téléchargement / aperçu en échec | `MatSnackBar` « Fichier indisponible. » |
| Suppression en échec | `MatSnackBar` « Suppression impossible. » ; la ligne reste |

## Critères d'acceptation
- [ ] Le bouton *Documents* est présent dans la barre complète et dans le menu, et ouvre `/atelier/:id/documents`.
- [ ] Chaque carte affiche type, titre, origine, version, date ; la liste est paginée (12).
- [ ] Aperçu visible seulement pour un PDF ; Télécharger pour tous.
- [ ] Les versions antérieures se déplient et se téléchargent.
- [ ] Supprimer demande confirmation (MatDialog), jamais `window.confirm`.
- [ ] Couleurs/polices/espacements du design system (variables `--cg-*`).

## Plan de test
- `generated-documents.service.spec.ts` : URLs et paramètres (`download`), `responseType: 'blob'`.
- `subject-documents-page.component.spec.ts` : rendu de la table, aperçu seulement PDF, état vide, erreur, suppression confirmée/annulée, versions.
- `atelier-terminal` : specs existantes inchangées (`openDocuments` = copie de `openVideos`, qui n'a pas de spec propre).
- Isolation : assurée par le backend (SF-281-01) ; l'écran n'envoie que l'id du sujet de la route.

## Tables / endpoints / composants impactés
- Composants : `SubjectDocumentsPageComponent` (nouveau), `GeneratedDocumentsService` + modèles (nouveaux), `AtelierTerminalComponent` (bouton), `app.routes.ts` (route).
- Endpoints consommés : ceux de SF-281-01.

## Préoccupations transversales
- Navigation / routing : **oui** — nouvelle route `atelier/:id/documents`, sous le même parent que `atelier/:id/videos`
  (mêmes guards). Composants impactés : `app.routes.ts` (ajout seul, aucune route existante modifiée ; la route
  `documents` historique F-05 reste distincte), `AtelierTerminalComponent` (barre + menu). Chemins existants vérifiés :
  `/atelier/:id`, `/atelier/:id/videos`, `/atelier/:id/fichiers`, `/documents` inchangés.
- Auth, tenant, plans : non.

## Périmètre — hors scope
- Aperçu Word/Excel ; vignettes ; écran au niveau du poste (tous sujets) ; lien depuis le bloc « PDF prêt ».
