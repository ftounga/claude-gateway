# F-300 — Mesurer la ventilation de Teams vers les sujets

But : savoir si les propositions de ventilation sont assez justes pour passer de « ventilation validée par moi » à
« ventilation directe » (cadrage F-300, Q1 : ≥ 90 % validées sans correction sur 2 semaines et ≥ 30 conversations).

Lecture seule : `bash ~/.local/share/claude-gateway/q-prod-ro.sh "<requête>"`.

## Taux de bonnes propositions, par semaine et par source

Une proposition est **bonne** si le PO l'a validée telle quelle (`VALIDE`). `CORRIGE` = le PO a changé le sujet ;
`A_RANGER` = le PO a laissé la conversation dans le terminal du poste alors qu'un sujet était proposé (ou rien n'était
proposé). `DIRECTE` = déposée sans validation (mode direct) : exclue du taux.

```sql
select date_trunc('week', decided_at)::date as semaine,
       source,
       count(*) filter (where decision in ('VALIDE','CORRIGE','A_RANGER')) as decidees,
       count(*) filter (where decision = 'VALIDE') as bonnes,
       count(*) filter (where decision = 'CORRIGE') as corrigees,
       count(*) filter (where decision = 'A_RANGER') as a_ranger,
       round(100.0 * count(*) filter (where decision = 'VALIDE')
             / nullif(count(*) filter (where decision in ('VALIDE','CORRIGE','A_RANGER')), 0), 1) as taux
from teams_routing_proposals
where decided_at > now() - interval '28 days'
group by 1, 2
order by 1 desc, 2;
```

## Les propositions vides (rien ne se dégage)

```sql
select count(*) filter (where proposed_workspace_id is null) as sans_proposition,
       count(*) as total
from teams_routing_proposals
where created_at > now() - interval '14 days';
```

## Les erreurs à regarder de près (corrigées), avec l'indice montré

```sql
select p.decided_at::date, p.source, p.conversation_label,
       wp.name as propose, wf.name as retenu, p.evidence
from teams_routing_proposals p
left join workspaces wp on wp.id = p.proposed_workspace_id
left join workspaces wf on wf.id = p.final_workspace_id
where p.decision = 'CORRIGE' and p.decided_at > now() - interval '14 days'
order by p.decided_at desc;
```
