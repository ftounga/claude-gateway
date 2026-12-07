# Release Checklist — Avant le merge sur main

À valider avant de merger une PR.
Tous les items doivent être verts.

---

## Validation technique

- [ ] La review est approuvée
- [ ] La suite complète est verte = le check **« CI ok »** de la PR est vert (CI GitHub, F-286) —
      jamais rejouée en local. Merge par `gh pr merge <n> --squash --auto --delete-branch` puis
      `gh pr checks <n> --watch --fail-fast` au premier plan ; vérifier `MERGED` (protection de `main` :
      un merge sans « CI ok » vert est refusé).
- [ ] Aucun conflit de merge avec `main`
- [ ] La branche est à jour avec `main` (rebase ou merge récent)

---

## Definition of Done

- [ ] Tous les critères de `project-governance/playbooks/definition-of-done.md` sont verts
- [ ] La mini-spec est respectée intégralement
- [ ] Tous les critères d'acceptation sont validés

---

## Base de données

- [ ] Si une migration Liquibase est présente : elle a été testée en local sur une base propre
- [ ] La migration ne casse pas les données existantes
- [ ] Les index et FK sont en place

---

## Jarvis — porte de conversation (F-239 / SF-239-07)
- [ ] Si la PR touche Jarvis (cerveau rapide, consigne, écoute, formules) : le banc de conversation est au vert
      (`POST /api/admin/jarvis/fast-brain/bench {"set":"CONVERSATION"}` sur le modèle de prod) — **aucun déploiement
      de Jarvis sans banc au vert** ; coût moyen par échange et taux de délégation reportés dans la PR
- [ ] **Banc à vraie voix (F-256)** — si la PR touche ce que Jarvis entend, dit ou montre (écoute, micro, transcription,
      voix, cerveau rapide, affichage, `/jarvis`) : `frontend/scripts/banc-jarvis-voix/lancer.sh --build` **au vert**
      (porte : ≥ 95 % de phrases entendues, premier son médian ≤ 2 s après la fin réelle de parole, 0 réponse répétée,
      0 « Voici » sans image, 0 repli de transcription) ; `resume.txt` collé dans la PR, comparé à la référence
      (`docs/features/F-256/CADRAGE-F-256-banc-a-vraie-voix.md` §7). **Aucun déploiement de Jarvis sans banc à vraie
      voix au vert.** Une porte non franchie se corrige d'abord ; tant qu'un correctif est en cours, la PR qui le livre
      montre l'écart avant / après au banc.

## Sécurité

- [ ] Aucune donnée sensible dans le diff (clé API, token, secret)
- [ ] L'isolation workspace est garantie sur toutes les nouvelles routes

---

## Documentation mise à jour

- [ ] Si endpoint modifié ou créé : contrat API à jour
- [ ] Si table créée : `docs/ARCHITECTURE_CANONIQUE.md` mis à jour
- [ ] Si question ouverte tranchée : `docs/OPEN_QUESTIONS.md` mis à jour
- [ ] Si décision d'architecture prise : ADR créé dans `project-governance/templates/`

---

## Post-merge

- [ ] **Attendre** la CI du push sur `main` (`gh run list --branch main --workflow CI --limit 1` puis
      `gh run watch <id> --exit-status`) : verte ET sans annotation « Test instable » (**BLOQUANT**, V10/V11).
      Rouge ou instable → PR de correctif IMMÉDIATE avant toute autre tâche ; aucune subfeature suivante sur un `main` rouge.
- [ ] Identifier si la subfeature suivante est débloquée
- [ ] Mettre à jour le statut de la feature parente si toutes ses subfeatures sont Done
- [ ] Communiquer le merge aux parties prenantes si la feature parente est complète
