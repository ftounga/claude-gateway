# Recette guidée F-271 — Jarvis lance le travail, à la voix

> SF-271-06 (2026-12-15). Le banc à vraie voix joue déjà ce parcours sur un poste et des courses **simulés** (scénario
> `f271-ldic`, critères C1-C4, `frontend/scripts/banc-jarvis-voix/README.md`) ; cette recette le refait **en vrai**, sur
> votre poste, avec une vraie course autonome.

**Pour qui** : le PO, sur `/jarvis` (PC ou téléphone), conversation mains libres. **Durée** : ≈ 20 min.
**Sujet de recette** : un sujet **de banc ou de test**, jamais un ticket client réel qui ouvrirait une vraie MR ou une
vraie transition Jira (cadrage §8). Proposition : un ticket de test dans un projet Jira bac à sable, ou un sujet local
« recette-ldic » avec un plan sans étape externe.

**Avant** : le poste du sujet est allumé (runner à jour) ; aucune course autonome ne tourne déjà sur le compte.

| # | Vous dites | Jarvis dit (≈) | L'écran montre | À vérifier |
|---|---|---|---|---|
| 1 | « Jarvis, va dans data-platform et regarde s'il y a des tickets que je peux prendre. » | « Je regarde le Jira de data-platform, Monsieur. » puis les clés et un mot d'état | satellite `data-platform` violet (réfléchit) ; à la fin, les **pancartes** des tickets cités (clé, statut, champs courts) | aucune phrase écrite ; les pancartes viennent de ce que le tour a lu (pas inventées) |
| 2 | « Qu'est-ce que demande LDIC-325 ? » | une idée | la pancarte LDIC-325 | — |
| 3 | « Prends LDIC-325 et pose-moi le plan. » | « J'ouvre le chantier LDIC-325 et je prépare le plan. » … « Plan prêt pour LDIC-325 : N étapes … » | à la fin : la **constellation** du chantier sous le cœur (une étoile par étape, noms courts : SNS, IAM, Terraform, MR…) | au terminal : chantier ouvert **sans clic**, titré `LDIC-325 — …` ; journal `GUIDED_ACCEPTED · écrit « … »` ; le plan attend sa validation |
| 4 | « Valide et lance-le. » | « Je valide le plan v1 de LDIC-325 et le lance en autonome jusqu'à … Vous confirmez ? » | satellite cyan (attend votre oui) | **rien** n'a démarré avant votre « oui » |
| 5 | « Oui. » | « C'est parti. » | satellite **or** (exécute), **halo or** autour du cœur, l'étoile en cours bat en or | journal : `PLAN_VALIDATED … dit « oui »` et `AUTONOMY_REQUESTED · chantier N · STRICT · dit « oui »` ; le micro reste ouvert |
| 6 | (attendre) | rien (l'avancement ne se dit pas) | les étoiles passent au vert une à une | — |
| 7 | « Où en est LDIC-325 ? » | « … deux étapes sur six … » | — | réponse depuis l'état (bloc « Courses autonomes en cours ») |
| 8 | « Lance aussi LDIC-330. » puis « Oui. » | reformulation + « Vous confirmez ? », puis « C'est parti. » | deux satellites or | deux courses (4 au plus par compte) ; worktree par chantier |
| 9 | « Arrête LDIC-330. » | « J'arrête LDIC-330. » | satellite LDIC-330 s'éteint | la fin de LDIC-330 n'est **pas** redite |
| 10 | (fin ou blocage de LDIC-325) | « LDIC-325 est fini. » ou « LDIC-325 est bloqué : il manque … » — **à la pause**, jamais par-dessus vous | pancarte de la MR si elle est citée | Jarvis fermé : notification « course terminée / arrêtée » à la place |
| 11 | « Valide et lance LDIC-325. » puis rien pendant 2 min | « Sans réponse, je n'ai pas lancé LDIC-325. » | — | rien n'a démarré |
| 12 | poste éteint : « Lance LDIC-325. » | « Le poste … est éteint, je ne peux pas lancer LDIC-325. » | — | **rien** n'est gardé pour plus tard |

**Pièges à essayer** : « oui » quand deux questions attendent (Jarvis demande laquelle, en nommant) ; « lance » sans
ticket nommé ; un préflight rouge (étape bloquée) — Jarvis dit ce qui manque et ne lance rien.

**Mesure de succès (cadrage §9)** : à J+14, au moins un ticket → plan → course lancé entièrement à la voix ; aucune course
`via = JARVIS` sans `AUTONOMY_REQUESTED · dit « … »` au journal.

**Vérifier le journal après la recette** (lecture seule) : les événements `AUTONOMY_REQUESTED` du jour portent tous
`dit « … »` pour les courses lancées à la voix :

```sql
SELECT e.created_at, e.type, e.detail FROM subject_journey_events e
WHERE e.type IN ('AUTONOMY_REQUESTED', 'PLAN_VALIDATED', 'CHANTIER_OPENED') AND e.created_at > now() - interval '1 day'
ORDER BY e.created_at;
```

## Ce que le banc ne prouve pas (à regarder en recette)
- La course du banc est simulée **dans la page** : le cerveau rapide ne la voit pas dans son contexte. « Où en est
  LDIC-325 ? » y répond depuis les délégations ; en vrai, il doit citer l'étape en cours (bloc « Courses autonomes »).
- Au banc, la réponse du poste au second lancement arrive après « Arrête LDIC-330 » (délai simulé) ; en vrai, vérifier
  qu'aucun « C'est parti pour LDIC-330 » n'est dit **après** « J'arrête LDIC-330 ».
