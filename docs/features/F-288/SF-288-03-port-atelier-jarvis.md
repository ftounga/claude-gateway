# Mini-spec — [F-288 / SF-288-03] `AtelierChatService` parle à Jarvis par un port

## Identifiant / parente / statut
`F-288 / SF-288-03` — F-288 « Le backend en modules » — `in-review` — 2026-12-07 — branche `feat/SF-288-03-port-atelier-jarvis`

## Objectif
Le dernier fichier du noyau qui cite Jarvis, `AtelierChatService`, ne connaît plus que l'interface noyau
`JarvisAtelierPort`. Ce qui part chez le fournisseur ne change **pas d'un octet**.

## Comportement attendu
- `atelier/JarvisAtelierPort` (noyau) : 22 méthodes. Elles couvrent les 14 collaborateurs Jarvis d'avant :
  - budget ;
  - délégations et ligne-lien ;
  - notes du message : consigne orale, coupure, portrait, état connu ;
  - univers ;
  - courrier et agenda : note, « oui » vérifié, outils, exécution ;
  - compteur et extraction d'état ;
  - annonce, rejeu des lignes-liens.
- `jarvis/JarvisAtelierAdapter` (@Component) reprend **telle quelle** chaque logique :
  - mêmes gardes « composant absent ⇒ rien », même ordre, mêmes textes ;
  - les collaborateurs restent facultatifs, branchés par mutateur comme avant (l'univers par `ObjectProvider`).
- Dans `AtelierChatService`, une seule injection facultative (`setJarvisAtelierPort`) remplace les 14 mutateurs Jarvis.
- `replayableHistory` (statique) reçoit le rejeu des lignes-liens en paramètre. Le service passe le port ; les formes
  historiques à 3 et 4 arguments gardent l'identité.

### Cas d'erreur

| Situation | Comportement |
|---|---|
| Refus de budget | `JarvisBudgetException` levée par le port avant tout appel ; même code, même phrase (scénario « refus-de-budget ») |
| Tour coupé | Le lien passe à « échec », la délégation à `FAILED`, l'annonce `failed=true` (scénario « tour-coupe ») |
| Port absent (noyau seul) | Aucun comportement Jarvis, et aucun outil `courriel_*`/`agenda_*` reconnu. En production le port est toujours présent (même jar) |

## Critères d'acceptation
- [x] **Payload identique à l'octet près**. `JarvisAtelierPayloadGoldenTest` porte 12 scénarios :
  - texte, outils, pièces jointes, interjection, suite F-282 ;
  - tour vocal (personnalité, ton sobre, coupure, état connu), présentation ;
  - délégation reformulée, délégation directe ;
  - fil Jarvis (univers, courrier, agenda, « oui », ligne-lien rejouée) ;
  - tour coupé, refus de budget.

  Pour chacun, le test sérialise **toutes** les requêtes envoyées au fournisseur (modèle, consigne système, outils,
  messages, raisonnement, contexte, mode, forme) et **tous** les appels reçus par Jarvis. Les références ont été
  enregistrées sur le code d'avant (commit `db64d9e3`) ; elles passent inchangées après l'inversion.
- [x] Le test voit un octet : une espace ajoutée au rejeu d'une ligne-lien fait échouer « fil-jarvis ».
- [x] Garde SF-288-04 sans exception : aucun fichier du noyau ne cite `fr.claudegateway.jarvis`.
- [x] Tests `AtelierChat*`, test de référence et contexte complet verts (85 classes) ; jar démarré en profil `dev`, santé identique.
- [ ] CI de la PR verte, puis CI de `main` (V10).

## Plan de test
Le test de référence ci-dessus fait foi. Tests existants : seul le branchement change (`jarvisAdapter.setX` au lieu
de `service.setX`) ; aucune assertion n'est modifiée. Isolation `user_id` : chaque appel du port reçoit le `user_id`
du tour, comme avant.

## Impact
- Aucune table, aucun endpoint, aucune configuration.
- **Artefact déployé** : 2 classes ajoutées (port, adaptateur), `AtelierChatService` modifié, sans changement de
  comportement (preuve ci-dessus).
- Préoccupation transversale **Contexte tenant** : les composants qui reçoivent `user_id` du tour sont
  `JarvisAtelierAdapter` (les 22 méthodes) et les 14 collaborateurs Jarvis qu'il appelle, tous inchangés.

## Hors périmètre
Déplacement de Jarvis dans son module (SF-288-05).
