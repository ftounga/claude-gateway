# Mini-spec — [F-281 / SF-281-03] Documents, un onglet comme Pages et Présentations

## Identifiant
`F-281 / SF-281-03`

## Feature parente
`F-281` — L'espace Documents du sujet : PDF, Word, Excel générés, avec leur version

## Statut
`done`

## Date de création
2026-12-06

## Branche Git
`feat/SF-281-03-onglet-documents`

## Origine
Retour du PO (2026-12-06) sur SF-281-02 : l'espace Documents ne devait pas être un bouton du terminal mais un
**onglet**, au même niveau que Pages / Vidéos / Présentations de la page du poste.

---

## Objectif
Un onglet **Documents** du poste (Forge) et du client (Vigie) liste les PDF, Word et Excel générés dans tous ses
sujets, avec leur sujet, leur origine et leurs versions ; le bouton *Documents* du terminal et l'écran
`/atelier/:id/documents` disparaissent.

## Comportement attendu

### Cas nominal
1. **Backend** — `GET /api/generated-documents?hostId={uuid}&space=FORGE|VIGIE` : les documents générés de l'utilisateur
   authentifié dont le sujet (`workspaces`) appartient à ce poste (`workspaces.host_id = hostId`) et à cet espace
   (`FORGE` = terminal non-Teams, `VIGIE` = terminal Teams — même règle que `PresentationToolCatalog.spaceOf` /
   `PageToolCatalog`), le plus récent d'abord. Filtre `user_id` sur le document **et** sur le sujet. Chaque entrée
   = l'entrée de la liste par sujet + `workspaceId` + `workspaceName`. Préfixe `generated-documents` aligné sur
   `/generated-images` (aucune confusion avec `/api/documents`, F-85).
2. **Front** — nouveau composant partagé `GeneratedDocumentsPanelComponent` (`app-generated-documents-panel`,
   `shared/generated-documents/`), entrées `hostId` + `space`, patron de `PresentationsPanelComponent` / `HostPagesComponent` :
   grille de cartes (responsive `auto-fill minmax`), pagination 12 (`mat-paginator`, comme Pages). Carte : icône +
   libellé du type, titre, `vN`, date, taille, **sujet** (nom), origine (PDF : lien vers la page `/pages/:id` ;
   Office : « Déposé dans le projet : fileName »), *Aperçu* (PDF seulement), *Télécharger*, *N versions*
   (dépliant : aperçu / téléchargement de chaque version), *Supprimer* (`ConfirmDialogComponent`).
   Versions, fichier et suppression réutilisent les routes par sujet existantes (`/api/workspaces/{workspaceId}/documents/…`)
   avec le `workspaceId` de l'entrée.
3. **Onglet Forge** — `ForgeTab` gagne `documents` (« Documents ») après `presentations` ; `@case ('documents')` dans
   `postes.component.html` : `<app-generated-documents-panel [hostId] space="FORGE">`. Le poste « Hébergé » n'a que
   *Projets* : inchangé.
4. **Onglet Vigie** — `VigieTab` gagne `documents` après `presentations` ; `space="VIGIE"`. Justification : le
   terminal Teams d'un client a les outils `page_pdf` (pages VIGIE) et `build_document`/`build_spreadsheet`
   (`OfficeToolCatalog.isOpenFor` ne dépend pas du type de terminal) ; ses documents sont rangés sous son sujet Teams.
5. **Terminal** — le bouton *Documents* (barre complète + menu replié) et `openDocuments()` sont **retirés** : le
   terminal ne renvoie aujourd'hui ni vers Pages ni vers Présentations (ce sont des onglets du poste seulement) ; on
   fait pareil. La route `atelier/:id/documents` et `SubjectDocumentsPageComponent` (+ spec) sont supprimés.
   `GeneratedDocumentsService.list(workspaceId)` (plus appelé) est remplacé par `listForHost(hostId, space)`.

### Cas d'erreur
| Situation | Comportement attendu |
|---|---|
| `space` absent ou inconnu, `hostId` absent | `400` |
| `hostId` d'un autre compte | `200 []` — rien de l'autre compte (filtre `user_id`) |
| Non authentifié | `401` |
| Liste en échec côté écran | « Les documents n'ont pas pu être lus. » (`role="alert"`) |
| Aperçu / téléchargement en échec | `MatSnackBar` « Fichier indisponible. » |
| Suppression en échec | `MatSnackBar` « Suppression impossible. » ; la carte reste |

## Contraintes de validation
| Champ | Règle |
|---|---|
| `hostId` | UUID obligatoire (400 sinon) |
| `space` | `FORGE` ou `VIGIE`, casse ignorée (400 sinon) |

## Critères d'acceptation
- [x] `GET /api/generated-documents?hostId&space` rend les documents de tous les sujets du poste dans l'espace demandé, avec `workspaceId` et `workspaceName`, le plus récent d'abord.
- [x] Un document d'un autre compte, d'un autre poste ou de l'autre espace n'apparaît jamais.
- [x] L'onglet *Documents* existe sur la page d'un poste machine (après *Présentations*) et dans la Vigie d'un client ; `?onglet=documents` l'ouvre.
- [x] Chaque carte montre type, titre, sujet, origine, version, date ; Aperçu seulement pour un PDF ; Télécharger pour tous ; versions précédentes dépliables et téléchargeables.
- [x] Le terminal n'a plus de bouton *Documents* ; `/atelier/:id/documents` n'existe plus ; `/documents` (F-85) inchangé.
- [x] Variables `--cg-*` seulement (design system), grille responsive comme Présentations.

## Plan de test
- **Backend** `GeneratedDocumentApiIntegrationTest` (ajouts) : liste par poste agrège deux sujets du même poste ; exclut
  un sujet d'un autre poste et un sujet Teams en `FORGE` (et inversement en `VIGIE`) ; **isolation** : Bob avec le
  `hostId` d'Alice → `[]` ; `space` inconnu → 400 ; sans jeton → 401.
- **Front** `generated-documents.service.spec.ts` : `listForHost` (URL + params).
- **Front** `generated-documents-panel.component.spec.ts` : liste rendue avec le sujet, aperçu seulement PDF,
  téléchargement via les routes du sujet de l'entrée, versions, état vide, erreur, suppression confirmée.
- **Non-régression** : `forge-tabs.spec.ts` (onglets machine), `postes.component.spec.ts`, `vigie-fleet`/`vigie.component.spec.ts`,
  `atelier-terminal` specs (bouton retiré), `app.routes` inchangé hors route supprimée.

## Tables / endpoints / composants impactés
- Tables : aucune (lecture `generated_documents` ⨝ `workspaces`), aucune migration.
- Endpoints : **nouveau** `GET /api/generated-documents` ; existants `/api/workspaces/{id}/documents/…` inchangés
  (la liste par sujet reste : c'est l'unité d'isolation des versions/fichier/suppression et elle est couverte par les tests de rangement).
- Backend : `GeneratedDocumentRepository` (requête ⨝ workspaces), `GeneratedDocumentService.listForHost`,
  `HostGeneratedDocumentController` (nouveau).
- Front : `GeneratedDocumentsPanelComponent` (nouveau), `GeneratedDocumentsService`, modèles, `forge-tabs.ts`,
  `postes.component.{ts,html}`, `vigie-fleet.ts`, `vigie.component.{ts,html}`, `atelier-terminal.component.{ts,html}`,
  `app.routes.ts` ; suppression de `atelier/documents/subject-documents-page.component.*`.

## Préoccupations transversales
- Navigation / routing : **oui** — route `atelier/:id/documents` supprimée ; onglets ajoutés (`?onglet=documents`).
  Composants impactés : `app.routes.ts` (suppression de la seule route `atelier/:id/documents` ; `atelier/:id`,
  `atelier/:id/videos`, `atelier/:id/fichiers`, `/documents` F-85 intactes), `forge-tabs.ts` (`effectiveTab`),
  `vigie-fleet.ts` (`effectiveVigieTab`), `AtelierTerminalComponent` (bouton retiré). Aucun guard modifié. Aucun
  lien interne ne pointait vers `/atelier/:id/documents` hors du terminal (vérifié par grep).
- Contexte tenant : non (aucun nouveau moyen de résoudre l'utilisateur : JWT → `CurrentUser`).
- Auth, plans : non.

## Périmètre — hors scope
- Aperçu Word/Excel, vignettes ; rangement rétroactif ; lien depuis le bloc « PDF prêt » du fil ; onglet sur le poste « Hébergé ».
