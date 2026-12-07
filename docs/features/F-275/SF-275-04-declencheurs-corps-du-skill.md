# Mini-spec — [F-275 / SF-275-04] Les déclencheurs « Déclenché par » écrits sous le titre d'un skill

## Identifiant

`F-275 / SF-275-04` — correctif (besoin `a94a236f`, BUG, 2026-12-07)

## Feature parente

`F-275` — Actions rapides : lancer un workflow configuré d'un clic (cadrage `CADRAGE-F-275-actions-rapides.md`)

## Statut

`done`

## Date de création

2026-12-07

## Branche Git

`feat/SF-275-04-declencheurs-corps-du-skill`

---

## Constat (diagnostic, prod en lecture seule)

- Skill `data-platform/.claude/skills/tour-tickets.md` (sujet `data-platform`), appliqué le 07/12 à 10:41 :
  lignes 1-3 = en-tête `---` / `description: …` / `---` ; ligne 5 = `# Tour des tickets LDIC` ; **ligne 7** =
  `Déclenché par « Tour des tickets », « Tour des tickets : relances », « Tour des tickets : backlog ».`
- Le cache de consigne (`prompt_source_files`) contient l'arborescence **et** le contenu du skill, rangés 5 s après
  l'application (09:41:36 UTC) : ni le listage, ni la lecture, ni la fraîcheur du cache ne sont en cause (hypothèses
  « parseur jamais appelé pour un skill de sujet », « cache non rafraîchi », « non indexé côté serveur » falsifiées).
- **Cause** : `SkillTriggers.parse` ne lit que l'en-tête `---` (clés `declencheurs:` / `triggers:`, ou la phrase
  « Déclenché par » **dans** `description:`). La phrase écrite dans le **corps** — la forme Markdown la plus naturelle,
  celle qu'invite le texte du menu vide « déclarez « Déclenché par « … » » » — n'est jamais lue. Le format
  (« », deux-points dans un libellé) n'y est pour rien : `QUOTED` les accepte.
- Doublon : les 3 actions manuelles posées en contournement ont exactement les phrases des déclencheurs ; la règle D1
  (une action personnalisée de même phrase masque le déclencheur) suffit — vérifié par test.

## Objectif

Lire aussi les déclencheurs d'un skill déclarés par une ligne « Déclenché par « … » » placée au début du corps,
pour qu'ils apparaissent dans Actions rapides et dans `action_rapide lister` sans ajout manuel.

---

## Comportement attendu

### Cas nominal

- Ordre de lecture inchangé : clés `declencheurs:`/`triggers:` de l'en-tête, puis `description:`.
- **Nouveau, à défaut** : dans les **20 premières lignes non vides du corps** (après l'en-tête `---`), hors bloc de
  code ```` ``` ````, la **première ligne qui commence** (après d'éventuels `>`, `-`, `*`, `_`, blancs) par un mot
  d'annonce (`Déclenché par`, `Déclencheurs :`, `Triggers:`, `Se lance par`, `Quand on dit`, `À dire`…) fournit les
  segments entre guillemets de cette ligne.
- Mêmes bornes : 5 déclencheurs, 80 caractères, doublons retirés.
- Format exact du rapport ⇒ `Tour des tickets`, `Tour des tickets : relances`, `Tour des tickets : backlog`.

### Cas d'erreur / limites

| Situation | Comportement attendu |
|-----------|---------------------|
| Mot d'annonce au milieu d'une phrase du corps (« les mots de la phrase déclenchante ») | Ignoré : seule une ligne qui **commence** par l'annonce compte |
| « Déclenché par » dans un bloc de code ou au-delà de 20 lignes de corps | Ignoré (exemples, documentation) |
| Skill sans en-tête `---` | Rien (inchangé : un fichier sans en-tête n'est pas un skill déclaratif) |
| Ligne d'annonce sans guillemets | Rien |
| Action personnalisée de même phrase (casse/espaces ignorés) | Le déclencheur est masqué : une seule entrée dans le menu |

Aucun endpoint, aucune table, aucun code HTTP nouveau.

---

## Critères d'acceptation

- [x] CA1 — `SkillTriggers.parse` sur le format exact du rapport (frontmatter `description`, titre, ligne 7) rend les 3 déclencheurs, dans l'ordre.
- [x] CA2 — `GET /api/workspaces/{id}/quick-actions` d'un sujet portant ce skill liste les 3 déclencheurs (source `SKILL`, skill `tour-tickets`).
- [x] CA3 — `action_rapide lister` les rend (même service, `withSkills=true`).
- [x] CA4 — Avec 3 actions personnalisées de mêmes phrases : 3 entrées seulement, toutes `PERSO` (pas de double entrée).
- [x] CA5 — Non-régression : les formes existantes (`declencheurs:`, `triggers:`, `description:` « Déclenché par ») rendent la même chose ; une annonce en milieu de phrase ou en bloc de code ne déclare rien.
- [x] CA6 — Isolation : un autre compte n'obtient rien du terminal d'Alice (404) et ne voit pas ses déclencheurs.

---

## Plan de test minimal

- Unitaires `SkillTriggersTest` : format exact du rapport ; annonce en milieu de phrase ; bloc de code ; au-delà de 20 lignes ; l'en-tête prime sur le corps ; marqueurs `>` / `**`.
- Unitaire `SkillCatalogServiceTest` : skill de **sujet** RUNNER lu par le cache de consigne (`PromptSourceStore`) au format exact → déclencheurs présents.
- Intégration `QuickActionApiIntegrationTest` : liste de bout en bout (3 déclencheurs) ; déduplication avec 3 actions manuelles ; isolation Bob.
- `QuickActionToolExecutorTest` (existant) : `lister` passe par `QuickActionService.list(…, true)` — le même chemin que CA2, donc CA3 couvert sans test nouveau.

---

## Impacts

- Code : `backend/.../atelier/skills/SkillTriggers.java` (lecture du corps). Textes de l'outil `action_rapide` et du menu vide inchangés (la promesse devient vraie).
- Tables / endpoints / composants Angular : **aucun**.
- Préoccupations transversales : Auth / tenant / plans / navigation — **non concernées** (parseur pur, appelé derrière `requireOwned`).

## Hors scope

- Skills sans en-tête `---`.
- Rafraîchissement du cache de consigne (constaté frais).
- Suppression des 3 actions manuelles en prod (geste du PO, facultatif : elles masquent déjà les déclencheurs).
