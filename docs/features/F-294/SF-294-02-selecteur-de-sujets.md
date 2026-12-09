# Mini-spec — F-294 / SF-294-02 Le sélecteur de sujets (Ctrl/⌘+K, Alt+1…3)

## Identifiant
`F-294 / SF-294-02`

## Feature parente
`F-294` — Basculer d'un sujet à l'autre sans quitter le terminal (cadrage `CADRAGE-F-294-basculer-entre-sujets.md`)

## Statut
`in-progress`

## Date de création
2026-12-09

## Branche Git
`feat/SF-294-02-selecteur-sujets`

---

## Objectif
Depuis le terminal d'un sujet, ouvrir n'importe quel autre sujet en un geste — bouton d'en-tête, Ctrl/⌘+K ou
Alt+1…3 — en voyant d'un coup d'œil lequel tourne, lequel attend une réponse et lequel a bougé.

## Comportement attendu

### Cas nominal
1. **Bouton** « changer de sujet » (icône `unfold_more`) juste après le fil d'Ariane de l'en-tête, volet principal ;
   quand des sujets du poste attendent une autorisation ou une réponse, leur nombre est écrit dessus (nom accessible :
   « Changer de sujet (Ctrl+K) — 2 sujets attendent votre réponse »).
2. **Ctrl+K / ⌘K** (n'importe où dans l'écran d'un sujet) ou le bouton ouvrent le **panneau** : champ de recherche
   (focus), puis les groupes **Récents** (≤ 5, ordre d'usage, hors sujet courant, Alt+1…3 sur les trois premiers),
   **Ce poste**, **Autres postes** (chacun : ce qui attend, puis ce qui tourne, puis par activité récente).
3. La première ligne (le sujet précédent) est présélectionnée : **Ctrl+K puis Entrée = retour au sujet d'avant**.
   ↑/↓ déplacent (en boucle), Entrée ouvre, Échap ferme, clic ouvre, Alt+1…3 ouvrent le récent correspondant.
4. **Recherche floue** (sous-séquence, sans accents ni casse) sur le nom du sujet puis le nom du poste : un seul groupe
   « Résultats » trié par score ; rien ⇒ « Aucun sujet ne correspond à « … » ».
5. Chaque ligne : icône (projet, dépôt, terminal du poste, Teams, Jarvis), nom, pastille du poste, **état écrit**
   « À vous » / « Tourne » / « Nouveau » (activité postérieure à mon dernier passage), heure de dernière activité.
6. **Alt+1…3** hors panneau ouvrent directement les 3 sujets récents (si le rang n'existe pas, le geste est laissé
   au navigateur).
7. Ouvrir un sujet = `router.navigate(['/atelier', id])` : l'écran est réutilisé (pas de rechargement), le tour du
   sujet quitté continue (F-198), son brouillon l'attend (SF-294-01).
8. **Téléphone (< 820 px)** : le panneau occupe l'écran, lignes de 56 px, sans les rappels clavier.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|-----------|---------------------|-----------|
| `GET /api/runner-hosts/overview` en échec | Panneau ouvert quand même ; états du poste via le fil des tâches seulement | — |
| Aucun sujet affiché | Raccourcis inactifs (le navigateur garde Ctrl+K) | — |
| Panneau déjà ouvert | Un second Ctrl+K n'en ouvre pas un autre | — |
| Sujet choisi disparu entre-temps | `followRouteWorkspace` relit la liste (comportement existant) | — |
| Panneau fermé sans choix | Rien ne bouge | — |

## Critères d'acceptation
- [ ] Ctrl+K et ⌘K ouvrent le panneau depuis le terminal d'un sujet ; le choix ouvre `/atelier/{id}` sans rechargement.
- [ ] Récents en tête, sujet courant exclu, précédent présélectionné ; Alt+1…3 affichés et actifs.
- [ ] Ordre des groupes hors récents : attente › tourne › activité.
- [ ] États toujours écrits (jamais la couleur seule) ; « Nouveau » seulement si activité > dernier passage.
- [ ] Recherche floue insensible aux accents/casse, nom du poste compris.
- [ ] Combobox ARIA (`role=combobox`, `listbox`, `option`, `aria-activedescendant`) ; utilisable entièrement au clavier.
- [ ] Bouton visible à tous les paliers d'en-tête, mobile compris (cible ≥ 48 px sous 820 px) ; lisible sur la barre
      navy et sur la peau Teams (encre `currentColor`).
- [ ] Contraste AA : libellés en encre principale sur les fonds de pastilles §5.
- [ ] Récents isolés par compte (SF-294-01) et filtrés par la liste servie (sujet supprimé/fusionné écarté).
- [ ] Un tour en cours n'est pas interrompu par la bascule (non-régression F-198, SF-294-01).

## Périmètre — Hors scope
- Épingler / réordonner les récents à la main ; synchroniser les récents entre appareils.
- Basculer de chantier (déjà couvert par les volets F-221/F-246) ; ouvrir un sujet dans un 2e volet.
- Raccourci global hors de l'écran d'un sujet (Forge, Vigie…).

## Contraintes de validation
| Champ | Obligatoire | Longueur max | Format | Normalisation |
|-------|-------------|-------------|--------|---------------|
| requête | Non | — | texte libre | NFD sans diacritiques, minuscules, espaces ignorés |

## Technique
### Endpoints (lus, existants)
| Méthode | URL | Auth | Note |
|---------|-----|------|------|
| GET | `/api/runner-hosts/overview` | JWT | à l'ouverture du panneau ; filtré `user_id` côté serveur |
| GET | `/api/workspaces/{id}/fil` | JWT | déjà relu par la bande F-191 ; dernière lecture partagée (`TerminalFilService.latest`) |

### Tables impactées
Aucune. Migration : non applicable.

### Composants Angular
- `atelier/switcher/subject-switcher.ts` — fonctions pures (signaux, états, flou, liste, raccourcis).
- `SubjectSwitcherDialogComponent` — le panneau (MatDialog).
- `SubjectSwitchButtonComponent` — le bouton d'en-tête.
- `AtelierTerminalComponent` — entrées `subjectSwitch`, `subjectSwitchWaiting`, sortie `openSubjectSwitcher`.
- `AtelierComponent` — `openSubjectSwitcher`, `switchToSubject`, `onSwitchKeydown` (document).
- `TerminalFilService` — `latest` (dernière lecture).

### Préoccupation transversale : Navigation / routing — cochée
Routes et gardes **inchangées**. Vérifiés : `app.routes.ts` (`atelier/:id` sous `authGuard` via le shell),
`ShellComponent.isWorkspaceScreen` (la barre globale se replie toujours sur `/atelier/:id`), garde mode privé F-289
(serveur + nginx, aucune route exemptée), `AtelierComponent.followRouteWorkspace` (seul point d'entrée de la bascule),
`TerminalFilComponent.goTo` (même chemin), bouton « précédent » du navigateur (l'historique reçoit une entrée par
bascule, comme le fil des tâches). Raccourcis : Ctrl/⌘+K n'existe ailleurs que dans le cockpit Jarvis (autre écran) ;
le voile discret (F-259) intercepte les touches quand il est posé — le sélecteur ne s'ouvre donc pas sous le voile.

## Plan de test
### Unitaires
- [ ] `subject-switcher.spec.ts` — sections et ordre, borne des récents, récent disparu écarté, attente › tourne ›
      activité, signaux fil + vue d'ensemble, « Nouveau », libellés, heures, flou, cibles Alt+1…3.
- [ ] `subject-switcher-dialog.component.spec.ts` — précédent présélectionné + Entrée, flèches en boucle, Alt+2,
      recherche + aucun résultat, états écrits + nom accessible, clic / fermeture ; bouton (nombre, nom accessible).
### Intégration (`atelier.component.spec.ts`)
- [ ] Ctrl+K ouvre le panneau avec la liste servie ; le choix navigue vers `/atelier/{id}`.
- [ ] ⌘K ; fermeture sans choix ⇒ aucune navigation.
- [ ] Alt+1 ⇒ sujet précédent ; Alt+2 sans cible ⇒ geste non consommé ; sans sujet affiché ⇒ rien.
- [ ] Non-régression : specs `atelier/terminal/**`, `layout/**`, `atelier.component.spec.ts`.
### Isolation
- [ ] Applicable — récents par compte (SF-294-01) ; les deux lectures serveur sont déjà filtrées par `user_id`.

## Dépendances
SF-294-01 — done (#1898).

## Notes et décisions
- Pas de rangée de puces permanente dans l'en-tête : paliers F-200 (icônes seules sous 1680 px) — un bouton suffit.
- Pas de sondage supplémentaire : la vue d'ensemble n'est lue qu'à l'ouverture ; le fil des tâches est déjà relu.
