# Mini-spec — [F-304 / SF-304-01] Contrôle des faits avant un message à partir

## Identifiant

`F-304 / SF-304-01`

## Feature parente

`F-304` — Fraîcheur et vérification des informations

## Statut

`ready`

## Date de création

2026-12-20

## Branche Git

`feat/SF-304-01-controle-des-faits`

---

## Objectif

À la fin normale d'un tour, la passerelle vérifie que chaque fait vivant (heure, date, nombre, clé de ticket,
état) d'un bloc ```` ```message ````/```` ```mail ```` a été relu dans l'heure ; sinon elle relance l'agent une fois,
puis marque le message « Non vérifié ».

---

## Comportement attendu

### Cas nominal

1. Le modèle rend la main de lui-même (branche « tour fini » de la boucle, après la porte F-296).
2. `MessageFactGate.check(userId, workspace, reply, turnResults, turnUserTexts)` :
   - découpe la réponse avec `MessageBlocks.parse` (mêmes blocs que l'écran) ; aucun bloc ⇒ verdict vide, rien ;
   - extrait les faits de chaque bloc (objet + corps ; destinataire exclu) avec `MessageFacts.factsOf` (pur) ;
   - rassemble les **sources** : résultats d'outils non en erreur du tour en cours ; résultats d'outils des
     réponses de ce terminal créées depuis `window-minutes` (60) ; textes de l'utilisateur du tour et des messages
     utilisateur de la même fenêtre ;
   - un fait est **relu** si sa forme normalisée apparaît dans une source (voir règles) ; il garde le libellé de
     sa source (« lu par bash », « dit par vous ») et l'heure de lecture.
3. Premier contrôle avec des faits non relus ⇒ la réponse est rejouée au modèle (comme F-296) et un message
   utilisateur `[Contrôle des faits de la gateway] …` liste, par bloc, les faits à relire ; la boucle continue.
   Une ligne « Contrôle des faits » s'ajoute au relevé du tour (bloc de contrôle, comme F-296).
4. Second contrôle (après la relance) : plus de relance. Les faits encore non relus ⇒ bandeau joint à la
   réponse : `**Non vérifié — contrôle des faits** : …`.
5. Le verdict du dernier contrôle est rangé dans le relevé du tour (`terminalJson.factCheck`), pour l'écran
   (SF-304-03) : par bloc, faits non relus et faits relus avec source et heure.
6. Journal : `Contrôle des faits : N bloc(s), K fait(s) non relu(s), relance=oui|non` — des nombres, jamais de
   contenu.

### Règles de reconnaissance (déterministes)

| Nature | Repéré dans le bloc | Accepté comme relu si la source contient |
|---|---|---|
| HEURE | `14:00`, `14h`, `14h30`, `9h05` (heure 0-23) | `HH:MM`, `H:MM`, `HHhMM`, (`HHh` si minutes 00), ou la même heure en UTC (décalage Paris du jour) |
| DATE | `18/12`, `18/12/2026`, `2026-12-18` | `JJ/MM`, `J/M`, `-MM-JJ` |
| TICKET | `ABC-123` (2-10 majuscules/chiffres, tiret, 1-6 chiffres) | la clé, casse ignorée |
| NOMBRE | entier ≥ 2 chiffres, nombre de « N sur M », pourcentage ; hors années 19xx/20xx, hors heures, dates, clés, URL | le nombre comme mot entier |
| ÉTAT | lexique fermé : terminé(e), en cours, ouvert(e), fermé(e), expiré(e), bloqué(e), pas de date, aucune date, livré(e), déployé(e), résolu(e), corrigé(e), appliqué(e), validé(e), annulé(e), reporté(e), en attente, en production, c'est fait, est fait(e) | le mot, ou un équivalent anglais (done, closed, in progress, open, expired, blocked, resolved, deployed, fixed, applied, cancelled, pending, waiting) ; ou, si le bloc cite des clés de ticket, toutes ces clés relues |

Bornes : 12 faits par bloc, 8 blocs par réponse, faits distincts (même valeur une fois).

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Aucun bloc message/mail | Aucun contrôle, réponse inchangée à l'octet près | — |
| Coupe-circuit `app.atelier.message-check.enabled=false` | Porte muette | — |
| Terminal Teams, tour vocal (Jarvis) | Porte muette | — |
| Tour interrompu, plafond, refus, réponse tronquée | Porte non interrogée (arrêts subis) | — |
| Panne de lecture de l'historique (base) | Sources du tour seules ; jamais d'échec du tour | — |
| Trajectoire illisible (JSON) | Ignorée | — |

---

## Critères d'acceptation

- [ ] Un bloc `message` qui affirme « 14:00 » sans aucune source ⇒ une relance avec « heure « 14:00 » ».
- [ ] Si un résultat d'outil du tour contient « 14:00 » (ou « 13:00Z » en hiver) ⇒ aucun contrôle bloquant.
- [ ] Un fait dit par l'utilisateur dans l'heure est relu (« dit par vous »).
- [ ] Un résultat d'outil d'une réponse vieille de plus de 60 min ne compte pas ; de 30 min, il compte.
- [ ] Au plus une relance par tour ; au second passage, le bandeau « Non vérifié » nomme les faits restants.
- [ ] Le verdict est dans `terminalJson.factCheck` ; absent quand la réponse n'a pas de bloc.
- [ ] Sans bloc, la réponse et le relevé sont inchangés ; consigne système inchangée (goldens SF-288-03 identiques).
- [ ] Les sources de l'historique sont lues sous `(workspace_id, user_id)`.

---

## Périmètre

### Hors scope (explicite)

- « ENVOYÉ » et doublons (SF-304-02) ; badge sur l'encart (SF-304-03).
- Contrôle du texte hors des blocs message/mail.
- Toute appréciation sémantique (aucune IA ne juge).
- Âge réel des fichiers de statut (réserve SF-304-04).

---

## Valeurs initiales

| Champ | Valeur initiale | Règle |
|-------|----------------|-------|
| `app.atelier.message-check.enabled` | `true` | `APP_ATELIER_MESSAGE_CHECK_ENABLED` |
| `app.atelier.message-check.window-minutes` | `60` | `APP_ATELIER_MESSAGE_CHECK_WINDOW_MINUTES`, borné 5-1440 |

---

## Contraintes de validation

Pas d'entrée utilisateur nouvelle. Bornes internes : 12 faits/bloc, 8 blocs, 400 messages relus au plus
(`findTop200…` sur la fenêtre), relance unique.

---

## Technique

### Endpoint(s)

Aucun.

### Tables impactées

| Table | Opération | Notes |
|-------|-----------|-------|
| `atelier_messages` | SELECT | réponses et messages utilisateur de la fenêtre, filtre `workspace_id` + `user_id` ; `terminal_json` de la réponse enrichi (colonne existante) |

### Migration Liquibase

- [x] Non applicable

### Composants

- `fr.claudegateway.atelier.factcheck.MessageFacts` (pur) — extraction et reconnaissance.
- `fr.claudegateway.atelier.factcheck.MessageFactGate` (service) — sources, verdict, relance, bandeau, JSON.
- `AtelierChatService` — branchement après la porte F-296, bandeau et verdict à la persistance.

### Préoccupations transversales

Aucune (ni auth, ni tenant, ni plans, ni navigation).

---

## Plan de test

### Tests unitaires

- [ ] `MessageFactsTest` — extraction de chaque nature, exclusions (années, URL, heures dans les nombres).
- [ ] `MessageFactsTest` — reconnaissance : heure UTC, clé casse ignorée, nombre mot entier (« 168 » ne relit pas « 68 »), état FR/EN, état relu par les clés.
- [ ] `MessageFactsTest` — relance et bandeau : textes, bornes.
- [ ] `MessageFactGateTest` (mocks) — fenêtre 60 min, parole de l'utilisateur, coupe-circuit, panne de base.

### Tests d'intégration

- [ ] `AtelierChatServiceFactCheckTest` (boucle simulée) — 1) fait non relu ⇒ relance puis réponse corrigée sans bandeau ; 2) fait toujours non relu ⇒ bandeau + `factCheck` dans `terminalJson` ; 3) sans bloc ⇒ un seul appel modèle, réponse inchangée.

### Isolation workspace

- [ ] Applicable — le dépôt est interrogé avec `workspaceId` et `userId` du tour (vérifié par mock).

---

## Dépendances

- F-211, F-296 (mécanique de relance) — terminées.
- Questions ouvertes : aucune.

---

## Notes et décisions

- **D1** Fenêtre d'une heure = compromis PO (« vivant > 1 h ⇒ revérifier »).
- **D2** Reconnaissance littérale assumée (faux « relu » possibles, jamais de faux « non vérifié » sur une valeur lue telle quelle).
- **D3** Pas de nouvelle phrase dans la consigne système : la relance explique au besoin.
