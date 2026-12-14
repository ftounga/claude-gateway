# Mini-spec F-301 / SF-301-02 : les sujets choisis au lancement (backend)

## Identifiant
`F-301 / SF-301-02`. Feature parente : `F-301` (un suivi du jour économe, sans perte de justesse).

## Statut
`in-review`

## Date de création
2026-12-14

## Branche Git
`feat/SF-301-02-choix-des-sujets`

---

## Objectif
Quand le PO a coché des sujets au lancement d'une routine qui déclare `sujets:`, seuls ces sujets sont passés. L'agrégation sait lesquels ont été choisis et le dit, et le contrôle de sortie ne réclame que ceux-là.

## Comportement attendu

### 1. La sélection voyage avec le message
- `POST /api/workspaces/{id}/chat` et `…/chat/stream` acceptent un champ optionnel `subjects` : une liste de noms, 20 au plus, de 120 caractères au plus chacun.
- Le contrôleur la pose dans le texte transporté, entre deux marques invisibles (U+2062), comme la carte Teams (F-285). Le service la lit puis la retire avant tout usage : le message rangé et le message envoyé au modèle n'en portent jamais.
- La précision (`/steer`) n'en porte pas.
- Sans champ, ou avec une liste vide : **aucune sélection**, tous les sujets sont passés, comme aujourd'hui. C'est le cas d'une routine planifiée ou d'une phrase tapée.

### 2. Seuls les sujets choisis sont passés
Le tour charge le skill par son déclencheur, qui déclare `sujets:` (F-296). Les sujets se répartissent en deux listes :

| Liste | Contenu |
|---|---|
| **Suivis** | Les sujets déclarés cochés, dans l'ordre de la déclaration (casse ignorée). Le sujet qui désigne le terminal de lancement en fait toujours partie : il est suivi par l'agrégation elle-même. |
| **Non suivis** | Les autres sujets déclarés. |

- Un nom coché qui n'est pas déclaré est ignoré.
- Si aucun nom coché n'est déclaré, la sélection est ignorée et tous les sujets sont passés. Le journal le dit.
- Les passages ne sont lancés que pour les sujets suivis, avec **la même demande qu'avant**, au caractère près.
- Le plafond F-183 est réparti entre les passages lancés.

### 3. L'agrégation le sait et le dit
- Quand la sélection laisse des sujets de côté, la note jointe au message d'agrégation (jamais la consigne système) gagne un paragraphe :
  > Choix de l'utilisateur au lancement : suivi sur N sujets sur M (a, b, …). Non suivis aujourd'hui, sans passage et par son choix : x, y. Dis-le dans ta réponse, en une ligne : « suivi sur N sujets sur M : a, b ; non suivis aujourd'hui : x, y ». Ne les relis pas et ne les compte pas comme manqués.
- Le tour reçoit aussi une étape de trace `skill`, rangée avec le tour : `sujets choisis : N sur M · non suivis : x, y`.

### 4. Variable `{sujets}` du contrat de sortie
- Dans `controle:`, `{sujets}` est remplacé par les sujets **suivis**, séparés par des virgules (`a,b,c`), y compris le sujet de lancement.
- Sans sélection, ce sont tous les sujets déclarés. Sans `sujets:`, c'est une chaîne vide.
- Seuls les noms faits de lettres, chiffres, `.`, `_` et `-` sont substitués. Un autre nom est omis de la variable (la commande est lancée par bash) et le journal le dit.
- **Le fichier d'actions est gardé en entier.** Ses lignes portent une catégorie et un texte, pas de sujet : on ne peut pas savoir de quel sujet est une action. C'est l'agent qui écrit ce fichier pendant le suivi, pour les seuls sujets suivis : il reste cohérent avec la sélection.
- Les attentes `MOI` contrôlées sont celles du terminal de lancement : inchangé.

### 5. Les sujets d'un déclencheur et le coût estimé
`GET /api/workspaces/{id}/skills/subjects?phrase=suivi%20du%20jour` répond :

```json
{
  "skill": "suivi-hebdo",
  "trigger": "suivi du jour",
  "subjects": [
    { "name": "alarm4tech", "launch": false, "estimatedEur": 1.35, "measuredPasses": 1 },
    { "name": "reporting-securite", "launch": true, "estimatedEur": null, "measuredPasses": 0 }
  ],
  "aggregationEur": 2.73,
  "defaultPassEur": 1.22
}
```

- `subjects` est vide quand la phrase n'est pas un déclencheur, que le skill ne déclare pas de sujets pour lui, ou que le poste est injoignable. L'écran envoie alors la phrase sans sélecteur, comme avant.
- **Coût estimé**, en euros au taux d'affichage, calculé sur les données réelles :
  - un **passage** : la moyenne des 3 derniers passages de ce sujet (première ligne `usage_turns` de son terminal dans les 3 h qui suivent la demande `[passage par sujet]`, 30 derniers jours) ; sans historique, la moyenne des 20 derniers passages du poste, `defaultPassEur` ; sans aucun historique, 1,20 $ ;
  - l'**agrégation** : la moyenne des 5 derniers lancements de cette phrase dans ce terminal, précédés de passages (première ligne `usage_turns` du terminal après le message) ; à défaut, 3,00 $.
- Les montants ne sortent que pour l'administrateur (règle F-133) : `null` sinon.

### Cas d'erreur
| Situation | Comportement | Code |
|---|---|---|
| Terminal d'un autre compte ou inexistant | refus | 404 |
| `phrase` absente, vide ou > 200 caractères | refus explicite | 400 |
| `subjects` > 20 noms ou nom > 120 caractères | refus explicite | 400 |
| Skill illisible, poste hors ligne | `subjects` vide, 200 | 200 |
| Calcul de coût en panne | montants par défaut, jamais d'exception | 200 |

---

## Critères d'acceptation
- [x] Une sélection `[alarm4tech]` sur `sujets: [alarm4tech, vulnman, waf]` ne lance que le passage `alarm4tech`, avec la même demande qu'avant ; la note dit « suivi sur 1 sujets sur 3 » et nomme `vulnman, waf`.
- [x] Sans sélection : tous les passages, note inchangée à l'octet.
- [x] Le sujet de lancement est toujours suivi, même décoché.
- [x] `controle: python3 c.py --sujets={sujets}` devient `python3 c.py --sujets=alarm4tech,reporting-securite`.
- [x] La marque de sélection n'apparaît ni dans le message rangé, ni dans le message envoyé au modèle.
- [x] L'endpoint rend les sujets du déclencheur, le coût estimé à l'administrateur, `null` sinon ; 404 sur le terminal d'un autre compte.
- [x] Consigne système et liste d'outils inchangées ; modèle et effort inchangés.

## Contraintes de validation
- `subjects` : 20 noms au plus (= `SkillSubjects.MAX_SUBJECTS`), 120 caractères au plus par nom.
- `phrase` : obligatoire, 200 caractères au plus.

## Plan de test
- `SubjectSelectionTest` (unitaires) :
  - pose, lecture et retrait de la marque ;
  - répartition suivis / non suivis (ordre, casse, sujet de lancement, noms inconnus, sélection vide) ;
  - texte de la note ;
  - substitution de `{sujets}` (noms non sûrs omis).
- `AtelierChatServiceSkillInvocationTest` (+3) :
  - la sélection filtre les passages et la note le dit ;
  - sans sélection, rien ne change ;
  - la marque n'atteint ni la base ni le modèle ;
  - `{sujets}` substitué dans la commande de contrôle.
- `SubjectPassCostEstimatorTest` : moyennes par sujet, repli poste, repli fixe, isolation `user_id`.
- `SubjectChoiceApiIntegrationTest` : 200 avec sujets et montants (admin), montants `null` (non-admin), 404 terminal d'autrui, 400 phrase absente.
- Non-régression :
  - `SubjectPassesTest`, `SubjectPassRunnerTest`, `SkillSubjectsTest` ;
  - `OutputContractCheckTest`, `AtelierChatServiceOutputContractTest` ;
  - `AtelierChatControllerTest` ou équivalent du transport (`ComplementFollowUp`).
- Isolation : l'endpoint passe par `requireOwned` ; les coûts ne lisent que les lignes du compte (`user_id`) et des terminaux de son poste.

## Impact
- **Composants** :
  - `SubjectSelection` (nouveau, `atelier`) ;
  - `ComplementFollowUp` (retire aussi la marque) ;
  - `AtelierChatRequest` (`subjects`), `AtelierChatController` (transport) ;
  - `AtelierChatService` (répartition, note, trace, contrat) ;
  - `SkillOutputContract.withSubjects` ;
  - `SubjectChoiceService` et `SubjectPassCostEstimator` (nouveaux) ;
  - `SkillCatalogController` (`GET …/skills/subjects`) ;
  - `SubjectPassRunner` (réutilise la désignation d'un sujet).
- **Tables, runner** : non modifiés. Lecture seule de `atelier_messages`, `usage_turns`, `workspaces`.
- **Frontend** : SF-301-03.

## Préoccupations transversales
- **Plans / limites** : le plafond F-183 est réparti sur les passages lancés (`SubjectPassRunner.run`, inchangé) ; `AtelierChatService.capSpend` et `releaseSpendCap` sont inchangés.
- **Contexte tenant** : `SubjectChoiceService` passe par `requireOwned(userId, workspaceId)`. `SubjectPassCostEstimator` filtre par `user_id` et par les terminaux du poste du compte.

## Risques
- Un sujet non suivi n'est pas relu ce jour-là. C'est le choix du PO, dit dans la réponse.
- `controle_suivi.py` doit accepter `--sujets=`. Sans cela, le contrôle KO sur les sujets non suivis le dira, comme aujourd'hui pour un sujet oublié. La modification est donnée au PO.

## Hors périmètre
- Le sélecteur à l'écran : SF-301-03.
- Une sélection pour une routine planifiée (F-183) : elle suit tous les sujets.
- Filtrer le fichier d'actions par sujet : il ne porte pas de sujet.
