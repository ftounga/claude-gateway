# Mini-spec — [F-175 / SF-175-08] L'agent voit toutes les étapes ouvertes de son terminal

**Statut** : done — **Date** : 2026-12-28 — **Branche** : `feat/SF-175-08-toutes-les-etapes-designees`

## Objectif

Toute étape ouverte du terminal courant est au moins désignée dans le message du tour, et l'agent sait lire lui-même le
reste au lieu de le demander à l'utilisateur.

## Constat (28/12)

La note des attentes est bornée à 3 000 caractères et 30 lignes, les plus récentes d'abord ; le surplus est seulement
compté. Sur un sujet à 14 étapes numérotées, les 5 premières disparaissaient. L'agent n'avait **aucun** outil pour les
lire (`record_blocker`, `update_blocker` et `close_blocker` n'en listent aucune) : il a demandé à l'utilisateur de les
recopier.

## Comportement nominal

1. Les attentes de **ce terminal** passent en premier, de la plus ancienne à la plus récente (l'ordre des étapes).
2. Elles tiennent en entier dans 6 000 caractères : rien n'est abrégé.
3. Sinon, les moins pressées sont **abrégées** (état, échéance, clé ou id, début du texte) ; relances dues et échéances
   dépassées gardent leur ligne entière en priorité, puis les plus anciennes.
4. « Ailleurs sur le poste » vient après, dans la place qui reste sous 3 000 caractères et 30 lignes, comme avant.
5. Toute coupe se dit, chiffrée, avec le moyen de lire la suite : `read_blockers`.
6. **`read_blockers`** (nouvel outil, lecture seule) : une attente par `key` ou `id`, ou la liste entière de ce terminal
   ou du poste, par pages. Ouvert aussi en mode plan.

## Cas d'erreur

| Situation | Comportement |
|---|---|
| Trop d'attentes même abrégées (≈ 60 et plus) | le surplus est compté, avec `read_blockers` |
| Clé ou id inconnu, ou d'un autre compte | « Aucune attente… », rien d'autre |
| Portée ou rang de page invalide | erreur d'outil qui dit les valeurs admises |
| Attente fermée | dite fermée, avec son texte |
| Aucune attente | consigne inchangée à l'octet près |

## Critères d'acceptation

- [x] 14 étapes aux textes les plus longs admis : les 14 sont désignées, dans l'ordre 1 → 14.
- [x] Une échéance dépassée garde sa ligne entière.
- [x] La mention de coupe nomme `read_blockers` et dit de ne pas faire recopier.
- [x] `read_blockers` rend chaque attente une fois et une seule, page après page.
- [x] La note ne dépasse jamais 6 000 caractères.
- [x] Rien d'un autre compte ni d'un autre poste n'est lu.

## Valeurs et contraintes

| Borne | Valeur | Pourquoi |
|---|---|---|
| Note, attentes de ce terminal | 6 000 caractères | elle voyage à chaque tour ; atteinte seulement par un sujet chargé |
| Note, avec « ailleurs » | 3 000 caractères, 30 lignes | inchangé |
| Page de `read_blockers` | 12 000 caractères | un appel suffit presque toujours |

Coût : inchangé tant que la note tient sous 3 000 caractères ; au plus ≈ 1 000 tokens de plus par tour sinon.

## Hors périmètre

Le registre des accès, l'écran des attentes, l'ordre des étapes à l'écran.

## Technique

- **Endpoints, tables, migration, composants Angular** : aucun. Libellé de scène Jarvis pour l'outil (`GENERIQUE`).
- **Composants** : `TerminalActionTurnNote`, `TerminalActionToolCatalog`, `TerminalActionToolExecutor`,
  `AtelierChatService` (aiguillage, liste blanche du mode plan).
- La consigne système reçoit une phrase fixe (guide des attentes) : une seule réécriture du cache au déploiement.
- **Préoccupations transversales** : aucune ; même garde d'espace que les autres outils d'attente.

## Plan de test

- **Unitaires** : 14 étapes longues, 60, 200, priorité des urgentes, ordre, ailleurs après, mention, outil (une, liste,
  pages, inconnue, fermée, paramètres invalides), garde.
- **Boucle** : l'appel de l'outil est servi en mode ordinaire et en mode plan.
- **Isolation utilisateur** : lectures sous `user_id` et poste du terminal ; id d'un autre poste refusé (base de test).
