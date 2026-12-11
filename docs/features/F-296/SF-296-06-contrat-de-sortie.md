# Mini-spec — F-296 / SF-296-06 — Le contrat de sortie, vérifié par la gateway

## Identifiant
`F-296 / SF-296-06` — feature parente `F-296`

## Statut
`done`

## Date de création
2026-12-11

## Branche Git
`feat/SF-296-06-contrat-de-sortie`

---

## Objectif
Quand un skill déclare ce que sa réponse doit contenir, la gateway le **vérifie mécaniquement** en fin de tour,
relance une fois avec la liste des écarts, puis marque la réponse **INCOMPLET** si l'écart persiste.

## Constat (audit C1, 5/10 des manqués)
Les scripts du poste produisaient la liste (5 messages, AA4, relance due) et la réponse disait « aucun ». Un
contrôle écrit sur le poste que l'agent peut ne pas lancer (`controle_suivi.py`) ne suffit pas : c'est la sortie
du tour que la gateway doit contrôler.

---

## Comportement attendu

### Déclaration (en-tête du skill, générique, aucun nom de client dans le code)
```
sortie:
  controle: python3 ~/dev/reporting-securite/notes/registre/controle_suivi.py
  actions: ~/dev/reporting-securite/livrables/{date}/actions-franck.md
  pages: [Vue 360 sécurité]
```
`{date}` = date du jour à Paris (`AAAA-MM-JJ`). `pages` en ligne ou en liste YAML. Sans `sortie:` : aucun
changement.

### Cas nominal
Le contrat s'applique au tour qui a **chargé le skill** (`/nom` ou déclencheur, SF-296-02). Quand le modèle rend
la main d'elle-même (jamais sur un arrêt subi : interruption, plafond, budget), la gateway rassemble les faits :
- **(a)** la commande `controle` lancée sur le poste (racine du poste, 120 s) : code de sortie **0** exigé ;
- **(b)** le fichier `actions` lu sur le poste : une action par ligne (titres `#`, commentaires, séparateurs
  ignorés), catégorie en tête (`message : …`, `relance : …`). Clé = première clé de ticket, sinon le texte après la
  catégorie (60 caractères). Ligne `message` → un bloc ```` ```message ```` de la réponse porte la clé ; autre
  ligne → la clé figure dans la réponse ;
- **(c)** chaque page déclarée a été **publiée pendant le tour** (bloc page de la transcription) ;
- **(d)** une sortie d'outil du tour porte un refus HTTP 401/403 → la réponse dit « non concluant » ;
- **(e)** chaque attente ouverte `qui = MOI` **de ce terminal** qui porte une clé de ticket figure dans la réponse.

Aucun écart → rien ne change. Écart → **relance unique** : la réponse est rejouée au modèle, suivie de
« [Contrôle de sortie de la gateway] … Traite chaque point, puis rends la réponse complète » et de la liste ; un
bloc de contrôle est rangé dans la transcription (visible au rechargement). Après la relance, nouveau contrôle :
écart persistant → bandeau joint à la réponse « **INCOMPLET — contrôle de sortie** : … (N écart(s)) » avec la liste,
et le **prochain passage du même skill dans ce terminal commence par ces écarts** (joints à son message).

### Cas d'erreur
| Situation | Comportement |
|---|---|
| Terminal sans poste | (a)/(b) : KO « ce terminal n'a pas de poste » |
| Commande non lancée (poste hors ligne, bash désactivé) | KO « contrôle … non lancé : motif » |
| Fichier d'actions absent ou illisible | KO « fichier d'actions … illisible » |
| Contrôle en panne inattendue | jamais d'exception : KO nommé ou liste vide |

---

## Critères d'acceptation
- [x] La réponse du 10/12 (« Aucun message à envoyer ») contre le contrat et les actions du jour donne 9 KO
  nommés (contrôle, 2 messages, 2 actions, 2 pages, accès refusé, attente ECS-1838).
- [x] Une réponse conforme n'a aucun KO.
- [x] Un KO déclenche une seule relance ; s'il persiste, le bandeau INCOMPLET est joint et le passage suivant du
  skill commence par la liste ; un passage conforme efface la liste.
- [x] Sans `sortie:`, aucune commande lancée, aucune relance.
- [x] Aucune IA ne juge ; consigne système et liste d'outils inchangées.

## Plan de test
- `OutputContractCheckTest` (6) : en-tête, liste YAML, absence ; réponse du 10/12 (9 KO) ; réponse conforme ;
  commande non lancée / fichier illisible ; textes de relance et de bandeau.
- `OutputContractGateTest` : faits rassemblés (code de sortie, `cat` avec `$HOME`, attentes `MOI` du terminal
  seulement — isolation `user_id + workspace_id`).
- `AtelierChatServiceOutputContractTest` : relance unique puis réponse conforme (pas de bandeau) ; KO persistant →
  bandeau + passage suivant ouvert par les écarts ; skill sans contrat → aucune vérification.

## Impact
- **Composants** : `SkillOutputContract`, `OutputContractCheck`, `OutputContractGate` (nouveaux, paquet
  `atelier.skills`), `AtelierChatService` (porte de fin de tour, bandeau, report au passage suivant).
- **Runner** : non modifié (commande et lecture via `bash` existant). **Tables, endpoints, frontend** : aucun.

## Préoccupations transversales
- Contexte tenant : `OutputContractGate` (attentes par `user_id + workspace_id`, cible runner = poste du
  terminal possédé), `AtelierChatService` (report des écarts clé `user:terminal:skill`).

## Hors périmètre
- Le contenu du skill `suivi-hebdo` : l'en-tête `sortie:` est à poser par `gouvernance_proposer` (audit § 6,
  retouche 4).
- La persistance du report des écarts au-delà d'un redéploiement (le bandeau, lui, reste dans le fil).
- Une seconde IA qui jugerait le fond.
