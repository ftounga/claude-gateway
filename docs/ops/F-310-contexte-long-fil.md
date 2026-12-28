# F-310 : régler et mesurer le contexte d'un long fil

Simulation, hypothèses et tableaux : `docs/features/F-310/SF-310-02-contexte-reel.md`.

## Les réglages

| Variable | Défaut | Effet |
|---|---|---|
| `APP_ATELIER_CONTEXT_CLEAR_TRIGGER_TOKENS` | 200000 | Taille à partir de laquelle le fournisseur retire d'anciens résultats d'outils |
| `APP_ATELIER_CONTEXT_CLEAR_KEEP` | 3 | Derniers résultats toujours gardés |
| `APP_ATELIER_CONTEXT_CLEAR_AT_LEAST` | 20000 | Retrait minimal ; en dessous, rien n'est retiré |
| `APP_ATELIER_CONTEXT_SUMMARY_TRIGGER_TOKENS` | 0 | Résumé sur la taille réelle rejouée ; 0 = règle d'avant (120 000 jetons estimés) |

- Les défauts sont le comportement d'avant F-310.
- Repousser le nettoyage sans régler le seuil du résumé laisse le contexte grossir jusqu'à la fenêtre du modèle (1 million de jetons). Régler les deux ensemble.
- Réglage étudié, **non retenu** : 700000 / 20 / 100000 / 600000. Surcoût estimé : 65 $ par semaine au régime du 21/12/2026.
- Changer une variable redémarre le backend, ce qui coupe les tours en cours.
- **Retour arrière** : retirer les variables.

## Mesure à J+7

À lire avant et après tout changement, sur deux périodes de même durée postérieures au 18/12/2026 : avant cette date, les rubans n'étaient presque pas rangés et la comparaison serait fausse. L'écriture du cache seule ne suffit pas : elle peut baisser pendant que la lecture et les reprises à froid augmentent.

**Coût, cache, durée** (tarif Opus 5.5, en dollars par million de jetons : entrée 4, sortie 20, écriture 8 à 1 h et 5 à 5 min depuis F-315, lecture 0,20)

```sql
SELECT date_trunc('day', occurred_at) AS jour, count(*) AS tours,
       round(avg(input_tokens * 4 + output_tokens * 20 + cache_write_tokens * 8 - coalesce(cache_write_short_tokens, 0) * 3 + cache_read_tokens * 0.2) / 1e6, 2)
           AS cout_par_tour_usd,
       round(avg(cache_write_tokens)) AS ecriture_par_tour,
       round(avg(cache_read_tokens)) AS lecture_par_tour,
       round(avg(iterations), 1) AS etapes_par_tour,
       round((percentile_cont(0.5) WITHIN GROUP (ORDER BY duration_ms))::numeric / 1000) AS duree_mediane_s,
       round((percentile_cont(0.5) WITHIN GROUP (ORDER BY max_context_tokens))::numeric) AS contexte_median,
       max(max_context_tokens) AS contexte_max
FROM atelier_turn_measures
WHERE occurred_at > now() - interval '7 days'
GROUP BY 1 ORDER BY 1;
```

Comparer aussi à nombre d'étapes proche : un tour plus long coûte plus, quel que soit le réglage.

**Aveux d'erreur** (indice grossier : des tournures, pas un jugement)

```sql
SELECT date_trunc('day', created_at) AS jour, count(*) AS reponses,
       count(*) FILTER (WHERE content ~* '(je me suis tromp|j.ai eu tort|mon erreur|erreur de ma part|je corrige ce que)')
           AS aveux
FROM atelier_messages
WHERE role = 'ASSISTANT' AND created_at > now() - interval '7 days'
GROUP BY 1 ORDER BY 1;
```

Repère : 19 aveux pour 599 réponses du 13 au 25/12/2026, soit environ 3 %. Avec si peu de cas, un écart d'un ou deux points en une semaine ne prouve rien.

**Résumés et débordements** : dans les journaux (`docs/ops/cloudwatch-requetes-forge.md`), compter « Fil d'Atelier compacté » et « Contexte débordé ». Repère : 22 résumés du 21 au 25/12/2026. Une hausse des résumés fait perdre de l'information : revenir en arrière.
