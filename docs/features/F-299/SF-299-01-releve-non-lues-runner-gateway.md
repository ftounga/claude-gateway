# Mini-spec — F-299 / SF-299-01 Relever les conversations Teams non lues (runner + gateway)

## Identifiant
`F-299 / SF-299-01`

## Feature parente
`F-299` — Relever mes conversations Teams non lues en un geste (accessibilité Windows)

## Statut
`in-review`

## Date de création
2026-12-14

## Branche Git
`feat/SF-299-01-relever-non-lues-runner`

---

## Objectif
Lister les conversations Teams non lues du poste sans rien toucher, puis, sur demande, les ouvrir une à une par UI
Automation, relever chacune « depuis la dernière lecture » (F-298) et revenir sur la conversation d'origine — et rendre
une seule collecte regroupée par conversation.

## Comportement attendu

### Cas nominal
1. **Liste** — `GET /api/workspaces/{id}/teams-uia/unread` : la gateway appelle `uia_teams_read` avec
   `{"unread":{"mode":"list"}}` (délai 35 s). Le runner lance `teams-uia-list.ps1` (lecture seule) et classe les
   éléments (Java, `TeamsUiaUnread.classify`) :
   - conversation = nom `[Message non lu ]Conversation instantanée|de groupe|de la réunion …`, hors section
     « Vues rapides » ; type `person` / `group` / `meeting` ; non lue = préfixe « Message non lu » ou mention
     (« Mention arobase », « à la mention ») ; libellé = titre sans type, présence ni marqueurs ; doublons (Favoris /
     Conversations) fusionnés ;
   - canaux non lus (`Teams et canaux … Non lu(e)s … Canal …`) : comptés ; « Voir plus N Conversation avec badge » :
     N comptées comme masquées ;
   - origine = l'élément dont le nom contient le titre court de la fenêtre (F-283).
   Réponse : `{originTitle, originFound, conversations:[{label,type,mention}] (≤ 15), overCap, hidden, channels,
   estimateSeconds}` ; la gateway y ajoute l'annonce « Teams va passer au premier plan pendant ~N s puis reviendra sur
   « X ». Les conversations relevées seront marquées lues dans Teams. » (N = 6 + 9 × nombre, mesuré).
2. **Relevé** — `POST /api/workspaces/{id}/teams-uia/collect?scope=unread` : identifiants connus du sujet (≤ 200,
   `user_id` + `workspace_id`) passés au runner, `{"unread":{"mode":"sweep","knownIds":[…]}}`, délai 240 s. Le runner :
   1. relit la liste, identifie l'origine (introuvable ⇒ refus `origin_unknown`, rien ne bouge) ;
   2. pour chaque non lue (≤ 15, ordre de la liste) tant que le budget (170 s) laisse ≥ 12 s :
      `teams-uia-select.ps1` (`SelectionItemPattern.Select()` par `AutomationId`, à défaut par libellé ; attend le
      changement de titre puis de la liste des messages, ≤ 5 s) → vérification du titre (titre court contenu dans le nom,
      ou son début avant la virgule) → `teams-uia-history.ps1` (portée « dernière lecture », plafond 20, plancher 7 j
      **toujours**, 20 s au plus) → structure F-298 bornée aux 20 plus récents. Un échec (introuvable, bascule non
      vérifiée, lecture en erreur) est **nommé** et on passe à la suivante ;
   3. **`finally`** : resélectionne l'origine et vérifie que le titre de la fenêtre est **identique** à l'avant (une
      seconde tentative si besoin) ; rend `origin.restored`.
   Réponse runner : `{origin:{title, restored}, conversations:[{label,type,mention,ok,error?,title,messages,history}],
   overCap, hidden, channels, budgetSkipped:[libellés], durationMs}`.
3. La gateway enregistre **une collecte** (`PREVIEW`) : titre « Conversations non lues (k) », messages marqués de leur
   conversation (`conversation`), « nouveau » calculé **par conversation** ; sélection = les nouveaux ; bloc =
   un en-tête puis le bloc F-283 de chaque conversation ; **pas de capture** (notice si une image est sélectionnée).
   La réponse porte `unread` : groupes `{title, type, mention, ok, error, count, fromIso, toIso, stopLabel}`, origine,
   `restored`, trace (« Teams est passé au premier plan pendant N s puis est revenu sur « X ». »), et ce qui n'a pas été
   relevé (plafond, masquées, canaux, budget).
4. À l'envoi (`commit`), les identifiants sélectionnés sont retenus **sous la clé de leur conversation**.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Runner sans `teams-uia-unread` | « Mettez à jour le runner de ce poste pour relever les conversations non lues. » | 409 |
| Sujet sans poste / poste hors ligne / Teams fermé | messages F-283 inchangés | 409 |
| Origine introuvable dans la liste (Calendrier, canal…) | `origin_unknown` « Ouvrez une conversation dans Teams (pas un canal ni le calendrier) puis relancez : c'est là que Teams reviendra. » ; rien n'est sélectionné | 409 |
| Un relevé déjà en cours sur ce poste | `busy` « Un relevé des conversations non lues est déjà en cours sur ce poste. » (garde gateway + verrou runner sans attente) | 409 |
| Une conversation échoue (introuvable, bascule non vérifiée, lecture) | nommée dans le groupe (`ok=false`, `error`), les suivantes continuent | 200 |
| Budget atteint | conversations restantes nommées « non relevées » | 200 |
| Retour à l'origine non vérifié | `restored=false`, trace en avertissement « rouvrez « X » dans Teams » | 200 |
| Aucune non lue au moment du relevé | collecte vide, groupes vides, aucune sélection faite | 200 |
| Sujet d'autrui | 404 | 404 |

## Critères d'acceptation
- [ ] La liste ne sélectionne rien (script sans `Select`, `Invoke`, `SetValue`, `SendKeys`, `SetForegroundWindow` —
      test sur la ressource) et classe correctement les noms mesurés (test sur les 69 noms réels anonymisés).
- [ ] Seules les conversations non lues sont ouvertes ; jamais un canal ; ≤ 15 ; budget 170 s respecté.
- [ ] Chaque bascule est vérifiée par le titre ; un échec est nommé et n'arrête pas les suivantes.
- [ ] Le retour à l'origine est tenté dans un `finally` même sur exception, et vérifié par le titre exact.
- [ ] Le script de sélection n'utilise ni `Invoke`, ni `SetValue`, ni `SendKeys`, ni `SetFocus` (test sur la ressource).
- [ ] Une seule exécution à la fois (runner et gateway).
- [ ] La collecte est regroupée par conversation ; « nouveau » et mémoire « déjà envoyé » par conversation.
- [ ] Isolation : identifiants connus, collecte et mémoire sous `user_id` + `workspace_id`.

## Périmètre

### Hors scope (explicite)
- Écran (entrée de menu, annonce, progression, résultat) : SF-299-02.
- Canaux, non lues masquées derrière « Voir plus » : comptées, jamais ouvertes (D4 du cadrage).
- Écrire dans Teams : mesure seule (partie 2 du cadrage), aucun code.
- Raccourci clavier et outil de l'agent : inchangés.
- Teams en anglais : les libellés reconnus sont ceux mesurés (français).

## Contraintes de validation
| Champ | Obligatoire | Valeurs | Normalisation |
|---|---|---|---|
| `scope` | Non | + `unread` | minuscules |
| plafonds | — | 15 conversations ; 20 messages / conversation ; plancher 7 j ; 20 s de défilement / conversation ; budget 170 s ; 300 messages stockés | constantes |
| `knownIds` | Non | ≤ 200, chiffres | filtrés (F-298) |

## Technique

### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---|---|---|---|
| GET | `/api/workspaces/{id}/teams-uia/unread` | Oui | accès Atelier |
| POST | `/api/workspaces/{id}/teams-uia/collect?scope=unread` | Oui | accès Atelier |

### Tables impactées
| Table | Opération | Notes |
|---|---|---|
| `teams_uia_sent_messages` | SELECT / INSERT | identifiants connus du sujet ; à l'envoi, clé = conversation de chaque message |
| `teams_uia_collections` | INSERT | une collecte ; `messages_json` porte `conversation` par message (champ JSON ajouté, nullable) |

### Migration Liquibase
- [x] Non applicable (champ ajouté dans le JSON stocké).

### Runner
- `teams-uia-list.ps1`, `teams-uia-select.ps1` (nouveaux) ; `teams-uia-history.ps1` : paramètre `floorAlways`.
- `TeamsUiaUnread` (classement, vérification de bascule, orchestration avec plafonds, budget et retour) ;
  `TeamsUiaTools` : entrée `unread`, capacité `teams-uia-unread`, verrou sans attente pour le relevé.

## Plan de test

### Tests unitaires
- [ ] `TeamsUiaUnreadTest` — classement des noms réels (types, non lu, mention, canaux comptés, « Voir plus », Vues
      rapides ignorées, doublons) ; libellé ; origine ; vérification de bascule (titre contenu, groupe à virgule, titre
      inchangé refusé).
- [ ] `TeamsUiaUnreadTest` — relevé simulé : seules les non lues ouvertes, ordre, plafond 15 ; un échec n'arrête pas ;
      budget ; retour fait dans le `finally` même si une lecture lève ; retour non vérifié ⇒ `restored=false` ; origine
      introuvable ⇒ aucune sélection.
- [ ] `TeamsUiaToolsTest` — ressources liste / sélection : aucun `Invoke`, `SetValue`, `SendKeys`, `SetFocus`,
      `SetForegroundWindow` ; liste sans `Select(` ; capacité annoncée ; relevé concurrent refusé.
- [ ] `TeamsUiaServiceTest` — sans capacité : 409 « mettre à jour » ; garde « déjà en cours » ; délai 240 s.
- [ ] `TeamsUiaCollectServiceTest` — collecte regroupée ; « nouveau » par conversation ; pas de capture ; `commit`
      retient sous la clé de chaque conversation ; identifiants connus du sujet seulement.

### Tests d'intégration
- [ ] `GET …/teams-uia/unread` → 200 ; `POST …/collect?scope=unread` → 200 regroupé ; sujet d'autrui → 404.

### Isolation workspace
- [x] Applicable — identifiants connus et mémoire sous `user_id` + `workspace_id` (test de service).

## Dépendances
- F-283, F-285, F-298 : done.

## Préoccupations transversales
- Auth / Principal : non. Contexte tenant : non (filtres `user_id` existants). Plans / limites : non.
  Navigation / routing : non.

## Notes et décisions
- Mesures réelles et décisions D1-D10 : `CADRAGE-F-299-relever-conversations-non-lues.md`.
- Le runner change : les postes devront être mis à jour (capacité `teams-uia-unread`).
