# Mini-spec — [F-314 / SF-314-03] Le relevé, visible sur l'encart du message

## Identifiant

`F-314 / SF-314-03`

## Feature parente

`F-314` — Un total vient toujours du même relevé daté

## Statut

`in-review`

## Date de création

2026-12-25

## Branche Git

`feat/SF-314-03-encart-releve`

---

## Objectif

Sur l'encart d'un message, chaque total montre d'où il vient, ou dit qu'il n'a pas de relevé.

---

## Comportement attendu

### Cas nominal

1. Total adossé : une ligne discrète, repliée, « 14 sites : relevé du 25/12/2026 à 10:39 ». Dépliée : ce qui est
   compté, critères, écart avec le relevé précédent, commande, éléments.
2. Total sans relevé, ancien, contredit ou liste incomplète : « **Total sans relevé** : … » dans le bandeau
   d'avertissement existant, avec la raison.
3. Total donné par l'utilisateur : rien.

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Réponse d'avant F-314, ou verdict illisible | Encart inchangé | — |
| Plus de 200 éléments | Les 200 premiers et « et N autres » | — |

---

## Critères d'acceptation

- [x] Total adossé ⇒ objet, critères, écart, commande et éléments lisibles sans quitter l'encart.
- [x] Total non adossé ⇒ avertissement ; « Copier » et « Marquer envoyé » restent actifs.
- [x] Le détail n'est jamais copié avec le message.
- [x] Même affichage au fil de l'eau et au rechargement.

---

## Périmètre

### Hors scope (explicite)

- Écran listant tous les relevés.
- Bouton « refaire le relevé ».

---

## Valeurs initiales

| Champ | Valeur initiale | Règle |
|-------|----------------|-------|
| `dated_counts.change_note` | vide | écart en clair avec le relevé précédent, posé à l'écriture |

## Contraintes de validation

Aucune saisie.

---

## Technique

### Endpoint(s)

Aucun : le verdict voyage déjà dans `factCheck`.

### Tables impactées

| Table | Opération | Notes |
|-------|-----------|-------|
| `dated_counts` | ajout de `change_note` | écrite une fois |

### Migration Liquibase

- [x] Oui — `314-03-dated-counts-change-note.xml`, réversible

### Composants Angular

- `shared/message-fact-check.ts` : lecture tolérante de `counts`.
- `chat/copy-block` : bandeau et ligne dépliable, jetons existants.

### Préoccupations transversales

Aucune.

---

## Plan de test

### Tests unitaires

- [x] `message-fact-check.spec.ts` : lecture, champs absents.
- [x] `copy-block.component.spec.ts` : adossé, sans relevé, dit par l'utilisateur, copie inchangée.
- [x] `CountCheckTest`, `DatedCountServiceTest` : écart et reste dans le verdict.

### Tests d'intégration

- [x] `DatedCountRepositoryIntegrationTest` : colonne relue.

### Isolation workspace

- [x] Non applicable — aucune lecture nouvelle.

---

## Dépendances

### Subfeatures bloquantes

- SF-314-01, SF-314-02.

### Questions ouvertes impactées

- Aucune.

---

## Notes et décisions

- **D1** Repli natif (`details`), accessible au clavier et au doigt ; une bulle ne tiendrait pas une liste d'éléments.
