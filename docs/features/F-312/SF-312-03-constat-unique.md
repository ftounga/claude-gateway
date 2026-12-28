# Mini-spec — [F-312 / SF-312-03] Pas de « fermé » ni de « joignable » sur un seul test

**Feature parente** : F-312 · **Statut** : done · **Date** : 2026-12-25 · **Branche** : `feat/SF-312-03-constat-unique`

## Objectif

Un message qui conclut à l'exposition ou à la protection d'une cible sans deux voies de lecture et un témoin porte une
réserve en clair.

## Comportement attendu

1. **Constat** = une phrase affirmative (sans « ? ») qui contient à la fois une tournure du lexique fermé (« est
   fermé », « reste ouvert », « joignable », « contournable », « protégé », « corrigé », « sans WAF », « ne répond
   plus », « passe encore », et leurs équivalents anglais) et une cible technique (nom d'hôte, adresse, LB, VIP, API,
   port, site…). « J'ai ouvert un ticket » n'en est pas un.
2. **Preuves** = commandes de la fenêtre d'une heure (tour compris), non en erreur, dans ce terminal :
   - voies : requête directe (curl, nc, openssl…), lecture de configuration (aws, az, kubectl, API de configuration),
     autre accès réseau (proxy, résolution, sortie hors réseau) ;
   - témoin : cible connue bonne ou mauvaise dans la commande (« témoin », adresses de documentation, `.invalid`,
     `example.com`).
   Étayé = **deux voies au moins et un témoin**.
3. Non étayé ⇒ le verdict du bloc porte la phrase (`singleFinding`). Une réserve déjà écrite dans la phrase (« à
   confirmer », « non vérifié », « un seul test ») suffit : rien n'est signalé.
4. **Pas de relance de l'agent à ce seul titre** (décision D1). Si le tour est déjà relancé pour un fait, un doublon ou
   une relance, le constat est joint : « refais-le par une autre voie, avec un témoin, ou écris la réserve ».
5. Bruit de F-304 réduit au passage : une durée (« 7 days », « sur 7 jours ») n'est plus un compte à relire.

| Cas d'erreur | Comportement |
|---|---|
| Entrée de commande absente (trajectoire ancienne) | Appel ignoré comme preuve |
| Coupe-circuit `second-finding=false` | Aucun contrôle de constat |

## Critères d'acceptation

- [x] « Le site est fermé » après un seul curl ⇒ `singleFinding`, aucun passage de plus.
- [x] Même phrase après curl + lecture de configuration + témoin ⇒ rien.
- [x] Deux curl sans témoin ⇒ signalé.
- [x] Phrase portant « à confirmer » ⇒ rien ; question ⇒ rien ; « j'ai ouvert le ticket » ⇒ rien.
- [x] Tour déjà relancé ⇒ le constat figure dans la relance.
- [x] « 7 days » et « sur 7 jours » ne sont plus des faits.

## Hors périmètre

Juger si le test est bon (F-313) ; rejouer un test à la place de l'agent.

## Contraintes de validation

Phrase rapportée ≤ 160 caractères ; premier constat du bloc seulement.

## Technique

Endpoints, tables, migration : aucun. Composants : `Findings` (nouveau, pur), `MessageFactGate` (`TurnCall` porte
l'entrée de l'appel), `MessageFacts`, `AtelierChatService` (une ligne : l'entrée est passée). Transversal : aucun.

## Plan de test

- Unitaires : `FindingsTest` (tournures, cibles, voies, témoin, réserve, question) ; `MessageFactGateTest`
  (fenêtre, coupe-circuit) ; `MessageFactsTest` (durées).
- Intégration : `AtelierChatServiceFactCheckTest` (nombre d'appels au modèle inchangé).
- Isolation : aucune lecture nouvelle.

## Décisions

- **D1** Mesuré sur 146 messages avec le code livré : 22 blocs désignés, dont 16 fautifs (73 %). En faire une cause de
  relance aurait porté les réponses relancées de 25 à 36 sur 111 ; le PO demande de ne pas empirer ce bruit. Réserve à
  l'écran, sans passage de plus.
