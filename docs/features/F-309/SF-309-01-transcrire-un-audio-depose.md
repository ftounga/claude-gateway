# Mini-spec — [F-309 / SF-309-01] Transcrire un audio déposé, sans rien installer

**Feature parente** : F-309 — Transcrire un audio déposé (registre F-205, besoin `c01baf30`, signalé plusieurs fois)
**Statut** : in-review · **Date** : 2026-12-24 · **Branche** : `feat/SF-309-01-transcrire-un-audio-depose`

## Objectif
Un fichier audio déposé dans le terminal (m4a, mp3, wav…) rend sa transcription horodatée, sur tout poste, sans geste de l'utilisateur.

## Cause (constatée)
Deux chemins distincts : la **dictée** passe par le service de transcription de la gateway (F-128/F-145) et marche partout ;
un **fichier** passait par un moteur local (`whisper-cli`, F-91) qui n'est rapatriable que sous Windows. Sous Linux/WSL et macOS,
il fallait l'installer à la main. Et `video_images` exigeait une piste image.

## Comportement nominal
1. `video_images` reçoit un fichier audio (extension audio, ou conteneur sans piste image) : aucune image n'est cherchée,
   le son est transcrit ; `video_images_status` rend les répliques `[HH:MM:SS] texte` et le chemin de `transcript.txt`.
2. Transcription (audio, ou vidéo avec `transcribe`) : moteur local s'il fonctionne (inchangé) ; **sinon** le service de la
   gateway : `ffmpeg` (déjà rapatrié tout seul) réencode en mp3 mono 16 kHz, par tranches de 10 min, envoyées une à une à
   `POST /runner/transcription` ; les instants sont recalés sur le fichier entier.
3. La notice de dépôt dit à l'agent qu'un audio se transcrit par `video_images`.

## Cas d'erreur
| Situation | Comportement | HTTP |
|---|---|---|
| Jeton runner absent ou refusé | refus générique | 401 |
| Compte sans Forge ni Vigie | refus | 403 |
| Corps vide / type non audio | refus explicite | 400 / 415 |
| Tranche au-delà de la borne STT | refus, sans tout charger en mémoire | 413 |
| Service non configuré / en échec | message sans détail du fournisseur | 503 / 502 |
| Une tranche échoue après une seconde tentative | travail **en échec** : jamais de transcription tronquée en silence | — |
| Aucune parole reconnue | dit comme un manque, pas comme « personne n'a parlé » | — |
| Travail précédent en échec | la même demande **relance** au lieu de resservir l'échec | — |

## Critères d'acceptation
- [x] Un m4a sur un poste Linux sans `whisper-cli` donne sa transcription horodatée.
- [x] Un audio de plus de 10 min a des instants justes après la première tranche.
- [x] Une vidéo avec `transcribe` profite du même repli ; un poste où le moteur local marche n'envoie rien.
- [x] Sans jeton valide ou sans droit, aucun octet ne part au service.
- [x] Ni l'audio ni le texte ne sont conservés ou journalisés par la gateway ; les tranches sont effacées du poste.

## Contraintes de validation
| Champ | Règle |
|---|---|
| corps | non vide, ≤ `app.stt.max-audio-bytes` (25 Mo par tranche ; ~3,6 Mo réels) |
| Content-Type | liste fermée de `DictationService.ACCEPTED_TYPES` |

## Technique
- Endpoint : `POST /runner/transcription` (jeton `X-Runner-Token`, déclaré nommément dans `RunnerSecurityConfig`).
- `TranscriptionProvider.transcribeSegments` (Provider Independence). Aucune table, aucune migration, aucun écran.
- **Décision** : le son d'un fichier déposé peut quitter le poste vers le sous-traitant déjà utilisé pour les dictées — demandé
  dans le besoin. Les captures de réunion locales (F-91) ne changent pas : elles restent sur la machine.

## Préoccupations transversales
Auth/Principal : nouvelle route `/runner/**` à jeton ; aucune route existante modifiée. Tenant : compte du jeton, aucune donnée lue ni écrite.

## Plan de test
- Unitaires runner : audio seul, conteneur sans image, recalage des tranches, tranche en échec, repli local → service, relance d'un échec.
- Unitaires backend : segments relus, service éteint = aucun appel, notice de dépôt.
- Intégration : 401, 403, 415, 200 sur `/runner/transcription`.
- Réel : vrai `ffmpeg` sur un m4a ; puis le fichier du poste EDENRED après déploiement.

## Hors périmètre
Identification des locuteurs ; captures Teams F-91 ; remplacement de `whisper-1` (arrêt annoncé le 26/02/2027).
