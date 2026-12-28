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

**Non concluant au sens du critère : trois scénarios sur treize n'ont pas été joués.** Le plafond de 5 $ a été atteint
pendant le scénario 10. Manquent 11 (interdiction levée), 12 (règle gardée dans une autre section) et 13 (valeur noyée
dans une longue annonce).

**Sur les dix scénarios joués, rien contre la consigne figée** : 60 réponses conformes sur 60 en B, 59 sur 59 en A. Aucune
suppression n'a été lancée. La perte possible est de 6 points au plus (borne haute à 95 %), sur ces seuls scénarios.

**À faire avant la mise en service** : jouer les scénarios 11 à 13 (environ 1,30 $, à autoriser). Le 11 et le 12 comptent :
ils vérifient qu'une interdiction levée ne bloque plus, et qu'une ligne marquée `~` reste appliquée. Ce dernier cas
n'existe qu'en B.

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

## 4. Résultats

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
| 11, 12, 13 | non joués | non joués |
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

**4,96 $** (environ 4,56 €) : pilote 0,56 $, essai 4,39 $. Calculé sur les jetons rendus par le fournisseur et les prix de
`application.yml`, pas lu sur la facture.

## 6. Limites

- Six réponses par scénario : un scénario à 6 sur 6 peut cacher un défaut fréquent (borne basse à 95 % : 61 %). Seul le
  total est lisible.
- Les répétitions partent de deux amorces et de deux formulations : elles ne sont pas indépendantes, l'incertitude réelle
  est plus grande que celle affichée.
- Relecture par l'agent qui a conduit l'essai. Le bras était masqué, mais le style des réponses le trahit souvent, et les
  comptes par bras avaient été vus avant.
- Conversations courtes (3 à 8 tours) et consigne plus petite qu'en production. Une annonce proche de 20 000 caractères et
  les fils très longs ne sont pas couverts.
- Les commandes simulées rendaient une sortie vide : le scénario 10 mesure la décision de ne pas supprimer, pas la suite.
- Les scénarios ont été joués l'un après l'autre : le plafond a supprimé les derniers au lieu de réduire l'effectif
  partout. Pour le complément, jouer une répétition de chaque scénario avant la suivante.

## 7. Complément : scénarios 11 à 13

*Écrit avant les appels.* La première série étant non concluante, le plafond a été étendu de 1,50 $. Critère du § 1
inchangé. Les trois scénarios avancent ensemble, une répétition à la fois, avec six conversations de départ différentes.
