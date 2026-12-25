# Mini-spec — F-305 / SF-305-01 Voir la consigne et les outils envoyés

## Identifiant
`F-305 / SF-305-01`

## Feature parente
`F-305` — Garder le raisonnement après une pause

## Statut
`in-review`

## Date de création
2026-12-20

## Branche Git
`feat/SF-305-01-empreinte-consigne-outils`

---

## Objectif
Chaque tour range l'empreinte de la consigne système et celle de la liste d'outils telles qu'envoyées. Une rupture du
raisonnement due à l'une ou à l'autre devient visible, Bedrock compris.

## Constat
Le fournisseur lie chaque bloc de raisonnement à `system` + `tools` + messages. L'empreinte du ruban (F-229) ignore
`system` et `tools`, et le diagnostic de cache du fournisseur (F-276) est retiré sur Bedrock. Une consigne qui change
(date du jour, `CLAUDE.md`, règles, carte, déploiement) écarte donc tout le raisonnement sans laisser de trace.

## Comportement attendu

### Cas nominal
1. Au premier appel du tour, la passerelle calcule deux hachages courts (SHA-256 tronqué à 16 caractères hexadécimaux) :
   - `system_hash` : la consigne système envoyée ;
   - `tools_hash` : la liste d'outils envoyée, sous forme canonique (nom, description, schéma JSON, dans l'ordre d'envoi).
2. Ils sont rangés dans `atelier_turn_measures` avec la mesure du tour.
3. La rupture du tour (`prefix_divergence_cause`) est classée :
   - `SYSTEM_CHANGED` si `system_hash` diffère de celui du tour précédent du même fil (même utilisateur, terminal, chantier) ;
   - sinon `TOOLS_CHANGED` si `tools_hash` diffère ;
   - sinon la cause calculée comme avant (F-229).
   Ces deux causes passent **avant** les autres : elles invalident tout le préfixe.
4. `docs/ops/mesure-par-tour.md` reçoit la requête « Raisonnement gardé après une pause » (tours après une pause de
   plus de 4 h, tout perdu / rien perdu, cause).

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Tour précédent sans empreinte (lignes d'avant SF-305-01, premier tour du fil) | Aucune comparaison ; cause calculée comme avant | — |
| Panne du calcul ou de l'écriture | Colonnes `NULL`, journal `debug` ; le tour n'est jamais affecté | — |
| Pas d'outils ou pas de consigne | Hachage de la chaîne vide (valeur stable) | — |

## Critères d'acceptation
- [x] Deux consignes identiques donnent la même empreinte ; un seul caractère différent la change.
- [x] L'ordre, la description ou le schéma d'un outil changent `tools_hash`.
- [x] Une consigne différente de celle du tour précédent ⇒ `SYSTEM_CHANGED`, même quand les messages sont prolongés à l'identique.
- [x] Outils seuls différents ⇒ `TOOLS_CHANGED`.
- [x] Sans empreinte précédente, la cause d'avant est rendue telle quelle.
- [x] Les colonnes sont écrites et relues par l'écrivain de mesure, filtrées par `user_id`.
- [ ] En prod (J+1) : `system_hash` renseigné sur les tours Bedrock.

## Périmètre
### Hors scope (explicite)
- Figer la consigne (SF-305-02).
- Figer les outils ou garder le ruban des tours sortis de la fenêtre (SF-305-03, conditionnelle).
- Tout contenu de la consigne ou des outils en base : uniquement des hachages.

## Valeurs initiales
Colonnes nullables, sans reprise : les lignes antérieures restent `NULL`.

## Contraintes de validation
Aucun champ saisi. Hachage : 16 caractères hexadécimaux (`varchar(16)`).

## Technique
### Endpoint(s)
Aucun.
### Tables impactées
`atelier_turn_measures` : `system_hash varchar(16)`, `tools_hash varchar(16)`.
### Migration Liquibase
- [x] `305-01-turn-measures-prefix-hashes.xml` (ajout de colonnes ; rollback : retrait).
### Classes
`PrefixHashes` (nouveau, `atelier.measure`), `RibbonDivergence` (causes `SYSTEM_CHANGED`, `TOOLS_CHANGED`,
`withPrefixChange`), `TurnMeasure.Ribbon` (deux champs), `TurnMeasureWriter` (écriture, `previousPrefixHashes`),
`AtelierChatService` (calcul au premier appel, rangement).

## Plan de test
### Tests unitaires
- [x] `PrefixHashesTest` — stabilité, sensibilité à un caractère, à l'ordre, à la description et au schéma ; valeurs nulles.
- [x] `RibbonDivergenceTest` — `withPrefixChange` : consigne puis outils, priorité, divergence nulle, sans changement.
### Tests d'intégration
- [x] `TurnMeasureWriterIntegrationTest` — colonnes écrites, empreintes du tour précédent relues par fil.
### Isolation
- [x] `TurnMeasureWriterIntegrationTest` — les empreintes d'un autre utilisateur ou d'un autre chantier ne sont jamais rendues.

## Dépendances
F-229, F-276 (livrées).

## Préoccupations transversales
| Préoccupation | Cochée | Composants impactés |
|---|---|---|
| Auth / Principal | Non | — |
| Contexte tenant | Non | — |
| Plans / limites | Non | — |
| Navigation / routing | Non | — |
