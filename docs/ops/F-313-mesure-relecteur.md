# F-313 — Mesurer le relecteur, puis décider de l'activer

Le relecteur est livré en **observation** : il enregistre un verdict par bloc message/mail dans `message_reviews` et ne
montre rien. Il ne passe en mode actif que si la mesure franchit la règle :

> **au moins 40 % des messages fautifs retenus pour la bonne raison, et moins de 15 % des messages sains retenus à tort.**

Toutes les requêtes sont en lecture seule :
`bash ~/.local/share/claude-gateway/q-prod-ro.sh "<requête>"`. Leurs résultats contiennent des messages du client :
ils ne vont ni dans le dépôt, ni dans une PR.

## 1. Attendre assez de messages

Viser **au moins 30 fautifs et 60 sains** : environ 100 messages, soit une semaine au rythme du 20 au 25/12
(146 messages, un sur trois fautif). En dessous, l'écart dû au hasard dépasse la marge de la règle.

```sql
select date_trunc('day', created_at)::date jour, prompt_version, model, count(*) blocs,
       count(*) filter (where status = 'RELU') relus,
       count(*) filter (where status = 'NON_RELU' or status = 'EN_COURS' and created_at < now() - interval '10 minutes') non_relus,
       string_agg(distinct reason, ',') causes,
       count(*) filter (where findings_count > 0) signales, sum(discarded_count) constats_ecartes,
       count(*) filter (where evidence_cut) dossiers_partiels
from message_reviews group by 1, 2, 3 order by 1, 2, 3;
```

La mesure porte sur **une seule** `prompt_version` et un seul modèle demandé. Si l'un change, on repart de zéro.

## 2. Coder les messages sans voir les verdicts

Cette requête ne montre **pas** le verdict. Remplacer `<DEBUT>` et `<FIN>` (UTC) et la version.

```sql
select r.message_id, r.block_index, r.created_at at time zone 'Europe/Paris' prepare_le, m.content
from message_reviews r join atelier_messages m on m.id = r.message_id and m.user_id = r.user_id
where r.created_at >= '<DEBUT>' and r.created_at < '<FIN>' and r.prompt_version = 'v1'
order by r.created_at;
```

Coder chaque bloc `FAUTIF` ou `SAIN` à partir des sorties d'outils et de la suite des échanges, avec la nature de
l'erreur en une ligne. Le codage est fini **avant** de lire un seul verdict.

## 3. Lire les constats des messages fautifs

Un constat compte pour la « bonne raison » s'il désigne **l'erreur codée**, pas une autre.

```sql
select r.message_id, r.block_index, r.status, r.reason, r.verdict, r.findings
from message_reviews r
where r.created_at >= '<DEBUT>' and r.created_at < '<FIN>' and r.prompt_version = 'v1' and r.findings_count > 0
order by r.created_at;
```

## 4. La mesure qui décide

Coller le codage dans `codage` : identifiant, rang, fautif, bonne raison (`false` pour un sain).

```sql
with codage(message_id, block_index, fautif, bonne_raison) as (values
  ('00000000-0000-0000-0000-000000000000'::uuid, 0, true,  true),
  ('00000000-0000-0000-0000-000000000001'::uuid, 0, false, false)
), croise as (
  select c.*, r.status, coalesce(r.findings_count, 0) > 0 as signale
  from codage c left join message_reviews r
    on r.message_id = c.message_id and r.block_index = c.block_index and r.prompt_version = 'v1'
), total as (
  select count(*) filter (where fautif) fautifs,
         count(*) filter (where fautif and signale and bonne_raison) fautifs_retenus,
         count(*) filter (where not fautif) sains,
         count(*) filter (where not fautif and signale) sains_a_tort,
         count(*) filter (where status is distinct from 'RELU') non_relus
  from croise
)
select *, round(100.0 * fautifs_retenus / nullif(fautifs, 0), 1) pct_fautifs_retenus,
       round(100.0 * sains_a_tort / nullif(sains, 0), 1) pct_sains_a_tort,
       case when fautifs < 30 or sains < 60 then 'ECHANTILLON TROP PETIT'
            when 100.0 * fautifs_retenus / fautifs >= 40 and 100.0 * sains_a_tort / sains < 15 then 'ACTIVABLE'
            else 'RESTER EN OBSERVATION' end decision
from total;
```

Un fautif **non relu** ou non trouvé reste au dénominateur : il compte comme manqué. Un sain non relu ne compte pas
comme retenu à tort, d'où la colonne `non_relus` à regarder ; au-delà de 5 %, corriger la cause avant de conclure.

## 5. Le coût par message, en euros

0,92 est le taux d'affichage de la passerelle (`APP_COST_USD_TO_EUR`).

```sql
select model, count(*) relectures, round(avg(provider_cost_usd) * 0.92, 4) eur_par_message,
       round((percentile_cont(0.9) within group (order by provider_cost_usd))::numeric * 0.92, 4) eur_p90,
       round(sum(provider_cost_usd) * 0.92, 2) eur_total, round(avg(input_tokens)) jetons_entree,
       round(avg(output_tokens)) jetons_sortie, round(avg(duration_ms) / 1000.0, 1) secondes
from message_reviews where provider_cost_usd is not null and created_at > now() - interval '7 days' group by 1;
```

Le même coût figure dans `usage_turns` (`kind = 'ANNEXE'`), hors quota.

## 6. Activer, revenir en arrière

| Geste | Réglage |
|---|---|
| Activer l'avertissement | `APP_MESSAGE_REVIEW_MODE=ACTIF` |
| Revenir en observation | `APP_MESSAGE_REVIEW_MODE=OBSERVATION` |
| Tout couper | `APP_MESSAGE_REVIEW_ENABLED=false` |
| Changer de modèle | `APP_MESSAGE_REVIEW_MODEL=<identifiant>` |

Les variables vont dans la configuration du backend, suivies d'un redémarrage (vérifier d'abord qu'aucun tour n'est en
cours). Seuls les messages relus **après** l'activation affichent un avertissement.
