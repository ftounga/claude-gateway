# Mini-spec — F-299 / SF-299-03 « Toutes mes conversations non lues » réservé au terminal central

## Identifiant
`F-299 / SF-299-03`

## Feature parente
`F-299` — Relever mes conversations Teams non lues en un geste (accessibilité Windows)

## Statut
`in-progress`

## Date de création
2026-12-14

## Branche Git
`feat/SF-299-03-non-lues-terminal-central`

---

## Objectif
L'entrée « Toutes mes conversations non lues » n'existe que dans le **terminal central du poste** (vue globale) ; dans
un terminal de sujet, seules les 4 portées de la conversation ouverte (F-298) restent, et la gateway refuse un relevé
des non lues venu d'un sujet.

## Règle retenue : qu'est-ce que le « terminal central » ?
- **Le terminal central = la ligne `workspaces` dont `host_terminal = true`** (F-74 / SF-74-01, « Terminal du poste »),
  rattachée à un poste (`host_id` non nul). C'est la marque que le code utilise déjà partout pour la vue globale du
  poste (outils de sujets `SubjectToolCatalog`, gouvernance du poste, recall à portée poste, synthèse du poste).
- **Ni le nom** (« Terminal du poste », renommable en théorie et fragile), **ni le terminal Teams** (`teams_terminal`,
  F-89 : un terminal de conversation, pas la vue globale), **ni le sujet de relevé** (F-247) ne comptent.
- Mesure en prod (lecture seule, poste EDENRED `82cc700e…`, 2026-12-14) : 18 lignes ; **une seule** à
  `host_terminal = t` — « Terminal du poste » ; les 17 sujets (EDENRED, reporting-securite, waf, vulnman…) à `f` ;
  aucune à `teams_terminal = t`. La règle désigne donc exactement la bonne ligne.

## Comportement attendu

### Cas nominal
1. Terminal du poste ouvert : le menu ▾ du bouton 💬 montre les 4 portées F-298 **et** « Toutes mes conversations non
   lues » (inchangé).
2. Terminal d'un sujet : le menu ▾ montre **seulement** les 4 portées F-298 ; l'entrée « non lues » est absente du DOM.
3. Gateway : `GET …/teams-uia/unread` et `POST …/collect?scope=unread` vérifient `host_terminal` **avant** tout appel
   au runner.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| `GET …/teams-uia/unread` depuis un sujet | `unread_central_only` « Le relevé de toutes les conversations non lues se lance depuis le terminal du poste, qui donne la vue globale. Ici, le bouton Teams lit la conversation ouverte. » ; runner non appelé | 409 |
| `POST …/collect?scope=unread` depuis un sujet | même refus ; rien enregistré, runner non appelé | 409 |
| Autres portées (`last_read`, `screen`, `today`, `last50`) depuis un sujet | inchangées | 200 |
| Sujet d'autrui | 404 (inchangé, `requireOwned` d'abord) | 404 |
| Terminal du poste sans poste / hors ligne | messages F-283 inchangés | 409 |

## Critères d'acceptation
- [ ] L'entrée « Toutes mes conversations non lues » n'est rendue que si le terminal ouvert est le terminal du poste.
- [ ] Les 4 portées F-298 et le clic simple restent présents dans un sujet.
- [ ] Liste et relevé des non lues depuis un sujet ⇒ 409 `unread_central_only`, sans appel au runner ni écriture.
- [ ] Depuis le terminal du poste, liste et relevé fonctionnent comme en SF-299-02.
- [ ] L'ordre des contrôles préserve l'isolation : propriété (`user_id`) d'abord (404), puis la règle du central.

## Périmètre

### Hors scope (explicite)
- Le runner : inchangé.
- Le raccourci clavier (F-285) : il ne relève jamais les non lues, inchangé.
- La ventilation des conversations relevées vers les sujets : F-300.

## Contraintes de validation
| Champ | Obligatoire | Valeurs | Normalisation |
|---|---|---|---|
| `scope=unread` | — | accepté seulement sur un `host_terminal` | — |

## Technique

### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---|---|---|---|
| GET | `/api/workspaces/{id}/teams-uia/unread` | Oui | accès Atelier + terminal du poste |
| POST | `/api/workspaces/{id}/teams-uia/collect?scope=unread` | Oui | accès Atelier + terminal du poste |

### Tables impactées
Aucune (lecture de `workspaces.host_terminal`, déjà chargé par `requireOwned`).

### Migration Liquibase
- [x] Non applicable

### Composants
- Backend : `TeamsUiaCollectService.unreadList` / `collectUnread` — garde `requireCentral`.
- Angular : `AtelierComponent.activeIsHostTerminal` → entrée `[teamsUnreadAllowed]` d'`AtelierTerminalComponent` ;
  l'entrée du menu est sous `@if (teamsUnreadAllowed)`.

## Plan de test

### Tests unitaires
- [ ] `TeamsUiaCollectServiceTest` — sujet (non `host_terminal`) : `unreadList` et `collect(…, unread)` ⇒
      `TeamsUiaException` `unread_central_only`, runner jamais appelé, rien enregistré ; terminal du poste : passe.
- [ ] `atelier-terminal.component.spec` — entrée absente par défaut (sujet) ; présente avec `teamsUnreadAllowed`.

### Tests d'intégration
- [ ] `TeamsUiaCollectApiIntegrationTest` — `GET …/unread` et `POST …/collect?scope=unread` sur un sujet ⇒ 409
      `unread_central_only` ; sur le terminal du poste ⇒ 200 (cas existants adaptés).

### Isolation workspace
- [x] Applicable — `requireOwned(userId, workspaceId)` reste le premier contrôle : un sujet d'autrui donne 404, jamais
      l'information « ce n'est pas un terminal du poste ».

## Dépendances
- SF-299-01, SF-299-02 : done.

## Préoccupations transversales
- Navigation / routing : non (aucune route). Auth / Principal : non. Contexte tenant : non (aucun nouveau moyen de
  résoudre le tenant). Plans / limites : non.

## Notes et décisions
- Défense en profondeur : l'écran masque, la gateway refuse ; le code 409 suit la convention des refus Teams
  (`TeamsUiaException`).
