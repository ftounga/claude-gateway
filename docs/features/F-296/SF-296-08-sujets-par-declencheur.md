# Mini-spec — F-296 / SF-296-08 — `sujets:` par déclencheur

## Identifiant
`F-296 / SF-296-08` — feature parente `F-296`

## Statut
`done`

## Date de création
2026-12-11

## Branche Git
`feat/SF-296-08-sujets-par-declencheur`

---

## Objectif
La liste `sujets:` d'un skill se déclare par déclencheur, comme `sortie:` (SF-296-07), pour qu'un mode sans passage
par sujet n'en lance pas.

## Constat
`sujets:` était global : posée sur le skill de suivi, elle lançait 9 passages aussi pour « après comité » et
« mise à jour EIS », qui ne doivent pas en lancer.

---

## Comportement attendu
```
sujets:
  suivi du jour: [alarm4tech, vulnman]
  point hebdo:
    - alarm4tech
    - vulnman
```
- En ligne (`[…]`) ou en liste indentée sous le déclencheur.
- Le nom du déclencheur est normalisé comme dans SF-296-07 (`SkillTriggers.key`, guillemets « » retirés), et
  c'est le même déclencheur du tour (`invokedTrigger`) qui sert à `sortie:` et à `sujets:`.
- La forme globale (`sujets: [a, b]`, ou `- a` juste sous `sujets:`) reste valable.
- Liste du déclencheur, sinon forme globale, sinon **aucun passage**. Un déclencheur absent, sans forme globale, ne
  lance donc aucun passage.
- `/nom` : la forme globale seule.

## Cas d'erreur
Une clé vide est ignorée. 20 sujets au plus par liste. Aucune exception.

## Critères d'acceptation
- [x] « suivi du jour », « point hebdo », « après comité » donnent leur liste, la leur, et aucune ; `/nom` aucune.
- [x] Forme mixte : la forme globale s'applique à `/nom` et aux déclencheurs sans liste propre.
- [x] Un tour lancé par un déclencheur sans sujets ne lance aucun passage.

## Plan de test
- `SkillSubjectsTest` (+2) : listes par déclencheur (en ligne, en liste), déclencheur absent, `/nom`, forme mixte.
- `AtelierChatServiceSkillInvocationTest` (+1) : des sujets déclarés pour un autre déclencheur ne lancent aucun
  passage.
- Non-régression : `SubjectPassesTest`, `SubjectPassRunnerTest`, `OutputContractCheckTest`,
  `AtelierChatServiceOutputContractTest`.

## Impact
- **Composants** : `SkillSubjects` (lecture par déclencheur), `AtelierChatService` (déclencheur du tour partagé
  entre `sortie:` et `sujets:`).
- **Runner, tables, endpoints, frontend** : non modifiés.

## Préoccupations transversales
Aucune cochée.

## Hors périmètre
- Poser l'en-tête sur le skill client : c'est le PO qui le fait.
