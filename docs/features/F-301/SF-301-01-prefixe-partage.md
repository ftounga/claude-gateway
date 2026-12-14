# Mini-spec F-301 / SF-301-01 : un préfixe de consigne partagé entre les terminaux d'un poste

## Identifiant
`F-301 / SF-301-01`. Feature parente : `F-301` (un suivi du jour économe, sans perte de justesse).

## Statut
`in-review`

## Date de création
2026-12-14

## Branche Git
`feat/SF-301-01-prefixe-partage`

---

## Objectif
Faire en sorte que la partie commune de la consigne système soit relue du cache d'un sujet à l'autre, au lieu d'être réécrite à chaque passage. Le contenu envoyé au modèle ne change pas.

## Constat (cadrage § 2)
La consigne est envoyée en un seul bloc et commence par le bloc « Environnement ». Ce bloc porte le répertoire de travail et l'état git du sujet. Chaque terminal a donc une consigne différente dès les premiers caractères, et chaque passage réécrit toute la consigne (~47 000 tokens avec le message), à 8 $/M.

---

## Comportement attendu

### Cas nominal
1. **Construction de la consigne** (`AtelierChatService.buildPrompt`). Le bloc « Environnement » est déplacé, rien d'autre ne bouge :
   - il quitte sa place, juste après l'amorce de rôle ;
   - il se place **après** les parties communes : rôle, doctrines, choix et guides des outils, sommaire de la carte du poste ;
   - il se place **avant** les sources du client : `CLAUDE.md`, règles de compte, du poste, du sujet, paquet de gouvernance et primauté des outils.
2. `PromptBuild` porte en plus `sharedPrefixChars`, la longueur de la partie commune.
3. **Envoi.** Le tour principal passe cette longueur à `AgentTurnRequest.systemCacheSplit`. `AnthropicAgentProvider` envoie alors `system` en **deux blocs** de texte, avec un repère de cache (TTL 1 h) chacun :
   - `[0, split)`, la partie commune ;
   - `[split, fin)`, la partie propre au terminal.

   La concaténation des deux blocs est la consigne, au caractère près.
4. **Repères de cache.** Quand la consigne est en deux blocs, la **fin des outils ne porte plus de repère**. Le repère de la partie commune la couvre, puisque les outils la précèdent. Le total reste à 4 repères au plus (outils/système ×2, intermédiaire, dernier message), la limite du fournisseur.
5. **Bedrock** reçoit le même corps. L'adaptateur ne déplace un repère d'outil que s'il en existe un.
6. **Coupe-circuit** : `APP_ATELIER_SHARED_SYSTEM_PREFIX=false` (`app.atelier.shared-system-prefix`, défaut `true`) donne `split = 0`, c'est-à-dire un bloc unique et le repère des outils, comme avant. Le déplacement du bloc « Environnement » reste en place.

### Cas limites et d'erreur
| Situation | Comportement |
|---|---|
| `split` ≤ 0, ou ≥ la longueur de la consigne | un seul bloc, comme avant |
| Consigne coupée à `SYSTEM_MAX_CHARS` avant la fin de la partie commune | un seul bloc |
| Appels autres que le tour principal (synthèse, compaction, exploration, Jarvis) | `split = 0`, inchangés |
| Consigne vide | aucun bloc `system`, comme avant |

---

## Critères d'acceptation
- [x] **Même contenu.** Sur un terminal de sujet, la consigne d'après a la même longueur que celle d'avant. Elle est égale à celle d'avant une fois le paragraphe « Environnement » remis après l'amorce de rôle. Le message envoyé est inchangé.
- [x] Deux sujets du même poste, avec des répertoires, des états git, des `CLAUDE.md` et des règles de sujet différents, ont une partie commune identique à l'octet.
- [x] Le corps envoyé porte 2 blocs `system` avec un repère chacun, le dernier outil n'en porte pas, et le total des repères est ≤ 4.
- [x] Sans `split`, et avec le coupe-circuit à `false` : un seul bloc `system` et un repère sur le dernier outil, comme avant.
- [x] Aucun outil, aucune doctrine, aucune source retirés ; modèle, effort et raisonnement inchangés.

## Contraintes de validation
- `split` est une longueur en caractères, sur la consigne après la coupe `SYSTEM_MAX_CHARS`.
- 4 repères de cache au plus par requête (limite du fournisseur).

## Plan de test
- `AtelierChatServiceSharedPrefixTest` (nouveau) :
  - partie commune identique entre deux sujets ;
  - contenu identique à l'ancien ordre, à la longueur près ;
  - split transmis au fournisseur ;
  - coupe-circuit à `false` ;
  - taille de la partie commune imprimée (mesure).
- `AnthropicAgentProviderTest` (+3) : deux blocs et repères ; un bloc sans split ; split hors bornes.
- Non-régression :
  - `AtelierChatServiceSystemPromptTest`, dont l'ordre des sections, ajusté : l'environnement suit désormais la section outils ;
  - `AtelierEnvironmentBlockTest` ;
  - `AtelierChatServiceHostKnowledgeTest` ;
  - `AtelierChatServiceSkillInvocationTest` ;
  - `BedrockRequestAdapterTest`.
- Isolation : sans objet. Aucune donnée lue en plus ; la consigne reste celle du terminal possédé (`user_id`).

## Preuve de non-perte (mesurée le 2026-12-14)
La consigne et le message d'un tour de deux terminaux de sujet du même poste ont été comparés, avant et après, sur le
même montage de test. Le code d'avant est celui du commit de base de la branche.

| Sujet | Longueur avant | Longueur après | Avant = après, l'environnement remis après le rôle | Message identique |
|---|---|---|---|---|
| alarm4tech | 21 774 | 21 774 | oui, à l'octet | oui |
| vulnman | 21 762 | 21 762 | oui, à l'octet | oui |

Sur ce montage, la partie commune fait 20 857 caractères et la partie propre au terminal 917. En prod, la partie
commune porte en plus les guides des outils ouverts et le sommaire de la carte du poste. La partie propre porte en plus
les règles du poste (19 410 car.), celles du sujet (5 à 6 k car.) et le paquet de gouvernance.

Estimation en prod : partie commune ≈ 30 k tokens, partie propre ≈ 8 à 10 k tokens. À partir du 2e passage, chaque
passage relit ces ≈ 30 k tokens au lieu de les réécrire, soit ≈ 0,23 $ de moins par passage. La mesure se fera après
déploiement, avec `docs/ops/F-301-cout-par-suivi.md` § 2.

## Impact
- **Composants** :
  - `AtelierChatService` (`buildPrompt`, `PromptBuild`, requête du tour principal, coupe-circuit) ;
  - `AgentTurnRequest` (`systemCacheSplit`) ;
  - `AnthropicAgentProvider` (blocs système, repère des outils) ;
  - `application.yml`.
- **Tables, endpoints, runner, frontend** : non modifiés.

## Préoccupations transversales
Aucune cochée : ni auth, ni tenant, ni plans/limites, ni navigation.

## Risques
- La 1re écriture d'une partie commune coûte un peu plus qu'avant : un repère de plus, donc deux écritures au lieu d'une, mais du même volume total.
- Un seul changement d'ordre, celui du paragraphe « Environnement ». Le texte est le même ; Claude Code place aussi son `<env>` en fin de consigne.
- Bedrock ne rend pas le diagnostic de cache. Le gain se lit sur `first_pass_cache_write` (`docs/ops/F-301-cout-par-suivi.md` § 2).

## Hors périmètre
- Sauter des sujets inchangés (levier A) et collecte préalable (levier C) : abandonnés par le PO.
- Retirer des outils ou des guides (levier D).
