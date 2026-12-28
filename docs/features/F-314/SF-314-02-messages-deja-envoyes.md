# Mini-spec — [F-314 / SF-314-02] Les messages déjà envoyés qui portaient l'ancien total

## Identifiant

`F-314 / SF-314-02`

## Feature parente

`F-314` — Un total vient toujours du même relevé daté

## Statut

`in-review`

## Date de création

2026-12-25

## Branche Git

`feat/SF-314-02-messages-deja-envoyes`

---

## Objectif

Quand un relevé corrige un total, la réponse nomme les messages déjà envoyés qui portaient l'ancien, avec leur
destinataire, et propose la rectification. Rien n'est envoyé.

---

## Comportement attendu

### Cas nominal

1. À la fin d'un tour qui a enregistré un relevé, la passerelle relit les messages **envoyés** (marqués ou détectés, non
   annulés) depuis 14 jours, dans **tous les terminaux du même poste**.
2. Un message est retenu si l'un de ses comptes parle du même objet et porte un autre total que le dernier relevé.
   **Prouvé** : un relevé d'alors donnait ce nombre, compté autrement. **À vérifier** : aucun relevé d'alors, mais tous
   les mots de l'objet sont sur la ligne, nombre d'au moins 4, sans « N sur M ».
3. La réponse reçoit une section « Déjà envoyé avec un ancien total » : destinataire, date d'envoi, ancien nombre,
   nouveau relevé. Si c'est prouvé, un encart de rectification suit, adressé au même destinataire, dans la langue du
   message d'origine. Sinon, la ligne dit « à vérifier », sans encart.
4. Le même message n'est signalé qu'une fois par objet, sauf nouveau changement de méthode.

### Ce qui n'est pas signalé

| Situation | Raison |
|---|---|
| Le total était celui d'un relevé d'alors, même critère et même commande depuis | la réalité a bougé, le message était juste |
| Le nombre est une partie (« 2 des 3 »), ou le bon total est sur la même ligne | pas un ancien total |
| Un message envoyé ensuite au même destinataire porte le bon total | déjà rectifié |
| La réponse propose déjà un message à ce destinataire avec le bon total | nommé, sans second encart |

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Destinataire inconnu | Nommé « destinataire non indiqué » ; encart sans « À » | — |
| Réponse d'origine effacée | L'extrait de l'envoi est relu ; sinon ignoré | — |
| Plus de 3 messages concernés | 3 encarts au plus, les autres nommés | — |
| Panne de base | Réponse inchangée ; journal sans contenu | — |
| Coupe-circuit baissé, voix (Jarvis), terminal Teams | Rien | — |

---

## Critères d'acceptation

- [x] « 10 sites » relevé et envoyé à Paul, puis 14 avec un autre critère ⇒ la réponse nomme Paul, la date, 10 et 14, et propose l'encart.
- [x] Un message envoyé depuis un autre terminal du même poste est retrouvé.
- [x] Même critère, même commande, total d'alors exact ⇒ rien.
- [x] Relevé suivant, même méthode ⇒ rien de plus.
- [x] Un message d'un autre utilisateur n'est jamais lu.
- [x] Aucun appel d'envoi, aucun dépôt dans Teams.

---

## Périmètre

### Hors scope (explicite)

- Messages partis sans passer par « Marquer envoyé » ni par la détection : l'application ne les connaît pas.
- Pages, PDF et classeurs qui portent l'ancien total.
- Un ancien message faux **sans nombre** (« il reste A et B »).

---

## Valeurs initiales

| Champ | Valeur initiale | Règle |
|-------|----------------|-------|
| `dated_counts.flagged_sends` | vide | identifiants des envois déjà signalés pour ce relevé |

## Contraintes de validation

Bornes internes : 14 jours, 200 envois relus, 3 encarts par réponse.

---

## Technique

### Endpoint(s)

Aucun.

### Tables impactées

| Table | Opération | Notes |
|-------|-----------|-------|
| `dated_counts` | ajout de `flagged_sends`, UPDATE | seule colonne modifiable |
| `message_block_sends`, `atelier_messages`, `workspaces` | SELECT | filtre `user_id`, terminaux du poste |

### Migration Liquibase

- [x] Oui — `314-02-dated-counts-flagged-sends.xml`, réversible

### Composants

- `SentTotals` (pur) : quels envois portent un ancien total ; texte de la section.
- `SentTotalsService` : lecture des envois, mémoire des signalements.
- `AtelierChatService` : une ligne, après les bandeaux.

### Préoccupations transversales

Aucune.

---

## Plan de test

### Tests unitaires

- [x] `SentTotalsTest` : chaque ligne de « ce qui n'est pas signalé », texte français et anglais, borne de 3.
- [x] `SentTotalsServiceTest` : terminaux du poste, une seule fois, panne, coupe-circuit.

### Tests d'intégration

- [x] `SentTotalsIntegrationTest` : base réelle de test, deux terminaux, deux utilisateurs.

### Isolation workspace

- [x] Applicable — même poste, deux comptes : aucun croisement.

---

## Dépendances

### Subfeatures bloquantes

- SF-314-01, F-211, F-302.

### Questions ouvertes impactées

- Aucune.

---

## Notes et décisions

- **D1** Texte écrit par la passerelle, sans appel au modèle : la proposition est garantie et ne coûte rien.
- **D2** Une évolution n'est pas une erreur : sans cette règle, un compte qui bouge chaque jour ferait proposer une
  rectification par jour.
- **D4** Deux niveaux, choisis par mesure : sur 51 messages réellement envoyés, les mots seuls confondaient « 15 sur
  65 » et le total cherché. Une rectification infondée serait pire que l'erreur : sans relevé d'alors, pas d'encart.
- **D5** « Même méthode » suit la règle de l'écart entre deux relevés (SF-314-01) : casse, accents et espaces du critère
  ne comptent pas.
- **D6** L'objet d'un mail est relu avec son corps. Un fil Jarvis ne reçoit pas la section : elle serait lue à voix haute.
- **D3** L'encart ne porte ni critères ni commande : ils restent à l'écran du PO.
