# Mini-spec — F-296 / SF-296-02 — Le clic charge le skill

## Identifiant
`F-296 / SF-296-02` — feature parente `F-296`

## Statut
`done`

## Date de création
2026-12-11

## Branche Git
`feat/SF-296-02-clic-charge-le-skill`

---

## Objectif
Une routine lancée d'un clic (action rapide F-275) ou en tapant exactement son déclencheur part **avec son skill
chargé**, comme `/nom`, et l'utilisateur voit quelle version a été chargée.

## Constat (audit § 2)
Le clic n'envoie que la phrase (« suivi du jour ») ; le chargement déterministe (F-177-03) n'avait lieu que sur
`/nom`. Sur 12 passages depuis le 23/11, 7 se sont faits sans le skill ; le 10/12, aucun des trois.

---

## Comportement attendu

### Cas nominal
1. Un message dont le texte, **normalisé** (casse, espaces réduits), est **égal** à un déclencheur déclaré par un
   skill du catalogue du terminal (en-tête `declencheurs:`, description « Déclenché par « … » », ou ligne
   d'annonce — `SkillTriggers`, F-275) charge ce skill dans la **consigne du tour** (le message envoyé), jamais dans
   la consigne système : préfixe de cache inchangé. Le message persisté reste la parole de l'utilisateur.
2. En-tête : `--- Skill chargé par son déclencheur « suivi du jour » : /suivi-hebdo (chemin, origine) ---`, puis le
   skill, puis « La demande ci-dessous est un déclencheur déclaré de ce skill : applique-le en entier. »
3. Trace : une étape `skill` en tête du tour, rendue à l'écran et rangée avec le tour (visible au rechargement) :
   `skill suivi-hebdo chargé par « suivi du jour » · 11 139 caractères · empreinte 2059e3a1`. L'empreinte est le
   début du SHA-256 du contenu, **le même calcul** que `governance_proposals.applied_digest` : on sait quelle version
   appliquée a servi. Même trace pour `/nom`.
4. Un skill au-delà de 20 000 caractères le dit : `· TRONQUÉ à 20 000 caractères : la fin du skill n'est pas
   chargée`. Journal INFO du chargement (nom, origine, taille, empreinte, sans contenu).
5. Coût de détection : l'index des déclencheurs est relevé à chaque calcul du catalogue (liste des actions rapides
   à l'ouverture du terminal, outil `skill`). Il n'est consulté que pour un message d'une ligne de 80 caractères au
   plus ; s'il est vide pour ce terminal, le catalogue est calculé une fois.

### Cas d'erreur
| Situation | Comportement |
|---|---|
| Message plus long, sur plusieurs lignes, ou seulement proche d'un déclencheur | rien n'est chargé (aucune devinette) |
| Skill déclaré mais illisible au moment du tour | le message part tel quel (comme `/nom` aujourd'hui) |
| Terminal Teams, `/agent …` | inchangé (exclus comme pour `/nom`) |

---

## Critères d'acceptation
- [x] « suivi du jour » (casse et espaces indifférents) charge `suivi-hebdo` ; « suivi du jour stp » ne charge rien.
- [x] Le skill va dans le message, pas dans la consigne système.
- [x] La trace `skill … chargé …` est émise et rangée avec le tour ; taille réelle, empreinte, troncature dites.
- [x] L'index est réutilisé sans relister le poste.
- [x] L'empreinte est le SHA-256 du contenu (vérifié sur « abc »).

## Plan de test
- `SkillCatalogServiceTest` (+4) : déclencheur exact, message plus long / multi-ligne, index réutilisé sans
  `listFiles`, taille + empreinte + troncature.
- `AtelierChatServiceSkillInvocationTest` (+3) : chargement par déclencheur et étape `skill` émise, message non
  déclencheur intact, libellé de troncature.
- Non-régression : `QuickActionServiceTest`, `AtelierChatServiceNamedAgentTest`, `SkillTriggersTest`.
- Isolation : l'index est clé `user_id:terminal` ; le catalogue reste calculé sur le terminal possédé.

## Impact
- **Composants** : `SkillCatalogService` (index des déclencheurs, `LoadedSkill` taille + empreinte),
  `AtelierChatService.withInvokedSkill` et ligne de trace.
- **Endpoints, tables, runner, frontend** : non modifiés (l'étape `skill` est un type déjà rendu par l'écran et
  déjà déclaré au registre des scènes Jarvis).

## Préoccupations transversales
- Contexte tenant : `SkillCatalogService` (index par `user_id` + terminal), `AtelierChatService`. Pas d'autre
  composant qui résout un skill.

## Hors périmètre
- Routines F-183 : leur demande est « nom de la routine + consigne », jamais égale à un déclencheur ; 0 routine
  configurée en prod. Repris par SF-296-05 (un passage par sujet).
- La date de la version chargée (le runner ne rend pas de date de fichier) : l'empreinte la remplace.
