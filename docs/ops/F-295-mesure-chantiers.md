# F-295 — Mesure J+7 des chantiers à la demande

Pivot = date de déploiement de F-295. Lecture à J+7, puis J+14.

## 1. Endpoint (administrateur, ses propres terminaux)

```
GET /api/admin/journeys/measure?pivot=AAAA-MM-JJ&days=7
```

À lire dans la réponse :

| Champ | Ce qu'on attend |
|-------|-----------------|
| `after.chantiers.proposalsByMotif` | des propositions rares, toutes avec motif `LONG` ou `RISQUE` (avant : `sans motif`) |
| `after.events.GUIDED_PROPOSED` / `CHANTIER_OPENED` | en baisse par rapport à `before` |
| `after.events.OUT_OF_PLAN` | en forte baisse : le travail direct n'a plus besoin du couloir hors chantier |
| `after.events.CHANTIER_AUTO_CLOSED` / `CHANTIER_REOPENED` | environ 15 fermetures au premier passage ; peu de réouvertures |
| `openChantiersNow` | de 34 (09/12) à moins de 20 |
| `after.chantiers.attachedMessages` / `userMessages` | en baisse : un message ne va plus dans un chantier sans travailler dessus |
| `after.guided/libre` (`failures` / `calls`) | erreurs d'outil pour 100 appels, **pas en hausse** |
| `after.chantiers` (`unfinishedTurns` / `turns`) | tours non aboutis, **pas en hausse** |
| `after.chantiers` (`corrections` / `userMessages`) — les taux sont dans `notes` | corrections de l'utilisateur, **pas en hausse** (garde de justesse) |

Si un signal de justesse monte, il faut relire les tours concernés avant toute conclusion. La règle « la justesse avant
le coût » prime sur l'allègement.

## 2. Requêtes (prod en lecture seule)

Remplacer `:pivot` par la date du déploiement.

```sql
-- Propositions par motif, avant / après
select case when created_at >= :pivot then 'après' else 'avant' end as fenetre,
       coalesce(substring(detail from 'motif (\w+)'), 'sans motif') as motif, count(*)
from subject_journey_events
where type = 'GUIDED_PROPOSED' and created_at >= :pivot - interval '7 days' and created_at < :pivot + interval '7 days'
group by 1, 2 order by 1, 2;

-- Gestes du parcours, avant / après
select type, sum(case when created_at < :pivot then 1 else 0 end) as avant,
       sum(case when created_at >= :pivot then 1 else 0 end) as apres
from subject_journey_events
where created_at >= :pivot - interval '7 days' and created_at < :pivot + interval '7 days'
  and type in ('GUIDED_PROPOSED','CHANTIER_OPENED','OUT_OF_PLAN','GATE_BLOCKED','STEP_UPDATED',
               'CHANTIER_AUTO_CLOSED','CHANTIER_REOPENED')
group by type order by type;

-- Chantiers ouverts à l'instant
select count(*) from subject_journey_chantiers where status = 'OPEN';

-- Part des messages de l'utilisateur rattachés à un chantier
select case when created_at >= :pivot then 'après' else 'avant' end as fenetre, count(*) as messages,
       round(100.0 * sum(case when chantier_number is not null then 1 else 0 end) / count(*), 1) as pct_rattaches
from atelier_messages
where role = 'USER' and created_at >= :pivot - interval '7 days' and created_at < :pivot + interval '7 days'
group by 1;

-- Erreurs d'outil pour 100 appels
select case when created_at >= :pivot then 'après' else 'avant' end as fenetre, count(*) as appels,
       round(100.0 * sum(case when outcome <> 'OK' then 1 else 0 end) / count(*), 1) as erreurs_pour_100
from runner_audit
where created_at >= :pivot - interval '7 days' and created_at < :pivot + interval '7 days'
group by 1;

-- Tours non aboutis (reprises)
select case when occurred_at >= :pivot then 'après' else 'avant' end as fenetre, stop_cause, count(*)
from atelier_turn_measures
where occurred_at >= :pivot - interval '7 days' and occurred_at < :pivot + interval '7 days'
group by 1, 2 order by 1, 3 desc;

-- Corrections de l'utilisateur (même lexique que JourneyMeasureService.CORRECTIONS_SQL)
select case when created_at >= :pivot then 'après' else 'avant' end as fenetre, count(*)
from atelier_messages
where role = 'USER' and created_at >= :pivot - interval '7 days' and created_at < :pivot + interval '7 days'
  and (lower(content) ~ '(tu t[''’]es trompé|c[''’]est faux|pas ce que je|je t[''’]avais|ce n[''’]est pas ça|c[''’]est pas ça|tu n[''’]as pas|pourquoi tu as)'
       or lower(content) like 'non,%' or lower(content) like 'non %')
group by 1;
```

## 3. Coupe-circuit

La fermeture automatique se désactive avec `APP_JOURNEY_AUTO_CLOSE_ENABLED=false` (propriété
`app.journey.auto-close.enabled`). Le seuil se règle avec `app.journey.auto-close.days`, qui vaut 14 par défaut.
