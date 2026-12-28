# Mini-spec — [F-315 / SF-315-02] Ne pas rejoindre un bloc d'état inchangé

**Statut** : done (coupée par défaut) — **Date** : 2026-12-25 — **Branche** : `feat/SF-315-02-blocs-d-etat-inchanges`
**Dépend de** : SF-315-01, F-310 / SF-310-01 (fusionnée)

## Objectif

Remplacer un bloc d'état inchangé par un court renvoi, seulement si sa copie complète est dans les messages envoyés.

## Le chiffre de l'audit, re-vérifié

L'audit annonçait 43 % de texte répété. Relevé du 25/12 sur les 106 rubans encore rangés (tailles et empreintes, aucun texte) :

| Bloc | Part du message d'ouverture | Identique au tour précédent du fil |
|---|---|---|
| État du sujet (STATE.md, PLAN-ACTION.md) | 49 % | **53 %** de son volume (53 tours sur 79 ayant un précédent) |
| Attentes ouvertes | 13 % | 39 % |
| Faits de la carte | 6 % | 3 % |
| Catalogue des skills | 2 % | 79 % |
| Parcours du sujet | 2 % | 42 % |
| **Ensemble du message d'ouverture** | 100 % | **34 %** |

Le chiffre retenu est donc **34 %**, et non 43 %. L'échantillon est petit et récent : les rubans anciens sont purgés.
Gain estimé avec les blocs retenus ici : **5 à 10 € par semaine**, soit 2 à 3 % du coût. À mesurer.

## Comportement nominal

1. Réglage actif seulement (`APP_ATELIER_STATE_BLOCKS_ONCE=true`) ; **désactivé par défaut**.
2. Deux blocs concernés : l'état du sujet (skills et agents compris) et les attentes ouvertes.
3. Au montage du message, la gateway cherche le bloc **caractère pour caractère** dans les messages rejoués.
4. S'il y est, un renvoi court le remplace : il nomme le bloc, dit qu'il est inchangé et complet plus haut, et reste valable.
5. Juste avant **chaque** appel, la présence de la copie est revérifiée dans la liste réellement envoyée. Si elle a
   disparu, le bloc entier reprend la place du renvoi. Si le renvoi a disparu lui aussi (fil rebâti depuis la base), le
   bloc est joint en tête du dernier message de l'utilisateur.

## Quand le bloc repart entier

| Situation | Pourquoi |
|---|---|
| Le bloc a changé, même d'un caractère | la copie n'est plus la même |
| Une autre version du bloc a été jointe après la copie | le renvoi désignerait la mauvaise |
| La copie était plus longue (skills, agents ou accès retirés depuis) | le renvoi les dirait toujours là |
| Le bloc ne commence pas par l'état ou par les attentes (skills seuls, accès seuls) | le renvoi affirmerait un état disparu |
| Copie présente seulement dans un résultat d'outil ou une réponse du modèle | le fournisseur peut nettoyer un résultat d'outil |
| Fil résumé, avant ou pendant le tour | la copie n'est plus dans les messages |
| Ruban absent, coupé, ou tour sorti de la fenêtre rejouée | idem |
| Contexte neuf (routine), autre chantier | idem |
| Copie à plus de 4 messages utilisateur | trop loin pour s'y fier |
| Bloc de moins de 1 500 caractères | gain nul |

## Critères d'acceptation

- [x] Réglage coupé (défaut) : message identique à l'octet près.
- [x] Bloc identique et copie présente : renvoi court, une seule copie entière dans les messages envoyés.
- [x] Chaque ligne du tableau ci-dessus renvoie le bloc entier.
- [x] Copie perdue pendant le tour : bloc entier rétabli avant l'appel suivant.
- [x] Un renvoi n'est **jamais** pris pour une copie.

## Hors périmètre

Les faits de la carte (3 % de répétition) et le parcours (2 % du message). Tout élagage du contexte.

## Valeurs et contraintes

| Réglage | Défaut |
|---|---|
| `app.atelier.state-blocks-once` (`APP_ATELIER_STATE_BLOCKS_ONCE`) | `false` |

## Pourquoi désactivé par défaut

La **présence** de la copie est prouvée à chaque envoi. L'**effet** sur le raisonnement ne l'est pas : un état lu plus haut
peut peser moins qu'un état relu juste avant la question. Le risque n'est pas démontré nul, donc le PO décide après mesure.

## Technique

Aucun endpoint, aucune table, aucune migration, aucune interface. Isolation : les messages comparés sont ceux du fil du
tour, déjà filtrés par `user_id`. Préoccupation transversale : aucune.

## Plan de test

- **Unitaires** : chaque ligne du tableau, renvoi jamais pris pour une copie, rétablissement.
- **Boucle du terminal** : deux tours de suite réglage actif, réglage coupé, fil résumé pendant le tour.
- **Isolation** : la copie d'un autre fil n'est jamais lue (seule la liste envoyée est regardée).

## Mesure

Procédure dans `docs/ops/mesure-par-tour.md` : activer 7 jours, comparer coût et part d'erreurs reconnues, puis décider.
