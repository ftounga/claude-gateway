# Mini-spec — F-306 / SF-306-02 — La réponse en réunion (backend)

**Feature parente** : F-306 — Le mode réunion (cadrage `CADRAGE-F-306-le-mode-reunion.md`, D5 à D9)
**Branche** : `feat/SF-306-02-la-reponse-en-reunion` — **Statut** : `in-progress` — **Date** : 2026-12-28 — **Estimation** : 1,5 j

## Objectif
Une question posée en réunion reçoit en quelques secondes une réponse écrite, courte et datée, tirée des fiches, ou
« Pas dans la fiche ».

## Comportement nominal
`POST /api/reunion/ask` `{question, workspaceIds?}` →
`{answer, found, askedAt, sources[{workspaceId, subjectName, kind, at, ofToday}], notices[], costEur, durationMs}`.

1. **Sources** : la dernière fiche de chaque sujet demandé ; sans fiche, son `STATE.md` tel que la passerelle l'a lu en
   dernier (24 000 caractères au plus, coupe dite) ; sinon rien. Sans sujet donné : les 12 fiches les plus récentes.
2. **Appel** : Claude Sonnet 5.5 par `AiAgentProvider`, réflexion adaptative, effort `low`, aucun outil, consigne fixe ;
   jour, sources encadrées et question dans le message. Réglable : `APP_REUNION_MODEL`, `APP_REUNION_EFFORT`,
   `APP_REUNION_TIMEOUT`.
3. **Avertissements posés par la passerelle**, même si le modèle les oublie : fiche d'un jour passé, repli `STATE.md` avec
   sa date, sujet sans rien à lire, **nombre de la réponse absent des sources**, réponse sans date, réponse coupée.
4. **Coût** en euros dans la réponse ; appel annexe au journal d'usage, origine Gateway (rien en clé personnelle).

## Cas d'erreur
| Situation | Comportement | HTTP |
|---|---|---|
| Question vide, > 1 000 caractères, > 12 sujets | `reunion_invalid` | 400 |
| Sujet inconnu ou d'un autre compte | Refus avant toute lecture | 404 |
| Sujet qui n'est pas sur poste | `routine_unsupported` | 400 |
| Rien à lire | « Pas dans la fiche. Aucune fiche… », **aucun appel** | 200 |
| Pas de réponse en 20 s | `reunion_timeout` ; l'appel abandonné reste compté | 504 |
| Fournisseur en échec, refus du modèle, réponse vide | `reunion_unavailable`, sans détail du fournisseur | 502 |
| Non authentifié / sans droit d'Atelier (ADMIN l'a d'office) | Refus | 401 / 403 |

## Critères d'acceptation
- [x] Réponse tirée de la fiche avec la date du fait ; « Pas dans la fiche » sinon (`found=false`).
- [x] Fiche ancienne et repli `STATE.md` annoncés avec leur date, sans dépendre du modèle.
- [x] Un nombre inventé est signalé ; un nombre qui ne vient que de la question aussi.
- [x] Une fiche contenant une instruction ne change pas le comportement et ne sort pas de son cadre.
- [x] Effort jamais vide ; appel accepté par Bedrock (vrai appel).
- [x] Coût en euros, inscrit au journal d'usage.

## Contraintes de validation
| Champ | Obligatoire | Max | Normalisation |
|---|---|---|---|
| question | Oui | 1 000 caractères | `strip()` |
| workspaceIds | Non | 12 sujets possédés, sur poste | doublons ignorés |
| APP_REUNION_EFFORT | Non | `low`, `medium`, `high` | vide ou inconnu ⇒ `low` |

## Technique
- Aucune table, aucune migration. Lectures : `meeting_briefs`, `prompt_source_files`. Écriture : `usage_turns` (annexe).
- `ReunionAnswerService`, `ReunionSources`, `ReunionPrompt`, `AnswerCheck` (purs), `ReunionProperties`, `ReunionConfig`.

## Plan de test
- Unitaires : `ReunionAnswerServiceTest` (nominal, fiche ancienne, information absente, nombre inventé, repli, plusieurs
  sujets, fiche hostile, rien à lire, clé personnelle, délai, échec, validations), `AnswerCheckTest`,
  `ReunionPropertiesTest`.
- Intégration : `ReunionApiIntegrationTest` (200, 400, 403, 404, repli).
- Isolation utilisateur : applicable — la fiche de B n'est jamais envoyée au modèle pour A ; sujet de B ⇒ 404, aucun appel.
- Réel, manuel : `ReunionBedrockLiveTest` (`BEDROCK_LIVE_TEST=1`), neuf questions sur des fiches fictives.

## Préoccupations transversales
- Auth, tenant, navigation : non. Plans / limites : appel annexe hors quota (comme Plume et la relecture) ; aucun gate
  modifié.

## Hors périmètre
- L'écran (SF-306-03), la voix, la mémoire d'une question à l'autre, Jarvis (non touché).

## Notes et décisions
- **Plafond de sortie 4 400 jetons, et non 400** : la réflexion compte dans le même plafond ; à 400, une réponse serait
  coupée après sa réflexion. La brièveté (60 mots) est tenue par la consigne.
- La question suivante ne voit pas la précédente : une réponse ne devient jamais la source d'une autre.
- Fiche présente mais ancienne : elle fait foi, signalée (cadrage D8 : `STATE.md` ne sert qu'à défaut de fiche).
