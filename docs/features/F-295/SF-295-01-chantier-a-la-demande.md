# Mini-spec — [F-295 / SF-295-01] Le chantier à la demande

## Identifiant

`F-295 / SF-295-01`

## Feature parente

`F-295` — Les chantiers à la demande : le travail direct dans le sujet par défaut
(cadrage `docs/features/F-295/CADRAGE-F-295-chantiers-a-la-demande.md`, décisions D1–D3, D9)

## Statut

`in-review`

## Date de création

2026-12-09

## Branche Git

`feat/SF-295-01-chantier-a-la-demande`

---

## Objectif

L'agent travaille directement dans le sujet par défaut et ne propose un chantier que pour un travail LONG ou
RISQUÉ — motif exigé et journalisé par la gateway —, une demande explicite de l'utilisateur ouvrant toujours un
chantier.

---

## Comportement attendu

### Cas nominal

1. **Doctrine stable** (`JourneyToolCatalog.GUIDE`, littéral, consigne système) : le paragraphe « QUALIFIER » est
   remplacé par « PAR DÉFAUT, TRAVAILLE DIRECTEMENT » : une question, un geste, une demande à plusieurs étapes se
   font dans le sujet, avec la même rigueur (lire avant de conclure, vérifier, preuve). Proposer un chantier
   (`propose_guided_mode`) seulement avec un motif : `LONG` (plusieurs jours / plusieurs sessions) ou `RISQUE`
   (prod, suppression, envoi externe, irréversible). Même règle pour un chantier « de plus » en mode guidé. Une
   demande explicite de l'utilisateur ouvre le chantier (`user_words`), quel que soit le motif.
2. **Outil `propose_guided_mode`** : nouveau paramètre `motif` (`LONG` | `RISQUE`). Description réécrite sur la
   même règle.
3. **Garde (exécuteur)** : sans `user_words` vérifiés, une proposition dont le `motif` est absent ou inconnu est
   **refusée** : rien n'est posé, aucun événement ; le résultat dit à l'agent de faire la demande directement.
   Avec un motif valide : comportement existant, et l'événement `GUIDED_PROPOSED` porte le motif dans son
   `detail` (`motif LONG`, `chantier de plus · motif RISQUE`).
4. **Demande explicite** (`user_words` dont la citation est vérifiée) : ouverture directe, motif non exigé
   (comportement F-271 inchangé). Citation refusée → retombe sur la proposition, donc soumise au motif.
5. **Note du tour** (`JourneyTurnNote`) : ne relance plus la proposition — suppression du rappel « premier message
   de ce sujet : qualifie la demande » et du rappel « chantier N clos… propose_guided_mode » (paramètre
   `firstTurn` et sa plomberie retirés : plus d'usage).
6. **Suites** (`NEXT_STEPS_DOCTRINE`) : « une option peut proposer d'ouvrir un nouveau chantier » seulement pour un
   travail long ou risqué.

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| `propose_guided_mode` sans `motif`, sans `user_words` | résultat d'erreur « Pas de chantier pour une demande courante… » ; rien posé, aucun événement | — (outil) |
| `motif` inconnu (`COURT`, vide) | même refus | — |
| `user_words` cité mais refusé (course autonome, citation absente du tour) et pas de motif | « Chantier NON ouvert : … » + refus du motif | — |
| `reason` vide | erreur existante « reason est requise » | — |

---

## Critères d'acceptation

- [ ] CA1 — demande courante : `propose_guided_mode` sans motif → refus, aucun `GUIDED_PROPOSED`, sujet inchangé.
- [ ] CA2 — travail risqué ou long : `motif` `RISQUE`/`LONG` → proposition posée, `GUIDED_PROPOSED` détail `motif …`.
- [ ] CA3 — demande explicite : `user_words` vérifiés sans motif → chantier ouvert directement.
- [ ] CA4 — la consigne stable ne contient plus « QUALIFIER » ni « qualifie la demande » ; elle contient la règle
  LONG/RISQUE et la demande explicite ; elle reste un littéral (aucune donnée volatile).
- [ ] CA5 — la note du tour d'un sujet Libre, premier message ou après un chantier clos, est vide ; une proposition
  en attente reste rappelée (« n'en reparle pas »).
- [ ] CA6 — non-régression : chantier « de plus » en mode guidé avec motif → `PROPOSED_NEW_CHANTIER` ; `DECLINED`,
  `ALREADY_PROPOSED` inchangés ; F-290 (go écrit) inchangé.
- [ ] CA7 — isolation : la proposition lit et écrit le parcours sous `user_id` (inchangé, testé).

---

## Périmètre

### Hors scope (explicite)

- Fermeture automatique, réouverture (SF-295-02) ; écran (SF-295-03) ; mesure (SF-295-04).
- La porte du mode guidé, `valider_plan`, `geste_hors_chantier`, les confirmations : inchangés.
- Le menu [Libre / Guidé] de l'écran : inchangé.

---

## Valeurs initiales

Non applicable (aucune entité créée).

---

## Contraintes de validation

| Champ | Obligatoire | Longueur max | Format / Valeurs autorisées | Unicité | Normalisation |
|-------|-------------|-------------|----------------------------|---------|---------------|
| `motif` | Oui sans `user_words` vérifiés ; ignoré sinon | — | `LONG`, `RISQUE` | — | trim, majuscules, accents retirés (`risqué` → `RISQUE`) |
| `reason` | Oui | 300 | texte | — | trim (existant) |

---

## Technique

### Endpoint(s)

Aucun. Outil d'agent `propose_guided_mode` (paramètre ajouté).

### Tables impactées

| Table | Opération | Notes |
|-------|-----------|-------|
| `subject_journey_events` | INSERT | `GUIDED_PROPOSED.detail` porte le motif |

### Migration Liquibase

- [x] Non applicable

### Composants Angular (si applicable)

Aucun.

### Préoccupations transversales

Aucune cochée (ni auth, ni tenant, ni plans/limites, ni navigation).

---

## Plan de test

### Tests unitaires

- [ ] `JourneyToolExecutorMotifTest` — sans motif → erreur, service non appelé ; motif `LONG` → proposé ;
  `risqué` normalisé ; motif inconnu → refus ; `user_words` vérifiés sans motif → ouverture.
- [ ] `JourneyToolCatalogTest`/garde de doctrine — pas de « QUALIFIER », règle LONG/RISQUE présente, `motif` dans le
  schéma de l'outil.
- [ ] `JourneyTurnNoteTest` — premier message et chantier clos → note vide ; proposition en attente → rappel.

### Tests d'intégration

- [ ] `SubjectJourneyServiceMotifIntegrationTest` (H2) — `proposeGuided` avec motif → événement `GUIDED_PROPOSED`
  détail `motif RISQUE` ; chantier de plus → `chantier de plus · motif LONG`.
- [ ] Golden SF-288-03 réenregistré (seule la phrase des suites change).

### Isolation workspace

- [x] Applicable — un parcours d'un autre utilisateur n'est ni lu ni écrit par la proposition (test existant
  `SubjectJourneyApiIntegrationTest` + cas dédié : la proposition de A ne pose rien sur le parcours de B).

---

## Dépendances

### Subfeatures bloquantes

Aucune.

### Questions ouvertes impactées

Aucune.

---

## Notes et décisions

- Garde plutôt que consigne seule : F-176 l'a établi (« une consigne se fait ignorer, une porte non »). Le motif
  rend la règle mesurable (SF-295-04).
- Le paramètre `firstTurn` de `JourneyTurnNote.render` et `AtelierChatService.withJourney` disparaît : sa seule
  raison d'être était le rappel de qualification.
