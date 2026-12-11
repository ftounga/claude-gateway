# Mini-spec — F-296 / SF-296-05 — Un sujet, un passage

## Identifiant
`F-296 / SF-296-05` — feature parente `F-296`

## Statut
`done`

## Date de création
2026-12-11

## Branche Git
`feat/SF-296-05-un-sujet-un-passage`

---

## Objectif
Quand un skill déclare `sujets:`, la gateway le lance **un tour par sujet**, dans le terminal du sujet, en contexte
neuf, l'un après l'autre, puis le tour de lancement **agrège** leurs résultats, reçus tels quels.

## Constat (audit C2/C4)
Un seul tour lisait 9 sujets : contexte saturé, sorties d'outils écartées en route, sujets survolés. Un passage par
sujet donne à chaque sujet un tour entier, sans rien retirer au raisonnement (même modèle, même effort, mêmes outils).

---

## Comportement attendu

### Déclaration (en-tête du skill)
```
sujets: [reporting-securite, appsec, mercury]
```
ou en liste YAML. 20 sujets au plus. Un sujet désigne un terminal **du même poste** que le terminal de lancement, par
son nom, sinon par le dernier segment de son dossier (casse ignorée). Sans `sujets:` : un seul tour, comme avant.

### Cas nominal
1. Le tour charge le skill (déclencheur ou `/nom`, SF-296-02) ; l'en-tête déclare des sujets.
2. Pour chaque sujet, l'un après l'autre : un tour **sans écran** (mécanisme des routines F-183 : tour vivant, même
   boucle qu'au clavier) dans le terminal du sujet, demande `"/<skill> [passage par sujet] Sujet « X »…"`. Le passage
   part en **contexte neuf** (SF-296-04), ne vérifie pas le contrat de sortie et ne relance jamais de passages. Il
   termine par un bloc ```` ```resultat ```` : `fait`, `attend-utilisateur` (avec le message), `attend-tiers`,
   `sources-lues`, `non-concluant`.
3. Si le skill n'est pas dans le catalogue du terminal du sujet, son contenu est joint à la demande.
4. Chaque passage laisse une ligne de trace dans le tour de lancement : `passage « X » : fait` ou
   `passage « X » : INCOMPLET — motif`.
5. Le tour de lancement reçoit dans son **message** (jamais la consigne système) la note « Passages par sujet » avec,
   pour chaque sujet, son statut et son résultat **tel quel** (8 000 caractères au plus). Il agrège selon le skill ;
   le contrat de sortie (SF-296-06) s'applique à cette agrégation.
6. Plafond en dollars de la routine (F-183), s'il existe : réparti à parts égales entre les passages et
   l'agrégation ; ce que les passages ont dépensé est retiré du plafond de l'agrégation.

### Cas d'erreur (passage INCOMPLET, nommé, jamais silencieux)
| Situation | Motif |
|---|---|
| Aucun terminal de ce nom sur le poste | « aucun terminal de ce nom sur le poste » |
| Sujet occupé (tour en cours) | « sujet occupé, un tour y tourne déjà » — jamais interrompu |
| Sujet = terminal de lancement | « c'est le terminal de lancement (agrégé par le tour lui-même) » |
| Plafond atteint / interruption / poste perdu | « plafond atteint » / « interrompu » / « poste perdu en cours de passage » |
| Exception du tour | « échec du tour (Type) » |

---

## Critères d'acceptation
- [x] `sujets: [appsec, mercury]` → deux passages dans l'ordre, puis agrégation avec les résultats tels quels.
- [x] Un passage ne relance pas de passages et part en contexte neuf.
- [x] Sujet occupé, introuvable ou de lancement : INCOMPLET nommé, aucun tour lancé.
- [x] Plafond 4 $ pour 3 sujets → 1 $ par passage.
- [x] Consigne système et liste d'outils inchangées ; aucun résultat dans la consigne système.

## Plan de test
- `SkillSubjectsTest` (4) : en ligne, liste YAML, absence, plafond.
- `SubjectPassesTest` (4) : demande et reconnaissance, contenu joint, extraction du bloc, note d'agrégation.
- `SubjectPassRunnerTest` (3) : terminaux du sujet, plafond réparti, sujet occupé jamais interrompu, terminal de
  lancement ignoré, skill absent joint, échec nommé, tours vivants refermés.
- `AtelierChatServiceSkillInvocationTest` (+2) : agrégation dans le message, pas dans le système ; un passage ne
  relance rien et part neuf.
- Non-régression : `RoutineTurnRunnerTest`, `AtelierChatServiceOutputContractTest`, `…CheckpointTest`,
  contexte Spring (`RoutineBenchApiIntegrationTest`).
- Isolation : candidats = terminaux du compte (`user_id`) sur le poste du lancement.

## Impact
- **Composants** : `SkillSubjects` (nouveau, `atelier.skills`), `SubjectPasses` (port + textes, `atelier`),
  `SubjectPassRunner` (nouveau, `atelier.routine`), `AtelierChatService` (lancement des passages, note, trace, garde).
- **Runner, tables, endpoints, frontend** : non modifiés.

## Préoccupations transversales
- Contexte tenant : `SubjectPassRunner` résout les terminaux par `findByUserIdAndHostId(userId, hostId)` — jamais
  d'autre compte.
- Plans / limites : `AtelierChatService.capSpend` / `releaseSpendCap` (plafond F-183 réparti), plafond de tokens par
  tour inchangé.

## Risques
- Coût : N préfixes de cache écrits au lieu d'un (cadrage § 7 : 4 à 8 € par suivi estimés) ; subordonné à la justesse.
- Durée : les passages sont séquentiels, le tour de lancement dure leur somme.
- Un redéploiement pendant les passages tue le tour comme tout tour.

## Écarts au cadrage
- Le résultat structuré est rendu dans un bloc ```` ```resultat ```` de la réponse du passage, pas écrit dans
  `STATE.md` : la gateway le lit sans commande supplémentaire et sans dépendre du format d'un client. Le skill peut
  toujours écrire `STATE.md`.

## Hors périmètre
- Passages en parallèle ; poser `sujets:` dans le skill du client (via `gouvernance_proposer`).
