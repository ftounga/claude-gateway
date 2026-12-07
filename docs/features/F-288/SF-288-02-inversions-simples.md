# Mini-spec — [F-288 / SF-288-02] Inversions simples : le noyau cesse de citer Jarvis (hors AtelierChatService)

## Identifiant / parente / statut
`F-288 / SF-288-02` — F-288 « Le backend en modules » — `in-review` — 2026-12-07 — branche `feat/SF-288-02-inversions-simples`

## Objectif
Supprimer 5 des 6 fichiers du noyau qui citent `fr.claudegateway.jarvis` (cadrage §1), sans aucun changement de comportement.

## Comportement attendu (identique à avant)

| Fichier du noyau | Avant | Après |
|---|---|---|
| `account/AccountService` | 7 setters optionnels sur des dépôts/services Jarvis, 7 purges à la suppression du compte | `List<AccountDataPurger>` (interface du noyau) ; `jarvis/JarvisAccountDataPurger` porte les 7 purges **dans le même ordre, mêmes conditions**, appelées **au même endroit** (après les veilles, avant le parcours F-176), même transaction |
| `stt/stream/ElevenLabsStreaming…`, `stt/utterance/ElevenLabsUtterance…` | importaient `jarvis.stt.JarvisSttStreamProperties` / `JarvisUtteranceProperties`, enregistrées par `JarvisConfig` | les deux records déplacés dans `stt.stream` / `stt.utterance` (mêmes noms, **mêmes préfixes** `app.jarvis.stt-stream` / `app.jarvis.utterance`), enregistrés par `stt/ElevenLabsSttConfig` (noyau) |
| `dictation/DictationController` | `JarvisUsageService` optionnel | `DictationClipUsage` (interface du noyau) optionnelle, implémentée par `JarvisUsageService` |
| `atelier/AtelierChatController` | `catch (JarvisBudgetException)` | `catch (NamedTurnRefusalException)` (noyau) ; `JarvisBudgetException` en hérite, mêmes codes `jarvis_budget_confirm/hard`, même phrase |

Reste : `atelier/AtelierChatService` → SF-288-03.

### Cas d'erreur
| Situation | Comportement |
|---|---|
| Jarvis absent (futur noyau seul) | Aucune purge Jarvis, dictée non comptée, aucun refus de budget — le noyau démarre |
| Nom de bean en double (`sttConfig` existait dans `teams.meeting.stt`) | Rencontré en test : la configuration s'appelle `ElevenLabsSttConfig` |

## Critères d'acceptation
- [x] `grep fr.claudegateway.jarvis` dans `src/main` hors `jarvis/` : seul `atelier/AtelierChatService` reste.
- [x] Tests ciblés verts : AccountServiceTest, Dictation*, JarvisBudget*, ElevenLabs*, JarvisUtterance*, JarvisSttSession*, JarvisVocabulary, AtelierChatServiceBudgetTest, JarvisPortraitApi, JarvisCalendarMail, contexte complet (22 classes).
- [ ] Suite complète verte sur la CI de la PR.

## Plan de test
Tests existants inchangés (aucun test affaibli) ; contexte complet ; CI. Isolation : `purgeUser(userId)` inchangé.

## Impact
Aucune table, aucun endpoint, aucune configuration. Artefact déployé : mêmes classes à 4 nouvelles près
(interfaces + adaptateur), comportement identique. Préoccupations transversales : **Contexte tenant** — la purge
d'un compte ; composants : `AccountService.deleteAccount` → `JarvisAccountDataPurger.purgeUser` (7 purges, toutes
filtrées par `user_id` comme avant).

## Hors périmètre
`AtelierChatService` (SF-288-03), garde (04), déplacement (05).
