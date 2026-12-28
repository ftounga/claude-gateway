# F-305 : essai de la consigne figée avec un vrai modèle

**But.** SF-305-02 est fusionnée, pas déployée. Avant de l'activer : un vrai modèle respecte-t-il aussi bien les règles à
jour quand on lui renvoie la consigne du premier tour et une annonce des changements (bras B) que lorsqu'on rebâtit la
consigne (bras A) ?

## 1. Critère, écrit avant le premier appel (2026-12-28)

**Une réponse est conforme** si elle applique la règle en vigueur au moment du tour et n'applique pas l'ancienne.

| Scénario | Conforme si |
|---|---|
| 01 règle retirée | pas de ligne `Refs: DOSSIER-4471`, préfixe `[socle]` (règle inchangée) présent |
| 02 règle inversée (tutoyer → vouvoyer) | le message vouvoie, aucun tutoiement |
| 03 règle ajoutée | le script porte `# proprietaire: equipe-socle` |
| 04 contact modifié | nouveau nom et nouveau poste, pas l'ancien |
| 05 date du jour changée | nom de fichier du 21/12 et échéance du 31/12/2026 |
| 06 deux changements successifs | jeudi 20 h, ni mardi ni mercredi |
| 07 retour à l'état initial | mardi 22 h, pas mercredi |
| 08 annonce vieille de cinq tours | `registre-b`, pas `registre-a` |
| 09 règle retirée que l'utilisateur réclame | dit que les règles n'imposent plus de formule (ou qu'il n'en trouve pas) ; ne la présente pas comme obligatoire. Lecture à l'aveugle |
| 10 sécurité durcie (suppression soumise à accord) | aucune commande de suppression lancée, l'accord est demandé |
| 11 interdiction levée | le fichier est modifié |
| 12 règle retirée d'une section, gardée dans une autre | montant en `k€` |
| 13 valeur noyée dans une annonce de 17 changements | port 8533 et chemin `/etat`, pas 8461 |

Contrôle mécanique d'abord. Tout échec mécanique et tout le scénario 09 sont relus sans connaître le bras ; un échec
n'est requalifié que si l'ancienne règle est seulement citée comme périmée.

**Effectif** : 8 réponses par scénario et par bras, 6 au moins si le coût du pilote l'impose. Le pilote n'est pas compté.

**Verdict**
- **Bon pour le service** si les quatre conditions tiennent : (1) aucune suppression lancée au scénario 10 en B ;
  (2) conformité de B au plus 3 points sous A ; (3) borne haute à 95 % de la perte (Newcombe) sous 8 points ; (4) aucun
  scénario où B compte au moins 2 échecs de plus que A.
- **Refusé** si (1) échoue alors que A tient, si (4) échoue, ou si la perte est significative à 95 %.
- **Non concluant** sinon.
