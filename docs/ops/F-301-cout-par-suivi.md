# Coût d'un suivi par sujets (F-301)

Ce document sert à comparer le coût d'un suivi avant et après F-301 :
- le préfixe partagé (SF-301-01) ;
- le choix des sujets au lancement (SF-301-02 et SF-301-03).

Les requêtes s'exécutent en lecture seule avec `bash ~/.local/share/claude-gateway/q-prod-ro.sh "<sql>"`. Les montants sont en dollars, la monnaie du fournisseur. Pour les euros, multiplier par le taux affiché à l'écran (≈ 0,92).

## 1. Coût par suivi : passages, agrégation, total

Un **lancement** est un message `suivi du jour` ou `point hebdo` tapé dans un terminal. Pour ajouter un déclencheur, l'ajouter à la liste `in (…)`.

Les **passages** d'un lancement sont les messages `[passage par sujet]` du même poste, envoyés dans les 3 heures qui précèdent le lancement. Le message du lancement n'est rangé qu'après les passages.

Le coût d'un passage est la première ligne `usage_turns` de son terminal qui suit sa demande. Celui de l'agrégation est la première ligne du terminal de lancement qui suit le lancement.

```sql
with launches as (
  select m.id, m.user_id, m.workspace_id, m.created_at, w.host_id, w.name
  from atelier_messages m join workspaces w on w.id = m.workspace_id
  where m.role = 'USER' and lower(btrim(m.content)) in ('suivi du jour', 'point hebdo')
    and m.created_at > now() - interval '30 days'
), passes as (
  select l.id as launch_id, p.workspace_id, p.created_at,
    (select u.provider_cost_usd from usage_turns u where u.workspace_id = p.workspace_id and u.user_id = p.user_id
       and u.occurred_at >= p.created_at and u.occurred_at < p.created_at + interval '2 hours'
     order by u.occurred_at limit 1) as cost
  from launches l join atelier_messages p on p.user_id = l.user_id and p.role = 'USER'
    and p.content like '%[passage par sujet]%' and p.created_at between l.created_at - interval '3 hours' and l.created_at
  join workspaces pw on pw.id = p.workspace_id and pw.host_id is not distinct from l.host_id
)
select to_char(l.created_at at time zone 'Europe/Paris', 'YYYY-MM-DD HH24:MI') as lancement, l.name,
  count(p.*) as passages, round(coalesce(sum(p.cost), 0), 2) as passages_usd,
  round((select u.provider_cost_usd from usage_turns u where u.workspace_id = l.workspace_id and u.user_id = l.user_id
          and u.occurred_at >= l.created_at order by u.occurred_at limit 1), 2) as agregation_usd,
  round(coalesce(sum(p.cost), 0) + coalesce((select u.provider_cost_usd from usage_turns u
          where u.workspace_id = l.workspace_id and u.user_id = l.user_id and u.occurred_at >= l.created_at
          order by u.occurred_at limit 1), 0), 2) as total_usd
from launches l left join passes p on p.launch_id = l.id
group by l.id, l.created_at, l.name, l.workspace_id, l.user_id order by l.created_at desc;
```

**Point de départ, mesuré le 14/12 à 11:57 (heure de Paris)** : 9 passages pour 11,93 $, une agrégation pour 2,96 $, soit **14,89 $ au total (≈ 13,7 €)**. Un passage coûte en moyenne 1,33 $. Avant F-296, entre le 23/11 et le 10/12, un suivi coûtait entre 1,5 et 8,9 $, en un seul tour.

## 2. La première écriture de cache de chaque passage (SF-301-01)

Avant SF-301-01, chaque passage réécrit 44 000 à 50 000 tokens dès son premier appel. La cause : la consigne système est d'un seul bloc, et elle commence par le répertoire de travail du sujet. Après SF-301-01, à partir du 2e passage, `first_pass_cache_write` doit baisser de la taille de la partie commune.

```sql
select to_char(m.occurred_at at time zone 'Europe/Paris', 'MM-DD HH24:MI') as fin, w.name, m.iterations,
       m.max_context_tokens, m.first_pass_cache_write, m.later_cache_write, m.cache_read_tokens, m.output_tokens
from atelier_turn_measures m join workspaces w on w.id = m.workspace_id
where m.host_id = '<poste>' and m.occurred_at between '<début UTC>' and '<fin UTC>'
order by m.occurred_at;
```

`occurred_at` est en UTC.

## 3. Lecture

- Le choix des sujets (SF-301-02/03) fait baisser `passages` et `passages_usd`. L'agrégation peut aussi baisser, puisqu'elle reçoit moins de résultats.
- Le préfixe partagé (SF-301-01) fait baisser le `first_pass_cache_write` des passages 2 à N, à nombre de passages égal.
- Pour juger la qualité, on ne regarde pas le coût :
  - le banc F-296-01 (`POST /api/admin/routines/bench`) ;
  - un contrat de sortie sans écart ;
  - `controle_suivi.py` à 0.
