# Mini-spec — F-282 / SF-282-04 — La suite, c'est l'utilisateur qui la dit

## Identifiant
`F-282 / SF-282-04`

## Feature parente
`F-282` — Un complément envoyé pendant l'analyse rejoint la même réponse (SF-282-01/02 livrées, déployées)

## Statut
`done`

## Date de création
2026-12-06

## Branche Git
`feat/SF-282-04-suite-indiquee`

---

## Objectif
L'utilisateur décide lui-même, par un bouton « ↪ Suite » du composer, qu'un envoi prolonge la réponse précédente ;
sans ce bouton, un envoi rapproché est une demande indépendante (fin de l'heuristique « message N s après ta réponse »).

## Origine
Retour PO du 2026-12-06 : la note automatique de SF-282-01 (tout message dans les 300 s après une réponse reçoit
« s'il complète la demande… c'est une SUITE, sinon demande nouvelle ») fait deviner l'IA ; le PO veut poser des
questions indépendantes rapprochées sans risque, et marquer lui-même une suite.

---

## Comportement attendu

### Cas nominal
1. **Composer (terminal de l'Atelier)** : bouton bascule « ↪ Suite » (`aria-pressed`, titre « Suite de la réponse
   précédente »), éteint par défaut. Allumé, l'envoi part avec `continuation: true` ; le bouton se **rééteint après
   l'envoi** (et au changement de sujet). Accessible au clavier (bouton natif : Tab, Espace/Entrée).
2. **Pendant un tour** : le bouton reste utilisable ; la précision (interjection) part avec `continuation: true` sur
   `POST /steer` (ou sur `/stream` si l'envoi y devient précision ; si le tour vient de finir, la précision différée
   repart comme message en gardant l'indicateur).
3. **Mention visible** : la bulle du message envoyé porte une petite mention « ↪ suite » ; elle survit au rechargement
   (colonne `atelier_messages.continuation`, exposée en `continuation: true` par `GET /chat`).
4. **Back — nouveau tour marqué** : la note est jointe **au message envoyé** (jamais à la consigne système, jamais au
   message persisté) : « [Suite de ta réponse précédente, indiquée par l'utilisateur : n'analyse que ce qui est
   nouveau et dis ce que ça change, sans refaire l'analyse complète ni répéter ce que tu as déjà dit. Commence par
   « Suite du fil : ».] ». Pas de note sans l'indicateur, **quel que soit le délai** depuis la réponse.
5. **Back — interjection marquée** : sous l'interjection étiquetée, la ligne « [Complément de la demande en cours,
   indiqué par l'utilisateur : … n'analyse que ce qui est nouveau… « Suite du fil : »] ». Interjection non marquée :
   comportement F-195 inchangé (elle s'ajoute à la demande en cours).
6. **Doctrine système** (`MULTI_SUBJECT_DOCTRINE`, littéral stable) : le paragraphe F-282 ne vaut plus que pour les
   envois **marqués** par l'utilisateur ; tout autre envoi, même rapproché, est une demande indépendante.
7. **Suppression** : `afterReplyComplementNote`, `ComplementFollowUp.afterReplyNote`/`withinWindow`, le réglage
   `app.atelier.complement-followup-window-s` et leurs tests disparaissent (pas de code mort).

### Transport interne
L'indicateur entre par l'API (`AtelierChatRequest.continuation`) et voyage avec le texte sous une **marque
invisible** (`ComplementFollowUp.CONTINUATION_MARK`, U+2063) posée par le contrôleur : elle traverse sans changement
de protocole la file des précisions, la coalescence, le relais vers le pod pair et le tour de suite ouvert par une
précision. Elle est **retirée** avant toute persistance, tout envoi au modèle et toute publication à l'écran
(`steer_queued`, résumé du tour, notes d'autonomie).

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| `continuation` absent / `false` | aucune note, message traité comme une demande indépendante | 200 |
| `continuation: true` sur le fil Jarvis | même règle (la marque est explicite) — l'écran Jarvis n'envoie jamais le champ | 200 |
| Précision marquée refusée (`409 no_live_turn`) | repart comme message, toujours marqué | 200 |
| Texte saisi contenant déjà la marque U+2063 | retirée par le contrôleur avant de poser (ou non) la sienne : un texte ne se marque jamais lui-même | — |
| Message blanc | inchangé (400 de validation) | 400 |

---

## Critères d'acceptation
- [ ] Bouton « ↪ Suite » éteint par défaut, `aria-pressed` reflète l'état, rééteint après l'envoi.
- [ ] Allumé : `continuation: true` dans le corps de `/chat/stream` (nouveau tour) et de `/steer` (précision) ; éteint : champ absent.
- [ ] La bulle du message marqué porte « suite », y compris après rechargement.
- [ ] Back : note « Suite de ta réponse précédente, indiquée par l'utilisateur » présente seulement si marqué ; absente sinon, même 10 s après une réponse.
- [ ] Interjection marquée : ligne « Complément de la demande en cours, indiqué par l'utilisateur » ; non marquée : absente.
- [ ] Le message persisté ne contient ni la note ni la marque ; `continuation = true` persisté.
- [ ] `MULTI_SUBJECT_DOCTRINE` mentionne l'envoi « marqué par l'utilisateur » et reste un littéral (aucune variable).
- [ ] Plus aucune référence à `complement-followup-window-s`.

## Plan de test minimal
- **Unitaires back** : `ComplementFollowUpTest` (marque posée / retirée, détection, coalescence, notes fixes) ;
  `AtelierChatServiceTest` (note présente si marqué, absente sinon à 10 s comme à 15 min ; persisté sans marque avec
  `continuation=true` ; interjection marquée/non marquée) ; `AtelierChatServiceSystemPromptTest` (doctrine).
- **Contrôleur / live** : `LiveTurn` publie `steer_queued` sans la marque ; `AtelierChatRequest` désérialise
  `continuation`.
- **Front** : `atelier.component.spec` — bascule, `continuation: true` envoyé (stream et steer), rééteint après envoi,
  mention « suite » dans la bulle ; `atelier.service.spec` — champ absent par défaut. Non-régression des specs du composer.
- **Isolation utilisateur** : inchangée — le message et la précision restent persistés sous le `user_id` du tour ;
  lectures `(workspace_id, user_id)` inchangées (aucune nouvelle requête).

## Tables / endpoints / composants impactés
- Table `atelier_messages` : colonne `continuation BOOLEAN NULL` (migration `282-04-message-continuation.xml`, rollback = drop).
- Endpoints : `POST /api/workspaces/{id}/chat`, `/chat/stream`, `/chat/steer` (champ additif `continuation`) ;
  `GET /api/workspaces/{id}/chat` (champ additif `continuation`).
- Back : `AtelierChatRequest`, `AtelierChatController`, `AtelierChatService`, `ComplementFollowUp`, `AtelierMessage`,
  `AtelierMessageResponse`, `LiveTurn`, `TurnDigest`, `AutonomyTurnRunner`.
- Front : `atelier.component.{ts,html,scss}`, `atelier.service.ts`, `atelier.models.ts`, `atelier.types.ts`.

## Préoccupations transversales
- Auth / Principal : non. Contexte tenant : non (aucune nouvelle résolution). Plans / limites : non. Navigation : non.

## Contraintes de validation
| Champ | Obligatoire | Longueur max | Format | Unicité | Normalisation |
|---|---|---|---|---|---|
| `continuation` | Non | — | booléen (absent = faux) | — | — |

## Hors périmètre
- Écran Jarvis et volets du split (`terminal-lane-pane`) : pas de bouton (le volet garde l'envoi simple).
- Raccourci clavier global dédié.
- Mesure d'usage du bouton.
