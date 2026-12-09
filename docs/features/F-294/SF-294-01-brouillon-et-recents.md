# Mini-spec — F-294 / SF-294-01 Brouillon par sujet et mémoire des récents

## Identifiant
`F-294 / SF-294-01`

## Feature parente
`F-294` — Basculer d'un sujet à l'autre sans quitter le terminal (cadrage `CADRAGE-F-294-basculer-entre-sujets.md`)

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-294-01-brouillon-recents`

---

## Objectif
Chaque sujet garde son propre brouillon de saisie, et l'écran retient, par compte, l'ordre dans lequel on a ouvert
ses sujets et l'instant du dernier passage — la base du sélecteur de SF-294-02.

## Comportement attendu

### Cas nominal
1. Je tape « vérifie les logs » dans le sujet A, je bascule vers B (fil des tâches, « précédent », lien, sélecteur) :
   la saisie de B montre **le brouillon de B** (vide s'il n'en a pas), jamais celui de A.
2. Je reviens sur A : « vérifie les logs » est de retour dans la saisie.
3. Les brouillons survivent à un rechargement de l'onglet (stockage de session de l'onglet), pas à la fermeture
   de l'onglet ; un brouillon vidé (envoi, effacement) est retiré.
4. Chaque ouverture d'un sujet l'inscrit en tête des **récents** (ordre d'usage, au plus 12), avec l'instant du
   passage ; quitter un sujet met à jour son instant de dernier passage (base de l'indicateur « Nouveau »).
5. Les récents sont lus **filtrés par la liste des sujets servie par le serveur** : un sujet supprimé, fusionné ou
   d'un autre compte n'apparaît jamais.
6. Un dépôt de phrase à l'ouverture (passation F-179, brouillon Radar, action rapide) garde la priorité sur le
   brouillon mémorisé, comme aujourd'hui.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Stockage indisponible (navigation privée, quota) | Rien ne casse : brouillons en mémoire seulement, récents vides | — |
| Contenu de stockage illisible / altéré | Ignoré et remplacé ; jamais d'exception | — |
| Pas de jeton / jeton illisible | Aucune lecture ni écriture (pas de clé de compte) | — |
| Sujet de la mémoire absent de la liste serveur | Écarté des récents | — |

## Critères d'acceptation
- [ ] Basculer de A vers B n'emporte pas le brouillon de A ; revenir sur A le rend.
- [ ] Les récents sont ordonnés du plus récemment ouvert au plus ancien, sans doublon, bornés à 12.
- [ ] Les clés de stockage portent l'identifiant du compte (`sub` du JWT) : le compte B ne lit jamais les récents
      ni les brouillons du compte A sur le même navigateur.
- [ ] Les récents sont filtrés par la liste serveur (sujet inconnu écarté).
- [ ] Une passation / un brouillon Radar déposé à l'ouverture n'est pas écrasé par la restauration.
- [ ] Un tour en cours sur A n'est pas interrompu par la bascule (comportement F-198 inchangé, test de non-régression).

## Périmètre — Hors scope
- Le sélecteur, le raccourci clavier et les indicateurs (SF-294-02).
- La position de défilement : le terminal se pose sur le dernier message à l'entrée (comportement établi, voulu).
- Synchronisation des récents entre appareils (la mémoire est par appareil ; pas de table).

## Contraintes de validation
| Champ | Obligatoire | Longueur max | Format | Normalisation |
|-------|-------------|-------------|--------|---------------|
| brouillon | Non | 20 000 caractères stockés | texte | vide ⇒ clé retirée |
| récents | — | 12 entrées | `{id, at}` | doublon retiré, plus récent en tête |

## Technique
### Endpoints
Aucun (frontend seul).
### Tables impactées
Aucune. Migration Liquibase : non applicable.
### Composants Angular
- `RecentSubjectsService` (nouveau, `core/services`) — récents par compte (localStorage `cg.subjects.recent.<sub>`),
  brouillons par sujet (sessionStorage `cg.subjects.draft.<sub>.<id>`).
- `AuthService` — `userId` (claim `sub`, affichage/clé seulement).
- `AtelierComponent.selectWorkspace` — range le brouillon du sujet quitté, rend celui du sujet ouvert, inscrit la visite.

### Préoccupation transversale : Navigation / routing — cochée
Aucune route ni garde modifiée. Composants vérifiés : `app.routes.ts` (`atelier/:id` sous `authGuard`), garde mode
privé F-289 (serveur, indépendante des routes), `AtelierComponent.followRouteWorkspace` / `openHandoff`,
`TerminalFilComponent.goTo`. Tenant : aucun nouveau moyen de résoudre `user_id` côté serveur ; la clé locale n'est
qu'un cloisonnement d'affichage, l'accès réel reste filtré par le serveur.

## Plan de test
### Unitaires (`recent-subjects.service.spec.ts`)
- [ ] visite : ordre MRU, sans doublon, borne 12 ; `lastSeen`
- [ ] filtrage par liste serveur
- [ ] isolation par compte (deux `sub` différents)
- [ ] brouillons : sauvegarde, restitution, vidage, stockage indisponible / JSON altéré
### Intégration (composant, `atelier.component.spec.ts`)
- [ ] A → B → A : brouillon par sujet
- [ ] passation à l'ouverture non écrasée
- [ ] tour en cours non interrompu (aucun appel d'interruption, reattach sur retour)
### Isolation
- [ ] Applicable — récents et brouillons cloisonnés par `sub` ; liste serveur déjà filtrée par `user_id`.

## Dépendances
Aucune SF bloquante. Questions ouvertes : aucune.

## Notes et décisions
- sessionStorage pour les brouillons (texte potentiellement sensible, poste partagé) ; localStorage pour l'ordre
  des récents (des identifiants seulement).
