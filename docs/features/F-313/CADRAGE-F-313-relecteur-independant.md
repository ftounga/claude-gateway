# Cadrage F-313 — Un relecteur indépendant contrôle chaque message sur les preuves

> Demande du PO du 25/12/2026, urgente : des informations fausses sont parties chez ses collègues.

## 1. Ce que dit la mesure (146 messages préparés, 20-25/12)

- 32 % des messages préparés contiennent une erreur ; 14 des 47 marqués envoyés.
- L'agent n'invente pas : il choisit, compte ou interprète mal une valeur réelle, ou laisse sa réserve hors du
  message. La bonne donnée était plusieurs fois déjà dans les sorties d'outils.
- La porte F-304 vérifie qu'une valeur **figure** dans une source ; elle ne voit pas une valeur réelle mal employée.
- Un essai de relecteur (message + preuves, sans la conversation) a retenu 9 fautifs sur 20 pour la bonne raison et
  2 sains sur 16 à tort. Il ne suffit pas seul, et certains lots contenaient des preuves postérieures au message.

## 2. Décision

Un **second appel**, séparé de l'agent, relit chaque bloc ```` ```message ````/```` ```mail ```` avec les preuves
disponibles **à l'instant du message**. Il rend un constat structuré, il ne réécrit jamais. Il est livré en
**observation** : il enregistre et ne montre rien. Le montrer est une décision mesurée (§5).

| Constat | Sens |
|---|---|
| `CONTREDIT` | une preuve dit autre chose que le message |
| `RESERVE_ABSENTE` | un doute connu (preuve ou reste de la réponse) manque dans le message |
| `NON_SOUTENU` | la mesure faite ne permet pas la conclusion écrite (filtre, périmètre, liste coupée, erreur) |
| aucun | rien à signaler |

## 3. Ce qui existe et ce qui est repris

- `MessageBlocks` (F-211) : même découpage que l'écran, même rang de bloc.
- `AtelierToolTrace` : sorties d'outils du tour et des réponses précédentes (têtes de 8 000 caractères).
- `AIProvider` et sa bascule Bedrock (F-277) : aucun appel direct à un fournisseur.
- `UsageLedgerService.recordAnnex` (F-224) : coût dans `usage_turns`, hors quota.
- Le juge de gouvernance (F-94) : conclusion après `===VERDICT===`, matière traitée comme une donnée.

## 4. Choix structurants

- **D1 — Le reste de la réponse est montré, à part.** Sans lui, une réserve laissée hors du message est invisible.
  Il est étiqueté « parole de l'agent, jamais une preuve » et ne sert qu'à `RESERVE_ABSENTE`. La conversation, elle,
  n'est pas transmise (seules les paroles de l'utilisateur comptent comme preuves).
- **D2 — Citations vérifiées par la passerelle.** Un constat dont le passage n'est pas dans le message, ou dont la
  preuve n'est pas dans le dossier remis, est écarté et compté. C'est la garde contre un relecteur qui invente.
- **D3 — Aucune preuve postérieure.** Le dossier est borné par l'instant d'enregistrement de la réponse.
- **D4 — Justesse avant coût** : par défaut, le modèle de la Forge (`app.atelier.model`), et un dossier large.
- **D5 — Jamais en travers** : après l'enregistrement de la réponse, sur des fils dédiés. Tout échec laisse le
  message intact et s'écrit `NON_RELU` avec sa cause.
- **D6 — Provider-First** : on ne réimplémente aucune capacité, on pose une seconde question au fournisseur.

## 5. La règle d'activation

Sur des messages codés à la main **sans voir les verdicts** : au moins **40 %** des fautifs retenus **pour la bonne
raison**, et moins de **15 %** des sains retenus à tort. Un fautif non relu compte comme manqué. Procédure et
requêtes : `docs/ops/F-313-mesure-relecteur.md`.

## 6. Découpage

| SF | Contenu | Charge |
|---|---|---|
| SF-313-01 | Relecteur, dossier de preuves, table, observation, mesure | 2 j |
| SF-313-02 | Mode actif derrière le réglage : avertissement avant « Copier », « Marquer envoyé », « Déposer dans Teams » | 1 j |

Hors périmètre : relance de l'agent sur un constat, correction automatique, contrôle du texte hors des blocs,
terminal Teams.
