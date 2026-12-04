# Cadrage — F-280 « Les présentations ont des versions, et la dernière s'affiche »

## Origine

- **BUG `bb2b1f66`** (03/12) : la présentation `4dcc5b1f…` republiée trois fois avec `presentation_publish` (même
  `presentation_id`, nouveau `.pptx`, nouveaux PNG, puis sous de nouveaux noms de fichiers) : l'application montre
  toujours une version antérieure.
- **ÉVOLUTION `70c1f264`** (+ complément `75410973`, 04/12) : versionner les présentations comme les pages HTML.
  Republier avec `presentation_id` crée la version N+1 (aperçu slide par slide + `.pptx`) ; la dernière s'affiche par
  défaut avec son numéro ; les versions 1..N-1 restent consultables et téléchargeables.
- Le volet **PDF** du complément est traité par **F-281** (espace Documents), pas ici.

## Cause réelle du bug (données prod en lecture seule)

Chronologie (`runner_audit`, UTC ; slide 2 = la slide modifiée) :

| Heure | Geste | Octets slide 2 | Titre slide 2 |
|-------|-------|---------------|---------------|
| 10:23:02 | publication 1 | 146 009 | « Sécurité infrastructure : revue mensuelle » |
| 10:27:22 | publication 2 (même id) | 146 441 | « · Infrastructure » / « Security engineering » |
| 10:32:16 | publication 3 (même id) | 146 009 | « Sécurité infrastructure » (retour) |
| 10:36:41 | capture de l'utilisateur | — | **montre la version 2** |
| 10:37:56 | publication 4, fichiers renommés `-v4` | 146 009 | « Sécurité infrastructure » |

- **Côté serveur, tout est juste** : la ligne `presentations` est mise à jour (10:37:56), `attachSlides` efface puis
  réécrit `slides/0002.png`, et le dernier PNG reçu est bien celui de la version 3.
- **Côté navigateur, l'image servie est périmée** : la visionneuse lit chaque slide à une adresse **sans version**
  (`/api/presentations/{id}/slides/{n}`) que le serveur marque `Cache-Control: private, max-age=3600`. Le navigateur
  garde donc **une heure** la première image lue et ne redemande rien au serveur. L'utilisateur a ouvert l'aperçu
  entre 10:27 et 10:32 (version 2) ; à 10:36 il voit **exactement la version 2**, ce qui exclut toute autre cause
  (un mauvais rendu côté poste aurait donné la version 1 ou 3).
- **Renommer les fichiers ne pouvait rien changer** : le nom sur le poste n'apparaît nulle part dans l'adresse servie.
- Le **téléchargement** du `.pptx` (`/api/presentations/{id}/pptx`, même `max-age=3600`) souffre du même défaut.
- Le service worker (PWA F-152) ne met **pas** l'API en cache (`ngsw-config.json` sans `dataGroups`) : hors de cause.

**Falsification sur un autre cas** : la présentation `12864b3a…` (« Monitoring Control-M ») a été republiée trois
fois le 02/12 en 35 minutes (14:31, 14:48, 15:06) — même adresse, même cache d'une heure : le même défaut s'applique
(c'est le souvenir « la version n'était pas mise à jour » du besoin `70c1f264`). Les miniatures Jarvis
(`/jarvis/pieces/…/thumb`) sont en `no-cache` et ne sont pas touchées ; la grande image de la visionneuse Jarvis
passe par l'adresse sans version : touchée.

**Audit du reste du chemin** (causes secondaires) :
1. L'onglet Présentations charge la liste **une fois** (changement de poste/espace) : une visionneuse rouverte depuis
   un onglet resté ouvert garde l'ancien `slideCount` et l'ancienne date — corrigé en relisant la présentation à
   l'ouverture.
2. La republication **écrase** l'ancien rendu : aucune trace de la version précédente (objet de l'évolution).
3. Entre `publish` et `attachSlides` (deux transactions), un lecteur voit un instant une présentation sans aperçu —
   corrigé en publiant le `.pptx` et ses slides d'un seul geste.

## Décisions

- **D1 — Modèle des pages (F-109) réemployé** : table `presentation_versions` (une ligne par version, `user_id`),
  `presentations.current_version`, objets sous `presentations/{u}/{p}/v{N}/…`. Une version est **immuable** une fois
  visible.
- **D2 — Adresses versionnées** : `…/slides/{n}?version=N` et `…/pptx?version=N` sont immuables (cache privé
  d'un jour sans risque) ; sans `version`, la version courante est servie en `no-cache` (revalidée à chaque lecture).
  L'écran demande **toujours** une version explicite.
- **D3 — Dix versions conservées** (comme les pages), réglable `APP_PRESENTATIONS_MAX_VERSIONS` ; au-delà, la plus
  ancienne est purgée. Décision réversible, tracée.
- **D4 — Les présentations existantes** deviennent leur version 1 (migration, id de version = id de présentation) ;
  leurs objets restent à l'ancienne adresse, relue en repli pour la version 1 seulement (aucune copie S3).
- **D5 — Outil** : `presentation_publish` avec `presentation_id` « crée la version N+1 » (texte de l'outil et du
  guide), le résultat dit le numéro.

## Découpage

| SF | Objet | Estimation |
|----|-------|-----------|
| SF-280-01 | Backend : versions, adresses versionnées, cache, publication atomique, outil | 1 j |
| SF-280-02 | Écran : numéro de version, dernière par défaut, versions précédentes consultables et téléchargeables | 1 j |

## Hors périmètre

- PDF et espace Documents (F-281).
- Comparaison visuelle entre versions, restauration d'une ancienne version comme courante.
- Rendu serveur des slides (toujours produit sur le poste/sandbox, F-129 D1).
