# Cadrage F-281 — L'espace Documents du sujet : PDF, Word, Excel générés, avec leur version

- **Origine** : besoin `b446a3c4` (EVOLUTION, 04/12/2026, sujet secrets-azure-devops, poste EDENRED) + **volet PDF** du
  besoin `70c1f264` et de son complément `75410973` (versionnement des livrables). Le volet **présentations** de ces
  besoins est traité par **F-280** (autre agent) : F-281 n'y touche pas.
- **Mots du PO** : « les PDF, j'ai pas l'impression qu'il y en a un endroit où on affiche les PDF. Il faudra aussi
  mettre un espace document où on affiche les PDF qu'on a générés. » ; « un PDF imprimé à partir d'une page porte le
  numéro de version de la page dont il vient, et les PDF successifs d'un même document restent rattachés à lui ».
- **Critère de fin du besoin** : un PDF imprimé il y a plusieurs jours se retrouve **en deux clics depuis le sujet**,
  avec **sa version et sa page d'origine**.
- **Décisions prises par défaut** (le PO veut qu'on tranche seul) : voir §3.

## 1. Ce qui existe déjà (vérifié dans le code le 04/12)

| Brique | Ce qu'elle fait | Pourquoi elle ne suffit pas |
|---|---|---|
| F-184 `page_pdf` (`PageToolExecutor.pdf`, `PagePdfService`) | Imprime une version d'une page ; bloc « PDF prêt » dans le fil ; `GET /pages/{id}/pdf?version=`. | Le PDF n'est **pas persisté** : cache mémoire de 10 min (`PagePdfCache`), aucune ligne en base. Passé ce délai, seul le bloc du fil permet de réimprimer, et il faut remonter le fil. |
| F-129 `build_document` / `build_spreadsheet` (`OfficeToolExecutor`) | La gateway construit le .docx / .xlsx et le **dépose dans le projet** (poste ou hébergé). | Rien n'est gardé côté gateway : aucune liste, aucune version, aucun téléchargement depuis l'application. |
| F-213 galerie Vidéos (`videos`, `video_versions`, `VideoStore`, écran `/atelier/:id/videos`, bouton *Vidéos* du terminal) | Un objet versionné par sujet, octets en S3, écran dans un nouvel onglet. | Modèle à suivre (version, date, télécharger) ; spécifique au média vidéo (tickets, plages, séries, coûts). |
| F-212 captures de preuve (`proof_captures`, `preuves/{user}/{ws}/`) | Ligne + objet par sujet, purge par cascade `workspace_id` + préfixe effacé par `WorkspaceService.delete`. | **Patron de stockage et de purge réutilisé** tel quel. |

**Conclusion** : il manque **la persistance** (une ligne + l'objet, par version) au moment où la gateway tient déjà les
octets (impression du PDF, construction Office), puis **un écran**. Aucun runner à mettre à jour, aucun nouvel outil
de l'agent, aucun appel fournisseur.

## 2. Ce que l'utilisateur verra

Dans la barre du terminal, à côté de *Vidéos* : **Documents** (nouvel onglet `/atelier/:id/documents`, comme les
vidéos — le tour vit dans le flux du terminal). L'écran liste les documents du sujet, le plus récent d'abord :

- **type** (PDF / Word / Excel), **titre**, **origine** (PDF : « Page « titre » » cliquable vers `/pages/:id` ;
  Office : « Déposé dans le projet : chemin »), **version** (« v3 », la dernière par défaut), **date** ;
- **Aperçu** (PDF : ouvert dans un nouvel onglet par le lecteur du navigateur ; Word/Excel : pas d'aperçu, le
  navigateur ne sait pas les afficher) et **Télécharger** ;
- **Versions** : les versions antérieures, rouvrables et téléchargeables ;
- **Supprimer** (confirmation `MatDialog`).

Deux clics depuis le sujet : *Documents* → *Télécharger* (ou *Aperçu*).

## 3. Décisions par défaut (réversibles, tracées)

| # | Décision | Pourquoi |
|---|---|---|
| D1 | **Un PDF = un document par (sujet, page d'origine)** ; **sa version = la version de la page imprimée** (page v3 → PDF v3). Réimprimer une version déjà rangée ne crée rien. | C'est littéralement le besoin (« porte le numéro de version de la page dont il vient », « les PDF successifs d'un même document restent rattachés à lui »). |
| D2 | **Un Word/Excel = un document par (sujet, type, nom de fichier déposé)** ; chaque construction = version N+1. | Reconstruire `compte-rendu.docx` remplace le fichier dans le projet : c'est une nouvelle version du même document. |
| D3 | **Les octets sont gardés** (stockage objet, `documents/{user}/{ws}/{docId}/v{n}.{ext}`), pas seulement une référence. | Réimprimer plus tard dépend du moteur de rendu et des ressources externes ; le fichier Office n'existe que sur le poste. Ce qui a été livré doit être ce qui se retélécharge. |
| D4 | **Rangement best-effort** : un échec de rangement n'échoue jamais l'outil (le PDF / le fichier est livré comme avant) ; un fichier > 30 Mo n'est pas rangé. **20 versions** au plus par document (la plus ancienne s'efface). | L'outil a déjà rendu son service ; borner le stockage sans quota nouveau. |
| D5 | Seuls les PDF imprimés **par l'agent** (`page_pdf`) sont rangés ; le téléchargement manuel depuis la bibliothèque de pages n'a pas de sujet et reste tel quel. | Le besoin parle des PDF « générés » dans le sujet. |
| D6 | Purge : lignes en cascade sur `workspace_id` (et compte) ; objets effacés par `WorkspaceService.delete` (préfixe), comme F-212. | Patron existant, couvre aussi la suppression du compte (qui passe par chaque sujet). |
| D7 | Le résultat de l'outil dit à l'agent « rangé dans l'espace Documents du sujet (vN) » pour qu'il puisse l'indiquer. | Sinon l'utilisateur ne sait pas où le retrouver. |

## 4. Découpage

| SF | Contenu | Estimation |
|---|---|---|
| **SF-281-01** | Backend : migration `281-01` (`generated_documents`, `generated_document_versions`), `GeneratedDocumentService` (rangement PDF / Office, versions, purge), branchement dans `applyPagePdf` et `OfficeToolExecutor`, API `GET /workspaces/{id}/documents`, `…/{docId}/versions`, `…/{docId}/versions/{n}/file`, `DELETE …/{docId}`. | 1,5 j |
| **SF-281-02** | Front : écran `/atelier/:id/documents` (table, versions, aperçu PDF, télécharger, supprimer), bouton *Documents* dans la barre et le menu du terminal. | 1 j |

## 5. Hors périmètre

- Les **présentations** (.pptx) et leur versionnement : F-280.
- Aperçu des .docx/.xlsx (conversion en PDF/HTML) ; vignette de première page des PDF.
- Les fichiers Office construits par le poste lui-même (python-docx), ou déposés à la main : la gateway ne les voit pas.
- Rangement rétroactif des PDF imprimés avant F-281 (ils n'ont jamais été gardés).
- Quota de stockage par compte (bornes D4 seulement).
