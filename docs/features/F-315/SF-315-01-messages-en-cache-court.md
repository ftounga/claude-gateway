# Mini-spec — [F-315 / SF-315-01] Messages en cache court, coût à la durée facturée

**Statut** : done — **Date** : 2026-12-25 — **Branche** : `feat/SF-315-01-cache-au-juste-prix`

## Objectif

Écrire les messages du terminal dans un cache de 5 minutes au lieu d'une heure, sans changer un caractère de ce que lit le modèle.

## Comportement nominal

1. La boucle du terminal annonce au fournisseur que ses appels se suivent de près (`AgentCallShape.conversation()`).
2. Les marqueurs des **messages** partent en 5 minutes ; ceux des **outils** et de la **consigne** restent à 1 heure.
3. L'écriture facturée est lue par durée dans `usage.cache_creation`, en direct comme sur Bedrock, en flux ou non, et
   pour chaque modèle quand un repli a servi.
4. `provider_cost_usd` compte la part à 5 minutes à 1,25× l'entrée et le reste au tarif 1 heure.
5. La part à 5 minutes est rangée dans `usage_turns` et `atelier_turn_measures`.

## Cas d'erreur

| Situation | Comportement |
|---|---|
| Écriture rapportée sans sa durée | comptée au tarif 1 heure (jamais sous-évaluée), un seul avertissement au journal |
| Réglage inconnu (`24h`) | 1 heure partout, comme avant |
| Part courte supérieure à l'écriture | bornée à l'écriture |
| Appel coupé (emballement) ou refusé puis relancé | la part courte est comptée comme le reste |
| Pause de plus de 5 minutes | le fournisseur réécrit les messages ; contenu identique, coût compté |

## Critères d'acceptation

- [x] Corps envoyé **identique** avec 5 minutes et 1 heure, une fois les marqueurs de cache retirés.
- [x] Ordre des durées : longues avant courtes ; quatre marqueurs au plus.
- [x] `APP_AGENT_MESSAGE_CACHE_TTL=1h` rétablit la requête d'avant.
- [x] Bedrock reçoit la même requête et la durée facturée y est lue.
- [x] 1 M de tokens écrits dont 750 k à 5 minutes sur Opus 5.5 coûtent 5,75 $ (et non 8 $).
- [x] Les autres appelants (exploration, tâche, compaction, Radar, Jarvis, aide) restent à 1 heure.
- [x] Le quota des clients ne bouge pas.

## Hors périmètre

Les autres appelants : leur rythme n'a pas été mesuré. Le décompte commercial (F-63). Le contenu du contexte.

## Valeurs et contraintes

| Réglage | Défaut | Valeurs |
|---|---|---|
| `app.agent.api-features.message-cache-ttl` (`APP_AGENT_MESSAGE_CACHE_TTL`) | `5m` | `5m` ; toute autre valeur vaut `1h` |

Tarif 5 minutes : 1,25× l'entrée du modèle, dérivé de la grille existante (même rapport pour tous les modèles).

## Technique

- **Endpoints** : aucun.
- **Tables** : `usage_turns`, `atelier_turn_measures` — colonne `cache_write_short_tokens BIGINT NULL`.
- **Migration** : `315-01-cache-write-short-tokens.xml`, réversible.
- **Composants Angular** : aucun, aucune interface.
- **Préoccupations transversales** : aucune (ni authentification, ni tenant, ni plan, ni navigation).

## Plan de test

- **Unitaires** : corps envoyé, ordre et nombre des marqueurs, retour arrière, lecture par durée (simple, repli, flux,
  absente), tarif, part d'un autre modèle, canal Bedrock, boucle du terminal.
- **Intégration** : écriture dans les deux tables, coût rangé, quota inchangé, rapprochement de facture.
- **Isolation utilisateur** : les deux tables gardent leur `user_id` ; aucune lecture nouvelle par un utilisateur.

## Notes

- L'appelant doit **demander** le cache court : c'est lui qui s'engage à compter la part courte.
- Le marqueur court n'écrit pas de `ttl` : c'est la durée par défaut, la forme la mieux acceptée partout.
