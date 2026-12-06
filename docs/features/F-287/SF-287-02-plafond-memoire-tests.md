# Mini-spec — F-287 / SF-287-02 Plafond mémoire des JVM de test, fixé par la mesure

## Identifiant

`F-287 / SF-287-02`

## Feature parente

`F-287` — Moins de contextes Spring dans les tests

## Statut

`in-progress`

## Date de création

2026-12-06

## Branche Git

`feat/SF-287-02-plafond-memoire-tests`

---

## Objectif

Borner la mémoire de chaque JVM de test backend (`-Xmx` dans `argLine`, et/ou taille du cache de contextes
Spring) **seulement** à la valeur que la mesure montre sans perte : ni plus lente, ni moins parallèle, ni rouge.

---

## Comportement attendu

### Cas nominal

1. Mesure comparée sur la CI GitHub, **dans un même run** (matrice temporaire de jobs backend), de variantes
   d'`argLine` : référence (aucun plafond), `-Xmx` à plusieurs niveaux, `spring.test.context.cache.maxSize`
   réduit. Indicateurs : vert/rouge, durée Maven, contextes démarrés, pic RSS par JVM (`scripts/mesure-tests.sh`).
2. Règle de décision (fixée AVANT la mesure) : on retient le plafond le plus bas qui est **vert** et dont la
   durée ne dépasse pas la référence de plus de 5 % (bruit d'un run GitHub), à contextes égaux. Si aucune
   variante ne satisfait la règle → **aucun plafond** (décision documentée).
3. Le plafond retenu va dans `backend/pom.xml` comme propriété `argLine` (surchargeable par `-DargLine`) ;
   `forkCount=0.5C` et `reuseForks=true` **inchangés** (le parallélisme n'est pas réduit).
4. La matrice temporaire est retirée avant merge ; `ci.yml` revient à un seul job backend.

### Cas d'erreur

| Situation | Comportement attendu |
|---|---|
| `OutOfMemoryError` / fork tué sous un plafond | Variante rejetée |
| Variante plus lente de > 5 % | Variante rejetée |
| `maxSize` réduit ⇒ plus de contextes démarrés | Variante rejetée (on recrée des contextes = plus lent) |

---

## Critères d'acceptation

- [ ] CA1 — Tableau des variantes (vert, durée, contextes, pic RSS) dans la PR.
- [ ] CA2 — Plafond retenu (ou « aucun ») justifié par la règle ci-dessus.
- [ ] CA3 — `forkCount`/`reuseForks` inchangés ; CI verte avec le plafond retenu.
- [ ] CA4 — `ci.yml` sans matrice temporaire au merge.

---

## Périmètre

### Hors scope

- Regroupement des configurations (SF-287-01, fait).
- Changer le ramasse-miettes, le nombre de forks, ou le code de production.

---

## Contraintes de validation / Technique

Sans objet (aucun endpoint, table, migration). Fichiers : `backend/pom.xml`, `.github/workflows/ci.yml` (temporaire),
`project-governance/playbooks/testing-strategy.md` (une ligne : le plafond et sa raison).

---

## Plan de test

- Le run de matrice lui-même (CA1) ; run final sans matrice, vert (CA3, CA4).
- Isolation utilisateur : sans objet.

---

## Préoccupations transversales

Aucune.

---

## Dépendances

SF-287-01 mergée (mesure intégrée à la CI).
