# Mini-spec — [F-288 / SF-288-04] Garde : le noyau ne cite pas Jarvis

## Identifiant / parente / statut
`F-288 / SF-288-04`, de F-288 « Le backend en modules ». Statut `in-review`, 2026-12-07, branche `feat/SF-288-04-garde-noyau-sans-jarvis`.

## Objectif
Verrouiller l'acquis de SF-288-02 : plus aucun fichier du noyau (hors `jarvis/`) ne cite `fr.claudegateway.jarvis`. La
seule exception est nommée et temporaire : `atelier/AtelierChatService.java` (SF-288-03).

## Comportement
- `NoyauNeCitePasJarvisTest` parcourt `src/main/java/fr/claudegateway`. Il ignore `jarvis/` et l'exception nommée, et
  échoue en listant chaque fichier fautif, avec le renvoi au cadrage.
- `laGardeVoitUneCitation` fige ce que la garde reconnaît :
  - un `import` et un nom pleinement qualifié sont des citations ;
  - `fr.claudegateway.jarvisien` n'en est pas une ;
  - une classe du noyau nommée `Jarvis…` n'en est pas une non plus.
- Cas d'erreur : un fichier illisible fait échouer la garde (`IllegalStateException` portant le chemin). Il n'est jamais
  ignoré en silence.

## Critères d'acceptation
- [x] Garde verte sur main (2 tests).
- [x] La garde échoue quand on ajoute une citation à un fichier du noyau. Vérifié en ajoutant
  `// fr.claudegateway.jarvis.JarvisUsageService` dans `dictation/DictationClipUsage.java` : la garde a renvoyé
  `["dictation/DictationClipUsage.java"]`, puis le fichier a été restauré.
- [ ] CI verte (PR, puis main).

## Impact
Test seulement. Aucun changement de l'artefact déployé, aucune table, aucun endpoint.

## Hors périmètre
Le port d'`AtelierChatService` (SF-288-03), qui retirera l'exception. Le déplacement de Jarvis dans son module (SF-288-05).
