# Mini-spec : F-303 / SF-303-03 Déposer chez une personne absente de la liste (annuaire Teams)

## Identifiant
`F-303 / SF-303-03`

## Feature parente
`F-303` : bouton « Déposer dans Teams » (brouillon, jamais envoyé)

## Statut
`in-review`

## Date de création
2026-12-15

## Branche Git
`feat/SF-303-03-teams-annuaire`

---

## Objectif
Quand aucune conversation de la liste Teams ne correspond à un destinataire qui est une personne, la joindre par le
parcours natif « Nouveau message » de Teams (annuaire), puis déposer le brouillon comme d'habitude.

## Défaut corrigé (prod, 15/12, poste EDENRED)
« Déposer dans Teams » sur un message « À : Fabien Saulnier » répondait « Aucune conversation Teams ne correspond ».
Le runner ne cherchait que dans les conversations **rendues** de la liste (65 éléments). Fabien, présent dans
l'annuaire, n'y figurait pas.

## Mesure (étape 0, 15/12, poste EDENRED, 4 passages, rien d'envoyé)
- **Ouvrir** :
  - bouton `Button` « Nouveau message » (sans AutomationId, `Invoke`) : ni clavier ni premier plan ;
  - titre « Conversation | Nouveau message | Microsoft Teams » ;
  - un élément « Nouveau message » apparaît dans la liste.
- **Champ « À : »** :
  - `ComboBox` `people-picker-input` (`Value`, `ExpandCollapse`) ;
  - `ValuePattern.SetValue(nom)` déclenche la recherche **sans aucune frappe**.
- **Suggestions** :
  - `List` `picker-listbox…` ;
  - options `ListItem` `fluent-option…` (classe `fui-TagPickerOption`, `Invoke`), en environ 3 s.
  - Une **personne** a au moins 2 textes enfants : le nom (« TOUNGA Franck »), puis « (Consulting For Edenred) (Vous) » ou « (ALIAS) fonction ».
  - Une conversation de groupe (« ERRAJI othmane, +3 », « MFA Spider ») n'a qu'un seul texte.
  - « TOUNGA Franck » donne **deux** personnes : « (Vous) » et un compte « (Az) ». Le cas ambigu est réel.
- **Personne avec un tête-à-tête existant** :
  - `Invoke` fait basculer Teams dessus en 1,5 s ;
  - titre « Conversation | TOUNGA Franck (…) (Vous) | Microsoft Teams » ;
  - en-tête `chat-header-<id>` ;
  - le champ « À : » disparaît, la zone `new-message-…` est vide.
- **Personne sans conversation** (compte « (Az) ») :
  - le titre reste « Nouveau message » ;
  - une pastille `ListItem` `recipient-line-entry-8:orgid:<id>` (classe `fui-Tag`) porte le nom ;
  - la zone `new-message-…` est présente et vide ;
  - la liste de suggestions reste ouverte.
- **Abandon** : resélectionner la conversation d'origine (UIA) fait disparaître l'élément « Nouveau message », même
  avec une pastille. Rien ne reste, rien n'est envoyé.

## Comportement attendu

### Cas nominal
1. Sans `aid`, le runner cherche dans la liste, comme aujourd'hui. Une seule conversation correspond : chemin actuel.
2. Aucune ne correspond, et le destinataire **ressemble à une personne** : 2 à 4 mots, lettres seulement, aucun mot
   de groupe (équipe, team, groupe, canal, projet, comité, support, service…). Le runner lance alors
   `teams-uia-directory.ps1`, qui :
   - note la conversation sélectionnée (origine) ;
   - actionne « Nouveau message ». À défaut, il envoie Ctrl+N, seulement si Teams est déjà au premier plan ;
   - pose le nom dans « À : » par `SetValue` ;
   - relève les options **personnes** dont le nom contient tous les mots du destinataire (mots entiers, accents et
     casse ignorés). Il attend que l'ensemble soit stable 1,2 s, avec un plafond de 6 s.
3. Selon le nombre de personnes retenues :
   - **une** : elle est choisie par `Invoke`, puis vérifiée par le titre (mode `chat`) ou par la pastille unique du
     champ « À : » (mode `new`) ;
   - **plusieurs** : abandon propre, puis `choose`. Chaque candidate a pour libellé le texte de l'option (nom,
     organisation, alias, fonction), pour `aid` « `annuaire:` + nom exact de l'option », et pour type `annuaire` ;
   - **aucune** : abandon propre, puis refus `not_in_directory` : « « X » est introuvable dans l'annuaire Teams :
     vérifiez le nom, ou copiez le message. »
4. L'utilisateur choisit une candidate (`aid` `annuaire:…`). Le même parcours choisit l'option dont le nom est
   **exactement** celui-là. S'il n'y en a pas exactement une, c'est un refus `directory_changed`.
5. Le dépôt passe par `teams-uia-deposit.ps1`, avec le même texte, les mêmes @mentions et les mêmes garanties. En mode
   `new`, la vérification du titre est remplacée par celle de la pastille : une seule, qui porte le nom.
6. Destinataire de type groupe ou canal introuvable : comportement actuel (`choose` vide). Le message devient : « Aucune
   conversation Teams ne correspond à « X ». Ouvrez la conversation dans Teams une fois, puis réessayez. »

### Cas d'erreur
| Situation | Comportement |
|-----------|-------------|
| Bouton « Nouveau message » absent et Teams pas au premier plan | `no_new_message` : rien n'a bougé |
| Champ « À : » introuvable | `no_to_field` : abandon propre |
| Plusieurs personnes | `choose` (`annuaire`), après un abandon propre |
| Aucune personne | `not_in_directory` (409, message lisible), après un abandon propre |
| Option choisie disparue ou dédoublée | `directory_changed`, après un abandon propre |
| Ni bascule ni pastille après le choix | `open_failed`, abandon propre, rien n'est déposé |
| Pastille absente ou multiple au moment du dépôt | `title_mismatch` : rien n'est déposé |

« Abandon propre » : vider « À : » par `SetValue("")`, puis resélectionner la conversation d'origine. Si l'origine est
inconnue, le parcours appuie sur Échap, seulement quand Teams est au premier plan.

## Garanties (inchangées)
- Jamais d'envoi : aucune touche Entrée (la frappe C# refuse 0x0D), aucun bouton Envoyer. Dans le script annuaire, les
  seuls `Invoke` portent sur « Nouveau message » et sur une option de suggestion.
- Jamais de Chrome debug ni de CDP : uniquement l'accessibilité Windows (UIA).
- Rien n'est deviné : plusieurs personnes donnent `choose`.
- Rien n'est tapé dans la zone de message avant la vérification.

## Critères d'acceptation
- [ ] Liste sans correspondance et une seule personne dans l'annuaire : brouillon déposé (`DEPOSITED`), conversation
      = nom de la personne.
- [ ] Plusieurs personnes : `CHOOSE` avec les libellés de l'annuaire. Un clic redépose chez la personne exacte.
- [ ] Aucune personne : refus lisible « introuvable dans l'annuaire Teams », et Teams revient sur l'origine.
- [ ] Destinataire de type groupe : jamais d'annuaire, message « Ouvrez la conversation dans Teams une fois… ».
- [ ] Mode `new` : le dépôt vérifie la pastille, pas le titre.
- [ ] Garde-fou : un test lit `teams-uia-directory.ps1`. Il vérifie : pas d'Entrée, pas d'« Envoyer », pas de
      SendKeys, exactement deux `.Invoke()`, et la frappe qui refuse 0x0D.

## Plan de test minimal
- Unitaires runner (`TeamsUiaDepositTest`) :
  - annuaire ouvert, mode `chat`, puis dépôt ;
  - annuaire ouvert, mode `new`, puis dépôt avec `newChat` ;
  - plusieurs personnes, puis `choose` avec `aid` `annuaire:` ;
  - choix `annuaire:`, puis option exacte transmise ;
  - aucune personne, puis `not_in_directory` ;
  - groupe, puis pas d'annuaire ;
  - `looksLikePerson` ;
  - garde-fou du script annuaire.
- Unitaires gateway (`TeamsUiaDepositServiceTest`) : message `choose` vide (« Ouvrez la conversation… ») et message
  `choose` annuaire.
- Isolation : inchangée (`requireOwned`, puis lecture sous `user_id`). Les tests d'intégration existants couvrent le 404.
- Mesure réelle : 4 passages au poste EDENRED (voir § Mesure).

## Impacts
- Runner :
  - nouveau script `teams-uia-directory.ps1` ;
  - `TeamsUiaDeposit` (repli annuaire, `aid` `annuaire:`) ;
  - `teams-uia-deposit.ps1` (paramètre `newChat`).

  **Il faut mettre à jour les runners.** Un ancien runner garde l'ancien comportement.
- Gateway : messages de `TeamsUiaDepositService` (choose vide, choose annuaire).
- Écran : aucun changement. Les candidates s'affichent déjà en boutons (SF-303-02).
- Tables et endpoints : aucun changement.

## Préoccupations transversales
- Auth / Principal : non.
- Contexte tenant : non.
- Plans / limites : non.
- Navigation : non.

## Hors périmètre
- Groupes et canaux absents de la liste : pas de création de conversation de groupe.
- Envoyer : jamais.
- Faire défiler la liste virtualisée : l'annuaire couvre le besoin.
