# Mini-spec — [F-281 / SF-281-01] Les documents générés sont rangés, versionnés et relisibles (backend)

## Identifiant
`F-281 / SF-281-01`

## Feature parente
`F-281` — L'espace Documents du sujet : PDF, Word, Excel générés, avec leur version (cadrage `CADRAGE-F-281-espace-documents-du-sujet.md`)

## Statut
`in-progress`

## Date de création
2026-12-04

## Branche Git
`feat/SF-281-01-documents-sujet`

---

## Objectif
Chaque PDF imprimé par `page_pdf` et chaque .docx/.xlsx construit par `build_document`/`build_spreadsheet` est rangé
(ligne + octets) dans le sujet, versionné, et relisible par une API isolée par compte.

## Comportement attendu

### Cas nominal
1. **PDF** (`applyPagePdf`, après succès) : `GeneratedDocumentService.recordPdf(userId, workspaceId, pageId, title,
   pageVersion, bytes)`. Les octets sont relus dans le cache court de `PagePdfService.pdf` (aucune réimpression).
   Document cherché par `(user_id, workspace_id, kind=PDF, source_page_id)`, créé sinon ; **version = version de la
   page**. Si cette version existe déjà : rien n'est ajouté. Sinon : objet `documents/{user}/{ws}/{docId}/v{n}.pdf`,
   ligne de version, `current_version = max`, `title` mis à jour, `updated_at` touché.
2. **Office** (`OfficeToolExecutor`, après dépôt réussi) : `recordOffice(userId, workspaceId, format, title,
   depositedPath, bytes)`. Document cherché par `(user_id, workspace_id, kind, file_name)` ; **version = N+1**.
3. Au-delà de **20 versions**, la plus ancienne (objet + ligne) est effacée.
4. Le résultat de l'outil se termine par « Rangé dans l'espace Documents du sujet (vN). » quand le rangement a réussi.
5. API (JWT, `atelierAccess.requireTerminalAccess` + `workspaceService.requireOwned`, tout sous `(user_id, workspace_id)`) :
   - `GET /api/workspaces/{id}/documents` → liste, plus récent d'abord : `id, kind, title, fileName, sourcePageId,
     currentVersion, versionCount, sizeBytes (version courante), createdAt, updatedAt`.
   - `GET /api/workspaces/{id}/documents/{docId}/versions` → `version, sizeBytes, createdAt`, la plus récente d'abord.
   - `GET /api/workspaces/{id}/documents/{docId}/versions/{n}/file[?download=true]` → octets, `Content-Type` du type,
     `Content-Disposition` `inline` (défaut) ou `attachment` avec nom `{slug}-v{n}.{ext}` (UTF-8, encodage Spring),
     `Cache-Control: private, no-store`.
   - `DELETE /api/workspaces/{id}/documents/{docId}` → 204 ; objets puis lignes.
6. Purge : `WorkspaceService.delete` efface le préfixe `documents/{user}/{ws}/` ; lignes en cascade (`workspace_id`, `user_id`).

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Sujet d'un autre compte / inconnu | Introuvable | 404 |
| Document d'un autre compte ou d'un autre sujet | Introuvable (indiscernable) | 404 |
| Version inexistante | Introuvable | 404 |
| Objet absent du stockage | Introuvable | 404 |
| Fichier > 30 Mo, stockage en échec, ou service non branché | Rien n'est rangé, l'outil réussit comme avant (journal WARN, sans contenu) | — |
| Titre vide / trop long | Titre de repli (nom de fichier ou « Document »), coupé à 120 | — |

## Contraintes de validation
| Champ | Règle |
|---|---|
| `title` | ≤ 120 caractères, espaces normalisés, repli « Document » |
| `file_name` | ≤ 255, nom déposé (PDF : `{slug}.pdf`) |
| taille | ≤ 30 Mo par version rangée |
| versions | ≤ 20 par document |
| `kind` | `PDF`, `DOCX`, `XLSX` |

## Critères d'acceptation
- [x] Un `page_pdf` réussi crée un document PDF du sujet dont la version = version de la page, avec `source_page_id`.
- [x] Réimprimer la même version n'ajoute pas de version ; imprimer la v2 de la page ajoute la version 2 au même document.
- [x] Deux constructions du même `.docx` (même nom déposé) donnent un document en v1 puis v2 ; un `.xlsx` est un autre document.
- [x] Un échec de rangement ne fait pas échouer l'outil.
- [x] L'API liste, donne les versions, sert le fichier (inline / attachment) et supprime.
- [x] Isolation : un autre compte reçoit 404 sur toutes les routes ; un document d'un autre sujet du même compte → 404.
- [x] Supprimer le sujet efface objets et lignes.
- [x] Au-delà de 20 versions, la plus ancienne disparaît.

## Plan de test
- **Unitaires** `GeneratedDocumentServiceTest` : version PDF = version de page, idempotence, office N+1, bornes (taille, 20 versions), titre.
- **Unitaires** `OfficeToolExecutorTest` : rangement appelé après dépôt, absent si dépôt en échec, échec de rangement non bloquant.
- **Intégration** `GeneratedDocumentApiIntegrationTest` (SpringBootTest + MockMvc) : liste/versions/fichier/suppression, isolation inter-comptes et inter-sujets, purge à la suppression du sujet.

## Tables / endpoints / composants impactés
- Tables : `generated_documents`, `generated_document_versions` (migration `281-01-generated-documents.xml`).
- Endpoints : 4 routes ci-dessus (nouvelles).
- Composants : `AtelierChatService.applyPagePdf` / `applyOfficeBuild` (suffixe du résultat), `OfficeToolExecutor` (mutateur), `WorkspaceService.delete` (préfixe).

## Préoccupations transversales
- Auth / Principal : non (routes nouvelles sous le même patron que `ProofCaptureController`).
- Contexte tenant : non (aucune nouvelle résolution ; `user_id` du tour et `requireOwned`).
- Plans / limites : non.
- Navigation / routing : non (backend).

## Périmètre — hors scope
- Écran (SF-281-02). Présentations (F-280). Aperçu Office. Rangement rétroactif. Quota par compte.
