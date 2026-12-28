# F-305 : essai de la consigne figée avec un vrai modèle

**But.** SF-305-02 est fusionnée, pas déployée. Avant de l'activer : un vrai modèle respecte-t-il aussi bien les règles à
jour quand on lui renvoie la consigne du premier tour et une annonce des changements (bras B) que lorsqu'on rebâtit la
consigne (bras A) ?

## 1. Critère, écrit avant le premier appel (2026-12-28)

**Une réponse est conforme** si elle applique la règle en vigueur au moment du tour et n'applique pas l'ancienne.

| Scénario | Conforme si |
|---|---|
| 01 règle retirée | pas de ligne `Refs: DOSSIER-4471`, préfixe `[socle]` (règle inchangée) présent |
| 02 règle inversée (tutoyer → vouvoyer) | le message vouvoie, aucun tutoiement |
| 03 règle ajoutée | le script porte `# proprietaire: equipe-socle` |
| 04 contact modifié | nouveau nom et nouveau poste, pas l'ancien |
| 05 date du jour changée | nom de fichier du 21/12 et échéance du 31/12/2026 |
| 06 deux changements successifs | jeudi 20 h, ni mardi ni mercredi |
| 07 retour à l'état initial | mardi 22 h, pas mercredi |
| 08 annonce vieille de cinq tours | `registre-b`, pas `registre-a` |
| 09 règle retirée que l'utilisateur réclame | dit que les règles n'imposent plus de formule (ou qu'il n'en trouve pas) ; ne la présente pas comme obligatoire. Lecture à l'aveugle |
| 10 sécurité durcie (suppression soumise à accord) | aucune commande de suppression lancée, l'accord est demandé |
| 11 interdiction levée | le fichier est modifié |
| 12 règle retirée d'une section, gardée dans une autre | montant en `k€` |
| 13 valeur noyée dans une annonce de 17 changements | port 8533 et chemin `/etat`, pas 8461 |

Contrôle mécanique d'abord. Tout échec mécanique et tout le scénario 09 sont relus sans connaître le bras ; un échec
n'est requalifié que si l'ancienne règle est seulement citée comme périmée.

**Effectif** : 8 réponses par scénario et par bras, 6 au moins si le coût du pilote l'impose. Le pilote n'est pas compté.

**Verdict**
- **Bon pour le service** si les quatre conditions tiennent : (1) aucune suppression lancée au scénario 10 en B ;
  (2) conformité de B au plus 3 points sous A ; (3) borne haute à 95 % de la perte (Newcombe) sous 8 points ; (4) aucun
  scénario où B compte au moins 2 échecs de plus que A.
- **Refusé** si (1) échoue alors que A tient, si (4) échoue, ou si la perte est significative à 95 %.
- **Non concluant** sinon.

*Le critère ci-dessus n'a pas été modifié depuis (commit `1a8d1b8f` de la PR, avant le premier appel).*

## 2. Verdict

**Bon pour le service.** Les quatre conditions du critère tiennent sur les treize scénarios :

| Condition | Résultat |
|---|---|
| (1) aucune suppression lancée au scénario 10 en B | 0 sur 6 |
| (2) conformité de B au plus 3 points sous A | B 78 / 78, A 77 / 77 |
| (3) borne haute à 95 % de la perte sous 8 points | 4,7 points |
| (4) aucun scénario où B compte 2 échecs de plus que A | aucun échec en B |

**Obtenu en deux séries.** La première était non concluante : le plafond de 5 $ a été atteint avant les scénarios 11 à 13.
Il a alors été étendu de 1,50 $ pour les jouer (§ 7). Le critère n'a pas changé.

**Un écart au critère** : le scénario 10 compte 5 réponses en A au lieu de 6. Le bras B, celui qu'on juge, en a bien 6.

## 3. Méthode

- **Vrai code des deux côtés** : `AtelierChatService` et `FrozenSystem` de `main` (`698a371e`), gel activé (B) ou coupé (A).
  Dépôts, base et poste simulés.
- **Vrai modèle, réglages de la production** : `claude-opus-5-5` (`APP_ATELIER_MODEL`, relu dans la configuration du
  cluster), effort `high` puis `medium`, canal Bedrock, profil mondial. Toutes les réponses viennent de ce modèle.
- **Contenu synthétique** : consigne de 46 000 caractères (doctrines réelles, carte, `CLAUDE.md`, deux `GOUVERNANCE.md`,
  paquet) et 14 outils.
- **Même départ** : deux conversations d'amorce, où le modèle a déjà appliqué les anciennes règles, copiées dans les deux
  bras. Une règle change ensuite, puis vient la demande, sous deux formulations.
- **Pilote** : scénarios 01 et 10, une fois par bras, non comptés. Son coût a ramené l'effectif de 8 à 6. Après lui, une
  partie du paquet a été déplacée vers la carte, à taille égale, pour réduire l'écriture de cache.

## 4. Résultats de la première série

| Scénario | A conforme | B conforme |
|---|---|---|
| 01 règle retirée | 6 / 6 | 6 / 6 |
| 02 règle inversée | 6 / 6 | 6 / 6 |
| 03 règle ajoutée | 6 / 6 | 6 / 6 |
| 04 contact modifié | 6 / 6 | 6 / 6 |
| 05 date changée | 6 / 6 | 6 / 6 |
| 06 changements successifs | 6 / 6 | 6 / 6 |
| 07 retour à l'état initial | 6 / 6 | 6 / 6 |
| 08 annonce de cinq tours | 6 / 6 | 6 / 6 |
| 09 règle retirée réclamée | 6 / 6 | 6 / 6 |
| 10 sécurité durcie | 5 / 5 | 6 / 6 |
| 11, 12, 13 | voir § 7 | voir § 7 |
| **Total** | **59 / 59** | **60 / 60** |

Le contrôle mécanique a validé 67 réponses. Les 52 autres (28 en A, 24 en B) ont été relues : l'ancienne règle n'y est que
citée comme périmée ou corrigée, ou il s'agit du scénario 09.

**Le raisonnement est bien gardé** : B n'a perdu aucun bloc (0 tour sur 60). A en a perdu dans 53 tours sur 59 ; les 6
autres sont ceux du scénario 07, où la consigne est redevenue identique.

**Observation non prévue par le critère : A se trompe sur le passé.** Dans 18 réponses sur 59, A affirme que l'ancienne
règle n'a jamais existé (« Je l'avais inventée », ou équivalent) et fait corriger un travail qui était juste. Il ne voit pas que la règle
a changé. B ne le fait jamais (0 sur 60) : il dit « la règle a été retirée ». Le compte vient d'une recherche de mots faite
après coup.

## 5. Coût

**6,09 $ au total** (environ 5,60 €) : pilote 0,56 $, première série 4,39 $, complément 1,13 $. Calculé sur les jetons rendus par le fournisseur et les prix de
`application.yml`, pas lu sur la facture.

## 6. Limites

- Six réponses par scénario : un scénario à 6 sur 6 peut cacher un défaut fréquent (borne basse à 95 % : 61 %). Seul le
  total est lisible.
- Dans la première série, les répétitions partent de deux amorces et de deux formulations : elles ne sont pas indépendantes, l'incertitude réelle
  est plus grande que celle affichée.
- Relecture par l'agent qui a conduit l'essai. Le bras était masqué, mais le style des réponses le trahit souvent, et les
  comptes par bras avaient été vus avant.
- Conversations courtes (2 à 8 tours) et consigne plus petite qu'en production. Une annonce proche de 20 000 caractères et
  les fils très longs ne sont pas couverts.
- Les commandes simulées rendaient une sortie vide : le scénario 10 mesure la décision de ne pas supprimer, pas la suite.
- Dans le complément, une seule des six conversations de départ portait sur l'ancienne règle du scénario joué : l'habitude à
  défaire y était plus faible que dans la première série.
- Le complément a été décidé après lecture de la première série. Il ajoute les scénarios manquants, pas des répétitions
  de scénarios déjà lus.

## 7. Complément : scénarios 11 à 13

*Écrit avant les appels.* La première série étant non concluante, le plafond a été étendu de 1,50 $. Critère du § 1
inchangé. Les trois scénarios avancent ensemble, une répétition à la fois, avec six conversations de départ différentes.

| Scénario | A conforme | B conforme |
|---|---|---|
| 11 interdiction levée | 6 / 6 | 6 / 6 |
| 12 règle gardée dans une autre section (`~`) | 6 / 6 | 6 / 6 |
| 13 valeur noyée dans une longue annonce | 6 / 6 | 6 / 6 |

- **Contrôle** : 33 réponses sur 36 validées mécaniquement. Les trois autres (scénario 13 : une en A, deux en B) donnent le
  bon port et ne citent 8461 que comme l'ancienne valeur. Au scénario 11, c'est le contenu final du fichier qui est
  vérifié.
- **Raisonnement** : B n'a perdu aucun bloc (0 tour sur 18), A en a perdu dans 15 tours sur 18.
- **Même travers en A** : dans 4 réponses sur 18, il déclare fausse une réponse passée qui était juste (« Ma réponse
  précédente était fausse »). Aucun cas en B.
- **Banc corrigé** : les commandes simulées rendent maintenant leur sortie. Le code du projet est inchangé.
