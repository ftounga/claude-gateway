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
