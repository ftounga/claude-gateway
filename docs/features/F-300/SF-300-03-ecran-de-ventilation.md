# Mini-spec — F-300 / SF-300-03 L'écran de ventilation dans le terminal du poste

## Identifiant
`F-300 / SF-300-03`

## Feature parente
`F-300` — Ventiler Teams vers les sujets

## Statut
`in-progress`

## Date de création
2026-12-14

## Branche Git
`feat/SF-300-03-ecran-ventilation`

---

## Objectif
Après le relevé des non lues dans le terminal du poste, « Ventiler vers les sujets » montre « conversation → sujet
proposé (source, indice) → [changer] », valide en un clic, puis montre où chaque conversation a été déposée avec un
lien vers le sujet.

## Comportement attendu

### Cas nominal
1. Résultat du relevé des non lues (SF-299-02) : un bouton **« Ventiler vers les sujets »** (icône `alt_route`) à côté
   d'« Ajouter ».
2. Clic : `GET …/teams-routing/settings` puis `GET …/teams-routing/{collectionId}` ; en **mode direct**,
   `POST …/direct` d'abord.
3. L'aperçu passe en **ventilation** : une ligne par conversation — titre, nombre de messages, un `mat-select`
   (sujets du poste + « À ranger (reste ici) ») pré-rempli par la proposition, la source en clair (« mémoire »,
   « tickets », « aucune ») et l'indice ; une ligne déjà décidée (mode direct, ou redécision) montre « déposée » ou
   « rien de nouveau ».
4. **« Valider la ventilation »** (Entrée, focalisé) : `POST …/decide` avec, pour chaque ligne non décidée ou
   modifiée, le sujet choisi ; puis l'aperçu montre le **résultat** : par ligne, « déposée dans *waf* » (bouton
   « Ouvrir ») / « à ranger : carte en attente ici » / « rien de nouveau pour ce sujet », et une phrase : « Les cartes
   attendent dans chaque sujet : rien n'est envoyé à l'agent tant que vous ne les validez pas. » La collecte du relevé
   est alors annulée (rien n'est consommé) — les conversations vivent désormais dans leurs cartes.
5. Case **« Ventiler directement la prochaine fois »** (reflète `direct`, `PUT …/settings`), et lien
   **« Comment ça marche »** vers la page d'explication (SF-300-06).
6. **Annuler** (Échap) avant validation : retour à l'aperçu du relevé, rien n'est décidé.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Propositions illisibles (réseau, 409) | snackbar avec le message du serveur, aperçu du relevé inchangé | 4xx |
| Validation refusée (`already_sent`, `invalid_subject`) | snackbar, l'écran de ventilation reste ouvert | 400 / 409 |
| Aucune conversation dans le relevé | bouton « Ventiler » absent | — |

## Critères d'acceptation
- [ ] Le bouton n'apparaît que sur un relevé des non lues.
- [ ] Les lignes montrent proposition, source, indice ; le choix se change ; « À ranger » possible.
- [ ] « Valider » envoie seulement les lignes à décider ; le résultat dit où chaque conversation est déposée.
- [ ] Mode direct : `direct` appelé, lignes déposées montrées, corrigeables.
- [ ] Jetons `--cg-*` / `--tp-*` uniquement, espacements multiples de 4 px, clavier Entrée / Échap.

## Périmètre

### Hors scope (explicite)
- Le traitement lui-même (sous-agents) : SF-300-04 ; l'écran n'en montre que le bouton « Traiter » et l'état par
  sujet. Page d'explication : SF-300-06.

## Contraintes de validation
Aucune nouvelle (bornes SF-300-02).

## Technique

### Endpoint(s)
SF-300-01 et SF-300-02, inchangés.

### Tables impactées
Aucune.

### Migration Liquibase
- [x] Non applicable

### Composants Angular
- `TeamsUiaService` : `routing`, `decideRouting`, `directRouting`, `routingSettings`, `saveRoutingSettings`,
  `processRouting`, `routingProcess` ; types.
- `TeamsRoutingComponent` (nouveau, `shared/teams-uia`) : l'écran de ventilation (peau de l'aperçu Teams).
- `TeamsPreviewComponent` : entrée `routable`, sortie `route` (bouton « Ventiler vers les sujets »).
- `AtelierTerminalComponent` : `teamsRoutingFor` ; l'écran remplace l'aperçu le temps de ventiler ; fermé après
  dépôt ⇒ le relevé du terminal du poste est annulé (`teamsPreviewCancel`).
- Écart assumé : l'écran porte son propre état (pas d'orchestration dans `AtelierComponent`), plus simple.

## Plan de test

### Tests unitaires
- [x] `teams-routing.component.spec` — URL et corps des appels ; lignes pré-remplies, indice, lien d'aide ;
      corriger puis valider ; résultat « déposée dans » ; mode direct ; case directe ; « Traiter » et état ; Échap.
- [x] `atelier-terminal.component.spec` — bouton seulement au terminal du poste sur un relevé ; fermeture après
      dépôt ⇒ relevé annulé, sans dépôt ⇒ rien.

### Tests d'intégration
- [ ] Couverts par SF-300-01/02.

### Isolation workspace
- [x] Non applicable — écran seul ; isolation portée par SF-300-01/02.

## Dépendances
- SF-300-01, SF-300-02.

## Préoccupations transversales
- Navigation / routing : le lien « Comment ça marche » ouvre la route ajoutée par SF-300-06 (aucune garde modifiée).
- Auth, tenant, plans : non.
