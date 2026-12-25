# Mini-spec — [F-313 / SF-313-01] Le relecteur, en observation

- **Feature parente** : F-313 — Un relecteur indépendant contrôle chaque message sur les preuves
- **Statut** : done — **Créée le** 2026-12-25 — **Branche** : `feat/SF-313-01-relecteur-observation`

## Objectif

Après chaque réponse, un appel de modèle séparé relit chaque bloc message/mail sur les preuves de l'instant et
enregistre un verdict mesurable, sans rien montrer.

## Comportement nominal

1. La réponse est enregistrée. `MessageReviewService.reviewAfterTurn` rend la main aussitôt ; la suite se fait sur
   des fils dédiés.
2. Pour chaque bloc (8 au plus), une ligne `message_reviews` est posée `EN_COURS`.
3. `ReviewDossier` rassemble les preuves : sorties d'outils du tour (commande comprise, erreurs comprises), sorties
   d'outils et paroles de l'utilisateur des 72 h précédentes du même terminal. Jamais rien de postérieur à la
   réponse, jamais une écriture de l'agent (`write_file`, `recall`…).
4. Les pièces sont classées par mots communs avec le message (tickets, nombres, adresses, noms), les mots rares pesant
   plus. Une pièce courte est donnée entière ; une longue par extraits, **coupures annoncées**. Plafond : 120 000
   caractères, puis ordre chronologique.
5. Le modèle répond ; la passerelle vérifie chaque citation (D2), écarte les constats sans appui, puis écrit
   `RELU` + verdict (`CONTREDIT` > `NON_SOUTENU` > `RESERVE_ABSENTE` > `RIEN`), jetons, coût et durée.
6. Le coût part dans `usage_turns` (`ANNEXE`), sauf clé BYOK.

## Cas d'erreur

| Situation | Effet |
|---|---|
| `enabled=false` | aucun appel, aucune ligne |
| Aucune preuve et aucun texte autour du message | `NON_RELU` / `SANS_PREUVE`, aucun appel |
| Fournisseur en échec ou délai HTTP dépassé | `NON_RELU` / `PANNE` |
| Réponse coupée au plafond | `NON_RELU` / `TRONQUE`, coût compté |
| Verdict illisible | `NON_RELU` / `ILLISIBLE`, coût compté |
| File pleine | `NON_RELU` / `FILE_PLEINE` |
| Serveur arrêté pendant la relecture | la ligne reste `EN_COURS` ; au-delà de 10 min, la mesure la compte non relue |

Dans tous les cas le message et la réponse sont inchangés. Aucun contenu n'est journalisé.

## Critères d'acceptation

- [x] Une réponse à deux blocs produit deux lignes, une par rang.
- [x] La réponse est rendue sans attendre le relecteur, et inchangée si le relecteur échoue.
- [x] Un résultat d'outil postérieur à la réponse n'entre jamais dans le dossier.
- [x] Un constat dont la citation est introuvable est écarté et compté.
- [x] Les quatre causes de `NON_RELU` sont enregistrées.
- [x] Le coût est écrit dans `usage_turns` et sur la ligne ; rien n'est décompté en BYOK.
- [x] L'historique est lu sous `(workspace_id, user_id)`.

## Réglages (`app.atelier.message-review`)

| Réglage | Variable | Défaut | Bornes |
|---|---|---|---|
| `enabled` | `APP_MESSAGE_REVIEW_ENABLED` | `true` | — |
| `mode` | `APP_MESSAGE_REVIEW_MODE` | `OBSERVATION` | `OBSERVATION`, `ACTIF` ; valeur inconnue ⇒ `OBSERVATION` |
| `model` | `APP_MESSAGE_REVIEW_MODEL` | vide ⇒ modèle de la Forge | — |
| `max-tokens` | `APP_MESSAGE_REVIEW_MAX_TOKENS` | 8 000 | 1 000 – 32 000 |
| `max-evidence-chars` | `APP_MESSAGE_REVIEW_MAX_EVIDENCE_CHARS` | 120 000 | 5 000 – 300 000 |
| `evidence-hours` | `APP_MESSAGE_REVIEW_EVIDENCE_HOURS` | 72 | 1 – 168 |

## Technique

- Paquet `fr.claudegateway.atelier.review`. Un seul point d'appel dans `AtelierChatService`, après l'enregistrement.
- Migration `313-01-message-reviews.xml` : table `message_reviews`, cascade sur le terminal et sur le message.
  Rollback : la table se retire. Aucun endpoint, aucun écran.
- Préoccupations transversales : aucune (ni auth, ni tenant, ni limites — appel annexe hors quota —, ni navigation).

## Plan de test

- Unitaires : dossier (choix, coupures annoncées, exclusions, bornes) ; lecture du verdict et citations ;
  réglages aberrants ; service (nominal, les causes de `NON_RELU`, BYOK, coupe-circuit, preuve postérieure).
- Intégration : migration et persistance, isolation (l'historique d'un autre compte n'entre pas), cascade.
- Boucle : la réponse part sans attendre et reste intacte si le relecteur lève.

## Validation hors ligne (25/12/2026)

Le corpus codé (149 blocs, 49 fautifs, tenu hors du dépôt) a servi à régler le **dossier**, sans appel de modèle : sur
les 26 fautifs dont la preuve existait déjà, part des mots de cette preuve présents dans le dossier remis.

| Plafond | Fenêtre | Mots retrouvés | Fautifs dont tous les mots y sont |
|---|---|---|---|
| 30 000 | 24 h | 180 / 223 | 7 / 26 |
| 60 000 | 24 h | 195 / 223 | 7 / 26 |
| 60 000 | 72 h | 201 / 228 | 10 / 26 |
| 120 000 | 24 h | 199 / 223 | 9 / 26 |
| **120 000** | **72 h** | **211 / 228** | **14 / 26** |
| 200 000 | 24 h | 204 / 223 | 11 / 26 |

D'où les défauts retenus, choisis sur ces mêmes 26 cas : l'écart entre deux lignes voisines tient à quelques messages
et n'a pas été confirmé sur une autre partie du corpus. C'est une mesure du dossier, **pas** du relecteur : elle dit que la matière est là, pas que
le modèle conclut juste. Le verdict lui-même n'a **pas** été mesuré hors ligne, faute de voie propre vers le
fournisseur de la passerelle depuis ce poste ; c'est l'observation qui le mesurera.

## Hors périmètre

Affichage et avertissement (SF-313-02), relance de l'agent, terminal Teams.
