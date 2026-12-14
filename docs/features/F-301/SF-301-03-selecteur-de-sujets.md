# Mini-spec F-301 / SF-301-03 : le sélecteur de sujets au clic de la routine (frontend)

## Identifiant
`F-301 / SF-301-03`. Feature parente : `F-301` (un suivi du jour économe, sans perte de justesse).

## Statut
`in-review`

## Date de création
2026-12-14

## Branche Git
`feat/SF-301-03-selecteur-de-sujets`

---

## Objectif
Un clic sur l'action rapide d'une routine qui déclare `sujets:` ouvre d'abord un sélecteur. Le PO y coche les sujets à suivre et voit le coût estimé. La phrase part ensuite avec sa sélection.

## Comportement attendu

### Cas nominal
1. **Clic.** Le PO clique une action rapide de source `SKILL` (F-275). L'écran demande `GET /api/workspaces/{cible}/skills/subjects?phrase=…` (SF-301-02). La cible est le terminal de l'action, sinon le terminal affiché.
2. **Sans sujets** (liste vide ou erreur) : comportement inchangé (F-275), la phrase part ou se dépose comme avant.
3. **Avec sujets** : un `MatDialog` « Sujets à suivre » s'ouvre.
   - **Une case par sujet déclaré.** Le sujet de lancement est coché et grisé, avec la mention « suivi par l'agrégation ».
   - **Par défaut** : les sujets cochés la dernière fois pour ce terminal et ce déclencheur, gardés dans le navigateur (`localStorage`, clé `cg.subjectChoice.<terminal>.<déclencheur>`). La toute première fois, tous sont cochés. Un sujet apparu depuis est coché.
   - **Raccourcis** : « Tous » et « Comme la dernière fois ». Ce dernier est grisé s'il n'y a pas de dernière fois.
   - **Coût estimé**, pour l'administrateur seulement (montants rendus par l'API) : « ≈ 7,40 € : 4 passages + agrégation », recalculé à chaque case. À côté de chaque sujet, son estimation (« ≈ 1,35 € »).
   - **Boutons** : « Annuler » (rien n'est lancé, aucun lancement enregistré) et « Lancer le suivi (N sujets) ». Ce dernier est grisé si aucun sujet hors lancement n'est coché.
4. **Lancer** :
   - la sélection est gardée pour la prochaine fois ;
   - le lancement de l'action rapide est enregistré, comme avant ;
   - la phrase part par le chemin F-275 habituel (envoi direct, passation vers le terminal cible, ou dépôt devant un brouillon) ;
   - le premier envoi de cette phrase vers ce terminal porte `subjects` : les noms cochés, sujet de lancement compris ;
   - si tout est coché, `subjects` n'est pas envoyé : tous sont suivis, comme aujourd'hui.
5. Une phrase tapée au clavier ne passe pas par le sélecteur : tous les sujets sont suivis.

### Cas d'erreur
| Situation | Comportement |
|---|---|
| API en erreur ou poste injoignable | pas de sélecteur, envoi comme avant |
| Sélection gardée illisible (`localStorage`) | ignorée, tous cochés |
| Fermeture du dialogue (Échap, clic hors) | comme « Annuler » |
| La phrase déposée n'est pas envoyée telle quelle (brouillon modifié) | la sélection n'est pas utilisée ; elle expire au premier envoi suivant du terminal |

---

## Critères d'acceptation
- [x] Clic sur « suivi du jour » qui déclare des sujets : le dialogue s'ouvre, les cases de la dernière fois sont cochées (toutes la 1re fois).
- [x] « Tous » coche tout ; « Comme la dernière fois » remet la dernière sélection.
- [x] Le coût total suit les cases (administrateur) ; il est absent sinon.
- [x] « Lancer » envoie la phrase avec `subjects` = les cochés ; tout coché → pas de `subjects`.
- [x] « Annuler » : rien n'est envoyé, aucun lancement enregistré.
- [x] Sans sujets déclarés : comportement F-275 inchangé.
- [x] Charte : couleurs, polices et espacements de `docs/DESIGN_SYSTEM.md` ; Angular Material (`MatDialog`, `mat-checkbox`, boutons).

## Plan de test
- `subject-choice-dialog.component.spec.ts` :
  - défaut (dernière fois, ou tous) ;
  - « Tous » et « Comme la dernière fois » ;
  - sujet de lancement verrouillé ;
  - coût total ;
  - résultat de « Lancer » et « Annuler ».
- `subject-choice.ts` (fonctions pures) : lecture et écriture de la dernière sélection, total estimé, sélection à envoyer (tout coché → `null`).
- `atelier.service.spec.ts` (+1) : `subjects` voyage dans le corps du flux, absent par défaut.
- `atelier.component.spec.ts` (+2) :
  - clic sur une action `SKILL` avec sujets → dialogue → envoi avec `subjects` ;
  - sans sujets → envoi direct comme avant.
- Isolation : l'API passe par `requireOwned` côté serveur ; la clé `localStorage` est propre au terminal.

## Impact
- **Composants** :
  - `SubjectChoiceDialogComponent` et `subject-choice.ts` (nouveaux, `atelier/subject-choice/`) ;
  - `QuickActionsService` (`subjects(…)`) ;
  - `AtelierService.streamChat` (`subjects`) ;
  - `AtelierComponent.launchQuickAction` et `startTurn`.
- **Backend** : SF-301-02 (déjà livrée).

## Préoccupations transversales
- **Navigation / routing** : la passation vers le terminal cible (`openHandoff`) est inchangée. La sélection en attente est liée au terminal cible et à la phrase. Chemins vérifiés :
  - envoi direct ;
  - passation avec envoi ;
  - dépôt devant un brouillon ;
  - « Revenir ».

## Hors périmètre
- Sélection pour une routine planifiée (F-183).
- Garder la sélection côté serveur, d'un appareil à l'autre.
