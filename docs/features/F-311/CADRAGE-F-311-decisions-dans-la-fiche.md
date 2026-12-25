# Cadrage — F-311 : les décisions se rangent toutes seules dans la fiche du bon sujet

Demande du PO, 2026-12-25. Statut : cadrée le 2026-12-25.

## 1. Le besoin

Depuis un terminal, un échange touche souvent plusieurs sujets. Une décision, une correction, un responsable ou une
échéance y sont dits, puis la fiche (`STATE.md`) du sujet concerné ne les porte pas : l'agent les perd, et un livrable
ressort avec l'ancienne valeur (cas du 22/12 : « activé » décidé, « partiel » réécrit ensuite). Ce rangement doit être
**automatique** : ni demande, ni clic, ni question de plus.

## 2. Décision actuelle et ce qu'on y ajoute

Aujourd'hui, seule la consigne demande à l'agent de tenir la fiche ; l'audit F-304 a montré qu'une phrase de plus ne
change rien. On ajoute un **mécanisme de la passerelle**, hors du temps de réponse. L'existant est prolongé : file
durable `async_jobs` (F-247), garde de citation (`StateNotesGuard`), attente du poste (F-284), candidats de sujets
(F-300), copie en base des fiches (`prompt_source_files`, F-148), permissions (F-121). La consigne système ne bouge pas.

## 3. Fonctionnement

1. **Détecter** — à la fin de chaque tour humain, un travail durable relit le message, la réponse et la réponse
   précédente, avec la liste des sujets du poste. Un appel au modèle rend au plus 6 notes typées, chacune avec une
   citation. La passerelle rejette toute note dont la citation n'est pas dans l'échange, dont le sujet n'est pas dans la
   liste, ou qui contient un secret. Sujet incertain : sujet du terminal, avec mention du doute.
2. **Garder** — les notes vivent dans `decision_notes`, sans expiration tant qu'elles attendent.
3. **Comparer** — poste connecté et sans tour en cours (attente bornée à 2 h), la fiche est lue en direct. Un second
   appel dit, pour chaque note, si la fiche la porte déjà et quelles lignes elle contredit. Les lignes sont désignées
   par leur numéro : le modèle ne rédige rien qui soit écrit.
4. **Écrire** — insertion seule, par un nouvel outil du runner, avec comparaison de l'empreinte du fichier. Section
   « Décisions notées automatiquement », la plus récente en tête ; la ligne contredite reçoit une marque de renvoi.
5. **Signaler** — les livrables récents qui portent encore l'ancienne valeur sont nommés, jamais modifiés.
6. **Dire** — une ligne discrète sous la réponse : ce qui est noté et dans quelle fiche.

## 4. Écriture sûre

| Risque | Garde |
|---|---|
| Écraser une modification concurrente | Outil `insert_into_file` : empreinte SHA-256 attendue, sinon refus et relecture |
| Perdre du texte | L'outil ne sait qu'insérer ; remplacement du fichier par déplacement atomique |
| Sortir du dossier du sujet | Chemin relatif, sans `..`, chemin réel sous la racine du sujet, pas de lien symbolique |
| Encodage, BOM, fins de ligne | Octets d'origine intacts ; la ligne ajoutée suit le jeu de caractères et la fin de ligne du fichier |
| Doublon après coupure | Avant d'écrire, une ligne identique déjà présente ⇒ « déjà notée » |
| Fiche absente | Rien n'est créé ; la note le dit |
| Permissions | Règle « refuser » ou « demander » sur l'écriture ⇒ rien n'est écrit, la raison est dite ; mode plan ⇒ attente |

Un runner antérieur n'a pas l'outil : les notes attendent, avec la raison « mettre à jour le runner ».

## 5. Validation sur des échanges réels (2026-12-25)

Échanges réels en lecture seule, rejoués hors production avec le fournisseur déjà utilisé par la passerelle. Aucun
contenu client n'est dans le dépôt. **Mise au point** : 88 tours, dont tous ceux du sujet concerné le 22/12.
**Contrôle** : 60 autres tours, tirés au sort, jamais vus pendant la mise au point.

Contrôle, consigne finale :

| Modèle | Faits importants trouvés | Notes justes | Hors attendu | Mauvais sujet affirmé | Entrée / sortie par tour |
|---|---|---|---|---|---|
| **Opus 5.5** | **56 / 57** | 75 | 0 | 1 | 6 900 / 575 |
| Sonnet 5.5 | 46 / 57 | 52 | 0 | 1 | 6 900 / 615 |
| Haiku 5.5 | 43 / 57 | 62 | 24 | 4 | 6 900 / 2 400 |

Mise au point : Opus 57 / 59 (consigne précédente), Sonnet 50 / 59 (consigne finale). Les trois corrections du 22/12
sont trouvées par Opus et par Sonnet.

**Limite de cette mesure** : la référence a été étiquetée par l'agent de livraison, après lecture des sorties des
modèles. Les rappels sont donc optimistes ; l'écart entre modèles est plus sûr que les valeurs absolues. Pas de
relecture par le PO.

**Comparaison à la fiche** (75 notes, 43 fiches) : Sonnet et Opus donnent le même verdict « déjà noté / nouveau » pour
73 notes sur 75. Avec un extrait de 24 000 caractères au lieu de 60 000, Sonnet garde 72 verdicts sur 75 pour 44 % de
jetons en moins.

**Choix** : Opus 5.5 pour détecter (Sonnet laisse passer environ une décision sur six, exactement le défaut signalé),
Sonnet 5.5 pour comparer. Les deux se règlent par configuration.

## 6. Coût (0,92 € pour 1 $)

| Étape | Par tour | Base |
|---|---|---|
| Détection, Opus 5.5 | ≈ 0,036 € | jetons mesurés, prix catalogue sans cache |
| Comparaison, Sonnet 5.5 | ≈ 0,02 € au plus | 0,72 fiche par tour ; moins quand plusieurs notes partent ensemble |
| **Total** | **≈ 0,055 €** | |

Pour 35 tours humains par jour sur 22 jours : environ 40 € par mois. Détection en Sonnet : environ 0,038 € par tour.
La consommation est décomptée comme celle d'un tour, et le coût rangé dans `async_jobs`.

## 7. Découpage

| SF | Contenu | Estimation |
|---|---|---|
| SF-311-01 | Détecter et garder : travail durable, gardes, table, lecture par l'écran | 1 j |
| SF-311-02 | Outil runner `insert_into_file` et capacité `insert_cas` | 0,5 j |
| SF-311-03 | Comparer, écrire, attendre le poste, nommer les livrables contredits | 1,5 j |
| SF-311-04 | La ligne sous la réponse | 0,5 j |

## 8. Limites assumées

- Terminaux hébergés (sans poste) : hors périmètre.
- Tours automatiques (courses, routines) : non relus.
- Le contenu des images et des PDF n'est pas lu : ils sont nommés « à vérifier » quand la page dont ils portent le nom
  contient l'ancienne valeur.
- Une fiche en UTF-16 n'est pas modifiée.
- L'agent peut ensuite déplacer ou réécrire ces lignes : la fiche reste la sienne.
