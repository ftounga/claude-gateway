# Mini-spec — [F-295 / SF-295-04] Écran : le fil du sujet à l'arrivée, [Rouvrir]

## Identifiant

`F-295 / SF-295-04`

## Feature parente

`F-295` — Les chantiers à la demande (cadrage `docs/features/F-295/CADRAGE-F-295-chantiers-a-la-demande.md`, D6, D8 a)

## Statut

`in-review`

## Date de création

2026-12-09

## Branche Git

`feat/SF-295-04-ecran-fil-du-sujet`

---

## Objectif

À l'arrivée sur un sujet, l'écran montre le fil du sujet (plus de chantier mis à l'écran d'office), et un chantier
fermé automatiquement se rouvre d'un clic depuis la liste des chantiers clos.

---

## Comportement attendu

### Cas nominal

1. **Arrivée sur un sujet** (`arrivalLayout`) : la disposition gardée par l'utilisateur revient (inchangé) ; sinon,
   le chantier au focus n'est mis à gauche **que si un tour tourne dans son fil** (fil vivant ou course autonome) ;
   sinon le volet de gauche montre le **fil du sujet**. Un autre chantier actif va à droite (inchangé).
2. **Chantier ouvert pendant la session** (numéro plus grand que tous ceux vus sur ce sujet : ouverture à la
   demande, proposition acceptée) : il vient à gauche, comme avant — l'utilisateur vient de le demander.
3. **Focus du serveur qui passe sur un chantier déjà connu** (clôture d'un autre, autre écran) : rien ne bouge.
4. **Disposition gardée** : clé de stockage versionnée `cg.atelier.panes.v2.` — les dispositions d'avant F-295,
   posées en partie par l'arrivée automatique, sont oubliées une fois.
5. **[Rouvrir]** dans « Chantiers clos » pour un chantier `autoClosed` (mention « fermé faute d'activité ») :
   `POST …/journey/chantiers/{n}/reopen`, puis le parcours et la liste sont relus et le chantier est mis à
   l'écran (`showChantier`). Un chantier clos par l'utilisateur n'a pas le bouton.

### Cas d'erreur

| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| Réouverture refusée (déjà rouvert ailleurs, clos à la main) | message d'erreur (snackbar), liste relue | 400 |
| Sujet d'autrui | message d'erreur | 404 |
| `localStorage` bloqué | arrivée sur le fil du sujet (comportement par défaut) | — |

---

## Critères d'acceptation

- [ ] CA1 — arrivée, focus 7 sans tour vivant, pas de disposition gardée → gauche = fil du sujet (`chatLane` nul).
- [ ] CA2 — arrivée, focus 7 avec un tour vivant dans son fil → gauche = 7 (inchangé F-221).
- [ ] CA3 — disposition gardée v2 → restaurée ; ancienne clé (v1) ignorée.
- [ ] CA4 — chantier nouvellement ouvert en session → à gauche ; focus déplacé sur un chantier connu → rien ne bouge.
- [ ] CA5 — [Rouvrir] présent seulement pour `autoClosed`, appelle l'API et émet l'affichage du chantier.
- [ ] CA6 — design system : boutons Material, couleurs `--cg-*` existantes, espacements multiples de 4 px.

---

## Périmètre

### Hors scope (explicite)

- Backend (fait en SF-295-02/03) ; mesure (SF-295-05).
- Retirer la carte des volets, les onglets, le split (inchangés).

---

## Valeurs initiales

Non applicable.

---

## Contraintes de validation

Non applicable.

---

## Technique

### Endpoint(s)

| Méthode | URL | Auth | Rôle minimum |
|---------|-----|------|-------------|
| POST | `/api/workspaces/{id}/journey/chantiers/{n}/reopen` | Oui | propriétaire (SF-295-02) |

### Tables impactées

Aucune.

### Migration Liquibase

- [x] Non applicable

### Composants Angular

- `pane-layout.ts` — `arrivalLayout` (fil du sujet par défaut), clé v2.
- `AtelierComponent.onFocusChantierChange` — arrivée vs chantier nouvellement ouvert.
- `TerminalJourneyChantiersComponent` — bouton [Rouvrir], sortie `reopen`.
- `AtelierTerminalComponent` — appel `JourneyService.reopen`, relecture, `showChantier`.
- `JourneyService.reopen`, modèle `ClosedChantier.autoClosed`.

### Préoccupations transversales

- [x] **Navigation / routing** — composants impactés : `AtelierComponent` (`onFocusChantierChange`,
  `applyLayout`, `applyLinkLane`, `onCommonShown`, `onPaneChantiers`), `pane-layout.ts` (`arrivalLayout`,
  `readLayout`, `writeLayout`), `TerminalLanePaneComponent` (volet de droite, inchangé). Vérifiés : lien profond
  `?chantier=N` (place toujours N à gauche), fil du sujet épinglé, carte des volets, split, fermeture de volet.

---

## Plan de test

### Tests unitaires

- [ ] `pane-layout.spec.ts` — `arrivalLayout` : focus inactif → fil du sujet ; focus vivant → gauche ; clé v2.
- [ ] `atelier.component.spec.ts` — arrivée sans tour vivant → `chatLane` nul ; chantier nouvellement ouvert →
  gauche ; focus connu → rien ; specs F-221/F-246 conservées.
- [ ] `terminal-journey-chantiers.component.spec.ts` — [Rouvrir] seulement si `autoClosed`, émet le numéro.
- [ ] `journey.service.spec.ts` — `reopen` poste sur la bonne URL.

### Tests d'intégration

- Couverts côté gateway (SF-295-02 `ChantierAutoCloseIntegrationTest`).

### Isolation workspace

- [ ] Non applicable côté écran — la gateway filtre (404 testé en SF-295-02).

---

## Dépendances

### Subfeatures bloquantes

- SF-295-02 (API de réouverture, `autoClosed`).

### Questions ouvertes impactées

Aucune.

---

## Notes et décisions

- « Chantier focalisé » = mis à l'écran par l'utilisateur (geste, disposition gardée, lien) ou en train de tourner ;
  le focus du serveur seul ne suffit plus à capter les messages.
