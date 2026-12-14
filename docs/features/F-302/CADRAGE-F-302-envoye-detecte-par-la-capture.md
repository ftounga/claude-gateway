# Cadrage — F-302 « Envoyé détecté » par la capture Teams 💬 (lecture seule)

## Besoin (PO, 2026-12-14)
Aujourd'hui, après avoir envoyé dans Teams un message préparé par l'agent, le PO revient dans le terminal dire « j'ai
envoyé » (souvent avec une capture d'écran), ou clique « Marquer envoyé » (F-211). Or la capture 💬 (F-283 / F-298 /
F-299) lit déjà la conversation Teams, **y compris ses propres messages** (auteur « Moi », `mine=true`). La gateway
peut donc reconnaître elle-même les messages partis.

## Existant vérifié (origin/main 422378b4)
- **F-211** `message_block_sends` (migration 167) : repère `(message_id, block_index)` d'un bloc ```` ```message ````
  / ```` ```mail ```` d'une réponse d'agent ; `MessageBlockSendService.mark` (idempotent) passe l'attente liée
  (`attente=<key>`) à « Demandé » ; `noteFor` joint au tour suivant « Messages marqués envoyés par l'utilisateur… » ;
  `cancel` remet l'attente comme avant. Parseur `MessageBlocks` (« À : » et « Objet : » en tête, facultatifs).
- **Attentes F-175** : mises à jour par `mark` (rien à inventer).
- **Capture 💬** : `TeamsUiaCollectService.collect` (et `collectUnread`, F-299) construit des `PreviewMessage`
  (`author`, `mine`, `timestampIso` à l'heure du poste, `text`, `conversation`).
- **contacts-journal.tsv** : fichier **du poste** tenu par le skill `suivi-hebdo` (audit 2026-12-10, F-296 SF-296-07
  en réserve). La gateway ne l'écrit pas (règle D5 : aucune écriture automatique dans les dépôts du poste) : elle
  informe l'agent, qui le tient à jour par son skill.

## Décisions
- **D1 — Où** : à chaque capture 💬 d'un sujet (`collect`, toutes portées) et au relevé des non lues
  (`collectUnread`), après la lecture, avant l'aperçu. Aucun appel au poste de plus, **aucun effet dans Teams**.
- **D2 — Candidats** : les blocs ```` ```message ```` (pas les mails : ils ne partent pas par Teams) des réponses
  d'agent **de ce sujet** des 14 derniers jours (200 derniers messages au plus), non déjà marqués envoyés.
- **D3 — Rapprochement** : chaque message « Moi » de la capture contre chaque candidat ; similarité **tolérante aux
  retouches** = coefficient de Dice sur les trigrammes de caractères, après normalisation (minuscules, accents ôtés,
  marques Markdown `**`, `_`, puces, liens `[t](u)` ôtées, ponctuation ⇒ espace). Message Teams postérieur au bloc
  (5 min de tolérance d'horloge) ; textes trop courts (< 20 caractères normalisés) ignorés ; un message Teams ne sert
  qu'un bloc et inversement (meilleure paire d'abord).
- **D4 — Seuil** : score ≥ **0,75** ⇒ **marqué envoyé** (même chemin que « Marquer envoyé » : attente liée
  « Demandée ») avec l'origine `DETECTED`, le score, l'identifiant Teams ; **0,50 ≤ score < 0,75** ⇒ **proposé**
  (l'écran offre « Marquer envoyé », rien n'est marqué). Si le bloc porte « À : X » et que la conversation ne contient
  aucun mot du nom de X ⇒ au mieux proposé. Un envoi **annulé** par l'utilisateur n'est jamais re-marqué : au mieux
  proposé.
- **D5 — L'agent** : la note de tour gagne une section « Envoyés détectés dans la capture Teams » : pour chacun,
  l'extrait, la conversation, l'heure Teams, le score, l'attente passée « demandé », et **« reçus depuis : N message(s)
  de X (hh:mm) »** (messages des autres auteurs postérieurs dans la même conversation). La consigne existante (« ne
  redemande pas s'ils sont partis ») vaut aussi ici. Le skill `suivi-hebdo` peut en tirer son journal.
- **D6 — Écran** : l'aperçu de la capture montre « ✓ Envoyé détecté : « extrait… » (92 %) » et « Peut-être envoyé :
  « extrait… » (63 %) [Marquer envoyé] » ; l'encart du message dans le fil passe « ✓ Envoyé » (rechargé), avec
  « Annuler » (F-211) comme pour un marquage manuel.
- **D7 — Best-effort** : un échec de la détection n'empêche jamais la capture.

## Découpage
| SF | Contenu | Estimation |
|---|---|---|
| SF-302-01 | Gateway : migration 302-01 (origine, score, identifiant Teams, reçus depuis), détecteur pur, service, branchement sur `collect`/`collectUnread`, note de tour, `detection` dans la réponse | 1,5 j |
| SF-302-02 | Écran : bloc « Envoyés détectés / Peut-être envoyés » dans l'aperçu, « Marquer envoyé » sur une proposition, encarts du fil rechargés | 1 j |

## Hors périmètre
Lire Teams sans geste de l'utilisateur (aucune détection en arrière-plan) ; écrire `contacts-journal.tsv` depuis la
gateway ; mails (Outlook).
