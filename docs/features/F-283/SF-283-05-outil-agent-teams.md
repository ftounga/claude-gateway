# Mini-spec — F-283 / SF-283-05 Outil de l'agent : lire la conversation Teams ouverte

## Identifiant
`F-283 / SF-283-05`

## Feature parente
`F-283` — Envoyer la conversation Teams ouverte au sujet (accessibilité Windows)

## Statut
`in-review`

## Date de création
2026-12-06

## Branche Git
`feat/SF-283-05-outil-agent-teams`

---

## Objectif
L'agent de la Forge dispose d'un outil `teams_conversation_ouverte` qui lit, en lecture seule, la conversation
Teams ouverte sur le poste du sujet (« regarde ce que David vient de m'écrire »).

## Comportement attendu

### Cas nominal
1. L'outil est déclaré sur un terminal servi par un poste (hors terminal Teams) dont le runner annonce `teams-uia`.
   Il s'agit d'une propriété **stable** du poste : la définition est courte et **fixe**, ce qui garde intact le
   préfixe caché. Rien de volatil n'entre dans la consigne système.
2. Appel `{nombre?}` ⇒ la gateway lit la conversation par le poste du sujet (`TeamsUiaService.read`, origine
   « agent », journal du poste). Elle rend au modèle le bloc du bouton du sujet (titre, auteur, heure, texte exact,
   liens, « [image dans le message] »), limité aux `nombre` messages les plus récents (30 par défaut, 200 au plus).
3. **Lecture seule** : rien n'est écrit dans Teams. La mémoire des messages envoyés au sujet (SF-283-03) n'est ni
   lue ni modifiée. Aucune capture n'est prise : le modèle ne voit pas les images.
4. L'outil est admis en mode « plan », car c'est une lecture.

### Cas d'erreur
| Situation | Comportement attendu |
|-----------|---------------------|
| Terminal hébergé / sans poste | erreur d'outil « Teams ne se lit que sur un poste Windows connecté… » |
| Poste hors ligne, runner ancien, non Windows | message de SF-283-02 rendu comme erreur d'outil |
| Teams fermé, aucune conversation, délai | message du runner rendu comme erreur d'outil |

## Critères d'acceptation
- [ ] L'outil est déclaré seulement si le poste annonce `teams-uia`, avec une définition identique d'un tour à l'autre.
- [ ] L'appel rend le bloc des messages récents ; les erreurs sont lisibles par le modèle.
- [ ] Une scène Jarvis est déclarée (`GENERIQUE`, libellé « Lecture de la conversation Teams ouverte »).

## Plan de test
- `TeamsUiaToolCatalogTest` : définition fixe, rendu borné.
- `AtelierChatServiceTeamsUiaTest` : déclaration selon la capacité et la cible, lecture nominale par le poste du
  sujet (filtre `user_id` porté par `TeamsUiaService.read`), Teams fermé ⇒ erreur, aucune capture.
- `JarvisSceneRegistryGuardTest` : l'outil figure au registre.

## Impact
- Gateway : `TeamsUiaToolCatalog` (nouveau), `AtelierChatService` (mutateur, déclaration, aiguillage, liste du mode
  plan).
- Front : `jarvis-scene-registry.json` (1 entrée).
- Aucune table, aucun endpoint, aucune route. Préoccupation transversale **Contexte tenant** : le poste vient du
  sujet possédé (`requireOwned`) et la lecture repasse par `RunnerHostService.requireOwned`.

## Hors scope
- Écrire dans Teams, lire une autre conversation que celle qui est ouverte, joindre la capture au modèle.
