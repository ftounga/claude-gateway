# Mini-spec — [F-314 / SF-314-01] Relevé daté et contrôle des totaux d'un message

## Identifiant

`F-314 / SF-314-01`

## Feature parente

`F-314` — Un total vient toujours du même relevé daté

## Statut

`in-progress`

## Date de création

2026-12-25

## Branche Git

`feat/SF-314-01-releve-date`

---

## Objectif

Un total écrit dans un message prêt à partir est calculé par la passerelle depuis les éléments d'un relevé identifié et
daté, ou il est signalé.

---

## Comportement attendu

### Cas nominal

1. **Relever.** `bash` accepte `releve: { objet, criteres }`. Convention : une ligne de sortie = un élément ; après une
   tabulation, un groupe facultatif. La passerelle compte les éléments distincts, au total et par groupe, puis range le
   relevé. Le résultat rendu au modèle commence par le total calculé.
2. **Comparer.** Le précédent est le dernier relevé du même poste dont l'objet porte les mêmes mots (Jaccard ≥ 0,6). Le
   résultat dit l'écart : ajoutés, retirés, critères ou commande changés. Un objet voisin est nommé, jamais fusionné.
3. **Contrôler.** À la fin normale du tour, pour chaque compte d'un bloc message/mail :

| Situation | Verdict |
|---|---|
| Égal au total ou au groupe du dernier relevé de l'objet, relevé de moins d'une heure, ou date du relevé dans le message | adossé |
| Dit par l'utilisateur dans l'heure | accepté |
| Égal au dernier relevé, mais vieux de plus d'une heure et non daté dans le message | à refaire ou à dater |
| Relevé du même objet avec un autre total | contredit par le relevé |
| Aucun relevé, compte ≥ 4 | sans relevé |
| Aucun relevé, compte < 4 | ignoré |

4. **Liste.** Un message qui énumère au moins la moitié des éléments d'un relevé qu'il cite, mais pas tous, est signalé
   avec les éléments manquants, sauf s'il annonce un extrait (« dont », « par exemple », « notamment »).
5. **Relancer une fois**, dans la même relance que F-304 si elle a lieu ; au second passage, bandeau « Total sans
   relevé » joint à la réponse. Sans `bash` dans le tour (mode réponse), pas de relance : bandeau seul.
6. Le verdict est rangé sous `terminalJson.factCheck.blocks[].counts` (lu par SF-314-03).

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Code de sortie non nul, appel en échec | Relevé refusé, raison dite au modèle | — |
| Sortie tronquée | Relevé refusé : un relevé partiel n'est pas un relevé | — |
| Ligne d'erreur ou ligne « Total : N » dans la sortie | Relevé refusé, ligne nommée par son rang | — |
| Plus de 5 000 éléments | Relevé refusé | — |
| `objet` ou `criteres` vide | Relevé refusé, la commande a quand même tourné | — |
| Commande en arrière-plan | Relevé refusé | — |
| Panne de base | Le tour continue ; aucun relevé ; journal sans contenu | — |
| Coupe-circuit baissé | `bash` et réponse identiques à avant | — |

---

## Critères d'acceptation

- [x] Le total rendu et rangé vient du nombre de lignes, jamais d'un nombre donné par le modèle.
- [x] 10 éléments puis 9 : le résultat nomme l'élément retiré, et dit si le critère ou la commande a changé.
- [x] « 10 sites » alors que le dernier relevé en compte 9 ⇒ une relance ; corrigé ⇒ aucun bandeau.
- [x] « 75 candidats » sans relevé ⇒ une relance, puis bandeau si rien ne change ; jamais plus d'une relance.
- [x] Une heure, un port, « 3 LB », un nombre dit par l'utilisateur ⇒ rien.
- [x] Un relevé d'un autre utilisateur n'est jamais lu.
- [x] Coupe-circuit baissé ⇒ schéma de `bash`, résultats et réponse inchangés.

---

## Périmètre

### Hors scope (explicite)

- Messages déjà envoyés (SF-314-02) ; affichage sur l'encart (SF-314-03).
- Texte hors des blocs, terminal Teams, Jarvis, projets sans poste, sous-tâches déléguées.
- Juger si la commande choisie est la bonne : elle est montrée, avec ses critères.

---

## Valeurs initiales

| Champ | Valeur initiale | Règle |
|-------|----------------|-------|
| `app.atelier.releve.enabled` | `true` | `APP_ATELIER_RELEVE_ENABLED` |
| `app.atelier.releve.fresh-minutes` | `60` | `APP_ATELIER_RELEVE_FRESH_MINUTES`, borné 5-1440 (compromis PO F-304) |
| `app.atelier.releve.min-count` | `4` | `APP_ATELIER_RELEVE_MIN_COUNT`, borné 2-1000 |

---

## Contraintes de validation

| Champ | Obligatoire | Longueur max | Format | Unicité | Message d'erreur |
|-------|-------------|-------------|--------|---------|-----------------|
| `objet` | oui | 200, coupé | texte | non | « objet et critères sont requis » |
| `criteres` | oui | 1 000, coupé | texte | non | idem |
| élément | — | 300, coupé pour l'affichage ; l'unicité se juge sur le texte entier | une ligne | par relevé | — |

---

## Technique

### Endpoint(s)

Aucun.

### Tables impactées

| Table | Opération | Notes |
|-------|-----------|-------|
| `dated_counts` | création, INSERT, SELECT | `user_id`, `workspace_id` (FK cascade), `host_id`, objet, clé, critères, commande, total, éléments (JSON), date, type d'écart |
| `atelier_messages` | SELECT | paroles de l'utilisateur de la fenêtre, filtre `(workspace_id, user_id)` |

### Migration Liquibase

- [x] Oui — `314-01-dated-counts.xml`, réversible (`dropTable`)

### Composants

- `fr.claudegateway.atelier.releve` : `CountListing` (sortie → éléments, pur), `CountClaims` (comptes d'un message,
  pur), `CountDelta` (écart, pur), `CountCheck` (verdict et textes, pur), `DatedCount` + dépôt, `DatedCountService`.
- `AtelierChatService` : paramètre de `bash`, enregistrement après la commande, contrôle avant la porte F-304, bandeau.

### Préoccupations transversales

Aucune : ni auth, ni résolution du tenant, ni plans, ni navigation.

---

## Plan de test

### Tests unitaires

- [x] `CountListingTest` : doublons, groupes, CRLF, vide, ligne d'erreur, ligne de total, plafond.
- [x] `CountClaimsTest` : comptes reconnus et exclus.
- [x] `CountDeltaTest` : ajouts, retraits, critère, commande, premier relevé.
- [x] `CountCheckTest` : chaque ligne du tableau des verdicts ; liste incomplète ; textes.
- [x] `DatedCountServiceTest` : refus, panne de base, coupe-circuit, filtre utilisateur et poste.

### Tests d'intégration

- [x] `DatedCountRepositoryIntegrationTest` : migration, écriture, relecture.
- [x] `AtelierChatServiceDatedCountTest` : relance puis correction ; bandeau ; relance commune avec F-304 ; schéma de
      `bash` avec et sans coupe-circuit.

### Isolation workspace

- [x] Applicable — un relevé d'un autre utilisateur, sur le même poste, n'est pas rendu.

---

## Dépendances

### Subfeatures bloquantes

- F-304, F-211 — terminées.

### Questions ouvertes impactées

- Aucune.

---

## Notes et décisions

- **D1** Un paramètre de `bash`, pas un nouvel outil : même permission, même audit, aucun runner à mettre à jour.
- **D2** Seuil de 4, choisi par mesure sur les 149 messages du corpus : 13 des 18 messages au compte non recalculé sont
  vus, contre 12 au seuil 5, pour un message sain de plus. Le seuil 3 en voit 15, mais par hasard (un autre nombre du
  message), et signale 8 messages sains de plus.
- **D3** La note est placée en tête du résultat : la trajectoire rejouée ne garde que la tête d'une longue sortie.
- **D4** Les relevés sont comparés par poste, pas par terminal : un même objet est compté depuis plusieurs sujets.
