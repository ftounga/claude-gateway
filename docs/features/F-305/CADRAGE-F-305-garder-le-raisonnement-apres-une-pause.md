# CADRAGE F-305 — Garder le raisonnement après une pause

**Statut :** cadrage du 2026-12-20 · **Demande PO (2026-12-20)** : feu vert pour diagnostiquer, cadrer, développer et livrer.
Origine : audit `docs/audits/AUDIT-2026-12-20-erreurs-agent-edenred.md`, remède n° 2 (« rouvrir la perte de raisonnement
entre deux tours »).

**Règle qui gouverne :** justesse avant coût. Le modèle ne voit jamais moins qu'aujourd'hui. Il retrouve le raisonnement
de ses tours passés et continue de voir la consigne à jour.

## 1. Constat (prod, rapporté par l'audit et le PO)

- F-276 (rejeu du ruban envoyé) et SF-277-04/05/06 (liaison du raisonnement sur Bedrock) **fonctionnent pendant une
  conversation suivie** : `thinking_dropped` reste constant pendant que `thinking_replayed` augmente.
- **Après une pause (la nuit), ou quand `ribbon_replayed_turns = 0`**, on mesure `thinking_dropped = thinking_replayed` :
  tout le raisonnement passé est écarté (`prefix_binding_mismatch`). Exemples : sujet data-platform le 18/12 à 10:11,
  sujet reporting-securite le 18/12 de 22:29 à 22:42 (poste EDENRED).
- 18 et 19/12 : 40 tours sur 40 perdent **une partie** du raisonnement (708 blocs écartés sur 1 013 envoyés le 18/12).

## 2. Cause trouvée (lue dans le code, cohérente avec les deux constats)

Le fournisseur lie chaque bloc de raisonnement à **tout ce qui le précédait** quand il a été produit : la consigne système
(`system`), la liste des outils (`tools`) **et** les messages. F-276 a rendu les **messages** append-only. Il n'a rien fait
pour la **consigne système**, que nous rebâtissons à chaque tour (`AtelierChatService.buildPrompt`). Or elle contient des
éléments qui changent hors de la conversation :

| Élément de la consigne système | Quand il change | Code |
|---|---|---|
| **« Date du jour : AAAA-MM-JJ »** (bloc Environnement) | **à minuit, à chaque fois** | `environmentBlock` → `AtelierEnvironmentBlock.runner/sandbox(LocalDate.now(), …)` |
| `CLAUDE.md` du sujet, `GOUVERNANCE.md` du poste et du sujet, règles « tous mes postes » (F-266), paquet de gouvernance | dès qu'un de ces fichiers ou règles est modifié (par l'agent, le PO ou un `apply`) | `promptFile`, `hostGovernanceFile`, `accountGovernance.promptBlock`, `governanceRules` |
| Sommaire de la carte du poste (titres) | dès qu'une note ou une section est ajoutée à la carte | `hostOutline` → `hostKnowledge.outlineFor` |
| Doctrines et guides (littéraux) | à chaque déploiement qui en modifie un (ex. SF-172-09 le 20/12) | constantes de `AtelierChatService` et des catalogues |
| Directive du mode « Réponse/Plan » | quand le PO change de mode | `ANSWER_PLAN_DIRECTIVE` |

Le guide officiel (« preserved thinking », cause `system_rerendered`, tier 1) classe exactement ce cas : *une consigne
système rebâtie avec un contenu propre à la requête (date, fichiers d'instructions…) invalide tous les blocs de
raisonnement produits avant le changement*. Le remède documenté : **rendre la consigne une fois, la garder avec la
conversation, la rejouer à l'identique, et envoyer les changements comme un message ajouté**.

**Pourquoi c'est « après une pause ».** Le premier tour d'une nouvelle journée porte une autre date : tous les blocs des
jours précédents sont écartés (`dropped = replayed`). Ensuite, ces blocs restent écartés à **chaque** tour suivant, tant
qu'ils sont rejoués. C'est la « partie perdue » constante de 40 tours sur 40. En journée, une modification de
`CLAUDE.md`, d'une règle ou de la carte, ou un déploiement, produit le même effet. Le cas de reporting-securite à 22:29
(même jour) relève de ces causes-là. Le déploiement du 18/12 au soir est à vérifier (§ 5).

**Pourquoi la mesure actuelle ne le voit pas.**
- L'empreinte du ruban (F-229) ne couvre que les messages, « hors consigne système et outils ».
- Le diagnostic de cache du fournisseur (F-276, `first_cache_miss_reason`, qui dirait `system_changed`) n'existe que
  sur l'API Anthropic. Le canal Bedrock le retire (`BedrockRequestAdapter.DROPPED_FIELDS`). Depuis le 26/11, tout passe
  par Bedrock : la cause est donc invisible.

## 3. Causes écartées ou secondaires (falsifiées sur d'autres chemins)

| Piste | Verdict |
|---|---|
| Rubans perdus après un redémarrage de pod | **Écartée** : les rubans sont en base (`atelier_messages.sent_ribbon`), pas en mémoire. |
| Expiration des rubans | **Écartée** : aucune durée de vie. Seule la compaction les purge (`purgeBefore`), et c'est une frontière déclarée. |
| Modèle de repli (Opus 5, Opus 4.8) | **Écartée pour EDENRED** : l'audit ne trouve aucun repli dans `usage_turns`. Un repli écarterait d'ailleurs pour la raison `model_binding_mismatch`, pas `prefix_binding_mismatch`. |
| Canal Bedrock qui retire les outils serveur | **Stable en mode Bedrock seul** (même retrait à chaque appel). Un aller-retour Anthropic ↔ Bedrock dans une même conversation change la liste d'outils (`tool_set_changed`) : c'est mesuré par SF-305-01. |
| Compaction (F-117) | **Frontière légitime** : le résumé remplace l'historique, et la perte y est attendue. Mesurée (`COMPACTION`). |
| Palier de la fenêtre des trajectoires (F-134, tous les 12 tours) | **Cause secondaire réelle, sans lien avec la pause** : un tour qui sort de la fenêtre passe de son ruban à son texte seul. C'est une modification au milieu de l'historique, qui écarte le raisonnement des tours suivants. Déjà mesurée (`prefix_divergence_cause = 'WINDOW_MOVED'`). Traitement conditionnel à la mesure (SF-305-03). |
| Liste d'outils qui change (capacités du runner, droits, mode Plan) | **Possible, non prouvée** : les capacités sont en base et stables, mais le mode « Réponse/Plan » retire les outils qui modifient. Mesurée par SF-305-01. Traitement conditionnel (SF-305-03). |

## 4. Remède

| SF | Objet | Estimation |
|---|---|---|
| **SF-305-01** | **Voir la consigne et les outils** : à chaque tour, ranger l'empreinte (hachage court, sans contenu) de la consigne système et de la liste d'outils **telles qu'envoyées**, et classer la rupture `SYSTEM_CHANGED` / `TOOLS_CHANGED` quand elles diffèrent du tour précédent du même fil. Fonctionne sur Bedrock. | ≤ 1 j |
| **SF-305-02** | **Consigne figée par conversation** : la consigne du premier tour d'une conversation est rangée et renvoyée à l'identique aux tours suivants. Ce qui a changé depuis (date, `CLAUDE.md`, règles, carte, doctrines) est annoncé **une fois**, dans le message du tour, sous forme de lignes retirées et ajoutées. Ce message fait partie du ruban et sera rejoué à l'identique. On refige à une frontière déclarée (compaction, remise à zéro), ou si l'écart dépasse 20 000 caractères. Coupe-circuit `APP_ATELIER_FREEZE_SYSTEM`. | ≤ 2 j |
| SF-305-03 *(conditionnelle)* | Si la mesure J+7 montre `WINDOW_MOVED` ou `TOOLS_CHANGED` fréquents : garder le ruban des tours sortis de la fenêtre, ou figer les outils. | à chiffrer |

**Justesse** : le modèle reçoit toujours l'information à jour. La date du jour, une règle modifiée ou une doctrine
nouvelle lui parviennent dans le message du tour, au lieu de remplacer silencieusement la consigne. Il garde en plus son
raisonnement passé. Il ne voit jamais moins.

**Coût** : la consigne figée rend le préfixe plus stable, donc plus de relectures de cache et moins de réécritures. Une
réserve : les sujets d'un même poste partagent la partie commune de la consigne (F-301). Après un déploiement, chaque
conversation garde sa version jusqu'à sa prochaine compaction, ce qui peut réduire ce partage. Rien n'est promis en
euros : le bilan à J+7 tranche.

**Préfixe stable** : rien de volatil n'entre dans la consigne système. L'annonce des changements va dans le message.

## 5. Mesures

### Avant mise en ligne (à lancer par le PO, lecture seule)

Part des tours qui perdent tout, selon qu'ils suivent une pause de plus de 4 h :

```sql
WITH t AS (
  SELECT occurred_at, thinking_replayed, thinking_dropped, prefix_divergence_cause, ribbon_replayed_turns,
         occurred_at - lag(occurred_at) OVER (PARTITION BY user_id, workspace_id, chantier_number
                                              ORDER BY occurred_at) AS ecart
  FROM atelier_turn_measures
  WHERE occurred_at > now() - interval '14 days' AND thinking_replayed > 0)
SELECT ecart > interval '4 hours' AS apres_pause, date(occurred_at) = date(occurred_at - ecart) AS meme_jour,
       count(*) AS tours,
       count(*) FILTER (WHERE thinking_dropped >= thinking_replayed) AS tout_perdu,
       count(*) FILTER (WHERE thinking_dropped = 0) AS rien_perdu
FROM t GROUP BY 1, 2 ORDER BY 1, 2;
```

Attendu si la cause est la bonne : `tout_perdu` concentré sur `meme_jour = false` (changement de date). Les cas
« même jour » à recouper avec les déploiements (`kubectl rollout history`) et les écritures de `CLAUDE.md`,
`GOUVERNANCE.md` ou de la carte.

### Après mise en ligne de SF-305-01 et SF-305-02 (bilan J+7)

La requête est dans `docs/ops/mesure-par-tour.md` (§ « Raisonnement gardé après une pause », ajouté par SF-305-01).
Cibles :
- `tout_perdu` des tours `apres_pause` proche de 0, hors compaction ;
- `prefix_divergence_cause = 'SYSTEM_CHANGED'` proche de 0 ;
- `thinking_dropped` proche de 0 en régime établi (cible de l'audit).

## 6. Contraintes

- **Provider Independence** : l'empreinte et le gel se calculent sur les types neutres (`String system`, `AgentTool`).
  Aucun code Anthropic ou Bedrock n'est modifié.
- **Isolation** : la consigne figée est rangée par `user_id` + terminal. Toute lecture est filtrée par `user_id`.
- **Mesure** : des hachages et des nombres, jamais de contenu (règle F-188).
- **Préoccupations transversales** (auth, tenant, plans, navigation) : aucune.
- Hors périmètre : récupérer le raisonnement déjà perdu (il n'est plus rejouable) ; la vérification automatique avant
  un message (remède n° 1 de l'audit) ; « déjà envoyé » (remède n° 3).
