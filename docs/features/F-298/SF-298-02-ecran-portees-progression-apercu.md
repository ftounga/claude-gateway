# Mini-spec — F-298 / SF-298-02 Le bouton 💬 : portées, progression, aperçu replié (écran)

## Identifiant
`F-298 / SF-298-02`

## Feature parente
`F-298` — Remonter l'historique de la conversation Teams (accessibilité Windows)

## Statut
`in-review`

## Date de création
2026-12-14

## Branche Git
`feat/SF-298-02-ecran-teams-portees`

---

## Objectif
Le bouton 💬 du terminal remonte par défaut « depuis ma dernière lecture », un petit menu ▾ accolé propose trois autres
portées, la lecture montre qu'elle remonte puis ce qu'elle a récupéré, et l'aperçu replie les messages en une ligne
chacun (auteur, heure, début du texte) avant l'envoi.

## Comportement attendu

### Cas nominal
1. **Clic simple** sur 💬 = portée `last_read` (défaut, plafond 100 messages côté runner).
2. **▾ accolé** (bouton séparé, même hauteur, `aria-haspopup="menu"`) : menu de 4 entrées —
   « Depuis ma dernière lecture » (défaut, coché), « Ce qui est à l'écran » (sans défilement), « Aujourd'hui »,
   « Les 50 derniers ». Choisir une entrée lance la lecture avec cette portée (`scope` de SF-298-01). Le choix
   **n'est pas mémorisé** : le clic simple reste « dernière lecture ».
3. **Progression** dans l'aperçu en chargement : « Remonte la conversation… » + secondes écoulées (« 12 s »), et pour
   « Ce qui est à l'écran » le libellé F-285 « Lecture de Teams sur *poste*… ».
4. **À la fin** : une ligne de résumé sous l'en-tête — « N messages récupérés, du JJ/MM HH:MM au JJ/MM HH:MM » —, la
   raison d'arrêt en petit (« arrivé au dernier message déjà envoyé à ce sujet »), et la trace de l'effet visible
   (« Teams a défilé vers le haut (6 pas) puis la vue a été remise en bas. »).
5. **Aperçu replié** : au-delà de 5 messages sélectionnés, une ligne par message (auteur, heure courte, début du texte
   sur une ligne, ellipse) ; « Tout déplier » montre les bulles F-285. ≤ 5 messages : bulles directement.
6. Runner ancien : la notice « Mettez à jour le runner… » s'affiche dans le résumé ; la lecture de l'écran reste
   utilisable.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Lecture en échec (poste hors ligne, Teams fermé, délai) | message F-285 inchangé, aperçu fermé | 409 |
| Vue non remise en bas | trace en avertissement (jetons `--tp-warn-*` de l'aperçu F-285, déjà conformes au design system) | 200 |
| Annuler pendant la remontée | aperçu fermé ; la collecte qui revient est annulée (F-285) ; Teams finit son pas et redescend (côté runner) | — |

## Critères d'acceptation
- [ ] Clic simple : `POST …/collect` sans `scope` (défaut serveur `last_read`).
- [ ] ▾ ouvre 4 portées ; chacune envoie `scope=last_read|screen|today|last50`.
- [ ] Pendant la lecture : « Remonte la conversation… » et un compteur de secondes.
- [ ] Résumé « N messages récupérés, du … au … » + raison d'arrêt + trace de défilement.
- [ ] > 5 messages : liste repliée (auteur, heure, début du texte) ; « Tout déplier » montre les bulles.
- [ ] Couleurs et polices du `DESIGN_SYSTEM.md` uniquement (jetons `--cg-*`), clavier : ▾ focalisable, Échap ferme le
      menu.

## Périmètre

### Hors scope (explicite) et arbitrages demandés par le PO
- **Compteur live « Remonte… N messages »** : **non retenu**. Le runner ne rend sa réponse qu'à la fin (pas de canal de
  progression entre l'outil runner, la gateway et l'écran pour cet appel) ; l'ajouter coûterait un flux SSE dédié +
  des trames de progression runner (≈ 1,5 j de plus) pour un geste de 10 à 30 s. Remplacé par un compteur de
  secondes honnête et le compte exact à la fin. À rouvrir si l'usage montre des attentes plus longues.
- Mémoriser la dernière portée choisie : non (le PO veut que le clic reste « dernière lecture »).
- Option « plus loin » au-delà des plafonds : non — les portées « Aujourd'hui » et « Les 50 derniers » la couvrent ;
  une portée libre ajouterait de la surface sans besoin mesuré.

## Contraintes de validation
| Champ | Obligatoire | Valeurs |
|---|---|---|
| `scope` (requête) | Non | `last_read`, `screen`, `today`, `last50` |

## Technique

### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---|---|---|---|
| POST | `/api/workspaces/{id}/teams-uia/collect?scope=…` (SF-298-01) | Oui | accès Atelier |

### Tables impactées
Aucune.

### Migration Liquibase
- [x] Non applicable

### Composants Angular
- `TeamsUiaService.collect(workspaceId, all, scope?)` — passe la portée.
- `AtelierTerminalComponent` — bouton 💬 + ▾ et menu des portées (émet la portée).
- `AtelierComponent.onTeamsUiaRead(all, scope)` — lit avec la portée, chronomètre la lecture.
- `TeamsPreviewComponent` — progression, résumé, liste repliée.

## Plan de test

### Tests unitaires
- [ ] `teams-uia.service.spec` — `collect` avec et sans `scope`.
- [ ] `teams-preview.component.spec` — chargement « Remonte… » + secondes ; résumé N/du/au ; > 5 messages repliés,
      « Tout déplier » ; trace en avertissement si non remise en bas ; notice runner ancien.
- [ ] `atelier-terminal` — le ▾ ouvre le menu, chaque entrée émet sa portée ; clic simple sans portée.

### Tests d'intégration
- [ ] Couverts par SF-298-01 (`scope` côté serveur).

### Isolation workspace
- [x] Non applicable — écran seul ; isolation portée par SF-298-01.

## Dépendances
- SF-298-01 (runner + gateway).

## Préoccupations transversales
- Navigation / routing : non. Auth : non. Plans / limites : non. Contexte tenant : non.
