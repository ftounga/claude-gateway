# Mini-spec — [F-304 / SF-304-02] « ENVOYÉ » comme fait, doublon d'un message parti

## Identifiant

`F-304 / SF-304-02`

## Feature parente

`F-304` — Fraîcheur et vérification des informations

## Statut

`ready`

## Date de création

2026-12-20

## Branche Git

`feat/SF-304-02-envoye-fait-doublon`

---

## Objectif

L'agent reçoit chaque envoi comme un fait non ambigu (« ENVOYÉ le 18/12 à 23:44 ») et la passerelle signale tout
bloc qui repropose un message déjà parti.

---

## Comportement attendu

### Cas nominal

1. **Note du tour** (`MessageBlockSendService.noteFor`, F-211/F-302) : mêmes sections (marqués / détectés), même
   borne, mais chaque ligne commence par le fait :
   `- ENVOYÉ le 18/12 à 23:44 — « Objet » (message, à Zahi) — attente key=… passée à « demandé »`.
   Les en-têtes disent : *ces messages sont PARTIS (fait, pas une hypothèse) ; ne les traite jamais comme des
   brouillons ; pour corriger, propose un NOUVEAU message.* Pas de nouvelle section, pas de duplication de F-302.
2. **Doublon** : la porte SF-304-01 reçoit en plus les messages déjà ENVOYÉS de ce terminal depuis 14 jours
   (envois actifs `message_block_sends`, corps relu dans la réponse d'origine). Un bloc de la réponse dont la
   similarité (`SentDetector.score`, F-302) avec un message envoyé est ≥ 0,75 est signalé :
   « déjà ENVOYÉ le 18/12 à 23:44 (« Objet ») ». Même relance unique, même bandeau, même `factCheck`
   (champ `alreadySent`).

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Envoi annulé | Ignoré (ni note, ni doublon) | — |
| Réponse d'origine introuvable ou bloc absent | Le corps est pris dans l'extrait (`excerpt`) ; sinon ignoré | — |
| Bloc trop court (< 20 caractères normalisés) | Jamais comparé (règle F-302) | — |
| Panne de base | Pas de contrôle de doublon ; le tour continue | — |

---

## Critères d'acceptation

- [ ] « 7 sites » jamais lu dans l'heure, ou connu du seul résumé de conversation ⇒ relance (signalement 6eeda6c9).
- [ ] La note commence chaque ligne par « ENVOYÉ le JJ/MM à HH:MM ».
- [ ] Un bloc identique (ou retouché, score ≥ 0,75) à un message envoyé il y a 2 jours ⇒ relance « déjà ENVOYÉ ».
- [ ] Un envoi annulé ou de plus de 14 jours n'est pas comparé.
- [ ] Lectures sous `(user_id, workspace_id)`.

---

## Périmètre

### Hors scope (explicite)

- Envoi dans Teams, lecture de Teams (F-298/F-299/F-302 inchangés).
- Écran (SF-304-03).

---

## Valeurs initiales

Sans objet (aucune entité nouvelle).

## Contraintes de validation

Seuil 0,75 (celui de F-302), fenêtre 14 jours, au plus 50 envois relus.

---

## Technique

### Endpoint(s)

Aucun.

### Tables impactées

| Table | Opération | Notes |
|-------|-----------|-------|
| `message_block_sends` | SELECT | envois actifs du terminal, 14 jours |
| `atelier_messages` | SELECT | réponses d'origine, `findByWorkspaceIdAndUserIdAndIdIn` |

### Migration Liquibase

- [x] Non applicable

### Préoccupations transversales

Aucune.

---

## Plan de test

### Tests unitaires

- [ ] `MessageBlockSendNoteTest` — nouvelle forme des lignes et des en-têtes.
- [ ] `MessageFactsTest` — doublon ≥ 0,75 signalé, < 0,75 non.
- [ ] `MessageFactGateTest` — envois relus sous `(user_id, workspace_id)`, 14 jours, annulés exclus.

### Tests d'intégration

- [ ] `SentDetectionIntegrationTest` / `MessageBlockSendApiIntegrationTest` — assertions de note mises à jour.

### Isolation workspace

- [ ] Applicable — requêtes filtrées par `user_id` et `workspace_id`.

---

## Dépendances

- SF-304-01 (porte) — à livrer avant.

## Notes et décisions

- **D1** Le doublon passe par la même porte que les faits : une seule relance par tour au total.
- **D2** (2026-12-24, signalement 6eeda6c9 « 7 sites ») Trou de SF-304-01 fermé ici : les nombres à **un chiffre**
  n'étaient jamais contrôlés. « 7 sites » (2 à 9, suivi d'un pluriel ou d'un sigle ; hors durées et mots du plan du
  message : points, étapes…) devient un fait. Un chiffre isolé dans une sortie ne le prouve pas : il faut « 7 sites »,
  « sites: 7 », « total: 7 », « 7 sur 9 » ou une ligne de comptage (`wc -l`).
- **D3** Ne sont plus des sources : `recall` (rend d'anciens échanges, donc la parole de l'agent) et les outils qui
  renvoient ce que l'agent vient d'écrire (`set_plan`, `write_file`, `edit_file`, `multi_edit`). Le résumé de
  conversation et les réponses passées de l'agent n'en ont jamais été.

## Limites connues

- Seuls les blocs message/mail sont contrôlés : un chiffre dans le reste de la réponse ne l'est pas.
- La valeur est relue, pas recalculée : un compte juste sur un relevé **incomplet** (page 1 d'une liste, filtre trop
  étroit) passe ; un nombre à deux chiffres et plus passe dès qu'il figure, même par hasard, dans une sortie.
- Une note du poste lue dans l'heure (`STATE.md`, carte) compte comme une lecture, quel que soit son âge (SF-304-04).
- Non contrôlés : « 0 » et « 1 », nombres écrits en lettres, au-delà de 12 faits par bloc et de 8 blocs.
- Une correction qui reprend presque mot pour mot un message envoyé est signalée comme doublon (score ≥ 0,75).
