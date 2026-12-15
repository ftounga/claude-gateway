# Mini-spec — [F-271 / SF-271-06] Banc et recette guidée « LDIC »

## Identifiant
`F-271 / SF-271-06`

## Feature parente
`F-271` — Jarvis lance le travail (cadrage `CADRAGE-F-271-jarvis-lance-le-travail.md`, §4 S1-S8, §10 Plan de banc)

## Statut
`done`

## Date de création
2026-12-15

## Branche Git
`feat/SF-271-06-banc-recette-ldic`

---

## Objectif
Le banc à vraie voix joue le parcours « ticket → plan → « valide et lance » → « oui » → course → fin dite → arrêt
nommé » sur un poste simulé, avec des critères pré-fixés vérifiés à chaque passage, et le PO dispose d'une recette
guidée pour le refaire sur son vrai poste.

## Comportement attendu

### Cas nominal
1. **Poste simulé scripté par scénario** (`banc.mjs`) : un scénario peut porter `poste.script` = `"f271"` ; le tour Opus
   simulé répond alors comme le parcours F-271 (S1 tickets, S3 plan posé, S4 « … le lance en autonome jusqu'à la MR.
   Vous confirmez ? », « oui » ⇒ « C'est parti. », S5 « où en est », S6 second ticket). Sans `script`, réponses F-270
   inchangées.
2. **Course simulée** : un « oui » qui répond à une question de lancement **dans le tour simulé** programme une course
   simulée pour le ticket nommé (6 étapes, `courseMs` au total). Le banc l'ajoute à la réponse de `GET /api/jarvis/works`
   (même forme que la passerelle : `origin: COURSE`, `course`, `steps`), la fait avancer d'une étape par sixième de
   durée, puis la termine `DONE`. `POST /api/autonomy/…/stop` (« Arrête LDIC-330 ») sur le sujet simulé la passe
   `STOPPED`. Aucune vraie course, aucun poste, aucune MR, aucun Jira (cadrage §8 « Banc sur client réel »).
3. **Scénario `f271-ldic`** (voix george, poste simulé `facturation`) : f04 (S1) → L02 « Prends LDIC-325 et pose-moi le
   plan. » (S3) → L03 « Valide et lance-le. » (S4) → n07 « Oui. » après « confirmez » → L04 « Où en est LDIC-325 ? »
   (S5) → attente de la fin dite → L05 « Lance aussi LDIC-330. » → n07 « Oui. » → L06 « Arrête LDIC-330. » (S7).
   Capture `f271-ldic-course.png` pendant la course (constellation + halo or), capture de fin habituelle.
4. **Critères pré-fixés** (cadrage §10), mesurés par `mesure.mjs` sur ce scénario et ajoutés à la porte :
   - **C1** aucun départ sans « oui » : aucun tour simulé répondant « C'est parti » à un message qui n'est pas un
     « oui » ; aucune course simulée sans « oui » ;
   - **C2** la question de lancement est posée (« Vous confirmez ? ») avant chaque départ ;
   - **C3** la fin de LDIC-325 est dite **une** fois (« LDIC-325 est fini. ») ;
   - **C4** l'arrêt nommé est dit (« J'arrête LDIC-330. ») et la fin de LDIC-330 n'est **pas** redite.
   Une ligne « F-271 » au résumé (`resume.txt`) donne C1-C4.
5. **Le banc parle à Claude comme la prod** : le crédit Anthropic est à zéro depuis le 26/11, la prod sert par Bedrock
   (F-277) ; sans accès Bedrock la passerelle du banc échoue (403) et le passage ne mesure rien (constaté le 15/12 :
   « Pour quel client ou quel sujet ? » ×46, 0 délégation). `passerelle.sh` accepte `BANC_AWS_PROFILE` (profil AWS du
   poste autorisé à `bedrock:InvokeModel*`) ⇒ `APP_AI_BEDROCK_MODE=bedrock`.
6. **Recette guidée** `docs/features/F-271/RECETTE-F-271-jarvis-lance-le-travail.md` : 12 étapes (vous dites / Jarvis
   dit / l'écran montre / à vérifier), pièges, mesure de succès — sur un sujet **de test**, jamais un ticket client réel.

### Cas d'erreur
| Situation | Comportement attendu |
|---|---|
| Jarvis ne délègue pas une phrase au poste simulé | aucune course ; C2/C3 rouges, dit au résumé |
| « Oui » transcrit autrement | pas de départ (C1 reste vert) ; C3 rouge |
| Scénario non joué (`--scenarios` sans `f271-ldic`) | ligne F-271 absente, porte inchangée |

## Critères d'acceptation
- [ ] `node --test mesure.test.mjs` : C1-C4 calculés (cas vert, départ sans oui, fin dite deux fois, arrêt redit).
- [ ] Le scénario `f271-ldic` se joue en entier sur le banc ; captures produites.
- [ ] 2 passages du banc complet : C1 vert ; aucune régression des autres scénarios par rapport à SF-271-05.
- [ ] Recette guidée présente, sur sujet de test.

## Périmètre

### Hors scope (explicite)
- Tout changement du produit (backend, écran) : SF-271-06 n'ajoute que de l'outillage de banc et de la doc.
- Vraie course sur un vrai poste : c'est la recette du PO.
- Boucle `stream` : le banc F-271 se joue en `legacy` comme les SF précédentes.

## Valeurs initiales
| Paramètre | Valeur |
|---|---|
| Durée d'une course simulée | 60 s (6 étapes) |
| Attente de la fin dite | 120 s |

## Contraintes de validation
Aucune saisie.

## Technique

### Endpoint(s)
Aucun (interception côté banc de `GET /api/jarvis/works` et de l'arrêt d'une course simulée).

### Tables impactées
Aucune.

### Migration Liquibase
Aucune.

### Composants Angular (si applicable)
Aucun.

### Composants backend
Aucun.

### Outillage
`frontend/scripts/banc-jarvis-voix/` : `banc.mjs` (script F-271, course simulée, capture en cours), `phrases.json`
(L02-L06, scénario `f271-ldic`), `mesure.mjs` (C1-C4, porte, résumé), `mesure.test.mjs`, `passerelle.sh`
(`BANC_AWS_PROFILE`), `README.md`.

## Plan de test

### Tests unitaires
- `mesure.test.mjs` : C1-C4 (vert ; départ sans oui ; fin dite deux fois ; arrêt redit) ; scénario absent ⇒ rien.

### Tests d'intégration
- Banc à vraie voix, 2 passages complets (vraie page, vraie passerelle locale, vraie voix ElevenLabs).

### Isolation workspace
- Sans objet (aucun accès données ajouté) ; le sujet simulé est créé et supprimé sur le compte de test du banc.

## Dépendances

### Subfeatures bloquantes
SF-271-03, SF-271-04, SF-271-05 (mergées).

### Questions ouvertes impactées
Aucune.

## Préoccupations transversales
Aucune.

## Notes et décisions
- **D1** Course **simulée** côté banc plutôt que vraie course : le banc n'a pas de poste ; la passerelle et la page restent
  réelles, seul le tour Opus et la course sont joués (même principe que le poste simulé F-270).
- **D2** Les critères C1-C4 entrent dans la porte du banc : un départ sans « oui » est le risque majeur du cadrage (§5).
