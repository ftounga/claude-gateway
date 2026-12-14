# Mini-spec — F-299 / SF-299-02 « Toutes mes conversations non lues » : annonce, progression, résultat (écran)

## Identifiant
`F-299 / SF-299-02`

## Feature parente
`F-299` — Relever mes conversations Teams non lues en un geste (accessibilité Windows)

## Statut
`in-review`

## Date de création
2026-12-14

## Branche Git
`feat/SF-299-02-ecran-non-lues`

---

## Objectif
Depuis le menu ▾ du bouton 💬, l'entrée « Toutes mes conversations non lues » montre d'abord les non lues trouvées et
annonce que Teams va passer devant (~N s), puis, sur « Relever », montre la progression et le résultat regroupé par
conversation avec l'aperçu replié de F-298.

## Comportement attendu

### Cas nominal
1. Menu ▾ : sous les 4 portées de F-298, une 5ᵉ entrée **« Toutes mes conversations non lues »** (icône
   `mark_chat_unread`).
2. Choisie : l'aperçu s'ouvre en chargement « Recherche des conversations non lues… » et appelle
   `GET …/teams-uia/unread` (rien ne bouge dans Teams).
3. **Annonce avant** : l'aperçu liste les conversations trouvées (titre, type « personne / groupe / réunion », « @ » si
   mention), puis l'annonce du serveur en avertissement (« Teams va passer au premier plan pendant ~N s, puis reviendra
   sur « X ». Les conversations relevées seront marquées lues dans Teams. ») et ce qui ne sera pas relevé (canaux,
   « Voir plus », plafond). Boutons **Annuler** (Échap) et **Relever N** (Entrée, focalisé).
4. « Relever » : chargement « Relève N conversations non lues… Teams est au premier plan » + secondes écoulées sur
   « ~N s », puis `POST …/collect?scope=unread`.
5. **Résultat** : en-tête « Conversations non lues (k) » + badge ; un récapitulatif par conversation — titre, type,
   « n messages, du … au … » — et les échecs nommés en avertissement ; la trace (« Teams est passé au premier plan
   pendant 42 s puis est revenu sur « X ». », en avertissement si le retour a échoué) et la notice de ce qui n'a pas
   été relevé. Puis l'**aperçu replié** de F-298 (une ligne par message, avec un intertitre par conversation) ;
   « Tout déplier » montre les bulles, avec le même intertitre par conversation. Ajouter / Annuler inchangés (F-285).
6. La carte du fil (message envoyé) montre aussi l'intertitre de conversation entre les bulles.

### Cas d'erreur
| Situation | Comportement attendu | Code HTTP |
|---|---|---|
| Aucune non lue | « Aucune conversation non lue dans Teams. » + notice éventuelle ; seul « Fermer » | 200 |
| Origine introuvable (`originFound=false`) | liste montrée, notice « Ouvrez une conversation… », « Relever » désactivé | 200 |
| Runner ancien, poste hors ligne, Teams fermé, déjà en cours | message du serveur (snackbar F-285), aperçu fermé | 409 |
| Annuler pendant le relevé | aperçu fermé ; la collecte qui revient est annulée (F-285) ; le runner, lui, finit et revient à l'origine | — |

## Critères d'acceptation
- [ ] L'entrée du menu émet la portée `unread` ; le clic simple et les 4 portées F-298 sont inchangés.
- [ ] La liste est demandée avant tout relevé ; l'annonce est visible avant le bouton « Relever ».
- [ ] « Relever » (ou Entrée) lance `collect?scope=unread` ; Échap / Annuler ferme sans rien lancer.
- [ ] Résultat regroupé : titre, type, nombre, période par conversation ; échecs nommés ; trace et notice.
- [ ] Aperçu replié avec intertitres par conversation ; bulles dépliées et carte du fil avec intertitres.
- [ ] Jetons `--cg-*` / `--tp-*` existants uniquement ; clavier : Entrée / Échap ; espacements multiples de 4 px.

## Périmètre

### Hors scope (explicite)
- Progression conversation par conversation pendant le relevé : non (la réponse du poste n'arrive qu'à la fin,
  même arbitrage que F-298 SF-298-02) ; remplacée par le compteur de secondes sur l'estimation.
- Choisir les conversations à relever (cases à cocher) : non demandé ; toutes les non lues listées sont relevées.

## Contraintes de validation
| Champ | Obligatoire | Valeurs |
|---|---|---|
| `scope` (requête) | Non | + `unread` |

## Technique

### Endpoint(s)
| Méthode | URL | Auth | Rôle minimum |
|---|---|---|---|
| GET | `/api/workspaces/{id}/teams-uia/unread` (SF-299-01) | Oui | accès Atelier |
| POST | `/api/workspaces/{id}/teams-uia/collect?scope=unread` (SF-299-01) | Oui | accès Atelier |

### Tables impactées
Aucune.

### Migration Liquibase
- [x] Non applicable

### Composants Angular
- `TeamsUiaService.unreadList()` ; types `TeamsUnreadList`, `TeamsUnreadView` ; portée `unread`.
- `AtelierTerminalComponent` — entrée du menu ; sortie `teamsUnreadConfirm`.
- `AtelierComponent` — liste puis relevé (`onTeamsUiaRead('unread')`, `onTeamsUnreadConfirm()`).
- `TeamsPreviewComponent` — annonce, progression, récapitulatif, intertitres ; `TeamsBubblesComponent` — intertitres.

## Plan de test

### Tests unitaires
- [ ] `teams-uia.service.spec` — `unreadList` (GET) ; `collect(…, 'unread')`.
- [ ] `teams-preview.component.spec` — annonce + liste + « Relever » émet ; Entrée relève ; Échap annule ; aucune non
      lue ⇒ « Fermer » seul ; origine introuvable ⇒ « Relever » désactivé ; chargement « Relève N… » ; résultat :
      récapitulatif, échec nommé, trace en avertissement si non revenu, intertitres repliés.
- [ ] `teams-bubbles` (via `teams-card.component.spec`) — intertitre quand la conversation change.
- [ ] `atelier-terminal` — l'entrée « Toutes mes conversations non lues » émet `unread`.

### Tests d'intégration
- [ ] Couverts par SF-299-01.

### Isolation workspace
- [x] Non applicable — écran seul ; isolation portée par SF-299-01.

## Dépendances
- SF-299-01.

## Préoccupations transversales
- Navigation / routing : non. Auth : non. Plans / limites : non. Contexte tenant : non.
