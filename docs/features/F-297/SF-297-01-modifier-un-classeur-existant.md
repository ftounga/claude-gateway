# Mini-spec — F-297 / SF-297-01 — Lire et modifier un classeur .xlsx existant, sans rien installer

## Identifiant
`F-297 / SF-297-01` — feature parente `F-297`

## Statut
`done`

## Date de création
2026-12-11

## Branche Git
`feat/SF-297-01-xlsx-edit`

---

## Objectif
Que l'agent de l'Atelier **mette à jour un classeur Excel déposé sur le poste** (cellules précises, lignes
ajoutées en bas d'un tableau) en conservant **tout le reste du fichier**, sans rien installer, et rende un
**diff cellule par cellule** avant/après.

## Le défaut (cas réel du 11/12, sujet nemesiis)
L'agent a lu le classeur Groupe en décompressant son XML, mais n'a pas pu l'écrire : pas d'openpyxl sur le
poste EDENRED, `pip` bloqué. L'utilisateur a dû recopier les valeurs à la main dans la ligne Edenred France et
les lignes serveurs. `build_spreadsheet` (F-129 / SF-129-07) ne sait que **créer** un classeur neuf.

## Où vit la capacité : la gateway, pas le runner
Lu avant de trancher :
- `build_spreadsheet` construit côté gateway (service `diagram-renderer`, Python) et dépose par
  `ProjectFileDeposit` ;
- le runner sait déjà **lire** (`read_file_bytes`) et **écrire** (`write_file_bytes`, F-115) un fichier binaire
  par tranches : `ProjectFileRead` / `ProjectFileDeposit` s'en servent ;
- le backend n'embarque **pas** `poi-ooxml` (seulement `poi-scratchpad`, pour les .doc/.ppt anciens).

Donc : la gateway **lit** le classeur dans le projet, le **modifie en Java** (JDK seul : `java.util.zip` +
texte XML), et le **redépose**. **Le runner n'est pas modifié** : aucun poste à mettre à jour. Le
`diagram-renderer` n'est pas touché non plus (aucune dépendance à un service externe : les outils sont
ouverts dès qu'un sujet existe).

## Le choix de fidélité, tranché par une mesure
Classeur de test riche (`RichWorkbookFixture`, 25 parties) : 3 feuilles, chaînes partagées (dont une riche),
styles et format monétaire, formule + `calcChain`, liste de validation simple **et** étendue `x14` (liste
pointant une autre feuille), commentaire + dessin VML, tableau Excel, tableau croisé (cache + définition +
enregistrements), propriétés personnalisées `MSIP_Label_*` et **étiquette de confidentialité**
(`docMetadata/LabelInfo.xml`). Même modification (B2 = 1350,75) par trois voies :

| Voie | Parties identiques à l'octet | Parties réécrites | Perdu |
|---|---|---|---|
| **Chirurgie XML (retenue)** | **23 / 25** | `sheet1.xml` (la cellule), `workbook.xml` (1 attribut) | rien |
| Apache POI 5.3 (aller-retour XSSF) | 1 / 25 | 24 (déclarations XML, ordre d'attributs, `width="22.0"`, `customWidth="true"`…) | rien sur ce fichier, mais tout est re-sérialisé |
| LibreOffice (aller-retour) | 1 / 25 | 23 | validation `x14` et `calcChain` **perdues** |

openpyxl n'est pas mesurable ici (absent du poste comme du serveur — c'est justement le problème).

**Décision** : chirurgie XML. POI ne perd rien sur ce fichier mais réécrit chaque partie qu'il charge : sur
un vrai classeur Groupe, la moindre extension qu'il modélise mal est réécrite sans qu'on le voie, et il
faudrait ajouter `poi-ooxml` + `xmlbeans` (~20 Mo) au backend. La chirurgie ne réécrit que ce qu'elle touche,
et **le prouve** à chaque appel (le compte « N parties sur M inchangées à l'octet » est rendu à l'agent).
Validation externe : LibreOffice ouvre le classeur produit et relit `1350.75` en B2.

---

## Comportement attendu

### Cas nominal
1. **`read_spreadsheet {path, sheet?, range?, find?}`** : liste des feuilles (dimension, tableaux Excel), puis
   - avec `find` : les cellules qui contiennent le texte (casse ignorée) **et le contenu de leur ligne** —
     c'est ainsi que l'agent trouve « la ligne Edenred France » sans décompresser le XML ;
   - sinon : les cellules non vides de la plage (ou de la feuille, bornée à 600 cellules), ligne par ligne.
   Les chaînes partagées sont résolues, une formule s'affiche `=B2*2 [2401]`.
2. **`edit_spreadsheet {path, output?, set_cells?, append_rows?}`** :
   - `set_cells: [{sheet?, ref: "B12", value}]` — nombre, texte, booléen, `null` (vider) ; « =… » = formule ;
   - `append_rows: {sheet?, table?, start_column?, rows: [[…]]}` — en bas du **tableau Excel** nommé (ou du seul
     tableau de la feuille), qui est **étendu** (`ref` + `autoFilter`) ; sans tableau, sous la dernière ligne
     remplie. Le style de la dernière ligne (hauteur, style de ligne, style de chaque cellule) est repris ;
   - résultat écrit par défaut dans une **copie** `<nom>-maj.xlsx` à côté de la source ; `output = path`
     écrase l'original (seulement sur demande de l'utilisateur — dit dans le guide) ;
   - rendu à l'agent : **diff cellule par cellule** (`Groupe!B2 : « 1200.5 » → « 1350.75 »`), **preuve de
     fidélité** (parties inchangées à l'octet, parties modifiées nommées), notes (tableau étendu, calcChain
     retirée, feuille protégée).
3. **Chirurgie** : seules les cellules visées changent dans la feuille (le style `s` de la cellule est gardé ;
   `cm`/`vm` sont retirés puisque la valeur est remplacée), la ligne prend une `spans` élargie si besoin, la
   `dimension` est élargie. Les textes s'écrivent en **chaînes en ligne** (`inlineStr`) : `sharedStrings.xml`
   n'est pas touché. `workbook.xml` reçoit `fullCalcOnLoad="1"` : Excel recalcule à l'ouverture les formules
   qui dépendent des valeurs écrites.
4. Le classeur produit est **relu** avant le dépôt : chaque valeur écrite doit s'y retrouver, sinon rien
   n'est écrit.

### Cas d'erreur
| Situation | Comportement |
|---|---|
| Chemin absolu, `..`, lecteur Windows (source ou sortie) | refus nommé, **rien n'est lu** |
| Extension non prise en charge (.xls, .xlsb, .csv) | refus nommé : l'enregistrer en .xlsx dans Excel |
| Sortie d'une autre extension que la source | refus (un .xlsm renommé .xlsx ne s'ouvre plus) |
| Classeur chiffré (mot de passe / étiquette avec chiffrement : conteneur CFB) | refus nommé : à modifier dans Excel |
| Pas une archive ZIP, pas de `workbook.xml`, ZIP démesuré (> 300 Mo décompressé, > 20 000 parties) | refus nommé |
| Feuille, tableau ou référence introuvable / illisible | refus nommé avec la liste des feuilles / tableaux |
| Même cellule écrite deux fois dans un appel | refus |
| Cellule maître d'une formule **partagée** ou **matricielle** sur plusieurs cellules | refus (l'écraser casserait les autres) |
| Ligne d'ajout non vide sous le tableau | refus, rien n'est écrasé |
| Tableau avec ligne de totaux | refus (l'ajout passerait sous le total) ; `set_cells` reste possible |
| Ligne plus large que le tableau | refus |
| Cellule à formule écrasée | accepté ; `calcChain.xml` retirée (relation + type de contenu), Excel la reconstruit |
| Feuille protégée | accepté, signalé dans les notes |
| Dépôt en échec (fichier ouvert dans Excel sous Windows, runner hors ligne) | erreur dite : fermer le classeur et réessayer |
| Texte > 32 767 caractères, nombre non fini | refus |

---

## Critères d'acceptation
- [x] **CA1** `edit_spreadsheet` écrit des cellules précises (référence A1) d'un classeur existant ; le diff avant/après est rendu.
- [x] **CA2** Toutes les parties non visées ressortent **à l'octet près** (étiquette de confidentialité, propriétés, commentaires, VML, tableau croisé, styles, chaînes partagées, autres feuilles) ; dans la feuille éditée, seul le texte des cellules visées change (validations simple et `x14`, vues, colonnes intactes).
- [x] **CA3** `append_rows` ajoute des lignes en bas d'un tableau Excel, l'étend (`ref` + `autoFilter`), reprend le style de la dernière ligne ; sans tableau, sous la dernière ligne remplie.
- [x] **CA4** Rien n'est installé ni exécuté sur le poste ; le runner n'est pas modifié.
- [x] **CA5** `read_spreadsheet` trouve la ligne d'un libellé (`find`) et lit une plage, chaînes partagées résolues.
- [x] **CA6** Le résultat va dans une copie par défaut ; l'écrasement n'a lieu que sur `output = path` et le dit.
- [x] **CA7** Tous les cas d'erreur ci-dessus sont des refus **nommés**, jamais un faux succès.
- [x] **CA8** Isolation : lecture/dépôt par `ProjectFileRead`/`ProjectFileDeposit` sous le `Workspace` du tour ; aucun chemin hors projet.
- [x] **CA9** Critère PO : sur le classeur de test, « Edenred France » est trouvée par `find`, sa ligne mise à jour par `set_cells`, une ligne serveur ajoutée au tableau — sans recopie manuelle.

---

## Périmètre

### Hors scope (explicite)
- Écriture en ligne dans un classeur SharePoint/OneDrive co-édité → **SF-297-02** (en attente d'accès).
- Insérer/supprimer des lignes **au milieu** (décalage des références, formules, plages nommées).
- Recopier les formules des colonnes calculées d'un tableau dans les lignes ajoutées (signalé dans les notes).
- Étendre automatiquement les plages de validation / mise en forme conditionnelle à des lignes ajoutées.
- Modifier les styles, créer une feuille, renommer, trier, filtrer ; .xls / .xlsb ; classeurs chiffrés.
- Écrire une date typée (l'agent écrit un nombre de série ou un texte).

---

## Contraintes de validation
- Classeur lu : ≤ 50 Mo ; ≤ 300 Mo décompressé ; ≤ 20 000 parties.
- `set_cells` ≤ 2 000 cellules ; `append_rows.rows` ≤ 1 000 lignes ; texte ≤ 32 767 caractères.
- Références : `A1` … `XFD1048576`, `$` accepté.
- Extensions : `.xlsx`, `.xlsm`, `.xltx`, `.xltm` ; la sortie garde l'extension de la source.
- Diff rendu : 200 lignes au plus (le reste compté) ; lecture : 600 cellules, `find` : 40 résultats.

---

## Technique

### Endpoint(s)
Aucun endpoint HTTP : deux **outils de l'agent** (`read_spreadsheet`, `edit_spreadsheet`).

### Composants
- `office/XlsxSurgery` (nouveau, pur JDK) — lecture, chirurgie, vérification relue.
- `office/SpreadsheetEditToolCatalog` (nouveau) — schémas + guide (texte fixe, cache de prompt intact).
- `office/SpreadsheetEditToolExecutor` (nouveau) — lecture dans le projet, chirurgie, dépôt, rapport.
- `AtelierChatService` — outils ajoutés au tour, aiguillage, guide (même garde) ; injection par mutateur
  (un seul constructeur).
- `JourneyRiskClassifier` — `read_spreadsheet` = LECTURE, `edit_spreadsheet` = RÉVERSIBLE.
- `SceneStepLabels` + registre des scènes Jarvis (`S7`) + `jarvis-scene-reader.ts`.

### Tables impactées
Aucune.

### Migration Liquibase
- [x] Non applicable

### Composants Angular (si applicable)
Aucun écran : l'étape s'affiche comme les autres outils du terminal (libellé = chemin du classeur). Le registre
des scènes Jarvis reçoit les deux outils (garde F-234).

---

## Préoccupations transversales
- Auth / Principal : non. Contexte tenant : non (le `Workspace` du tour, déjà possédé). Plans / limites : non
  (aucun appel fournisseur, gratuit). Navigation / routing : non.

---

## Plan de test

### Tests unitaires
- [x] `XlsxSurgeryTest` — écriture chirurgicale (diff, styles gardés, chaîne en ligne échappée, feuille identique hors cellules visées, `fullCalcOnLoad`) ; fidélité à l'octet de 11 parties sensibles ; formule écrasée → `calcChain` retirée partout ; « =… » formule ; ajout au tableau (style de ligne, `ref`/`autoFilter`, dimension) ; ajout sans tableau (style de colonne repris) ; lecture (feuilles, plage, find) ; refus nommés (feuille, référence, doublon, rien, tableau inconnu, ligne trop large, CFB chiffré, pas un ZIP) ; ligne cible non vide ; formule partagée maître ; feuille préfixée `x:` et `sheetData` vide.
- [x] `SpreadsheetEditToolExecutorTest` — critère PO (copie `-maj`, diff, octets déposés relus) ; écrasement explicite ; `find` + ligne, plage ; chemins refusés **sans lecture** ; sortie hors projet / autre extension ; refus et échec de dépôt dits ; projet hébergé = nom nettoyé.
- [x] `SpreadsheetEditToolCatalogTest` — garde, guide fixe, classement du risque.

### Tests d'intégration
- [x] `JarvisSceneRegistryGuardTest`, `AtelierChatServiceSystemPromptTest`, `JourneyRiskClassifierTest`, `SceneStepLabelsTest`, `OfficeToolExecutorTest` — non-régression.
- [x] Mesure hors CI : LibreOffice ouvre le classeur produit et relit la valeur écrite.

### Isolation workspace
- [x] Applicable — lecture et dépôt passent par `ProjectFileRead` / `ProjectFileDeposit` avec le `Workspace` du tour ; tout chemin hors projet est refusé avant lecture (testé).

---

## Dépendances

### Subfeatures bloquantes
- F-115 (lecture/écriture binaire par le runner) — done. F-129 / SF-129-07 — done.

### Questions ouvertes impactées
- Aucune.

---

## Notes et décisions
- **Copie par défaut** plutôt qu'écrasement : un classeur Groupe partagé ne doit pas être remplacé sans que
  l'utilisateur l'ait vu ; le guide demande de montrer le diff, et d'écraser seulement sur demande.
- **Chaînes en ligne** plutôt qu'ajout aux chaînes partagées : une partie de moins réécrite ; Excel les
  convertit à son prochain enregistrement.
- **Runner non modifié** : aucun poste à mettre à jour.
