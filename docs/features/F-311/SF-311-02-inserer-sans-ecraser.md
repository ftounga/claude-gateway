# Mini-spec — [F-311 / SF-311-02] Insérer dans un fichier sans jamais écraser

- **Feature parente** : `F-311` · **Statut** : `ready` · **Créée le** : 2026-12-25
- **Branche** : `feat/SF-311-02-inserer-sans-ecraser`

## Objectif

Donner au runner un outil qui insère du texte dans un fichier existant du sujet, seulement si ce fichier est encore
celui qu'on a lu.

## Comportement attendu

### Cas nominal

`insert_into_file {path, expected_sha256, inserts:[{at, content}]}` : `at` est une position en octets dans le fichier
d'origine, `content` du Base64. L'outil relit le fichier, compare l'empreinte, compose le résultat, l'écrit à côté puis
le déplace en place de façon atomique, droits conservés. Capacité annoncée : `insert_cas`. Outil interne à la
passerelle, jamais proposé au modèle.

### Cas d'erreur

| Situation | Code rendu |
|---|---|
| Fichier modifié depuis la lecture | `conflict` |
| Fichier absent / dossier / lien symbolique | `not_found` / `is_directory` / `not_a_file` |
| Chemin absolu, `~`, `..`, ou chemin réel hors du sujet | `invalid_input` |
| Plus de 20 insertions, plus de 16 Kio, position hors du fichier | `invalid_input` |
| Fichier de plus de 8 Mio | `too_large` |

## Critères d'acceptation

- [ ] Tous les octets d'origine sont conservés, dans l'ordre.
- [ ] Empreinte différente ⇒ fichier intact.
- [ ] Aucun fichier hors du dossier du sujet n'est touché, lien symbolique compris.
- [ ] Les droits du fichier sont conservés ; aucun fichier temporaire ne reste.
- [ ] Un runner antérieur répond `unsupported_tool`.

## Hors scope

Création de fichier, suppression, remplacement.

## Contraintes de validation

Voir le tableau des erreurs.

## Technique

`FileTools`, `ToolRouter.capabilities()`, `RunnerToolGateway.insertIntoFile`. Aucune table, aucun endpoint. Préoccupations
transversales : aucune.

## Plan de test

- Unitaires (runner) : insertion multiple, conflit, hors dossier, lien symbolique, CRLF, bornes, droits.
- Unitaires (gateway) : trame émise.
- Isolation : l'outil passe par la cible du sujet possédé, comme les autres.
