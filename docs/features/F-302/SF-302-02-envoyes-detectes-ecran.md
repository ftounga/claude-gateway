# Mini-spec — F-302 / SF-302-02 « Envoyés détectés » à l'écran

## Identifiant
`F-302 / SF-302-02`

## Feature parente
`F-302` — « Envoyé détecté » par la capture Teams 💬 (lecture seule)

## Statut
`in-review`

## Date de création
2026-12-14

## Branche Git
`feat/SF-302-02-envoye-detecte-ecran`

---

## Objectif
L'aperçu d'une capture 💬 montre les messages préparés reconnus (« ✓ Envoyé détecté ») et ceux seulement proposés
(« Peut-être envoyé » + « Marquer envoyé ») ; les encarts du fil passent « Envoyé (vu dans Teams) ».

## Comportement attendu

### Cas nominal
1. La collecte (SF-302-01) rend `detection` : l'aperçu ajoute, sous le résumé, une ligne par message : icône, « Envoyé
   détecté » ou « Peut-être envoyé », l'extrait entre guillemets, puis « à X · conversation · Teams jj/MM HH:mm · N % ».
2. Une proposition porte **« Marquer envoyé »** : même appel que l'encart (`POST …/messages/{id}/sends/{rang}`) ; la
   ligne devient « Marqué envoyé » ; l'encart du fil passe « Envoyé ».
3. Une capture qui a reconnu au moins un envoi fait relire les envois du sujet : l'encart du message reconnu affiche
   « Envoyé (vu dans Teams) · jj/MM HH:mm » et garde « Annuler » (F-211).

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Le marquage d'une proposition échoue | snackbar « Impossible de marquer ce message comme envoyé. », ligne inchangée | 4xx/5xx |
| Pas de détection | aucune ligne ajoutée (aperçu inchangé) | 200 |
| Un marquage est en cours | les autres boutons « Marquer envoyé » sont désactivés | — |

## Critères d'acceptation
- [ ] Les deux listes sont rendues avec extrait, destinataire, conversation, heure Teams et score.
- [ ] « Marquer envoyé » n'existe que sur une proposition et émet le bloc visé.
- [ ] Après une capture avec détection, l'encart du fil se lit « Envoyé (vu dans Teams) ».
- [ ] Jetons `--tp-*` / `--cg-*` existants ; espacements multiples de 4 px ; aucune boîte native.

## Périmètre

### Hors scope (explicite)
- Refuser une détection depuis l'aperçu (on passe par « Annuler » sur l'encart, F-211).

## Contraintes de validation
Aucune saisie.

## Technique

### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---|---|---|---|
| POST | `/api/workspaces/{id}/teams-uia/collect` (SF-302-01, champ `detection`) | Oui | accès Atelier |
| POST | `/api/workspaces/{id}/messages/{messageId}/sends/{index}` (F-211) | Oui | accès Atelier |
| GET | `/api/workspaces/{id}/messages/sends` (champ `origin`) | Oui | accès Atelier |

### Tables impactées
Aucune.

### Migration Liquibase
- [x] Non applicable

### Composants Angular
- `TeamsPreviewComponent` : bloc `tp__detect`, entrées `markedProposals`, `markingProposal`, sortie `markProposed`.
- `AtelierTerminalComponent` : `onMarkProposed`, relecture des envois quand la capture en a reconnu, `sentDetectedOf`.
- `CopyBlockComponent` : entrée `sentDetected` (« Envoyé (vu dans Teams) »).
- Modèles `TeamsDetection`, `TeamsDetectionItem`, `MessageSend.origin`.

## Plan de test

### Tests unitaires
- [ ] `teams-preview.component.spec` : rendu des deux listes et du méta ; « Marquer envoyé » émet ; marqué ⇒ libellé ;
      bouton désactivé pendant un marquage ; sans détection ⇒ rien.
- [ ] `copy-block.component.spec` : « Envoyé (vu dans Teams) · 14/12 14:05 » avec « Annuler ».

### Tests d'intégration
- [x] Couverts par SF-302-01.

### Isolation workspace
- [x] Non applicable — écran seul ; isolation portée par SF-302-01 et F-211.

## Dépendances
- SF-302-01.

## Préoccupations transversales
- Navigation / routing : non. Auth : non. Plans / limites : non. Contexte tenant : non.
