# Mini-spec — [F-304 / SF-304-03] Badge « Non vérifié » et sources sur l'encart

## Identifiant

`F-304 / SF-304-03`

## Feature parente

`F-304` — Fraîcheur et vérification des informations

## Statut

`ready`

## Date de création

2026-12-20

## Branche Git

`feat/SF-304-03-badge-non-verifie`

---

## Objectif

L'encart d'un message prêt à partir montre, d'un coup d'œil, s'il contient des faits non relus (ou s'il
repropose un message déjà envoyé), et d'où viennent ses faits relus.

---

## Comportement attendu

### Cas nominal

- Le relevé du tour (`terminalJson.factCheck`, SF-304-01/02) arrive à l'écran avec la réponse (rechargement et
  fin de flux), comme `nextSteps`.
- Pour le bloc message/mail de rang `index` :
  - faits non relus ⇒ sous l'en-tête, un bandeau d'alerte « **Non vérifié** : heure « 14:00 », ticket « NEM-12 » »
    (couleur d'alerte du design system, icône `warning`) ;
  - doublon ⇒ « **Déjà envoyé** le 18/12 à 23:44 » dans le même bandeau ;
  - faits relus ⇒ une mention discrète « 3 faits relus » dont l'infobulle liste « 14:00 — lu par bash à 10:32 ».
- Rien n'est affiché pour une réponse sans `factCheck` (réponses d'avant F-304).

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| `factCheck` absent ou mal formé | Aucun badge | — |
| Rang de bloc inconnu | Ignoré | — |

---

## Critères d'acceptation

- [ ] Un encart dont le bloc a des faits non relus affiche le bandeau « Non vérifié » avec la liste.
- [ ] Un encart sans fait non relu n'affiche pas d'alerte ; « N faits relus » si N > 0.
- [ ] Couleurs et polices conformes à `docs/DESIGN_SYSTEM.md` (jetons existants uniquement).
- [ ] Aucun appel backend nouveau.

---

## Périmètre

### Hors scope (explicite)

- Bloquer « Copier » ou « Marquer envoyé » (le PO garde la main).
- Terminal Teams.

## Valeurs initiales

Sans objet.

## Contraintes de validation

Sans objet (affichage seul).

---

## Technique

### Endpoint(s)

Aucun (champ existant `terminalJson` du message).

### Tables impactées

Aucune.

### Migration Liquibase

- [x] Non applicable

### Composants Angular

- `atelier.models.ts` — type `AtelierFactCheck`.
- `CopyBlockComponent` — entrée `factCheck` (par bloc) ; bandeau et mention.
- Parent qui rend les encarts — passe le verdict du bloc.

### Préoccupations transversales

Aucune.

---

## Plan de test

### Tests unitaires

- [ ] `copy-block.component.spec.ts` — bandeau avec faits non relus ; doublon ; mention « faits relus » ; rien sans verdict.
- [ ] Test du parent / de l'extraction — verdict lu dans le relevé, rang de bloc.

### Tests d'intégration

- [ ] Non applicable (aucun endpoint) ; le contrat JSON est testé côté backend (SF-304-01).

### Isolation workspace

- [ ] Non applicable — affichage d'un message déjà chargé sous l'isolation existante.

---

## Dépendances

- SF-304-01, SF-304-02.

## Notes et décisions

- **D1** L'événement de fin de flux (`done`) ne portait pas `factCheck` : champ additif ajouté (`AtelierChatResult`,
  `StreamDone`), sinon le badge n'apparaîtrait qu'après rechargement. Aucun appel nouveau.
- **D2** Lecture tolérante dans `shared/message-fact-check.ts` (`normalizeFactChecks`), commune au rechargement et au flux.
- **D3** Couleurs : `--cg-gold-ink` sur clair, `--cg-orange-2` sur la peau sombre du terminal ; aucun jeton nouveau.
