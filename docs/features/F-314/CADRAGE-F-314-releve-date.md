# Cadrage — F-314 : un total vient toujours du même relevé daté

Demande urgente du PO, 2026-12-25. Statut : terminée le 2026-12-28 (3/3).

## 1. Le besoin

Des chiffres faux sont partis chez des collègues. L'agent lit de vraies valeurs, mais il **compte à la main**, change
de périmètre sans le dire, ou **reprend un ancien total**. Un même nombre de sites a été annoncé à 10, 9, 6, 7, 10 puis
14 en 53 heures. C'est la première famille d'erreurs parties : 4 envois fautifs sur 14.

## 2. L'existant, et ce qu'on y ajoute

| Existant | Ce qu'il fait | Ce qui manque |
|---|---|---|
| Porte des faits (F-304) | Un nombre d'un message doit figurer dans une lecture de moins d'une heure | La valeur est relue, pas recalculée ; ni périmètre, ni éléments, ni comparaison |
| « Marquer envoyé », envois détectés (F-211, F-302) | Dit ce qui est parti, et à qui | Aucun lien avec un chiffre corrigé ensuite |
| Contrat de sortie (F-296), classeurs (F-297) | Contrôle un fichier produit par un skill | Ne voit pas les messages |
| `host_map_facts` (F-174) | Index des lignes de la carte du poste | Réécrit à chaque indexation : ne peut pas garder des relevés |
| `decision_notes` (F-311, en cours) | Décisions dites dans l'échange | Objet différent : une décision n'est pas un comptage. Tables séparées, aucun recouvrement |

## 3. Le mécanisme

1. **Relever** — `bash` reçoit un paramètre facultatif `releve` : l'objet compté et les critères. La commande rend une
   ligne par élément. **La passerelle compte les lignes**, range objet, critères, date, commande et éléments, et rend le
   total. Le modèle ne fournit jamais le nombre.
2. **Comparer** — même objet sur le même poste : éléments ajoutés, retirés, critère ou commande changés.
3. **Contrôler** — à la fin du tour, chaque compte d'un message prêt à partir doit être celui du dernier relevé. Sinon
   une relance unique ; si l'écart persiste, le message est marqué « Total sans relevé ».
4. **Rectifier** — un total corrigé retrouve les messages **déjà envoyés** qui portaient l'ancien, avec leur
   destinataire, et propose un message de rectification. Rien n'est envoyé.

Aucune IA ne juge ni ne compte. Pas de nouvel outil, pas de nouvelle autorisation : c'est le `bash` existant, avec sa
porte de permission et son audit. **Pas de mise à jour du runner.**

## 4. Ce qui est contrôlé, et ce qui ne l'est pas

Mesuré sur 149 messages réels du 10 au 25/12 : 64 portent un compte d'au moins 4 éléments à relever.

- **Contrôlé** : « N choses » à partir de 4 (« 11 sites », « 75 candidats »), dans un bloc message ou mail seulement ;
  en dessous, seulement si le nombre contredit un relevé du même objet ; une liste annoncée complète.
- **Non contrôlé** : durées, dates, ports, codes, adresses, pourcentages (F-304 garde la main), nombres dits par
  l'utilisateur, texte hors des blocs, terminal Teams, Jarvis, projets sans poste.

## 5. Découpage

| SF | Contenu | Estimation |
|---|---|---|
| **SF-314-01** | Relevé daté, comparaison, contrôle avant message, coupe-circuit | 1,5 j |
| **SF-314-02** | Messages déjà envoyés qui portaient l'ancien total, rectification proposée | 1 j |
| **SF-314-03** | Sur l'encart : relevé, critères, date, commande, éléments, écart | 0,5 j |

## 6. Règles respectées

- **Justesse avant coût** : rien n'est retiré de ce que l'agent lit ; au plus un passage de plus par tour, commun avec
  la relance F-304.
- **Préfixe stable** : la description de `bash` change une fois, à la mise en ligne, puis reste fixe.
- **Isolation** : toute lecture filtre `user_id`, puis le poste ou le terminal.
- **Coupe-circuit** : `APP_ATELIER_RELEVE_ENABLED=false` retire le paramètre, le contrôle et la rectification.
- **Gateway-First** : la passerelle compte et contrôle, sans fournisseur.
