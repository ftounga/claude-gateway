# Mini-spec — F-306 / SF-306-03 — L'écran `/reunion` (frontend)

**Feature parente** : F-306 — Le mode réunion (cadrage `CADRAGE-F-306-le-mode-reunion.md`, D4, D9 à D12)
**Branche** : `feat/SF-306-03-l-ecran-reunion` — **Statut** : `in-progress` — **Date** : 2026-12-28 — **Estimation** : 2 j

## Objectif
Sur le téléphone, l'utilisateur prépare ses fiches, lit une réponse datée en réunion et garde ses notes pour le compte rendu.

## Comportement nominal
Écran plein cadre hors coquille, ouvert par « Réunion » dans le menu du compte. En tête, le sujet de la réunion
(« Toutes les fiches » par défaut). Trois onglets.

1. **Répondre** : la question est tapée ou dictée au clavier du téléphone ; la dernière réponse s'affiche juste sous la
   saisie, en grand. Sous la réponse : les réserves de la passerelle, la fiche d'où elle vient avec sa date, le coût.
2. **Fiches** : une case par sujet, une heure (07:30 par défaut), « Programmer » (tous les matins de semaine),
   « Préparer maintenant », la fiche lisible en Markdown, l'état de la dernière préparation. **Rien n'est coché ni
   programmé d'office.** L'état est relu toutes les 15 s tant qu'une préparation tourne, et seulement alors.
3. **Notes** : notes et questions posées, gardées sur l'appareil par compte. « Préparer le compte rendu » ouvre le terminal
   du sujet avec un brouillon, **sans l'envoyer**. « Nouvelle réunion » efface après confirmation.

## Cas d'erreur
| Situation | Comportement |
|---|---|
| Réponse en échec ou hors délai (serveur 20 s, écran 30 s) | Motif affiché, question remise dans la saisie |
| Sans droit d'Atelier (403) | « Le mode réunion s'ouvre avec le droit d'Atelier. » |
| Lecture des fiches en échec | Message et « Réessayer » |
| Préparation refusée (poste hors ligne, budget…) | Motif, sujet par sujet |
| Fiche ancienne, préparation finie sans fiche | Dit sur la carte du sujet |
| L'appareil refuse d'écrire les notes | Avertissement permanent « Copiez-les avant de quitter l'écran » |
| Carnet trop long pour la saisie du terminal | Notes entières ; questions les plus anciennes retirées, et le texte le dit |

## Critères d'acceptation
- [x] Question → réponse, source datée, réserves et coût en euros visibles.
- [x] « Pas dans la fiche » se distingue d'une réponse trouvée.
- [x] Aucune programmation sans case cochée puis « Programmer ».
- [x] Notes et questions retrouvées après rechargement, séparées par compte.
- [x] Compte rendu déposé en brouillon, jamais envoyé ; carnet conservé.
- [x] Une fiche contenant du HTML actif ne l'exécute pas.
- [x] Aucun débordement horizontal à 320, 390 et 1280 px (captures dans un vrai Chrome) ; cibles d'au moins 40 px.

## Composants impactés
- Nouveaux : `ReunionComponent`, `ReunionService`, `meeting-notebook.ts`, route `/reunion`.
- Modifiés : menu du compte (`ShellComponent`), `RADAR_DRAFT_MAX_CHARS` (4 000 → 30 000).
- Endpoints consommés : `/api/reunion/*` (SF-306-01, SF-306-02). Aucune table, aucune migration.

## Préoccupation transversale — navigation
| Composant | Vérification |
|---|---|
| `app.routes.ts` | Route déclarée avant la zone authentifiée, sous `authGuard` ; test ajouté, tests existants verts |
| `ShellComponent` | Une entrée de plus dans le menu du compte ; tests existants verts |
| Terminal (`/atelier/:id`), galerie vidéo | Seuls lecteurs du brouillon : un message long est désormais repris au lieu d'être ignoré ; sous la limite serveur de 32 000 |

## Plan de test
- **Unitaires** : `meeting-notebook.spec.ts` (rangement par compte, contenu illisible, taille du brouillon),
  `reunion.component.spec.ts` (réponse, réserves, erreurs, programmation, relecture, Markdown assaini, compte rendu),
  `app.routes.spec.ts`.
- **Isolation utilisateur** : côté serveur (SF-306-01/02) ; ici, carnet d'un autre compte jamais relu.
- **Visuel** : captures à 320, 390 et 1280 px.

## Hors périmètre
Micro, voix, enregistrement ; notes synchronisées entre appareils ; modification de Jarvis ; compte rendu côté serveur.

## Décisions
- Chaque question est indépendante de la précédente.
- Les notes restent après le dépôt : seul « Nouvelle réunion » les efface.
- « Demander » par le bouton ou Ctrl+Entrée ; Entrée passe à la ligne.
