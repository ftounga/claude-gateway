# Mini-spec — [F-295 / SF-295-02] Fermeture automatique des chantiers inactifs (14 jours), réouverture

## Identifiant

`F-295 / SF-295-02`

## Feature parente

`F-295` — Les chantiers à la demande (cadrage `docs/features/F-295/CADRAGE-F-295-chantiers-a-la-demande.md`, D4–D7)

## Statut

`in-review`

## Date de création

2026-12-09

## Branche Git

`feat/SF-295-02-fermeture-automatique`

---

## Objectif

Un chantier sans aucun geste sur son état depuis 14 jours est clos automatiquement, journalisé, sans rien perdre, et
l'utilisateur peut le rouvrir dans sa phase d'avant.

---

## Comportement attendu

### Cas nominal

1. **Tâche** `IdleChantierCloser` : au démarrage de l'application (`ApplicationReadyEvent`) puis chaque nuit
   (`app.journey.auto-close.cron`, défaut `0 20 4 * * *`). Coupe-circuit `app.journey.auto-close.enabled`
   (défaut `true`), seuil `app.journey.auto-close.days` (défaut 14, minimum 1).
2. **Candidats** : lignes `subject_journey_chantiers` `status = 'OPEN'` et `updated_at < maintenant − 14 j`, tous
   comptes (tâche de fond), bornées à 500 par passage. Un chantier dont le rappel est **reporté**
   (`chantier_snoozes.snoozed_until` > maintenant) est ignoré.
3. **Fermeture** (`SubjectJourneyService.autoCloseIdle`), pour chaque candidat, sous **son** `user_id` + `workspace_id` :
   - mise à jour **conditionnelle** `status = 'CLOSED', closed_at, auto_closed_from = phase, phase = 'CLOS'`
     `WHERE id = ? AND status = 'OPEN' AND updated_at < seuil` — un seul pod la gagne ;
   - le plan, le plan validé, le diagnostic, les étapes et leurs preuves restent **tels quels** (pas de
     remplacement par le plan validé, contrairement à la clôture manuelle) ;
   - si c'était le **focus** du sujet : le chantier ouvert le plus récent prend le focus (sujet guidé) ; sinon le
     sujet revient en Libre, phase Clos (même règle que la clôture manuelle) ;
   - événement `CHANTIER_AUTO_CLOSED`, détail `chantier N · inactif depuis J j · phase P`.
4. **Réouverture** d'un chantier fermé automatiquement (`auto_closed_from` non nul) :
   - `POST /api/workspaces/{id}/journey/chantiers/{n}/reopen` (bouton [Rouvrir] — écran en SF-295-03), et outil
     d'agent `rouvrir_chantier` (`chantier`, `user_words` cités dans le tour, jamais en course autonome) ;
   - le chantier redevient `OPEN` dans sa phase d'avant, `closed_at` et `auto_closed_from` effacés, `updated_at` =
     maintenant (il ne se referme pas aussitôt) ; il prend le **focus** ; le sujet repasse en Guidé si besoin ;
   - événement `CHANTIER_REOPENED`, détail `chantier N · clic` ou `chantier N · écrit « … »`.
5. **Réponse** `GET …/journey/chantiers` : chaque chantier clos porte `autoClosed` (booléen).
6. **Doctrine** : « EN SOMMEIL » dit désormais qu'après 14 jours sans geste la gateway clôt le chantier
   (journalisé, sans perte) et qu'il se rouvre d'un clic ou par écrit (`rouvrir_chantier`). La note du tour
   (plusieurs chantiers, chantiers en sommeil) dit la même chose.

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Rouvrir un chantier d'un sujet d'autrui | 404 (`requireOwned` en premier) | 404 |
| Rouvrir un chantier ouvert, inconnu, ou clos par l'utilisateur | « Le chantier N n'a pas été fermé automatiquement : il ne se rouvre pas ainsi. » | 400 |
| `rouvrir_chantier` sans `user_words` ou citation absente du tour | erreur d'outil, rien rouvert | — |
| `rouvrir_chantier` en course autonome / routine | erreur d'outil, rien rouvert | — |
| Deux pods ferment le même chantier | un seul gagne la mise à jour conditionnelle ; un seul événement | — |
| Activité entre la lecture des candidats et la fermeture | la condition `updated_at < seuil` échoue : rien | — |
| Une ligne illisible | journalisée en `debug`, le passage continue | — |

---

## Critères d'acceptation

- [ ] CA1 — un chantier OPEN sans geste depuis 15 jours est clos, `auto_closed_from` = sa phase, plan conservé tel
  quel, événement `CHANTIER_AUTO_CLOSED`.
- [ ] CA2 — un chantier avec un geste il y a 13 jours, ou au rappel reporté, n'est pas touché.
- [ ] CA3 — focus fermé avec un autre chantier ouvert → l'autre prend le focus, sujet guidé ; dernier chantier →
  sujet Libre, porte ouverte.
- [ ] CA4 — rejouer la tâche ne ferme rien de plus et n'écrit aucun second événement (idempotence, multi-pods).
- [ ] CA5 — `POST …/reopen` rend le chantier ouvert, au focus, dans sa phase d'avant ; il n'est pas refermé par
  le passage suivant.
- [ ] CA6 — un chantier clos par l'utilisateur ne se rouvre pas (400).
- [ ] CA7 — isolation : Bob ne rouvre pas le chantier d'Alice (404) ; la fermeture n'écrit que sous le `user_id`
  de la ligne.
- [ ] CA8 — non-régression : clôture manuelle, chantiers ouverts, porte, F-292 (déplacement de chantier) inchangés.
- [ ] CA9 — migration additive (colonne nullable) : l'ancienne version tourne sur le nouveau schéma.

---

## Périmètre

### Hors scope (explicite)

- Bouton [Rouvrir] et arrivée sur le fil du sujet (SF-295-03) ; mesure (SF-295-04).
- Rouvrir un chantier clos par l'utilisateur.
- Notification push de la fermeture (le rappel des chantiers dormants F-220 cesse de lui-même pour un chantier clos).

---

## Valeurs initiales

| Champ | Valeur initiale | Règle |
|-------|----------------|-------|
| `auto_closed_from` | `NULL` | posé à la phase quittée par la fermeture automatique, effacé à la réouverture |

---

## Contraintes de validation

| Champ | Obligatoire | Longueur max | Format / Valeurs autorisées | Unicité | Normalisation |
|-------|-------------|-------------|----------------------------|---------|---------------|
| `{n}` (chemin) | Oui | — | entier ≥ 1 | — | — |
| `chantier` (outil) | Oui | — | entier ≥ 1 | — | — |
| `user_words` (outil) | Oui | — | cité dans le tour | — | trim |
| `app.journey.auto-close.days` | — | — | entier ≥ 1 (défaut 14) | — | borné à 1 |

---

## Technique

### Endpoint(s)

| Méthode | URL | Auth | Rôle minimum |
|---------|-----|------|-------------|
| POST | `/api/workspaces/{workspaceId}/journey/chantiers/{number}/reopen` | Oui | propriétaire du sujet |
| GET | `/api/workspaces/{workspaceId}/journey/chantiers` | Oui | propriétaire (champ `autoClosed` ajouté) |

### Tables impactées

| Table | Opération | Notes |
|-------|-----------|-------|
| `subject_journey_chantiers` | UPDATE | colonne `auto_closed_from` varchar(16) nullable |
| `subject_journeys` | UPDATE | focus déplacé ou retour en Libre |
| `subject_journey_events` | INSERT | `CHANTIER_AUTO_CLOSED`, `CHANTIER_REOPENED` |
| `chantier_snoozes` | SELECT | report en cours |

### Migration Liquibase

- [x] Oui — `295-02-chantier-auto-close.xml` : `addColumn auto_closed_from varchar(16)` nullable ; rollback
  `dropColumn`. Compatible rollout à deux versions (l'ancienne ignore la colonne).

### Composants Angular (si applicable)

Aucun (SF-295-03). Registre des scènes Jarvis : `rouvrir_chantier` → S9 « Chantier rouvert ».

### Préoccupations transversales

Aucune cochée : pas de changement d'auth ni de résolution du tenant ; la tâche lit tous les comptes mais écrit
chaque ligne sous son propre `user_id`.

---

## Plan de test

### Tests unitaires

- [ ] `JourneyToolCatalogGuideTest` — doctrine « EN SOMMEIL » mise à jour ; `rouvrir_chantier` au catalogue (schéma
  `chantier`, `user_words` requis).
- [ ] `JourneyTurnNoteTest` — note des chantiers en sommeil.

### Tests d'intégration

- [ ] `ChantierAutoCloseIntegrationTest` (H2) — CA1 à CA7 : fermeture (focus seul, focus + autre, autre), seuil,
  report, idempotence, réouverture par API et par outil, refus (ouvert, clos à la main, citation absente,
  course autonome), isolation Bob, `autoClosed` dans la liste.

### Isolation workspace

- [x] Applicable — Bob → 404 sur la réouverture d'un chantier d'Alice ; la fermeture d'un chantier d'Alice ne
  touche pas ceux de Bob.

---

## Dépendances

### Subfeatures bloquantes

- SF-295-01 — mergée (#1900).

### Questions ouvertes impactées

Aucune.

---

## Notes et décisions

- Activité = `updated_at` de la ligne (tout geste d'état passe par `writeBack`/`mirror`), jamais les messages du fil
  (rattachement passif). Mesure prod : 1 reprise réelle sur 1 456 après plus de 14 jours de silence.
- Pas de verrou distribué : la mise à jour conditionnelle suffit, et rend la tâche sûre au démarrage de chaque pod.
- La tâche vit dans `atelier.dashboard` à côté de `DormantChantierScanner` (elle lit les reports) ; la primitive de
  fermeture dans `SubjectJourneyService` (l'état du parcours y est tenu).
