# Mini-spec — F-306 / SF-306-01 — La fiche du matin (backend)

## Identifiant
`F-306 / SF-306-01`

## Feature parente
`F-306` — Le mode réunion (cadrage `docs/features/F-306/CADRAGE-F-306-le-mode-reunion.md`)

## Statut
`in-progress`

## Date de création
2026-12-20

## Branche Git
`feat/SF-306-01-la-fiche-du-matin`

---

## Objectif
Chaque matin de semaine, la routine « Fiche réunion » des sujets cochés fait écrire par le terminal du sujet une fiche
d'une page, que la gateway range dès la fin du tour pour l'écran `/reunion`.

---

## Comportement attendu

### Cas nominal
1. **Consigne fixe** (`MeetingBriefInstruction`) : lire ce qui fait foi (STATE.md, PLAN-ACTION.md, fil récent, attentes,
   sources vivantes accessibles), vérifier un fait vivant à sa source, dater et sourcer chaque fait `(JJ/MM, source)`,
   ne rien inventer (« Ce que la fiche ne sait pas »), 6 000 caractères au plus, ne rien envoyer ni modifier, et finir
   la réponse par un bloc ```fiche-reunion de forme imposée (titre + heure, `## État`, `## Chiffres clés`,
   `## Décisions`, `## Questions probables`, `## Ce que la fiche ne sait pas`).
2. **Capture** : après chaque tour d'un sujet sur poste (`RoutineService.isRoutineCapable`), le **dernier** bloc
   ```fiche-reunion non vide de la réponse est rangé dans `meeting_briefs` (utilisateur, sujet, contenu, message source,
   heure de production = heure de la réponse). Au-delà de 6 000 caractères, le contenu est coupé et la coupe se dit
   (« [fiche coupée à 6 000 caractères] »). Best-effort : un échec ne touche jamais au tour. Peu importe l'origine du
   tour (routine, clavier) : une fiche demandée à la main est captée pareil.
3. `GET /api/reunion/subjects` : les sujets sur poste de l'utilisateur, non archivés, chacun avec sa routine « Fiche
   réunion » (programmée ou non, heure), sa dernière fiche (heure de production, du jour ou non, taille) et sa dernière
   préparation (statut, heures, coût **en euros**).
4. `GET /api/reunion/briefs` : la dernière fiche de chaque sujet de l'utilisateur (sujet, nom, heure, du jour ou non à
   l'heure de Paris, contenu).
5. `PUT /api/reunion/schedule` `{workspaceIds, runTime}` : chaque sujet coché reçoit (ou garde) la routine « Fiche
   réunion » active, jours ouvrés, à l'heure donnée (défaut 07:30), fuseau Europe/Paris, plafond 3 $ par exécution,
   consigne remise à jour ; la routine d'un sujet décoché passe en pause (son historique reste). Rend la liste des sujets.
6. `POST /api/reunion/briefs/prepare` `{workspaceIds}` : « Préparer maintenant ». Pour chaque sujet, la routine est
   créée en pause si elle manque, puis lancée par `RoutinePlanner.runNow` (mêmes gardes qu'à l'heure dite). Rend, par
   sujet, `started` ou le code et le message de refus (poste hors ligne, sujet occupé, budget atteint).

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Sujet d'un autre utilisateur ou inconnu dans `workspaceIds` | Refus, rien n'est modifié | 404 |
| Sujet qui ne peut pas porter de routine (bac à sable, terminal du poste, fil Jarvis) | Refus explicite | 400 |
| Heure invalide (`25:00`, `abc`) | « L'heure s'écrit HH:mm » | 400 |
| Plus de 30 sujets dans `workspaceIds` | Refus | 400 |
| Sujet déjà à 10 routines (limite F-183) à la programmation | Refus `routine_limit` | 409 |
| Préparer : poste hors ligne / sujet occupé / budget atteint | Ligne de résultat `started=false` avec le code et le message, les autres sujets partent | 200 |
| Réponse sans bloc, ou bloc vide | Rien n'est rangé | — |
| Échec d'écriture de la fiche | Journalisé (sans contenu), le tour continue | — |
| Non authentifié | Refus | 401 |
| Sans droit d'Atelier (le rôle ADMIN l'a d'office) | Refus | 403 |

---

## Critères d'acceptation
- [x] Une réponse contenant un bloc ```fiche-reunion dans un sujet sur poste crée une ligne `meeting_briefs` avec le
      contenu du dernier bloc, le message source et l'heure.
- [x] Une réponse sans bloc, avec un bloc vide, ou dans le terminal du poste, ne crée rien.
- [x] Une fiche de plus de 6 000 caractères est coupée et la coupe se dit.
- [x] `GET /api/reunion/briefs` rend la fiche la plus récente de chaque sujet, jamais celle d'un autre utilisateur.
- [x] `PUT /api/reunion/schedule` crée la routine « Fiche réunion » (WEEKDAYS, heure, 3 $, consigne fixe) sur un sujet
      coché, la réactive si elle existe, la met en pause sur un sujet décoché.
- [x] `POST /api/reunion/briefs/prepare` lance la routine (créée en pause si besoin) et rend le refus par sujet.
- [x] Un `workspaceId` d'un autre utilisateur ⇒ 404, aucune routine créée.
- [x] La consigne de la fiche demande la date et la source de chaque fait, « Ce que la fiche ne sait pas », 6 000
      caractères, aucun envoi.

---

## Périmètre

### Hors scope (explicite)
- La réponse en réunion (SF-306-02) et l'écran (SF-306-03).
- Rendu du bloc ```fiche-reunion dans le terminal (affiché comme un bloc de code, comme aujourd'hui).
- Toute modification de la consigne système de l'Atelier ou des routines existantes.
- Purge des anciennes fiches (volume faible : une par sujet et par jour) — suit la suppression du compte.

---

## Valeurs initiales

| Champ | Valeur initiale | Règle |
|---|---|---|
| routine.name | `Fiche réunion` | fixe, sert à retrouver la routine |
| routine.cadence | `WEEKDAYS` | jours ouvrés |
| routine.runTime | `07:30` | réglable par `runTime` |
| routine.timeZone | `Europe/Paris` | défaut des routines |
| routine.maxRunUsd | `3.00` | plafond par fiche (≈ 2,8 €) |
| routine.active | vrai (programmer) / faux (préparer sans programmer) | |
| meeting_briefs.produced_at | heure de la réponse | horloge serveur |

---

## Contraintes de validation

| Champ | Obligatoire | Longueur max | Format | Normalisation |
|---|---|---|---|---|
| workspaceIds | Oui (peut être vide pour schedule = tout mettre en pause) | 30 éléments | UUID de sujets possédés | doublons ignorés |
| runTime | Non | 5 | `HH:mm` | défaut `07:30` |
| contenu de fiche | — | 6 000 caractères | texte du bloc | `strip()`, coupe dite |

---

## Technique

### Endpoint(s)

| Méthode | URL | Auth | Rôle minimum |
|---|---|---|---|
| GET | `/api/reunion/subjects` | Oui | USER |
| GET | `/api/reunion/briefs` | Oui | USER |
| PUT | `/api/reunion/schedule` | Oui | USER |
| POST | `/api/reunion/briefs/prepare` | Oui | USER |

### Tables impactées

| Table | Opération | Notes |
|---|---|---|
| `meeting_briefs` | INSERT / SELECT | nouvelle ; index `(user_id, workspace_id, produced_at)` |
| `subject_routines` | INSERT / UPDATE (par `RoutineService`) | aucune modification de schéma |

### Migration Liquibase
- [x] Oui — `306-01-meeting-briefs.xml` (rollback : `dropTable`)

### Composants
- `reunion.MeetingBriefs` (pur : extraction du bloc), `reunion.MeetingBriefInstruction` (consigne fixe),
  `reunion.MeetingBrief` + `MeetingBriefRepository`, `reunion.MeetingBriefCapture` (crochet après tour, sans dépendance
  vers les routines : pas de cycle de beans), `reunion.MeetingBriefService` (sujets, programmation, préparation),
  `reunion.ReunionController`, `reunion.ReunionExceptionHandler`.
- `AtelierChatService` : un appel best-effort après l'enregistrement de la réponse (setter facultatif, comme les
  autres crochets).

---

## Plan de test

### Tests unitaires
- [x] `MeetingBriefsTest` : dernier bloc retenu, bloc vide ignoré, texte sans bloc, autre fence ignorée, coupe à 6 000.
- [x] `MeetingBriefCaptureTest` : sujet sur poste ⇒ rangé ; terminal du poste / fil Jarvis ⇒ rien ; erreur du dépôt
      avalée.
- [x] `MeetingBriefServiceTest` : programmer crée / réactive / met en pause ; préparer crée en pause puis lance, refus
      par sujet rendu ; sujet étranger ⇒ 404 ; sujet non capable ⇒ 400 ; plus de 30 ⇒ 400.
- [x] `MeetingBriefInstructionTest` : la consigne contient date + source, « Ce que la fiche ne sait pas », la fence,
      ≤ 4 000 caractères (limite d'une consigne de routine).

### Tests d'intégration
- [x] `ReunionApiIntegrationTest` (MockMvc + H2) : `GET /subjects`, `PUT /schedule`, `GET /briefs` ; 401 sans jeton ; 404 sur
      un sujet d'un autre utilisateur ; purge à la suppression du compte.

### Isolation utilisateur
- [x] Applicable — les fiches et sujets d'un utilisateur B ne sont jamais rendus à A ; un `workspaceId` de B dans la
      demande de A ⇒ 404.

---

## Dépendances

### Subfeatures bloquantes
- Aucune (cadrage mergé).

### Questions ouvertes impactées
- Aucune.

---

## Préoccupations transversales
- Auth / Principal : non (endpoints standard sous `CurrentUser`).
- Contexte tenant : non (filtre `user_id` habituel).
- Plans / limites : **oui** — les routines de fiche passent par les gardes existantes de F-183 (plafond par
  exécution, budget du mois, limite de 10 routines par sujet). Composants impactés : `RoutineService.create/update`,
  `RoutinePlanner.runNow` (appelés, non modifiés).
- Navigation / routing : non.

## Notes et décisions
- Le crochet de capture vit dans un composant séparé (`MeetingBriefCapture`) : `MeetingBriefService` dépend des
  routines, qui dépendent de `AtelierChatService` ; l'injecter dans le service de chat formerait un cycle.
- Reprise du 28/12 (relecture complète) : reprogrammer ne réécrit plus un budget réglé à la main ; « Préparer
  maintenant » remet la consigne à jour ; une routine de ce nom proposée par l'agent est acceptée quand le PO coche le
  sujet (sinon elle n'aurait jamais tourné) ; dernière préparation rendue, pour que l'écran dise « en cours » ou l'échec.
- Contrôles des messages sortants (F-304, F-312, F-313, F-314) : ils ne lisent que les blocs ```message / ```mail ; le
  bloc ```fiche-reunion n'en est pas un (test dans la boucle de l'Atelier). Relevé des décisions (F-311) : les tours de
  routine en sont exclus par construction, la fiche ne crée pas de décision.
- **Aucune routine n'est programmée d'office** : rien au démarrage, `prepare` crée une routine en pause.
- Coût attendu : ≈ 1,2 € par fiche (passage F-301 mesuré), plafond 3 $.
