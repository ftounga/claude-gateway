# Mini-spec — F-287 / SF-287-02 Plafond mémoire des JVM de test, fixé par la mesure

## Identifiant

`F-287 / SF-287-02`

## Feature parente

`F-287` — Moins de contextes Spring dans les tests

## Statut

`done`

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

---

## Mesure (CI GitHub, `ubuntu-latest`, variantes jouées EN PARALLÈLE dans un même run)

| Série / run | Variante (`argLine`) | Résultat | Durée `verify` | Contextes | Pic RSS / JVM |
|---|---|---|---|---|---|
| 1 / 47701769918 | référence (aucun plafond) | vert | 8 min 08 | 93 | 5 452 Mo |
| 1 | `-Xmx1g` | **rouge** (OutOfMemoryError) | — | — | 2 110 Mo |
| 1 | `-Xmx1536m` | **rouge** (OutOfMemoryError) | — | — | 2 671 Mo |
| 1 | `-Xmx2g` | **rouge** (OutOfMemoryError, interrompu) | — | — | — |
| 1 | `-Xmx3g` | vert | 8 min 54 (+9 %) | 93 | 4 637 Mo |
| 1 | cache 16 seul | vert | 10 min 48 | 93 | 5 437 Mo |
| 2 / 47703995300 | référence | vert | 10 min 09 | 92 | 5 451 Mo |
| 2 | `-Xmx3g` | vert | 9 min 51 | 91 | 4 569 Mo |
| 2 | cache 16 + `-Xmx2g` | vert | 6 min 46 | 92 | 3 432 Mo |
| 2 | cache 16 + `-Xmx1536m` | vert | 10 min 29 | 95 | 3 028 Mo |
| 2 | cache 8 + `-Xmx1536m` | vert | 9 min 40 | 93 | 2 679 Mo |
| 2 | cache 8 + `-Xmx1g` | vert | 7 min 36 | 94 | 2 384 Mo |
| 3 / 47705560295 | référence ×2 | vert | 7 min 20 / 8 min 01 | 90 / 92 | 5 305 / 5 564 Mo |
| 3 | **cache 8 + `-Xmx1536m` ×2** | vert | **7 min 36 / 7 min 28** | 94 / 94 | **2 956 / 2 801 Mo** |
| 3 | cache 8 + `-Xmx1g` ×2 | vert | 8 min 03 / 8 min 12 | 94 / 92 | 2 368 / 2 389 Mo |

**Lecture** : le bruit d'un run GitHub à l'autre est grand (référence de 7 min 20 à 10 min 09) ; seule la
comparaison DANS un même run est probante. Un plafond seul échoue (32 contextes en cache ne tiennent pas
sous 2 Go) ; un plafond n'est sûr qu'avec un cache de contextes réduit. Réduire le cache à 8 ne recrée
presque rien (+1 à +3 contextes, dans le bruit) : les classes d'une même configuration se suivent.

## Décision

**`-Xmx1536m -Dspring.test.context.cache.maxSize=8`** (propriété `argLine` de `backend/pom.xml`) :
vert sur 3 exécutions, durée moyenne 8 min 15 contre 8 min 30 pour la référence sur les mêmes runs (pas de
ralentissement), **pic par JVM divisé par deux (≈ 2,8 Go contre ≈ 5,4 Go)**. `-Xmx1g` fonctionne aussi mais
sans marge (OOM sans cache réduit, pic à 2,4 Go déjà) : écarté pour la sécurité de la suite qui grandit.
`forkCount=0.5C` / `reuseForks=true` inchangés.
