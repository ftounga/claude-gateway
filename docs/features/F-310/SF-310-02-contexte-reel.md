# Mini-spec — F-310 / SF-310-02 Seuils du contexte réglables, résumé sur la taille réelle

## Identifiant
`F-310 / SF-310-02`

## Feature parente
`F-310` — Un long fil reste fiable

## Statut
`in-review`

## Date de création
2026-12-25

## Branche Git
`feat/SF-310-02-contexte-reel`

---

## Objectif
Les seuils de nettoyage et de résumé du contexte se règlent par variables d'environnement, et le résumé peut être déclenché par la taille réelle de la conversation rejouée ; par défaut, rien ne change.

## Décision
Les **valeurs actuelles restent les défauts** (arbitrage du coordinateur, 2026-12-25). La simulation ne montre pas de gain à les changer, et aucun bénéfice de justesse n'est démontré.
Cette subfeature n'est **pas** un correctif des erreurs du modèle : sur 1 337 tours, aucun lien n'est visible entre taille du contexte et erreurs (p = 0,13).

## Faits
- Nettoyage actuel, fait par le fournisseur (`clear_tool_uses`) : au-delà de 200 000 jetons, garde 3 résultats, retire au moins 20 000 jetons. Chaque nettoyage réécrit le cache.
- Résumé actuel : au-delà de 120 000 jetons **estimés** sur le texte et les trajectoires coupées. Cette estimation ne voit pas le ruban envoyé (F-276), qui pèse l'essentiel.
- Fenêtre des modèles concernés (documentation du fournisseur, lue le 2026-12-25) : 1 million de jetons pour Opus 5.5, Opus 5 et Opus 4.8, sur l'API directe comme sur Bedrock. Les explorations et Jarvis n'utilisent pas cette politique. Bedrock limite en plus la requête à 20 Mo ; la plus grosse fenêtre rejouée relevée pesait environ 6,5 millions de caractères.
- **Les rubans ne sont rangés pour presque tous les tours que depuis le 18/12/2026** (de 0 à 35 % des tours par jour du 26/11 au 17/12). La semaine du 21/12 n'est donc pas forcément atypique : c'est le régime actuel. Les comparaisons avec les semaines d'avant sont faussées d'autant.

## Simulation

### Hypothèses
- Rejeu tour par tour des mesures de production (tailles seulement, aucun contenu), du 14 au 25/12/2026.
- 2,45 caractères de ruban par jeton (médiane sur 47 paires de tours sans nettoyage ; de 2,07 à 4,65 entre le 10e et le 90e centile) ; outils et consigne : 65 000 jetons.
- Un tour sans ruban rangé est rejoué avec son texte et sa trajectoire.
- Tarif du fournisseur, par million de jetons : lecture du cache 0,20 $, écriture 8 $. Sortie non comptée, supposée égale.
- Une reprise après plus d'une heure réécrit tout le contexte ; un résumé réécrit tout sauf outils et consigne.

### Calage
- Résumés du 21 au 25/12 : 21 simulés, 22 dans les journaux.
- Taille du contexte : l'estimation dépasse la mesure de **13 %** (médiane des tours mesurés entre 160 000 et 185 000 jetons, avant tout nettoyage). Les coûts sont corrigés de cet écart ; les tailles et les déclenchements du tableau ne le sont pas.

### Nettoyage repoussé en garde-fou, résumé sur la taille réelle
Écart = coût simulé moins coût réel de la même période.

| Seuil du résumé | Résumés 14-20/12 (18 aujourd'hui) | Écart | Résumés 21-25/12 (21 aujourd'hui) | Écart | Contexte médian / 90e centile, 21-25/12 |
|---|---|---|---|---|---|
| 400 000 | 8 | -1 $ | 42 | -10 $ | 356 k / 484 k |
| 450 000 | 5 | +9 $ | 38 | -2 $ | 374 k / 529 k |
| 500 000 | 4 | +11 $ | 28 | +9 $ | 416 k / 571 k |
| 550 000 | 3 | +31 $ | 25 | +45 $ | 445 k / 621 k |
| 600 000 | 3 | +39 $ | 19 | +65 $ | 496 k / 659 k |
| 650 000 | 2 | +45 $ | 18 | +61 $ | 481 k / 697 k |

- Tenir la fréquence actuelle des résumés demande environ 600 000 jetons, pour un surcoût estimé de 65 $ sur la semaine du 21/12.
- Les seuils sans surcoût doublent les résumés, donc font perdre de l'information.
- Pourquoi pas de gain : les réécritures évitées (~7,4 millions de jetons) sont compensées par ~370 millions de jetons relus en plus et par des reprises à froid sur un contexte deux fois plus gros.

### Seuils actuels, nettoyages moins nombreux et plus gros
Seul `clear_at_least` varie ; le résumé reste à la règle actuelle, donc leur nombre ne bouge pas.

| `clear_at_least` | Période | Coût simulé | Résumés | Nettoyages | Retiré au modèle |
|---|---|---|---|---|---|
| 20 000 (actuel) | 14-20/12 | 256 $ | 18 | 46 | 1,4 M jetons |
| 60 000 | 14-20/12 | 230 $ | 18 | 14 | 0,9 M |
| 100 000 | 14-20/12 | 226 $ | 18 | 4 | 0,4 M |
| 20 000 (actuel) | 21-25/12 | 656 $ | 21 | 169 | 5,1 M |
| 60 000 | 21-25/12 | 462 $ | 21 | 63 | 4,4 M |
| 100 000 | 21-25/12 | 440 $ | 21 | 35 | 3,8 M |

**Ces montants ne sont pas fiables.** Au réglage actuel, le simulateur trouve 656 $ là où la facture mesurée est de 380 $ (21-25/12), et 256 $ contre 310 $ (14-20/12) : il ne reproduit pas la façon dont le fournisseur choisit ses nettoyages. Seul le sens est à retenir : moins de nettoyages et moins d'information retirée, contre un contexte plus gros. Le gain éventuel ne peut être établi que par un essai mesuré.

## Comportement attendu

### Cas nominal
1. Quatre variables règlent les seuils (`app.atelier.context`) ; absentes, les valeurs d'avant s'appliquent.
2. `APP_ATELIER_CONTEXT_SUMMARY_TRIGGER_TOKENS` à 0 (défaut) : résumé selon la règle d'avant.
3. Au-dessus de 0 : le fil est résumé quand la conversation **telle qu'elle partirait** (rubans, raisonnement signé, images) dépasse ce seuil. Cette règle **remplace** l'ancienne, elle ne s'y ajoute pas. La jauge d'écran suit le seuil en vigueur.
4. `APP_ATELIER_CONTEXT_PRUNING=false` garde le dernier mot : aucun nettoyage.

### Cas d'erreur
| Situation | Comportement attendu |
|---|---|
| Valeur nulle ou négative | Valeur d'avant ; le garde-fou n'est jamais coupé par une faute de frappe. |
| Contexte refusé car trop long | Inchangé : résumé, puis une relance. |
| Idem, seuil réel réglé, et les derniers tours gardés débordent à eux seuls | Relance avec les trajectoires bornées de ces tours, sans leurs rubans. |
| Second refus | Inchangé : message clair. |

## Critères d'acceptation
- [x] Sans variable, la requête, la politique de nettoyage et le déclenchement du résumé sont identiques, même avec 1,2 million de jetons de rubans.
- [x] Sans variable, un débordement irréductible rend le même message qu'avant, sans relance ajoutée.
- [x] Les quatre variables sont lues depuis `application.yml`.
- [x] Seuil réel réglé : pas de résumé en dessous, un résumé au-dessus.
- [x] Un débordement causé par les rubans est résumé puis relancé ; le résumé ne reçoit pas les rubans.
- [x] Si les tours gardés débordent seuls, la relance part sans leurs rubans.

## Périmètre
### Hors scope
- Changer un défaut, déployer, modifier la configuration de production.
- La consigne augmentée rejouée à chaque tour (~10 000 jetons par tour) : constat transmis, non traité.

## Contraintes de validation
| Champ | Règle | Défaut |
|---|---|---|
| `APP_ATELIER_CONTEXT_CLEAR_TRIGGER_TOKENS` | entier > 0 | 200000 |
| `APP_ATELIER_CONTEXT_CLEAR_KEEP` | entier > 0 | 3 |
| `APP_ATELIER_CONTEXT_CLEAR_AT_LEAST` | entier > 0 | 20000 |
| `APP_ATELIER_CONTEXT_SUMMARY_TRIGGER_TOKENS` | entier ≥ 0, 0 = règle d'avant | 0 |

## Technique
- Endpoints : aucun. Tables : aucune. Migration : non applicable. Écran : aucun changement (la jauge existante lit le seuil en vigueur).
- Composants : `AtelierContextProperties` et `ReplaySize` (nouveaux), `AtelierConfig`, `AtelierChatService`, `AtelierCompactionService`, `AtelierThreadContextService`, `AgentImageFitter.visualTokens`.
- Préoccupations transversales : aucune (ni authentification, ni tenant, ni plans, ni navigation).

## Plan de test
- Unitaires : `AtelierContextPropertiesTest`, `ReplaySizeTest`, `AtelierChatServicePromptOverflowTest`, `AtelierChatServiceContextTest`, `AtelierThreadContextServiceTest` ; non-régression de la compaction et du ruban.
- Intégration : aucun endpoint touché.
- Isolation : aucune nouvelle lecture ; les rubans restent lus par `user_id` (vérifié dans le test).

## Dépendances
`SF-310-01` (jetons visuels d'une image).

## Notes et décisions
- Mesure à J+7 et retour arrière : `docs/ops/F-310-contexte-long-fil.md`.
- Limite connue : un appel de l'Atelier est plafonné à 30 millions de jetons par tour (`APP_ATELIER_MAX_TURN_TOKENS`). Avec un contexte de 600 000 jetons, il serait atteint en une cinquantaine d'étapes.
