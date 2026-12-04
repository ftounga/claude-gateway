# Mini-spec — F-282 / SF-282-01 — La capture d'une précision rejoint la même réponse (passerelle)

## Identifiant
`F-282 / SF-282-01`

## Feature parente
`F-282` — Une capture envoyée pendant l'analyse s'ajoute à la même réponse (cadrage `CADRAGE-F-282-capture-ajoutee-a-la-reponse.md`)

## Statut
`in-progress`

## Date de création
2026-12-04

## Branche Git
`feat/SF-282-01-capture-dans-l-interjection`

---

## Objectif
Une capture envoyée pendant un tour est lue dans **ce** tour comme pièce de la précision (et jamais resservie au tour
suivant), et l'agent sait qu'une capture qui prolonge un fil déjà lu ne s'analyse que sur ses messages nouveaux.

---

## Comportement attendu

### Cas nominal
1. **Précision avec capture** : quand la boucle prend les précisions (`takeAndRecordSteers`), pour chaque précision
   persistée, les chemins des marqueurs `[Image|Vidéo|Fichier #N = chemin]` de son texte désignent des dépôts
   (`atelier_deposited_files`) **du même `user_id` et `workspace_id`, non consommés** : ils sont marqués consommés et
   rattachés (`message_id`) à la précision. L'interjection envoyée au modèle reçoit en dessous une ligne courte :
   « Pièce(s) jointe(s) à cette interjection — lis-les avec read_file : - chemin » (+ indice vidéo F-190 s'il y a lieu).
2. Le tour **suivant** ne revoit plus ces dépôts (fenêtre F-115) ; le fil rechargé (`GET /chat`) rend la pièce dans les
   `files` de la précision (F-169, inchangé).
3. **Doctrine** (préfixe système stable, `MULTI_SUBJECT_DOCTRINE`) — **générique** (précision PO du 04/12) : un
   complément de ce qui est déjà lu — capture refaite, nouveau message de la même personne, mail arrivé entre-temps,
   texte collé, fichier — en interjection ou juste après la réponse, est une **suite** : n'analyser que ce qui est
   nouveau, commencer par « Suite du fil : », ne pas répéter ; un autre sujet se traite normalement.
4. **Note « juste après »** : tout nouveau tour alors que le dernier message du fil de chantier est une réponse de
   l'agent (à une demande) datant de moins de `complement-followup-window-s` (défaut 300 s) reçoit, **dans le message
   envoyé** (jamais persistée, jamais au système), une note conditionnelle : « [Message envoyé N s après ta réponse
   précédente. S'il complète la demande… c'est une SUITE : n'analyse que ce qui est nouveau… Sinon, traite-le comme
   une demande nouvelle.] ». Jamais sur le fil Jarvis.

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Marqueur dont le chemin ne correspond à aucun dépôt (inconnu, d'autrui, autre projet) | rien n'est consommé ni rattaché ; interjection inchangée | — |
| Dépôt déjà consommé (ex. tour de suite qui l'a pris) | ignoré, jamais rattaché deux fois | — |
| Échec base pendant la consommation | best-effort : journal debug, interjection envoyée sans la ligne | — |
| Précision au texte blanc | inchangé (ni persistée ni envoyée) | — |
| Fenêtre `complement-followup-window-s = 0` | aucun marqueur « juste après » | — |
| Réponse précédente > 5 min, ou demande précédente sans image | aucun marqueur | — |

---

## Critères d'acceptation
- [ ] Une précision contenant `[Image #1 = .atelier/entrees/x.png]` consomme et rattache le dépôt `x.png` du même compte et projet.
- [ ] Le dépôt d'un autre utilisateur ou d'un autre projet au même chemin n'est ni consommé ni rattaché.
- [ ] Le tour suivant (fenêtre F-115) ne ressert plus ce dépôt.
- [ ] L'interjection envoyée au modèle porte la ligne « Pièce(s) jointe(s) à cette interjection » quand au moins un dépôt est rattaché, et elle seule.
- [ ] `MULTI_SUBJECT_DOCTRINE` contient la règle « suite du même fil » et reste byte-stable.
- [ ] Marqueur « juste après » présent seulement dans les conditions décrites ; le message persisté reste la parole de l'utilisateur.

## Plan de test minimal
- **Unitaires** : `ComplementFollowUpTest` (extraction des chemins des marqueurs, note générique, conditions de
  la fenêtre) ; `DepositConsumptionServiceTest` (consommation par chemins, isolation `user_id`/`workspace_id`, déjà
  consommé ignoré).
- **Service** : `AtelierChatServiceSteerTest` / test dédié — une précision avec marqueur rattache le dépôt et ajoute la
  ligne ; sans dépôt correspondant, interjection inchangée.
- **Doctrine** : `AtelierChatServiceSystemPromptTest` — la règle « Suite du fil » est dans la doctrine.
- **Isolation utilisateur** : dépôt d'autrui au même chemin jamais consommé (requête filtrée `user_id` + `workspace_id`).

## Contraintes de validation
| Champ | Obligatoire | Longueur max | Format | Unicité | Normalisation |
|---|---|---|---|---|---|
| chemin de marqueur | Non | 1024 (colonne `path`) | `[(Image|Vidéo|Fichier) #N = chemin]` | — | trim |
| `app.atelier.complement-followup-window-s` | Non | — | entier ≥ 0 (0 = coupé) | — | — |

## Technique
### Endpoint(s)
Aucun nouveau. `POST /api/workspaces/{id}/chat` et `/chat/steer` inchangés.

### Tables impactées
| Table | Opération | Notes |
|---|---|---|
| `atelier_deposited_files` | SELECT / UPDATE (`consumed_at`, `message_id`) | filtre `user_id` + `workspace_id` |
| `atelier_messages` | SELECT (6 derniers du projet) | filtre `workspace_id` + `user_id` |

### Migration Liquibase
- [x] Non applicable

### Composants Angular
Aucun (SF-282-02).

## Préoccupations transversales
Aucune cochée (auth, tenant, plans, routage inchangés).

## Hors périmètre
Écran (SF-282-02) ; comparaison d'images par la passerelle ; protocole de précision entre pods (inchangé, D1).
