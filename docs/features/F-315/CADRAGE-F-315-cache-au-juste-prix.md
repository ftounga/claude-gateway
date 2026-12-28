# Cadrage — F-315 « Payer le cache au juste prix, sans rien retirer au modèle »

Demande PO du 2026-12-25 (audit des surcoûts, recommandations validées). Règle absolue : **la justesse avant le coût**.
Montants en euros, 1 $ = 0,92 €.

## Le constat

Tout le contexte est écrit en cache pour **1 heure**, à 2× le prix de l'entrée. Une écriture à **5 minutes** coûte 1,25×.
Or les étapes d'un même tour se suivent en quelques secondes (médiane 8 s, 99 % sous 141 s), et chaque lecture relance
la durée gratuitement. Seules les reprises entre 5 et 60 minutes profitent de l'heure.

## Les faits vérifiés chez le fournisseur

- La durée longue doit **précéder** la courte ; l'ordre de rendu est outils, consigne, messages.
- Quatre marqueurs au plus ; la requête d'un tour long les emploie déjà tous.
- La durée court depuis le **début** de la requête qui écrit ou lit. Une réponse de plus de 5 minutes perd donc l'entrée.
- `usage.cache_creation` ventile l'écriture facturée : `ephemeral_5m_input_tokens` et `ephemeral_1h_input_tokens`.
- Bedrock : mêmes règles et mêmes rapports de prix pour les modèles servis ici (Opus 5.5, repli Opus 4.8). Prix publics
  Opus 5.5 (profil mondial, `eu-west-3`), par million : lecture 0,20 $, écriture 5 min 5 $, écriture 1 h 8 $.

## La simulation (1 255 tours réels, du 28/11 au 25/12)

Gain net par semaine si les messages passent à 5 minutes, outils et consigne restant à 1 heure :

| Semaine du | Coût total | Gain brut (écriture moins chère) | Perte (reprises de 5 à 60 min) | Perte (étapes > 5 min) | **Gain net** |
|---|---|---|---|---|---|
| 30/11 | 222 € | 49,7 € | 16,4 € | 2,4 € | **30,8 €** |
| 07/12 | 352 € | 77,3 € | 41,7 € | 2,8 € | **32,8 €** |
| 14/12 | 322 € | 76,8 € | 26,0 € | 2,1 € | **48,7 €** |
| 21/12 (5 jours) | 393 € | 88,5 € | 64,1 € | 3,9 € | **20,4 €** |

Le gain reste positif chaque semaine dans les cas défavorables :

| Cas défavorable | 30/11 | 07/12 | 14/12 | 21/12 |
|---|---|---|---|---|
| durée utile de 4 minutes au lieu de 5 | 28,6 € | 24,6 € | 41,8 € | 7,4 € |
| contexte maximal, lots de 5 s | 30,5 € | 32,1 € | 48,0 € | 19,3 € |
| outils et consigne entièrement réécrits à chaque reprise | 24,8 € | 16,9 € | 41,6 € | 5,1 € |

Il est aussi positif pour chaque type de terminal, chaque poste et chaque semaine pris séparément.

**Hypothèses.** Le début de chaque étape est déduit du journal du poste. Outils et consigne sont estimés à 57 500 tokens,
le contexte du premier appel à « 2 × moyenne − maximum ». Une expiration relit tout le contexte au prix d'écriture de
5 minutes. Les délégations de lecture ajoutent au pire 6,9 € de perte sur toute la période. C'est une **estimation** :
seule la mesure à J+7 fait foi.

## Découpage

| Subfeature | Contenu | Défaut |
|---|---|---|
| **SF-315-01** | Messages en cache 5 minutes, coût compté à la durée réellement facturée | **5 minutes** (gain positif chaque semaine) |
| **SF-315-02** | Ne pas rejoindre un bloc d'état inchangé dont la copie complète est encore dans le contexte envoyé | **désactivé** : présence prouvée à chaque envoi, effet sur le raisonnement non démontré nul |

## Hors périmètre

Réduire, résumer ou élaguer le contexte ; changer de modèle ou d'effort ; le décompte commercial des clients.
