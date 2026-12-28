# ARCHITECTURE_CANONIQUE.md
claude-gateway — Architecture produit et technique de référence

> ⚠️ **DOCUMENT SUBORDONNÉ À `docs/PROJECT.md`** (source de vérité produit).
> **Séquence de livraison** : la **passerelle** (F-01→F-12) d'abord, **puis** le **traitement documentaire**
> (OCR/Textract, RAG, chunking, embeddings, pgvector, recherche vectorielle, indexation) — désormais
> **dans le périmètre** (amendement `PROJECT.md` du 2026-07-01, **ADR-011** superséde ADR-004,
> `PRODUCT_SPEC.md` F-05→08 + F-13/14/15/16). Les sections ci-dessous décrivant le pipeline documentaire
> sont donc **valides** (à construire). Auth = OAuth2/OIDC **+** email/mot de passe (JWT). Restent hors
> périmètre : V3 (F-17 équipes, F-18 on-prem). En cas de conflit, `PROJECT.md` prévaut.

Ce document constitue la référence architecturale technique du projet claude-gateway.
Toute implémentation technique, toute proposition d'évolution ou toute génération
de code doit rester cohérente avec `PROJECT.md` puis ce document.

Toute divergence doit être explicitement signalée.

> Voir aussi `docs/spec.md` (spécification technique détaillée) et `docs/marketing.md`.

---

# 1 — Vision du produit

claude-gateway est une application de chat LLM hébergée (proxy Claude), accessible par navigateur,
destinée principalement aux **consultants en mission** dont l'accès direct aux LLM est bloqué par
les proxys/DSI.

Objectif principal :

Fournir un accès simple, sécurisé et traçable aux meilleurs LLM (Claude) depuis le navigateur,
avec en option l'analyse documentaire (OCR + RAG), en modèle **Hosted** (clé et facturation gérées
par la plateforme) ou **BYOK** (l'utilisateur fournit sa propre clé), le tout monétisé par
abonnement (Stripe).

Le système :

1. Authentifie l'utilisateur et vérifie son entitlement/quota.
2. Reçoit un message et le relaie (proxy) vers l'API Claude, en Hosted ou BYOK.
3. Permet d'uploader des documents (pdf, docx, txt, png, jpg — max 20 Mo) stockés sur S3.
4. Extrait le texte (OCR AWS Textract pour images/PDF scannés), le découpe (chunking) et l'indexe (embeddings + pgvector) — indexation opt-in.
5. Répond à des questions ancrées sur les documents indexés (RAG : recherche sémantique top-K → prompt cité → Claude).
6. Gère les abonnements et la facturation via Stripe (webhooks → entitlements).

---

# 2 — Positionnement produit

## Domaine initial (V1)

Chat proxy vers Claude + analyse documentaire optionnelle, pour consultants (freelances, cabinets
boutique, développeurs freelance). L'accent V1 : proxy fiable, upload/OCR/RAG, BYOK/Hosted, billing.

Cas d'usage principaux :

- Poser des questions à Claude depuis le navigateur en mission, sans accès direct.
- Uploader un document client et interroger son contenu (RAG cité).
- Utiliser sa propre clé API (BYOK) pour maîtriser sa facturation.
- Souscrire un abonnement (Solo/Pro/Daily) ou un daily pass.

Documents ou entités typiques manipulés :

- Documents (pdf, docx, txt, images), chunks de texte + embeddings, messages/conversations, abonnements.

## Extension progressive

- **V1** : chat proxy, upload + OCR + RAG, BYOK/Hosted, billing Stripe, quotas.
- **V2** : templates métier (audit, rapport), export, embeddings locaux (all-MiniLM), rapports d'usage/coût in-app.
- **V3** : espaces d'équipe (cabinets), on-prem/allowlist, connecteurs, multimodal étendu.

---

# 3 — Modèle SaaS

claude-gateway est un SaaS **multi-tenant par utilisateur** (B2C/B2B individuel) : chaque utilisateur
est son propre périmètre d'isolation. Il n'y a pas (en V1) de notion d'organisation/workspace
partagé ; la colonne d'isolation est **`user_id`**.

## Concepts fondamentaux

### Conversation
Fil d'échange entre un utilisateur et Claude (`messages.conversation_id`). Les messages appartiennent
à un `user_id`. Sert d'historique et de contexte.

### Document indexé
Fichier uploadé (`documents`) → texte extrait (OCR si besoin) → chunks (`chunks`) → embeddings
(pgvector) permettant la recherche sémantique et le RAG cité. Indexation opt-in.

### Utilisateur
Personne physique (consultant) accédant à la plateforme. Porte son historique, ses documents, sa
clé BYOK (chiffrée) et son abonnement. Toute donnée est isolée par `user_id`.

---

# 4 — Stack technique

La stack est volontairement simple et maîtrisée.

Frontend
Angular 19 (Angular Material)

Backend
Spring Boot 3.5 / Java 21

Base de données
PostgreSQL (production, extension **pgvector**) — H2 en mémoire (dev/test)

Migrations de schéma
Liquibase (XML, versionné dans `db/changelog/migrations/`). Colonnes JSON/vector spécifiques Postgres
isolées en changesets `dbms="postgresql"`.

Authentification
Spring Security **stateless** + JWT (HS256, secret plateforme `APP_JWT_SECRET`). Deux modes (OQ-05
tranchée le 2026-07-01, F-01 livrée) : **email/mot de passe** (BCrypt) et **OAuth2/OIDC Google**
(fédération par e-mail → même JWT plateforme). Le frontend gère 401 → /login.
Tables du domaine auth (migrations `001`–`004`) :
- `users` — compte (`id`, `email`, `password_hash` nullable, `email_verified`, `provider` LOCAL/GOOGLE,
  `role`, `token_version`, timestamps). Racine de l'isolation `user_id`.
- `email_verification_tokens` — tokens de vérification d'e-mail (usage unique, expiration).
- `password_reset_tokens` — tokens de réinitialisation de mot de passe (usage unique, expiration).
Déconnexion « toutes sessions » via incrément de `users.token_version` (claim `tv` du JWT vérifié
par le filtre). Pas de session serveur (hors handshake OAuth transitoire).

Stockage fichiers
Object storage S3 (AWS), SSE-KMS. En local : conteneur compatible (MinIO/localstack) ou S3 de dev.

Intégration IA
- Proxy vers l'API Claude (Anthropic) — Hosted (clé plateforme) ou BYOK (clé utilisateur chiffrée).
- OCR : AWS Textract (sync images, async PDF avec polling).
- Embeddings : via API fournisseur (Anthropic/OpenAI) en V1, migration possible vers local.
Tous les traitements longs (Textract PDF, ingestion embeddings) sont **asynchrones** (workers).

---

# 5 — Architecture système

Architecture logique :

Frontend Angular
→ interface utilisateur (Chat, Upload, Documents, Settings, Billing)

Backend Spring Boot
→ API métier, orchestration, proxy Claude, contrôle du pipeline d'ingestion

PostgreSQL (pgvector)
→ persistance (documents, chunks+embeddings, messages, subscriptions)

Composants supplémentaires :
- **Claude API** (Anthropic) — proxy des messages, Hosted/BYOK.
- **AWS S3** — stockage des uploads (SSE-KMS).
- **AWS Textract** — OCR (accès via IRSA).
- **Embedding API** (provider) — génération des vecteurs.
- **Worker(s) Kubernetes** — ingestion/Textract polling/embeddings (asynchrone).
- **Stripe** — abonnements + webhooks.
- **Secrets** : Kubernetes Secrets ; clés BYOK chiffrées (KMS). Accès AWS via IRSA.

Déploiement : cluster EKS partagé `legalcase-shared` (eu-west-3), workspace dédié
(namespace `claude-gateway-staging`), exposé sur `portal.ng-itconsulting.com` (nginx-ingress +
cert-manager). RDS PostgreSQL partagé avec legalcase, base dédiée `claudegatewaydb`.

---

# 6 — Modèle de données (entités principales)

- **users** — compte (F-01). Racine de l'isolation multi-tenant (`user_id = users.id`).
- **conversations** (1) → (N) **messages** — fil d'échange (F-02, migrations `005`/`006`).
  - `conversations` : `id (uuid)`, `user_id (uuid)`, `title`, `model`, `created_at`, `updated_at`. Index `user_id`.
  - `messages` : `id (uuid)`, `conversation_id (uuid, FK cascade)`, `user_id (uuid)`, `role (USER|ASSISTANT)`, `content`, `model (nullable)`, `created_at`. Index `conversation_id`, `user_id`.
  - **Note** : la table `messages` du schéma initial `001-init-schema` (issue de l'ancien `spec.md`, jamais câblée à une entité, `user_id text`, sans `model`/FK) a été **remplacée** en `006` par la table V1 conforme ci-dessus (typage `uuid`, FK cascade, colonne `model`).
- **uploaded_files** — métadonnées d'un fichier téléversé puis transmis au fournisseur (F-04, migration `007`). **Aucun contenu binaire stocké** (relais pur, PROJECT.md §11.6). Dossier de fichiers par conversation (F-23, migration `033-uploaded-files-conversation`) : colonne `conversation_id` rattachant le fichier à la conversation où il a été joint.
  - `uploaded_files` : `id (uuid)`, `user_id (uuid)`, `conversation_id (uuid, nullable, FK → conversations(id) ON DELETE SET NULL)`, `provider_file_id (interne, jamais exposé)`, `filename`, `media_type`, `size_bytes`, `created_at`. Index `user_id`, index `conversation_id`. Stampé au premier rattachement à un tour de chat (F-23) ; `GET /api/conversations/{id}/files` liste les fichiers d'une conversation (isolation `user_id`).
- **documents** — document soumis au pipeline OCR (F-05, migration `010`). Isolé par `user_id`.
  - `documents` : `id (uuid)`, `user_id (uuid)`, `filename`, `media_type`, `size_bytes`,
    `status (UPLOADED|PROCESSING|EXTRACTED|INDEXING|INDEXED|FAILED)`,
    `ocr_mode (SYNC|ASYNC|LOCAL)` — LOCAL = extraction Word sur la machine, sans fournisseur OCR (F-86), `provider_job_id (interne, nullable, jamais exposé)`,
    `extracted_text (nullable)`, `textract_raw (brut fournisseur, nullable, jamais exposé)`,
    `error_message (neutre, nullable)`, `chunk_count (int, F-06, migration 011)`,
    `created_at`, `updated_at`. Index `user_id`.
  - OCR via l'interface abstraite **`OcrProvider`** (Provider Independence) : impl AWS Textract
    (`TextractOcrProvider`, SDK confiné au package provider) ou `StubOcrProvider` (dev/tests).
    Images → sync `DetectDocumentText` ; PDF/TIFF → async `StartDocumentTextDetection` +
    worker de polling intra-backend (`OcrPollingWorker`, `@Scheduled` ; OQ-10). Secrets AWS via
    IRSA, jamais loggés.
  - **Note** : la table `documents` du schéma initial `001-init-schema` (placeholder legacy `spec.md`,
    `uploaded_by text`, sans `user_id`) a été **remplacée** en `010` par la table V1 conforme
    ci-dessus (même stratégie que `006-messages`/`008-subscriptions`).
- **chunks** — (N) fragments d'un **documents** issus de l'ingestion RAG (F-06, migration `011`).
  Isolé par `user_id` (filtre direct pour la recherche vectorielle F-07). Reconstruite en `011` :
  `id (uuid)`, `document_id (uuid, FK→documents CASCADE)`, `user_id (uuid)`, `chunk_index (int)`,
  `text`, `char_start`/`char_end (offsets, nullable)`, `page_number (nullable, non dérivé en F-06)`,
  `created_at`. Index `document_id`, `user_id`.
  - Colonne pgvector **`embedding vector(1536)`** (OQ-01) + index **ivfflat `lists=100`** (OQ-03) :
    **Postgres uniquement** (DDL isolé `dbms=postgresql`). L'entité JPA `Chunk` ne mappe pas `embedding` ;
    sa persistance passe par l'abstraction **`EmbeddingStore`** (`PgVectorEmbeddingStore` SQL natif /
    `NoopEmbeddingStore` par défaut → tests H2 verts sans type vectoriel).
  - Embeddings via l'interface abstraite **`EmbeddingProvider`** (Provider Independence) : impl
    `StubEmbeddingProvider` (défaut, déterministe) ou `ApiEmbeddingProvider` (HTTP OpenAI-compatible,
    clé env jamais loggée). Ingestion asynchrone via `IngestionWorker` (`@Scheduled`, intra-backend ;
    OQ-10) — hors thread HTTP. Idempotente (suppression + recréation des chunks, isolée `user_id`).
  - **Recherche vectorielle (F-07, Q&A `/ask`)** : `EmbeddingStore.search(userId, queryVector, topK)`
    (extension de l'abstraction) — impl `PgVectorEmbeddingStore` (SQL natif plus-proches-voisins `<->`
    L2, **filtre `user_id`**, index ivfflat de `011`) / `NoopEmbeddingStore` (vide → repli en H2/tests).
    `AskService` : quota (F-10) → embedding question → recherche isolée → rechargement chunks/documents
    **filtré `user_id`** → prompt cité `[filename:page:chunkIndex]` → relais Claude (`AIProvider`).
    Endpoint **`POST /ask`** (authentifié). Aucune nouvelle table (réutilise `chunks.embedding`).
- **subscriptions** — abonnement d'un utilisateur (F-09, migration `008`). **Un seul par `user_id`** (unique).
  - `subscriptions` : `id (uuid)`, `user_id (uuid, unique)`, `status (TRIALING|ACTIVE|PAST_DUE|CANCELED|INCOMPLETE)`,
    `plan_code (nullable ; SOLO|PRO|DAILY|GOLD)`, `trial_ends_at (nullable)`, `current_period_end (nullable)`,
    `stripe_customer_id (interne, nullable, jamais exposé)`, `stripe_subscription_id (interne, nullable, jamais exposé)`,
    `atelier_option_status (nullable ; même énumération que status — F-40, migration 054)`,
    `atelier_option_stripe_subscription_id (interne, nullable, unique, jamais exposé — F-40, migration 054)`,
    `atelier_option_cancel_at (nullable ; terme d'une résiliation programmée — F-40, migration 055)`,
    `teams_option_status (nullable ; même énumération que status — F-89 / SF-89-01, migration 078 ; état de l'option Vigie depuis F-107 / SF-107-03)`,
    `vigie_option_stripe_subscription_id (interne, nullable, unique, jamais exposé — F-107 / SF-107-03, migration 093)`,
    `vigie_option_cancel_at (nullable ; terme d'une résiliation d'option Vigie programmée — migration 093)`,
    `created_at`, `updated_at`. Index `user_id`, `stripe_subscription_id`, `atelier_option_stripe_subscription_id` (unique), `vigie_option_stripe_subscription_id` (unique).
  - **Droit d'Atelier (F-40)** : l'accès à l'Atelier n'est plus un test de **plan** (`plan_code = GOLD`)
    mais un test de **droit**, porté par le plan Gold actif **ou** par l'option Atelier active sur un
    plan Solo/Pro actif. La règle vit dans `SpaceEntitlementService` (paquet `billing`, espace `FORGE`,
    F-107 / SF-107-02 — anciennement `AtelierEntitlementService`). L'option
    est un abonnement fournisseur **distinct** de celui du plan, d'où la seconde colonne
    d'identifiant : les confondre ferait qu'une résiliation d'option annulerait le plan.
    L'option ouvre un droit et **jamais** un jeton : les quotas de `app.quota.plans` sont inchangés.
    Endpoints d'option : **`GET /billing/atelier-option`**, **`POST /billing/atelier-option/checkout`**,
    **`POST /billing/atelier-option/cancel`** (authentifiés) ; activation et fermeture appliquées par le
    webhook signé **`POST /webhook/stripe`**, qui route les événements d'option **avant** sa résolution
    générique — sans quoi le repli « par client » écraserait le statut du plan. Résiliation **en fin de
    période** : le statut reste `ACTIVE` jusqu'au terme déjà payé. Prix d'affichage et price ID en
    configuration (`APP_BILLING_ATELIER_OPTION_PRICE`, défaut 40 € ; `STRIPE_PRICE_ATELIER_OPTION`).
  - **Note** : la table `subscriptions` du schéma initial `001-init-schema` (placeholder legacy `spec.md`,
    `user_id text`, `plan`, sans statut typé ni unicité) a été **remplacée** en `008` par la table V1 conforme
    ci-dessus (même stratégie que `006-messages`).
- **usage_counters** — compteur de consommation de tokens (F-10, migration `009`). **Une ligne par
  (`user_id`, période)** (unique).
  - `usage_counters` : `id (uuid)`, `user_id (uuid)`, `period_start (date ; 1er du mois calendaire UTC)`,
    `input_tokens (bigint)`, `output_tokens (bigint)`, `bonus_tokens (bigint, défaut 0 ; tokens rachetés
    top-up F-21, migration `032`)`, `sandbox_seconds (bigint, défaut 0 ; F-28)`,
    `quota_alert_raised_at (timestamptz, nullable ; F-42, migration `058`)`,
    `quota_alert_dismissed_at (timestamptz, nullable ; F-42, migration `058`)`,
    `billed_tokens (bigint, défaut 0 ; F-63, migration `069`)`,
    `created_at`, `updated_at`. Unique `(user_id, period_start)`, index `user_id`.
  - **Décompte au coût réel (F-63)** : `input_tokens` / `output_tokens` restent des **volumes** —
    ce que le fournisseur a traité, cache compris —, et c'est d'eux que vivent le rapport d'usage
    (F-16) et la consommation par client (F-61), qui en déduisent un coût estimé. Ce que le quota
    oppose est `billed_tokens`, où **chaque nature de token pèse son coût** : une sortie coûte cinq
    fois une entrée chez le fournisseur, une lecture de cache un dixième. Écrire le décompte pondéré
    dans les colonnes de volume aurait appliqué les mêmes tarifs deux fois — un coût au carré —,
    d'où une colonne distincte. Les tarifs, la valeur d'un token de quota et le markup sont en
    **configuration** (`app.atelier.agent.cost.*`), jamais en dur. Reprise de la migration :
    `billed_tokens = input_tokens + output_tokens` — le changement de comptage ne vaut que pour les
    tours à venir.
  - Alimente la vérification de quota **avant** l'appel fournisseur (`ChatService` → `402 quota_exceeded`
    à la limite) et `GET /usage`. Le quota **effectif** = quota mensuel (dérivé de `subscriptions` via la
    configuration `app.quota`, jamais en dur, réversible) **+ `bonus_tokens`** de la période (rachats top-up,
    F-21). V1 = **blocage à la limite** (overage non monétisé, OQ-08 ; variante payante ouverte).
  - **Alerte de consommation (F-42)** : les deux colonnes `quota_alert_*` portent la marque « déjà
    prévenu ». Elles vivent ici, et pas dans une table dédiée ni en mémoire, parce que la ligne
    `(user_id, period_start)` **est** déjà l'unité « un utilisateur, une période » : la marque coûte zéro
    lecture (le compteur est déjà chargé par `recordUsage`), elle survit au redéploiement et reste
    cohérente entre les deux replicas (application stateless), et le mois suivant crée une nouvelle ligne
    qui **ré-arme l'alerte sans code de remise à zéro**. `raised_at` est posé **une seule fois** (unicité
    de l'émission) ; `dismissed_at` retient que l'utilisateur l'a écartée. L'évaluation est faite après
    l'incrément et **avant** la sauvegarde — même écriture — et encadrée : elle n'échoue jamais l'appel.
- **cost_budgets** — budget **hebdomadaire** de dépense (F-133 / SF-133-04, migration `120`).
  - `cost_budgets` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `host_id (uuid, nullable)`,
    `amount_eur (numeric(10,2), NOT NULL)`, `updated_at (timestamptz)`.
    Index unique `(user_id, host_id)` + index partiel `(user_id) WHERE host_id IS NULL`.
  - **Deux portées, une seule table** : `host_id` à `null` est le budget **par défaut**, celui qui
    vaut pour tout client qui n'en a pas de propre. Une seconde table pour le défaut aurait dédoublé
    les lectures et les validations sans rien clarifier.
  - **Pourquoi l'index partiel** : PostgreSQL traite deux `NULL` comme **distincts** dans un index
    unique. Sans lui, rien n'empêcherait deux budgets par défaut pour le même utilisateur, et la
    résolution deviendrait non déterministe — elle prendrait l'un ou l'autre selon l'ordre de
    lecture.
  - **Aucune clé étrangère** vers `runner_hosts`, même choix que `usage_turns` : ranger un poste ne
    doit pas faire disparaître silencieusement la consigne de dépense qui le visait.
  - **Il n'arrête rien** : aucun tour n'est refusé parce qu'un budget est dépassé. Le refus de
    service reste l'affaire du quota commercial (F-10 / F-36). Mélanger les deux ferait qu'un client
    serait coupé, un jour, par un réglage interne qu'il n'a jamais vu.
- **prompt_source_files** — cache des **sources de la consigne système** relues à chaque message sur
  le runner (F-148 / SF-148-06, migration `126`). Copie de travail, côté gateway, de `CLAUDE.md`, de
  `STATE.md`/`PLAN-ACTION.md` du sujet, de l'arborescence et des fichiers de skills d'un **projet** ;
  relue **après** un tour (throttlé ~30 s/projet, pool dédié borné), servie au tour suivant sans
  ~19 allers-retours runner avant le 1er token. Même geste que `host_map_files`.
  - `prompt_source_files` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `host_id (uuid, NOT NULL)`,
    `workspace_id (uuid, NOT NULL)`, `path (varchar(512), NOT NULL)`, `content (text)`,
    `digest (varchar(64))`, `observed_at (timestamptz, NOT NULL)`.
    Unicité `(user_id, workspace_id, path)` + index `(user_id, workspace_id)`.
  - **Clé par projet, pas par poste** : ces fichiers sont lus **relativement au `projectPath` du
    workspace** — deux sujets d'un même poste ont des `CLAUDE.md` différents. Une clé `(host, path)`
    servirait la consigne d'un sujet à un autre. `host_id` reste rangé pour l'isolation et la purge.
    (À l'inverse, `host_map_files` clé par `(user, host)` car il ne range que les fichiers `MAP` de la
    **racine** du poste.)
  - **Byte-identique tant que le digest ne change pas** : le contenu servi est identique à la lecture
    directe → le préfixe reste stable, le cache de prompt (F-134) est préservé.
  - **Aucune clé étrangère** vers `workspaces`/`runner_hosts`, même choix que `usage_turns` et
    `host_map_files` : ranger un projet ne doit pas faire disparaître en silence la copie de sa
    consigne. Purge explicite à la suppression du compte (`deleteByUserId`).
- **repo_index_paths** — index de repo persistant (**chemins seuls**) pour servir l'outil `glob`
  depuis la base, aide de localisation (F-148 / SF-148-07, migration `127`). Une ligne par projet :
  la liste des chemins de fichiers, relue **après** un tour (throttlée ~30 s, pool dédié borné).
  - `repo_index_paths` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `host_id (uuid, NOT NULL)`,
    `workspace_id (uuid, NOT NULL)`, `paths (text)`, `path_count (int, défaut 0)`,
    `observed_at (timestamptz, NOT NULL)`.
    Unicité `(user_id, workspace_id)` + index `(user_id, workspace_id)`.
  - **Ni contenu ni symboles** : `grep` (contenu) reste sur le runner ; les symboles imposeraient une
    analyse par langage sur la gateway (frôlant le « moteur » proscrit par Gateway-First). Décision
    minimale et sûre du cadrage.
  - **L'index ne ment jamais** : `glob` n'est servi depuis la base que si l'index est amorcé **et**
    qu'aucune mutation du projet n'a eu lieu pendant le tour ; un repo au-delà de la borne
    (`MAX_PATHS`/`MAX_CONTENT_CHARS`) n'est **pas** indexé (jamais de liste incomplète servie). C'est
    une aide, jamais l'autorité — `bash` reste.
  - **Aucune clé étrangère** vers `workspaces`/`runner_hosts`, même choix que `usage_turns`,
    `host_map_files` et `prompt_source_files`. Purge explicite à la suppression du compte
    (`deleteByUserId`).
- **host_map_lookups** — **journal des consultations de la carte** par la gateway (F-174 /
  SF-174-01, migration `138`). Une ligne par tour d'un poste à carte (`kind = TURN`) et par appel de
  l'outil `carte_chercher` (`kind = TOOL`) : `strategy` (`NONE` / `LEXICAL` / `HYBRID`), `facts_count`,
  `chars`, `pitfalls_count`, `deadlines_count`, `sources` (fichiers cités). **Aucun contenu** (ni
  question, ni fait). Index `(user_id, host_id, created_at)`. Lu par la mesure avant / après
  (`GET /admin/map-index/measure`, SF-174-07) avec `runner_audit` (fouilles de la carte par l'agent).
- **host_map_sections / host_map_facts / host_map_entities / host_map_relations** — **l'index de la
  carte** (F-174 / SF-174-02, migration `139` ; `host_map_facts.embedding vector(1536)` + hnsw,
  migration `140`, PostgreSQL seulement). **Lecture dérivée** de `host_map_files` (D1 : le Markdown
  reste la référence ; l'index se reconstruit, rien n'est écrit sur le poste). `host_map_files`
  gagne `indexed_digest` : différent de `digest` ⇒ fichier à ré-indexer (rétro-remplissage naturel).
  - `host_map_sections` : une par titre `##` (`path`, `heading`, `ordinal`, `fingerprint` SHA-256,
    `status` PENDING/DONE/SKIPPED/FAILED, `attempts`, `input_tokens`, `output_tokens`, `model`,
    `extracted_at`). Extraction **incrémentale** : seule une section dont l'empreinte change est relue.
  - `host_map_facts` : une par ligne porteuse (`line_no`, `text` mot pour mot, `kind`
    FAIT/PIEGE/ECHEANCE, `due_on`, `observed_on`, `identifiers` exacts encadrés de `\n`).
  - `host_map_entities` : ressources (`kind`, `label`, `label_norm`, `identifiers`, `attributes` JSON,
    `state`, `origin` MOTIF = motif déterministe / MODELE = lu par Claude via `AIProvider`, identifiants
    vérifiés contre le texte).
  - `host_map_relations` : liens par libellé (`from_label`, `to_label`, `nature`).
  - Faits, entités, relations : **clé étrangère vers leur section, en cascade**. `user_id` + `host_id`
    partout ; toute lecture filtre les deux ; purge nommée au compte et au poste (`HostMapIndexPurge`).
  - Tenue asynchrone (`HostMapIndexWorker`, 60 s, bornes par passe) ; coupe-circuit
    `APP_MAP_INDEX_ENABLED` ; modèle `APP_MAP_INDEX_MODEL` (défaut `claude-sonnet-5-5`).
- **resolution_memory** — mémoire de résolutions « question → conclusion (+ fichiers touchés) » des
  tours **aboutis**, PAR POSTE, pour proposer une résolution déjà trouvée sur une question similaire
  (F-148 / SF-148-08, migration `128`). Append par tour abouti ; le rappel se fait par **similarité
  lexicale** (Jaccard sur tokens significatifs), avec un **rappel sémantique** (embeddings pgvector)
  branché par-dessus en SF-148-11, **repli Jaccard** si éteint ou sans résultat au-dessus du seuil.
  - `resolution_memory` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `host_id (uuid, NOT NULL)`,
    `workspace_id (uuid, nullable)`, `question (varchar 4000)`, `conclusion (text)`,
    `files (varchar 4000)`, `created_at (timestamptz, NOT NULL)`,
    `embedding (vector(1536), Postgres only, nullable — migration `137` / SF-148-10)`.
    Index `(user_id, host_id, created_at)` ; index **HNSW** `vector_cosine_ops` sur `embedding`
    (Postgres only, migration `137`).
  - **Rappel sémantique de la question** (F-148 / SF-148-10→12, réserve F-148 activée) : la colonne
    `embedding` range le vecteur de la **question** (SQL natif `CAST(? AS vector)`, jamais mappée en
    JPA, comme `atelier_messages.embedding`) ; la recherche `<=>` (distance cosine) est isolée
    `(user_id, host_id)`. **Dormant sans `APP_EMBEDDING_API_KEY`** : la colonne reste NULL et le rappel
    retombe sur le Jaccard — zéro régression par défaut.
  - **Par poste, pas par sujet** : un problème d'infra tranché dans un sujet vaut pour un autre du
    même poste. `workspace_id` est rangé pour référence, le rappel filtre par `(user_id, host_id)`.
  - **Où vit le rappel** : dans le MESSAGE du tour (patron F-137), jamais dans la consigne système —
    il dépend de la question, l'y mettre casserait le cache de prompt (F-134). Encadré comme une
    **donnée à vérifier** (anti-injection), jamais une consigne.
  - **Seul un tour abouti fait mémoire** : ni interrompu, ni coupé au plafond, réponse non vide — un
    tour inachevé n'a pas de conclusion fiable.
  - **Aucune clé étrangère**, même choix que `usage_turns` / `host_map_files` / `prompt_source_files`
    / `repo_index_paths`. Purge explicite à la suppression du compte (`deleteByUserId`).

- **terminal_actions** — **les actions à faire d'un terminal** : ce que l'utilisateur doit faire,
  LUI, pour qu'un tour bloqué reprenne — contacter quelqu'un, demander un accès, obtenir une
  validation (F-154 / SF-154-01, migration `130`). Écrite par l'agent quand il bute sur une
  dépendance **humaine**, elle **survit au tour** qui l'a produite.
  - `terminal_actions` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `workspace_id (uuid, NOT NULL)`,
    `subject_id (uuid, nullable)`, `description (varchar 300, NOT NULL)`, `blocks (varchar 200)`,
    `person (varchar 120)`, `kind (varchar 16, NOT NULL : ACTION | MESSAGE)`,
    `status (varchar 16, NOT NULL : OPEN | DONE | CANCELLED)`, `closed_reason (varchar 300)`,
    `closed_at (timestamptz)`, `created_at (timestamptz, NOT NULL)`,
    `updated_at (timestamptz, NOT NULL)`, `dedup_key (varchar 200, nullable — migration `131`)`.
    Index `(user_id, workspace_id, status, created_at)` ; index **unique**
    `(user_id, workspace_id, dedup_key)`.
  - **La clé de dédoublonnage** (F-154 / SF-154-02) : l'agent rencontre le même blocage à chaque tour
    tant qu'il n'est pas levé. L'unicité porte sur la clé **quel que soit le statut** — c'est
    exactement ce qui empêche de recréer une action que l'utilisateur a **annulée**. `NULL` pour une
    action ajoutée à la main : plusieurs `NULL` cohabitent sans violer l'unicité.
  - **Le fil des attentes** (F-175, migrations `141`→`144`) : états **`A_FAIRE | DEMANDE | FAIT |
    ANNULE`** (reprise `OPEN→A_FAIRE`, `DONE→FAIT`, `CANCELLED→ANNULE`) ; `host_id (uuid, nullable)` —
    le **poste** de naissance, déduit du terminal (lecture par poste, index `(user_id, host_id,
    status)`) ; `requested_at (timestamptz)`, `requested_to (varchar 120)`, `channel (varchar 60)` —
    la demande partie ; `proposed_status (varchar 16)`, `proposed_reason (varchar 300)`,
    `proposed_at (timestamptz)` — la fermeture **proposée** par l'agent, appliquée seulement sur
    [Confirmer] ; `embedding vector(1536)` (**PostgreSQL seulement**, `143`, non mappée JPA) — le
    dédoublonnage par le sens ; `review_pending (boolean, NOT NULL, défaut faux)` — les attentes
    héritées de F-154 à vérifier une fois (`144`). Isolation inchangée : `user_id` sur tout accès,
    `host_id` toujours lu du terminal possédé, jamais du client.
  - **Pourquoi pas `radar_commitments`**, qui dit déjà tout cela (F-99) : son `subject_id` est
    **NOT NULL** — un engagement appartient à un **sujet** du Radar, et un terminal de projet n'en a
    pas toujours un. Le rendre nullable toucherait le **cœur** du Radar (extraction, relances,
    corrections, purge) pour un besoin qui n'est pas le sien. D'où une table à soi — et **une seule
    liste à l'écran** : le menu du terminal agrège les actions du terminal **et**, quand le terminal
    porte un sujet, les engagements « à faire par moi » de ce sujet.
  - **Trois états, et trois seulement** : `OPEN`, `DONE`, `CANCELLED`. Une action fermée **garde sa
    raison** (`closed_reason`) : sans elle, on ne saurait plus pourquoi elle a disparu de la liste —
    et une action qui disparaît sans raison est une action qu'on refait.
  - **Isolation** : toute lecture et toute écriture filtrent `(user_id, workspace_id)`, et
    `requireOwned` passe **en premier** — le terminal d'un autre compte est **introuvable** (404).
  - **Aucune clé étrangère**, même choix que `resolution_memory` / `usage_turns` /
    `repo_index_paths`. Purge explicite à la suppression du projet (`purgeWorkspace`) **et** du
    compte (`purgeUser`).
  - **Deux racines d'API** (F-154 / SF-154-03) : `/workspaces/{id}/actions` pour le menu d'un
    terminal (filtre `user_id` **et** `workspace_id`, `requireOwned` d'abord), et
    `/terminal-actions` pour la section « Ailleurs » — lecture **volontairement transverse** aux
    projets, dont le seul verrou est `user_id`. Racine distincte parce que `/workspaces/actions`
    aurait le même nombre de segments que `/workspaces/{id}/actions` et serait lu comme un projet
    nommé « actions ».

- **governance_proposals** — **les propositions de gouvernance faites par l'agent** (F-177 / SF-177-02,
  migration `148`) : `id (uuid)`, `user_id (uuid)`, `workspace_id (uuid, FK workspaces ON DELETE
  CASCADE)`, `host_id (uuid, null)`, `type (REGLE|SKILL|GABARIT)`, `scope (POSTE|SUJET)`, `name`,
  `path`, `reason`, `content` (contenu complet à écrire), `diff_json`, `base_digest` (empreinte du
  fichier à la proposition, `ABSENT` sinon), `status (PENDING|APPLIED|REFUSED)`, `applied_digest`,
  `created_at`, `decided_at`. Index `(user_id, workspace_id)`. **Rien ne s'écrit à la proposition** :
  seul [Appliquer] écrit (via le runner), et refuse si le fichier a changé depuis. Isolation `user_id`
  + `requireOwned` ; purge nommée à la suppression du compte. F-266 : `scope` accepte aussi `COMPTE`
  (type `REGLE` seulement, `path` = `compte · tous mes postes`, `content` = le texte de la règle).

- **account_governance_rules** — **les règles de tous mes postes** (F-266 / SF-266-01, migration
  `266-01`) : `id (uuid)`, `user_id (uuid, NOT NULL)`, `title (varchar 120)`, `title_key (varchar 120,
  titre en minuscules, espaces réduits)`, `content` (≤ 4 000 car.), `source_host_id (uuid, null)`,
  `source_proposal_id (uuid, null)`, `created_at`, `updated_at`. Unique `(user_id, title_key)`.
  Injectées dans la consigne de chaque tour de l'utilisateur, avant les `GOUVERNANCE.md` du poste et du
  sujet ; une règle de poste/sujet de même titre l'emporte. Pas de clé étrangère ; purge nommée à la
  suppression du compte.

- **quick_actions** / **quick_action_launches** — **les actions rapides du terminal** (F-275 / SF-275-01,
  migration `275-01`). `quick_actions` : `id`, `user_id (NOT NULL)`, `scope (SUJET | POSTE | COMPTE)`,
  `workspace_id` (portée SUJET), `host_id` (portée POSTE), `label (60)`, `label_key (60)`, `phrase (2000)`,
  `target_workspace_id` (sujet où lancer, null = ici), `click_mode (DEPOSER | ENVOYER)`, `suggest_days`
  (jours ISO « 1,5 »), `suggest_moment (MATIN | APRES_MIDI | JOURNEE)`, `created_at`, `updated_at`.
  `quick_action_launches` : dernier lancement depuis le bouton par `(user_id, action_key)` unique — clé
  `c:<uuid>` (perso) ou `s:<ancre>:<skill>:<déclencheur>` (déclencheur d'un skill, lu sans configuration dans
  son en-tête). Visibilité : COMPTE partout, POSTE dans les terminaux du poste, SUJET dans ce terminal ;
  jamais Teams ni fil Jarvis. Pas de clé étrangère ; purge nommée à la suppression du compte.

- **subject_journeys** / **subject_journey_events** — **le parcours du sujet d'un terminal** (F-176,
  migration `145`) : mode **Libre** (défaut) ou **Guidé** — Investigation → Plan → Exécution →
  Vérification → Clos — avec une **porte** tenue par le harnais devant toute modification.
  - `subject_journeys` : `workspace_id (uuid, PK, FK workspaces ON DELETE CASCADE)`,
    `user_id (uuid, NOT NULL)`, `mode (varchar 16, NOT NULL : LIBRE | GUIDE)`,
    `phase (varchar 16 : INVESTIGATION | PLAN | EXECUTION | VERIFICATION | CLOS, NULL = jamais guidé)`,
    `phase_changed_at`, `guided_proposed_at`, `guided_proposal_reason (varchar 300)`,
    `guided_declined_at` — la carte [Passer en guidé] [Rester libre] ; `plan_json`, `plan_version
    (int, NOT NULL, défaut 0)`, `validated_plan_json`, `validated_version`, `plan_validated_at` — le
    plan structuré et sa validation en un clic ; `diagnosis`, `diagnosis_evidence`,
    `diagnosis_confidence (FAIBLE | MOYENNE | ELEVEE)`, `diagnosis_proposed_at`, `close_proposed_at`
    — les transitions ; `created_at`, `updated_at`. Index `(user_id)`. **Pas de ligne = Libre** : la
    lecture n'écrit jamais.
  - `subject_journey_events` : `id (uuid)`, `user_id`, `workspace_id (FK workspaces ON DELETE
    CASCADE)`, `type (varchar 32)`, `mode`, `phase`, `detail (varchar 300)`, `created_at` — le journal
    des gestes (mesure `GET /admin/journeys/measure`). **Jamais la commande** dans `detail` (un refus
    de la porte n'y écrit que la classe et l'outil). Index `(user_id, created_at)`, `(type, created_at)`.
  - Colonnes longues en `varchar(1000000)` (convention H2/PostgreSQL du dépôt).
  - **Isolation** : `requireOwned` d'abord sur toute route `/workspaces/{id}/journey/**` ; lectures
    sous `(user_id, workspace_id)` ; les outils de l'agent écrivent sur le terminal **du tour**. Purge :
    cascade au terminal, purge nommée au compte (`purgeUser`).
  - **La porte** (`JourneyGate`, `JourneyRiskClassifier`) n'a pas de table : elle lit le parcours au
    moment de l'appel d'outil. Lecture, notes du sujet **et authentification du poste** (`aws sso login`,
    `az login`…, SF-176-07) libres ; toute autre modification seulement en Exécution sur la version
    validée du plan. Mode Libre : aucune porte. **Clore ramène en Libre** (migration `146`, SF-176-07).
  - **Chantiers** (SF-176-11, migration `147`) : `subject_journeys` porte le chantier courant
    (`chantier_number int NOT NULL défaut 0`, `chantier_title varchar 200`, `chantier_opened_at`) ;
    passer en Guidé après une clôture ouvre le chantier suivant (plan et diagnostic remis à zéro).
- **subject_journey_chantiers** — **les chantiers d'un sujet, clos et ouverts** (F-176 / SF-176-11,
  migration `147` ; F-206, migration `164`) : `id (uuid)`, `user_id (NOT NULL)`, `workspace_id (FK
  workspaces ON DELETE CASCADE)`, `number (int)`, `title (varchar 200)`, `opened_at`, `closed_at`
  (nullable depuis F-206 : `null` tant que le chantier est ouvert), `status` (`OPEN` | `CLOSED`, défaut
  `CLOSED`), `phase`, `phase_changed_at`, `plan_json` (clos : plan validé final ; ouvert : plan courant),
  `plan_version`, `validated_plan_json`, `validated_version`, `plan_validated_at`, `diagnosis`,
  `diagnosis_evidence`, `diagnosis_confidence`, `diagnosis_proposed_at`, `close_proposed_at`,
  `updated_at`, `auto_closed_from` (F-295, migration `295-02` : phase quittée quand la gateway ferme un chantier
  sans geste depuis 14 jours ; `null` sinon — il se rouvre dans cette phase). Index `(user_id, workspace_id, number)` ;
  unicité `(workspace_id, number)` (posée sous précondition). F-206 : plusieurs chantiers OUVERTS par sujet ; le chantier en **focus** a sa copie de
  travail dans `subject_journeys` (`chantier_number` = focus), recopiée dans sa ligne `OPEN` à chaque
  écriture. Lue par `GET /workspaces/{id}/journey` (`chantiers[]`) et `…/journey/chantiers` (clos) après
  `requireOwned`, sous `(user_id, workspace_id)`. Purge : cascade au terminal, purge nommée au compte.

- **subject_journey_plan_versions** — **l'historique des versions du plan d'un chantier** (F-208 /
  SF-208-02, migration `166`) : `id (uuid)`, `user_id (NOT NULL)`, `workspace_id (FK workspaces ON DELETE
  CASCADE)`, `chantier_number (int)`, `version (int)`, `plan_json` (le plan posé, avec `dependsOn` et
  `subSteps` depuis F-208), `created_at`. Une ligne par `set_subject_plan` accepté, jamais modifiée.
  Index `(user_id, workspace_id, chantier_number, version)`. Lue par
  `GET /workspaces/{id}/journey/chantiers/{n}/versions` (ce qui a changé d'une version à l'autre, calculé
  côté serveur) après `requireOwned`, sous `(user_id, workspace_id)`. Purge : cascade au terminal, purge
  nommée au compte.

- **chantier_autonomy_runs** — **les courses autonomes d'un chantier** (F-219 / SF-219-02, migration `175`) :
  `id (uuid)`, `user_id (NOT NULL)`, `workspace_id (FK workspaces ON DELETE CASCADE)`, `chantier_number (int)`,
  `chantier_title (≤ 200)`, `status (RUNNING|DONE|PARTIAL|BLOCKED|STOPPED|FAILED)`, `mode (STRICT|UNTIL_BLOCKED, défaut STRICT — SF-219-05, migration 177)`, `turns`, `steps_done`, `steps_total`,
  `cost_usd numeric(12,6)`, `stop_reason (≤ 300)`, `error_code (≤ 40)`, `turn_id`, `started_at`, `heartbeat_at`,
  `finished_at`. Aucun contenu de tour. Index `(status, heartbeat_at)`, `(user_id, status)`,
  `(workspace_id, started_at)`. Écrite par la boucle autonome (tours sans écran, schéma des routines F-183) ;
  clôture conditionnelle (`status = RUNNING`) pour qu'une reprise en main ne soit jamais réécrite ; courses
  orphelines closes après `app.autonomy.stale-after`. Lue par `GET /workspaces/{id}/journey/autonomy` et
  `GET /atelier/autonomy/runs` après `requireOwned`, sous `user_id`. Vérification avant déploiement :
  `SELECT … WHERE status = 'RUNNING'` (un rollout tue le tour en cours). Purge : cascade au terminal.

- **chantier_snoozes** — **les chantiers reportés du tableau du client** (F-220 / SF-220-05, migration `176`) :
  `id (uuid)`, `user_id (NOT NULL)`, `workspace_id (FK workspaces ON DELETE CASCADE)`, `chantier_number (int)`,
  `snoozed_until (timestamptz)`, `created_at`, `updated_at`. Unique `(user_id, workspace_id, chantier_number)` :
  un report remplace le précédent ; un report échu ne compte plus. Index `(user_id, snoozed_until)`. Écrite par
  `POST|DELETE /workspaces/{id}/journey/chantiers/{n}/snooze` après `requireOwned` (chantier ouvert exigé) ;
  lue par `GET /runner-hosts/{hostId}/chantiers` (le chantier est rangé à part et sort des compteurs) et par le
  rappel quotidien des chantiers dormants (récapitulatif F-185, événement `CHANTIERS_DORMANT`), toujours sous
  `user_id`. Purge : cascade au terminal.

- **dated_counts** — **les relevés datés** (F-314 / SF-314-01, migration `314-01`) : `id (uuid)`, `user_id (NOT NULL)`,
  `workspace_id (FK workspaces ON DELETE CASCADE)`, `host_id` (sans FK), `subject (≤ 200)` — ce qui est compté —,
  `criteria (≤ 1 000)`, `command`, `total` — **calculé par la passerelle** depuis les lignes de la commande —,
  `elements` (JSON `[{e, g}]`, 5 000 au plus, secrets masqués), `change_kind (FIRST|SAME|EVOLUTION|METHOD)`, `taken_at`,
  `flagged_sends` — identifiants des envois déjà signalés pour ce total (SF-314-02, migration `314-02`), seule colonne
  modifiable —, `change_note` — écart en clair avec le relevé précédent, montré sur l'encart (SF-314-03, migration `314-03`).
  Le comptage n'est jamais modifié après coup. Index `(user_id, host_id, taken_at)` et
  `(user_id, workspace_id, taken_at)`. Écrite par `bash` avec le paramètre `releve` ; lue au relevé suivant et par le contrôle des totaux d'un message, toujours sous
  `user_id`, puis le poste. Purge : cascade au terminal.

- **message_block_sends** — **les encarts mail/message marqués envoyés** (F-211 / SF-211-01, migration
  `167`) : `id (uuid)`, `user_id (NOT NULL)`, `workspace_id (FK workspaces ON DELETE CASCADE)`,
  `message_id (FK atelier_messages ON DELETE CASCADE)`, `block_index (int)` — rang du bloc mail/message
  dans la réponse persistée, vérifié côté serveur —, `kind (MAIL|MESSAGE)`, `subject (≤ 300)`,
  `recipient (≤ 120)`, `excerpt (≤ 120)`, `attente_key` et l'instantané de l'attente d'avant
  (`attente_action_id`, `attente_prev_status`, `attente_prev_requested_at|to`, `attente_prev_channel`,
  `attente_marked_at`) pour « Annuler », `sent_at`, `cancelled_at`. Unique `(user_id, message_id,
  block_index)`. Routes `GET /workspaces/{id}/messages/sends`, `POST|DELETE
  /workspaces/{id}/messages/{messageId}/sends/{index}` après `requireOwned`, sous `(user_id,
  workspace_id)`. Alimente la note de tour « Messages marqués envoyés » (consigne du tour, jamais le
  système). Purge : cascade au terminal et au message.

- **message_reviews** — **la relecture indépendante des encarts mail/message** (F-313 / SF-313-01, migration `313-01`) :
  `id (uuid)`, `user_id (NOT NULL)`, `workspace_id (FK workspaces ON DELETE CASCADE)`, `message_id (FK atelier_messages
  ON DELETE CASCADE)`, `block_index (int)`, `status (EN_COURS|RELU|NON_RELU)`, `reason` (cause d'une non-relecture),
  `verdict (CONTREDIT|NON_SOUTENU|RESERVE_ABSENTE|RIEN)`, `findings` (constats cités, JSON), `findings_count`,
  `discarded_count`, `mode (OBSERVATION|ACTIF)`, `model`, `prompt_version`, `evidence_*`, jetons, `provider_cost_usd`,
  `duration_ms`, `created_at`, `finished_at`. Unique `(message_id, block_index)`. Le message n'est jamais modifié.
  Isolation : toute lecture filtre `(user_id, workspace_id)`. Route `GET /workspaces/{id}/messages/reviews`
  (SF-313-02), après `requireOwned` : `{active, reviews}`, toujours vide en observation.

- **generated_documents** / **generated_document_versions** — **l'espace Documents du sujet** (F-281 / SF-281-01,
  migration `281-01`) : `generated_documents` = `id`, `user_id (FK users ON DELETE CASCADE)`, `workspace_id (FK
  workspaces ON DELETE CASCADE)`, `kind` (`PDF` / `DOCX` / `XLSX`), `title (≤ 120)`, `file_name (≤ 255)`,
  `source_page_id` (page d'origine d'un PDF), `current_version`, `created_at`, `updated_at` ;
  `generated_document_versions` = `id`, `document_id (FK ON DELETE CASCADE)`, `user_id`, `version` (unique par
  document ; pour un PDF = version de la page imprimée), `storage_key`, `size_bytes`, `created_at`. Rangés par
  `page_pdf` (octets relus dans le cache court) et `build_document` / `build_spreadsheet` (après dépôt), best-effort,
  ≤ 30 Mo, ≤ 20 versions. Octets sous `documents-generes/{user_id}/{workspace_id}/{document_id}/v{n}.{ext}` (clé
  reconstruite). Routes `GET /workspaces/{id}/documents`, `…/{docId}/versions`, `…/{docId}/versions/{n}/file`,
  `DELETE …/{docId}` après `requireOwned`, sous `(id, user_id, workspace_id)`. Purge : cascade au terminal ; préfixe
  effacé par `WorkspaceService.delete`. SF-281-03 : lecture par poste `GET /generated-documents?hostId&space=FORGE|VIGIE`
  (sujets relus sous `(user_id, host_id)`, Teams = VIGIE, puis documents sous `user_id`) — l'onglet *Documents* du
  poste et du client.

- **proof_captures** — **les captures de preuve** (F-212 / SF-212-03, migration `168`) : `id (uuid)`,
  `user_id (NOT NULL)`, `workspace_id (FK workspaces ON DELETE CASCADE)`, `call_id` (appel
  `capturer_preuves`), `title (≤ 300)`, `step (≤ 120)`, `position` (rang de l'image dans la session),
  `host`, `os`, `shell`, `width`, `height`, `commands_json` (relevés des commandes : code, durée, heure,
  statut — affichés sous la vignette, jamais dans l'image), `storage_key`, `captured_at`. Une ligne par
  IMAGE (une fenêtre de terminal rendue par `diagram-renderer /terminal-shot` depuis la sortie brute du
  poste, secrets masqués). Image dans le stockage objet sous `preuves/{user_id}/{workspace_id}/{id}.png`
  (clé reconstruite). Route `GET /workspaces/{id}/proofs/{captureId}` après `requireOwned`, sous
  `(id, user_id, workspace_id)`. Purge : cascade au terminal ; préfixe effacé par `WorkspaceService.delete`.

- **video_series / videos / video_versions** — **les vidéos et les sons publiés par l'agent** (F-213 /
  SF-213-01, migration `169`). `video_series` : `id`, `user_id (FK users CASCADE)`, `workspace_id (FK
  workspaces CASCADE)`, `host_id`, `title (≤ 120)`, `description (≤ 300)`, dates. `videos` : `id`,
  `user_id`, `workspace_id` (mêmes FK), `host_id`, `kind (VIDEO | AUDIO — un son n'entre jamais en
  galerie)`, `series_id (FK video_series CASCADE, null)`, `episode`, `title`, `description`,
  `current_version`, `duration_s`, dates. `video_versions` : `id`, `video_id (FK CASCADE)`, `user_id`,
  `version` (unique par vidéo, 5 conservées), `storage_key`, `size_bytes`, `mime`, `chapters_json`,
  `poster_key`, `poster_mime`, `label` (libellé de piste), `sources_json (≤ 16 000, null — fiche des sources
  de la version, F-215 / SF-215-04)`, `created_at`. Migration `172` ajoute aussi à `video_series` : `voice
  (≤ 32, null)` et `voice_instructions (≤ 1 000, null)` — voix fixée pour la série (`voix_off` : explicite >
  série > préférence). Octets sous
  `videos/{user_id}/{video_id}/v{n}/` (envoi multipart, lecture par plage). Plafond 5 Go par compte
  (somme de `size_bytes`, ADMIN exempté, D1). Routes : `GET /videos/{id}` (+`/versions`,
  `/versions/{n}/media` avec `Range`) sous `(id, user_id)` ; `GET /video-media/{ticket}` sans JWT (ticket
  HMAC lié à vidéo + version + compte). Purge : objets et lignes par `WorkspaceService.delete` ; objets du
  compte par `AccountService`.

- **video_comments** — **les retours à la seconde** (F-214 / SF-214-01, migration `171`). `id`,
  `user_id (FK users CASCADE)`, `video_id (FK videos CASCADE)`, `version` (version regardée), `t_start_ms`,
  `t_end_ms (null = instant)`, `frame` (image à 30 i/s), `text (≤ 1 000)`, `status (OUVERT | ENVOYE | TRAITE |
  REJETE)`, `resolution (motif ≤ 300)`, `resolved_version`, `sent_at`, dates. Routes `GET|POST
  /videos/{id}/comments`, `PATCH|DELETE /videos/{id}/comments/{cid}`, `POST /videos/{id}/comments/send`
  (message structuré, `OUVERT → ENVOYE`) sous `(id, user_id, video_id)` après la vidéo possédée. L'écran ne fait
  que rouvrir ; l'agent clôt (`TRAITE | REJETE`) via `video_publier(remplace, retours_traites)`. Outil
  `video_retours` en lecture seule. Purge : cascade sur la vidéo et le compte.

- **video_quotes** — **le devis d'une vidéo, d'une série ou d'une retouche** (F-216 / SF-216-01, migration
  `173`). `id`, `user_id (FK users CASCADE)`, `workspace_id (FK workspaces CASCADE)`, `kind (SINGLE | SERIES |
  RETOUCHE)`, `series_title`, `video_id (retouche, sans FK)`, `episodes`, `episode_duration_s`,
  `narration_chars`, `retouches`, fourchettes `voice/agent/low/high_usd`, `turn_cost_usd` + `turn_cost_measured`,
  `render_minutes`, `status (OPEN | CLOSED)`, `created_at`, `closed_at`. Écrit par l'outil `video_devis`
  (calcul serveur, aucun contenu) ; un nouveau devis vidéo/série clôt les ouverts du sujet, une retouche ne clôt
  que les retouches. Toute lecture sous `(user_id, workspace_id)`.
  **Coût réel** (SF-216-02, migration `174`) : `video_quotes.spent_usd` (dépensé pendant l'ouverture, plans abandonnés
  compris), `unassigned_usd`, `last_activity_at` ; `video_versions.quote_id`, `cost_usd`, `cost_pending` ;
  `videos.cost_usd`, `estimate_low_usd`, `estimate_high_usd`, `last_quote_id` (cumuls : la purge des versions ne
  fait pas disparaître la dépense). Rattachement : tout relevé du journal d'usage `(user_id, workspace_id)` va aux
  versions en attente du tour en cours, sinon au devis ouvert le plus récent du sujet ; publication = part non
  rattachée ; fin de tour = attente levée, clôtures (vidéo unique/retouche ; série complète ; 48 h d'inactivité).
  Routes : coût et estimation dans `GET /videos`, `GET /videos/{id}` ; `GET /videos/costs` (total du mois du compte).

- **speech_preferences** — **la voix off par défaut d'un compte** (F-215 / SF-215-01, migration `170`).
  `user_id (PK)`, `voice (≤ 32, liste blanche du fournisseur)`, `instructions (≤ 1 000, consignes de ton,
  null = D2)`, `updated_at`. Absente = `onyx` + consignes de formateur (D2). Lue par l'outil `voix_off`
  (appel > préférence > D2) ; routes `GET /speech/voices`, `PUT|DELETE /speech/preference` sous le
  `user_id` du jeton. Aucun audio n'est stocké côté gateway (mp3 et `.mots.json` déposés sur le poste).
  Purge : `AccountService`.

- **session_bilans** — **le bilan d'une session, gardé comme artefact** (F-155 / SF-155-04,
  migration `132`). Un bilan qui n'existe que dans une réponse HTTP est un bilan qu'on ne relit
  jamais et qu'on ne peut pas **comparer** — or comparer est tout l'intérêt (« le cache est remonté
  depuis la semaine dernière »).
  - `session_bilans` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `workspace_id (uuid, NOT NULL)`,
    `workspace_name (varchar 255)`, `from_at`/`to_at (timestamptz, NOT NULL)`,
    `origin (varchar 16 : AUTOMATIQUE | MANUEL)`, `turns (int)`, `cost_eur (numeric(12,2))`,
    `cache_share (int)`, `suggestion_count (int)`, `discarded_count (int)`,
    `ledger_json`/`suggestions_json (varchar 1000000)`, `created_at (timestamptz, NOT NULL)`.
    Index `(user_id, created_at)`.
  - **Deux colonnes JSON, cinq colonnes de tête.** Le relevé et les suggestions sont des
    **photographies** d'un instant, pas des données à interroger. Les cinq chiffres que la liste
    **trie et compare** sont en colonnes — tout mettre en JSON obligerait à désérialiser la base
    entière pour afficher une liste.
  - **`varchar(1000000)`, pas `text`** : convention du projet (voir `resolution_memory`) — sinon H2
    rend un CLOB et la validation de schéma refuse de démarrer.
  - **Le nom du projet est figé** au moment du bilan : renommer un projet ne doit pas rendre un
    ancien bilan illisible, et le projet peut disparaître.
  - **Administrateur seulement**, par la **définition unique** (`AdminService.assertAdmin`, qui
    accepte aussi le super-admin par e-mail). Un non-admin reçoit **403**, jamais une liste vide.
  - **Isolation** : toute lecture filtre `user_id` ; un bilan n'est jamais lu par son seul
    identifiant. **Aucune clé étrangère** ; purge explicite à la suppression du compte.

- **usage_turns** — journal de consommation **par tour** (F-61 / SF-61-01, migration `068` ;
  **coût réel** F-133 / SF-133-01, migration `118`).
  **Append-only** : une ligne par tour facturé, jamais modifiée, effacée seulement avec le compte.
  - `usage_turns` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `workspace_id (uuid, nullable)`,
    `host_id (uuid, nullable)`, `input_tokens (bigint, défaut 0)`, `output_tokens (bigint, défaut 0)`,
    `cache_read_tokens (bigint, défaut 0)`, `cache_write_tokens (bigint, défaut 0)`, `cache_write_short_tokens (bigint, null : part écrite pour 5 min, F-315)`,
    `provider_cost_usd (numeric(12,6), nullable)`, `cost_source (varchar(16), nullable)`,
    `model (varchar(64), nullable)`, `pricing_version (varchar(32), nullable)`,
    `pricing_fallback (boolean, défaut false)`, `web_search_requests (bigint, défaut 0)`,
    `sandbox_seconds (bigint, défaut 0)`, `occurred_at (timestamptz)`.
    F-244 / SF-244-01 (migration `244-usage-turns-origin`) : `origin (varchar(8), défaut 'GATEWAY')` — `GATEWAY` ou
    `JARVIS` — et `jarvis_part (varchar(16), nullable)` — `FAST`, `VOICE`, `STT_STREAM`, `STT_UTTERANCE`, `DICTATION`,
    `OPUS`, `MAIL`, `AGENDA` (vocabulaire fermé, enums Java). Index `(user_id, origin, occurred_at)`. Une ligne
    `JARVIS` n'entre **pas** dans `usage_counters` (SF-244-02) ; la consommation par client lue à côté du quota ne
    compte que `GATEWAY` et montre « dont Jarvis » à part ; la dépense réelle par client la garde, ventilée.
    Index `(user_id, occurred_at)`.
  - **Ventilation, pas addition** : `input_tokens` porte le volume d'entrée **traité**, cache
    compris, comme depuis F-61 ; les deux colonnes de cache le **détaillent**. Les y ajouter ferait
    compter deux fois, et le rapport d'usage (F-16) comme la consommation par client (F-61)
    mentiraient du jour au lendemain.
  - **Le coût est nullable** : les lignes antérieures à la migration `118` n'en ont pas et ne
    peuvent pas en avoir — ni le cache, ni le modèle n'étaient conservés. Elles ne sont **pas**
    rétro-calculées : inventer un cache plausible produirait des montants crédibles et faux, ce qui
    est pire que des montants absents. Un trou se voit, une approximation non.
  - **Les deux dépenses hors tokens** (F-133 / SF-133-08, migration `119`) : la **recherche web**
    (10 $ les mille) n'était comptée nulle part, et le **temps de session** (0,08 $/heure) était
    compté depuis F-30 sans jamais être tarifé. Les compteurs vivent à côté du montant pour qu'un
    coût élevé puisse être **expliqué** et pas seulement constaté. Quand le fournisseur rapporte
    lui-même son coût, il les comprend déjà : ils ne sont alors **pas** rajoutés au montant.
  - **Toujours aucun texte libre** : `model` est un identifiant de modèle (`claude-opus-5`) borné à
    64 caractères, `pricing_version` une date de relevé, `cost_source` un **énuméré**
    (`CALCULATED` / `PROVIDER`). La garantie — aucun contenu utilisateur dans le journal — est
    tenue par la structure, et le test qui la vérifie exige que tout champ texte soit nommément
    autorisé **et** borné.
  - **Pourquoi elle existe** : `workspaces.agent_input_tokens` (migration `040`) est un **repère de
    delta remis à zéro à chaque ouverture de session** (`markSessionOpened`) — l'agréger ferait
    **rétrécir** les totaux, et un consultant verrait la consommation d'un client baisser toute
    seule. `usage_counters` est monotone mais son grain est (utilisateur × mois) : aucune dimension
    projet ni poste. Le relevé de tour existait déjà dans `atelier_messages.terminal_json`, mais en
    **JSON d'affichage**, aux côtés de la transcription — facturer en traversant des contenus est
    exclu.
  - **Aucune colonne de texte**, volontairement : des identifiants, deux volumes, un horodatage.
    Les écrans de F-61 montrent des volumes et des coûts, **jamais** des contenus, et cette garantie
    est tenue par la **structure** de la table plutôt que par la prudence des requêtes.
  - **Aucune clé étrangère** vers `workspaces` ni `runner_hosts` : une pièce de refacturation ne
    disparaît pas parce qu'on a rangé un projet. `host_id` est un **instantané** du poste au moment
    du tour — déplacer un projet demain ne déplace pas une dépense déjà refacturée.
  - Alimente `GET /usage/by-client` (F-61 / SF-61-02). La console d'administration
    (`GET /admin/usage`, SF-61-03) ne la lit **pas** : elle agrège `usage_counters`, qui ignore les
    projets — une vue admin bâtie sur ce journal donnerait à l'administrateur la carte des missions
    de ses utilisateurs.
- **host_seat_months** — le **mois-poste** (F-65 / SF-65-01, migration `070`). Une ligne = « ce
  poste a été facturable pendant cette période, à partir de `billable_from` ».
  - `host_seat_months` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `host_id (uuid, NOT NULL)`,
    `space (varchar 16, NOT NULL, défaut FORGE — F-107 / SF-107-05, migration 095)`,
    `period_start (date, NOT NULL)`, `billable_from (date, NOT NULL)`, `created_at (timestamptz)`.
    **Unicité `(host_id, space, period_start)`** (le supplément est par espace ; `(host_id, period_start)`
    avant la migration 095), index `(user_id, period_start)`.
  - **Pourquoi elle existe** : l'état de mission de F-60 (`runner_hosts.mission_status`) dit quels
    postes sont facturables **maintenant** — tous sauf les clôturés. Il ne dit pas ce qui a été vrai
    **pendant le mois**, et c'est exactement ce dont la facturation au poste a besoin : un poste
    clôturé le 12 a engagé le mois, un poste rouvert le 20 après clôture ne doit pas être compté
    deux fois. L'unicité `(host_id, period_start)` **est** la règle « un mois-poste se paie une
    fois » : la réouverture retrouve la ligne et la laisse intacte — ni piège à utilisateur (pas de
    double facturation), ni faille (pas de compteur remis à zéro par un aller-retour).
  - **L'absence de ligne est signifiante** : un poste facturable aujourd'hui sans ligne sur la
    période l'est depuis le premier jour du mois — ou depuis sa création, si elle est plus tardive.
    C'est ce qui dispense F-65 de toute écriture périodique : **aucun job mensuel ne peut manquer,
    puisqu'aucun n'existe**. Deux écritures seulement, aux frontières de facturabilité (clôture,
    réouverture).
  - **Aucune clé étrangère** vers `runner_hosts` : même choix que `usage_turns`. La purge est
    explicite — suppression du poste (`deleteByHostId`), suppression du compte (`deleteByUserId`).
  - Alimente `GET /billing/seats` et la part de quota apportée par les postes supplémentaires
    (`EntitlementService.resolveEffectiveMonthlyTokenQuota`). **Aucun montant n'est stocké ici** :
    les jetons se recalculent à partir de la configuration `app.seat` (défauts inertes).
- **host_spaces** — les **espaces d'un client** (F-106 / SF-106-01, migration `091`). Une ligne =
  « ce poste est activé dans cet espace depuis `activated_at` », `space ∈ {FORGE, VIGIE}`.
  - `host_spaces` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `host_id (uuid, NOT NULL)`,
    `space (varchar 16, NOT NULL)`, `activated_at (timestamptz, NOT NULL)`. **Unicité
    `(host_id, space)`**, index `(user_id, space)`.
  - **Un poste, deux regards** : le poste reste une seule entité (machine, runner, appairage,
    mission). Activer dans un espace n'appaire rien ; retirer d'un espace ne supprime rien ailleurs ;
    le dernier espace ne se retire pas. La migration active **tous les postes existants dans la
    Forge**, aucun dans la Vigie. Un poste **sans ligne** est lu comme activé dans la Forge
    (déploiement progressif).
  - Filtre `GET /runner-hosts/overview?space=` ; les API de la Vigie (Radar) exigent le poste activé
    dans la Vigie (409 `host_not_in_space`), sauf export et purge.
  - **Le runner est commun aux deux espaces** (F-107 / SF-107-07) : postes, appairage, statut,
    coupe-circuit, `GET /teams/access` et terminal Teams s'ouvrent avec le droit Forge **ou** Vigie
    (`AtelierAccessService.requireRunnerAccess` / `requireTerminalAccess`) ; l'espace visé
    (`?space=`, création, activation) exige son propre droit ; projets, terminaux de projet, terminal
    du poste, carte et gouvernance restent Forge. `GET /workspaces?space=VIGIE` rend les seuls
    terminaux Teams.
  - **Aucune clé étrangère** : purge explicite à la suppression du poste (événement `DELETED`) et du
    compte.
- **host_mail_addresses** — l'**adresse de réception d'un client** (F-110 / SF-110-01, migration `100`).
  Une ligne au plus par poste : là où l'utilisateur reçoit, pour ce client, les courriels qu'il s'envoie.
  - `host_mail_addresses` : `id (uuid)`, `user_id (uuid, NOT NULL, FK users ON DELETE CASCADE)`,
    `host_id (uuid, NOT NULL, FK runner_hosts ON DELETE CASCADE)`, `address (varchar 254, NOT NULL)`,
    `verified_at (timestamptz)`, `code_hash (varchar 64)`, `code_expires_at`, `code_sent_at`,
    `code_attempts (int, NOT NULL, 0)`, `created_at`, `updated_at`. **Unicité `(host_id)`**, index
    `(user_id, host_id)`.
  - **Vérifiée ou inutilisée** : un code à 6 chiffres (empreinte SHA-256 seule, 15 min, 5 essais, une minute
    entre deux envois) prouve l'adresse ; changer d'adresse la repasse non vérifiée.
    `HostMailAddressService.resolveRecipient` rend l'adresse vérifiée du poste, sinon l'adresse du compte
    (`verifiedForClient=false`, à dire) — jamais une adresse en attente, jamais une adresse fournie par un
    appelant. API `/runner-hosts/{hostId}/mail-address` (garde runner : Forge ou Vigie).
  - **Clés étrangères en cascade** (choix assumé, contrairement à `host_spaces`) : l'adresse tombe avec le
    poste et avec le compte sans purge à écrire ailleurs.
- **client_emails** — les **courriels que l'utilisateur s'envoie** : file d'envoi **et** journal (F-110 /
  SF-110-02, migration `102`).
  - `client_emails` : `id`, `user_id (FK users ON DELETE CASCADE)`, `host_id (FK runner_hosts ON DELETE
    CASCADE)`, `workspace_id` (terminal d'origine, nullable), `kind (AGENT | MORNING_SUMMARY)`, `client_name`,
    `recipient`, `recipient_verified`, `subject (200)`, `size_bytes`, `attachment_count`, `body_text`,
    `body_html` (`text` ; `varchar(1000000)` en H2), `status (PENDING | SENDING | SENT | FAILED)`, `attempts`,
    `next_attempt_at`, `leased_until`, `failure_reason`, `sent_at`, `created_at`, `updated_at`. Index
    `(user_id, kind, created_at)` (limite quotidienne), `(status, next_attempt_at)` (travailleur),
    `(user_id, host_id)`.
  - **Destinataire jamais fourni par le modèle** : l'outil `email_me` (`ClientMailTool`, donné dans
    `AtelierChatService.buildTools` à tout terminal de poste avec Forge ou Vigie) n'a aucun champ destinataire ;
    `resolveRecipient` (SF-110-01) le fixe à la mise en file. Refus des secrets manifestes, 50 courriels `AGENT`
    par compte sur 24 h glissantes, Markdown rendu par commonmark (HTML brut échappé, liens assainis).
  - **Envoi asynchrone** : `ClientMailWorker` → `ClientMailOutbox.runOnce()` prend chaque ligne sous bail (mise
    à jour conditionnelle, 2 min), envoie par `EmailService.sendClientMail` (`multipart/alternative`, nom
    affiché « claude-gateway pour <client> », délais SMTP bornés F-77). Refus définitif → `FAILED` ; échec
    passager → reprise 1/5/15/60 min, `FAILED` au 5ᵉ. **Corps effacés à l'état final** : la ligne reste le
    journal. `GET /client-emails/{id}` rend l'état (jamais le corps) ; le terminal le relit (bloc « Courriel
    envoyé », champ `email` du bloc de transcription, événement SSE `email`).
  - **Pièces jointes** (SF-110-03, sans migration) : `attachments` de `email_me` — fichier du poste lu par le
    runner en binaire par tranches (outil runner `read_file_bytes`, 10 Mo au plus, tracé dans `runner_audit`),
    page F-109 du même poste (HTML joint + lien privé `/pages/{id}` dans le corps, ou `link_only`), export
    Markdown du Radar. **10 Mo au total** (pièces + corps), au-delà refus et consigne de proposer un lien ;
    conteneurs de secrets refusés par leur nom, pièces texte passées à `ClientMailSecrets`. Les octets vivent
    dans le stockage objet (`WorkspaceStorage`) sous `client-emails/{userId}/{emailId}/{nn}/{nom encodé}`,
    écrits dans la transaction de la mise en file, relus par le travailleur (`multipart/mixed`), **effacés à
    l'état final** (pièce manquante → `FAILED` sans reprise) et à la suppression du compte.
- **user_api_keys** — clé API personnelle BYOK chiffrée au repos (F-03, migration `030`, OQ-06 : AWS KMS
  envelope encryption). **Une seule clé par utilisateur** (`user_id` unique). **Aucune clé en clair** : seuls
  le blob chiffré et les 4 derniers caractères sont persistés.
  - `user_api_keys` : `id (uuid)`, `user_id (uuid, unique)`, `provider (ANTHROPIC)`, `encrypted_data_key`,
    `cipher_iv`, `ciphertext` (base64 chiffré), `key_last4`, `active (bascule Hosted/BYOK)`, `validated_at`,
    `created_at`, `updated_at`. Index `user_id`.
  - Le chiffrement est confiné à `fr.claudegateway.byok` (`ByokKeyCipher` : `KmsEnvelopeCipher` en cluster,
    impl locale dev/tests, impl dormante si non configuré → 503). `ChatService` déchiffre la clé active à la
    volée pour l'appel fournisseur (jamais persistée ni journalisée), sinon utilise la clé plateforme (Hosted).
    La clé est passée à `AIProvider` en paramètre neutre (Provider Independence).
- **user_git_credentials** — jeton d'accès GitHub de l'utilisateur, chiffré au repos (F-31 / SF-31-01,
  migration `042`). **Table dédiée**, et non extension de `user_api_keys` : le **chiffrement** de F-03 est
  réutilisé (`ByokKeyCipher`), pas le stockage — toucher à l'unicité vivante de la table qui porte la clé
  Claude serait un risque sans contrepartie. **Un seul jeton par utilisateur** (`user_id` unique).
  **Aucun jeton en clair** : seuls le blob chiffré, les 4 derniers caractères et le compte GitHub sont persistés.
  - `user_git_credentials` : `id (uuid)`, `user_id (uuid, unique)`, `github_login (varchar 100 ; public)`,
    `encrypted_data_key`, `cipher_iv`, `ciphertext` (base64 chiffré), `token_last4`, `created_at`,
    `updated_at`. Index `user_id`.
  - Endpoints **`GET/POST/DELETE /user/git-token`** (authentifiés, `user_id` du `SecurityContext` uniquement).
    Le jeton est **vérifié auprès de GitHub avant toute écriture** (`GitHubClient` → `GET /user` ; seul point
    du code couplé à GitHub) : 401/403 → `400 invalid_git_token`, 5xx/réseau → `503 github_unavailable` —
    une panne n'efface jamais un jeton valide. Jamais journalisé, jamais renvoyé. Inclus dans la
    suppression RGPD du compte (F-11). Il ne sera **jamais** injecté dans le sandbox : le proxy git du
    fournisseur l'ajoute après la sortie du conteneur (ADR-015).
- **workspaces — source du projet** (F-31 / SF-31-02, migration `043`). Le workspace d'Atelier gagne
  une **source** : `ARCHIVE` (archive `.zip` téléversée, comportement historique) ou `GIT` (dépôt monté
  par le fournisseur). **Aucune table nouvelle** : colonnes ajoutées à `workspaces`, toutes nullables ou
  à valeur par défaut — aucune donnée existante cassée.
  - Colonnes : `source (varchar 16, défaut ARCHIVE, non nul)`, `git_repo_url (varchar 500 ; URL publique)`,
    `git_owner (varchar 100)`, `git_repo (varchar 100)`, `git_branch (varchar 255 ; branche montée, et
    branche de base interdite au push)`. **Aucun secret** : le jeton vit chiffré dans
    `user_git_credentials`, déchiffré à la volée au seul moment du montage de session.
  - Un projet `GIT` **ne copie aucun fichier** dans le stockage objet : le dépôt est cloné dans la
    sandbox (`resources: [{type: "github_repository", …}]`), ce qui supprime le plafond
    `maxSessionFiles` (300) sur ces projets. Le stockage objet ne reçoit que les fichiers **réécrits**
    par la session.
  - **Explorateur** (SF-31-03) : arborescence = union de la branche (API GitHub, sans coût de sandbox)
    et des fichiers réécrits ; la version locale prime à la lecture. **Lecture seule** sur un projet
    `GIT` (`409 git_workspace_read_only`) et mode « Assistant » écarté (`409 git_workspace_terminal_only`) :
    écrire dans le stockage pendant que l'agent travaille sur le clone créerait deux vérités divergentes.
  - **Publication** (SF-31-04) : `POST /workspaces/{id}/git/push` fait pousser une **branche dédiée**
    par l'agent via le proxy git, puis **constate** l'existence de la branche auprès de GitHub avant
    d'annoncer un succès. Jamais sur la branche de base ; jamais de session ouverte pour l'occasion
    (`409 no_active_session`).
  - **Pull request** (SF-31-05) : `POST /workspaces/{id}/git/pull-request` fait appeler l'outil
    `create_pull_request` du **serveur MCP GitHub** par l'agent, puis **constate** l'existence de la
    pull request ouverte auprès de GitHub (`GET /repos/{owner}/{repo}/pulls?head={owner}:{branche}`)
    avant d'annoncer une URL. Même règles qu'au push : branche dédiée obligatoire, session existante
    obligatoire, échec = `200 created:false` + compte rendu.
- **user_git_credentials — vault de credentials MCP** (F-31 / SF-31-05, migration `045`). Deux
  colonnes ajoutées, **nullables** et **sans aucun secret** : `mcp_vault_id (varchar 64)` et
  `mcp_credential_id (varchar 64)` — des identifiants opaques rendus par le fournisseur
  (`vlt_…`, `vcrd_…`). Le PAT reste chiffré dans les colonnes existantes ; sa copie déposée dans le
  vault est **write-only** côté fournisseur (jamais relue, jamais renvoyée) et **n'entre jamais dans
  le conteneur** (proxy MCP, même garantie que le proxy git).
  - **Un vault par utilisateur** : le fournisseur n'accepte qu'une credential par `mcp_server_url` et
    par vault — un vault partagé ne pourrait porter qu'un seul PAT — et mélanger les jetons violerait
    l'isolation `user_id`.
  - **Créé paresseusement**, à la première session sur un dépôt Git ; **détruit à la révocation** du
    jeton (remplacement ou retrait), par événement applicatif consommé après commit. Un jeton révoqué
    chez nous mais toujours utilisable chez le fournisseur serait une révocation de façade.
  - Le vault s'attache **à la création de session** (`vault_ids`) : le fournisseur refuse de l'ajouter
    ensuite. Une session ouverte avant SF-31-05 n'a donc pas l'outil ; « Réinitialiser la sandbox »
    en rouvre une équipée.
- **workspaces — validation avant exécution** (F-33 / SF-33-01, migration `044` ; **défaut inversé
  par F-73 / SF-73-02, migration `073`**). Colonne
  `agent_ask_before_bash (boolean, non nul, défaut **true**)` : quand elle est posée, la session
  d'agent est ouverte avec `permission_policy: always_ask` sur le **seul outil `bash`** (surcharge
  d'outils session-locale, `agent_with_overrides.tools` — l'agent plateforme n'est jamais modifié).
  **Aucune table nouvelle**, et la migration `073` ne fait **aucun `UPDATE`** : seul le défaut de
  colonne change, les projets existants gardent le réglage qu'ils portent. Le défaut est posé aussi
  sur l'**entité** (`@Builder.Default`), pour que tout chemin de création l'hérite (ADR-019).
  - La politique est fixée à l'**ouverture** de session : `PUT /workspaces/{id}/agent/confirmation`
    répond `appliesToCurrentSession: false` quand une sandbox tourne déjà, plutôt que d'annoncer une
    protection qui n'est pas en vigueur. La réinitialisation (F-30 SF-30-06) l'applique.
  - **La demande en attente n'est jamais persistée** (SF-33-02) : elle ne vaut que le temps du run.
    Elle est relayée dans le flux SSE (`confirm_request`), tranchée par
    `POST /workspaces/{id}/agent/confirm` (`allow` / `deny` + motif relayé à l'agent), et le
    rendez-vous passe par la session chez le fournisseur — donc sans état partagé entre répliques.
    Sans réponse dans `app.atelier.agent.confirm-timeout` (défaut `PT2M`), la commande est **refusée**.
  - ⚠️ Une session en attente de confirmation émet `session.status_idle` : seul un `idle`
    **non `requires_action`** termine un run, sous peine de clore le tour sans exécuter la commande.
- **teams_uia_hotkeys — raccourci clavier Teams d'un poste** (F-283 / SF-283-04, migration `283-04`). Une ligne par poste ayant réglé son raccourci (`host_id` clé, `user_id`, `enabled` défaut faux, `combo` ex. `Ctrl+Alt+T`, `workspace_id` du sujet visé, `updated_at`). Aucune ligne = désactivé. Lue par la carte du poste (JWT, `user_id`) et par le runner (`GET|POST /api/runner/teams-uia/hotkey`, jeton du poste : compte et poste tirés du jeton). Un appui fait la collecte SF-283-03 et l'envoie au sujet (`AtelierMcpTurnLauncher`). F-285 / SF-285-03 (migration `285-03`) : `send_without_confirm` (défaut faux) — éteint, l'appui dépose une collecte `PENDING` à valider (bulle du poste, carte du sujet, push `TEAMS_AWAITING_VALIDATION`) ; allumé, il envoie directement.
- **teams_uia_sent_messages — messages Teams déjà envoyés à un sujet** (F-283 / SF-283-03, migration `283-03`). Une ligne par message de la conversation Teams ouverte inséré dans un sujet par le bouton « Teams » : `user_id`, `workspace_id`, `conversation_key` (titre normalisé), `message_id` (identifiant UI Automation), `sent_at`. Unicité (`workspace_id`, `conversation_key`, `message_id`). Sert à n'insérer que les messages **nouveaux** ; toute lecture filtre `user_id` + `workspace_id`. Purge quotidienne au-delà de 90 jours. Aucun texte de message n'est conservé.
- **teams_uia_collections — lectures Teams montrées puis envoyées** (F-285 / SF-285-01, migration `285-01`). Une ligne par lecture de la conversation Teams ouverte : `user_id`, `workspace_id`, `conversation_key`, `title`, `origin` (`SUJET` | `RACCOURCI`), `status` (`PREVIEW` | `PENDING` | `SENT` | `CANCELLED`), `include_all`, `new_count`, `total_count`, `messages_json` (messages visibles, chacun marqué nouveau ou non), `block` (texte envoyé à l'agent, format F-283), `deposits_json` (captures), `image_notice`, `created_at`, `sent_at`. Les messages ne sont retenus dans `teams_uia_sent_messages` qu'au passage `SENT` (l'envoi du message du sujet). Rendue en **carte** dans le fil via `atelier_messages.teams_collection_id`. Toute lecture filtre `user_id` + `workspace_id`. Purge quotidienne des collectes non envoyées de plus de 7 jours. Depuis F-285, `teams_uia_sent_messages` porte aussi l'index (`user_id`, `conversation_key`, `sent_at`) : le sujet où une conversation est partie en dernier (garde-fou « mauvais sujet »). **Note** : ces collectes conservent le texte des messages Teams envoyés (comme `atelier_messages`).
- **teams_routing_proposals — ventilation de Teams vers les sujets** (F-300 / SF-300-01, migration `300-01`). Une ligne par conversation d'un relevé des non lues (F-299) fait dans le terminal du poste : `user_id`, `host_id`, `central_workspace_id`, `collection_id`, `position`, `conversation_key`, `conversation_label`, `message_count`, `proposed_workspace_id` (nul = à ranger), `source` (`MEMOIRE` | `TICKETS` | `AGENT` | `AUCUNE`), `evidence` (indice en clair), puis `decision` (`VALIDE` | `CORRIGE` | `A_RANGER` | `DIRECTE`), `final_workspace_id`, `deposited_collection_id`, `created_at`, `decided_at`. Mémoire des correspondances (la dernière décision l'emporte sur `teams_uia_sent_messages`) et mesure du taux de bonnes propositions (`docs/ops/F-300-mesure-ventilation.md`). Toute lecture filtre `user_id`. Aucun texte de message n'est conservé.
- **teams_routing_settings — mode de ventilation de Teams d'un poste** (F-300 / SF-300-02, migration `300-02`). Une ligne par poste ayant réglé la ventilation : `host_id` clé, `user_id`, `direct` (défaut faux : chaque ventilation est validée par le PO ; vrai : déposée sans écran, décision `DIRECTE`), `auto_process` (défaut faux : enchaîner le traitement par sujet, SF-300-04), `updated_at`. Aucune ligne = les deux à faux. Toute lecture filtre `user_id`. Une décision dépose une `teams_uia_collections` `PENDING` dans le sujet retenu (comme une capture 💬 du sujet) ; `teams_routing_proposals.deposited_collection_id` la référence.
- **decision_notes — décisions relevées dans les échanges** (F-311 / SF-311-01, migration `311-01`). Une ligne par décision, correction, responsable ou échéance : `user_id`, `host_id`, `source_workspace_id` (où c'est dit) et `target_workspace_id` (le sujet concerné) en clés étrangères `workspaces` avec cascade, `message_id` + `position` uniques (rejouer n'ajoute rien), `kind`, `body`, `old_value`, `quote` (la preuve), `said_by`, `doubtful`, `status` (`A_ECRIRE` | `ECRITE` | `DEJA_NOTEE` | `NON_ECRITE`), `reason`, `stale_deliverables`, `attempts`, `lease_until`, `said_at`, `created_at`, `settled_at`. Pas d'expiration tant qu'elle attend. Travail `DECISION_DETECT` dans `async_jobs`. Toute lecture filtre `user_id` ; purge du compte par `DecisionNotesPurger`.
- **meeting_briefs — fiches réunion** (F-306 / SF-306-01, migration `306-01`). Une ligne par fiche produite (dernier bloc ```fiche-reunion non vide d'une réponse d'agent, sujet sur poste seulement) : `user_id`, `workspace_id` (clé étrangère `workspaces`, cascade), `message_id` (sans clé étrangère), `content` (6 000 caractères au plus, coupe dite), `produced_at`. La plus récente d'un sujet fait foi ; index `(user_id, workspace_id, produced_at)`. Écrite par `MeetingBriefCapture` après le tour, best-effort. Toute lecture filtre `user_id` ; purge du compte par `ReunionAccountPurger`.
- **atelier_messages — suite indiquée** (F-282 / SF-282-04, migration `282-04`). Colonne `continuation` (booléen, **nullable** ; `NULL` = non marqué, toutes les lignes d'avant) : l'utilisateur a marqué ce message ou cette précision « suite de la réponse précédente » (bouton « ↪ Suite »). Donnée d'**affichage** (mention « ↪ suite » au rechargement) ; la note envoyée au modèle ne dépend que de la requête. Aucune nouvelle lecture : isolation `user_id` inchangée.
- **atelier_messages — ruban envoyé** (F-276 / SF-276-02, migration `276-02`). Colonne `sent_ribbon` (texte JSON, **nullable**), sur le message assistant d'un tour : les messages que le tour a **envoyés** au fournisseur (consigne augmentée, consignes d'effort, étapes avec raisonnement signé et résultats entiers, précisions, dernière réponse réelle). Le rejeu des tours de la fenêtre tracée la renvoie **à l'octet près**, ce qui rend l'historique append-only : le fournisseur n'écarte plus le raisonnement des tours passés. Sans elle, le rejeu reste celui de `tool_trace`.
  - **Hors entité** : lue et écrite par `JdbcSentRibbonStore`, filtrée par `user_id`, et jamais chargée avec le fil.
  - **Bornée** : un ruban de plus de 4 Mo n'est pas rangé.
  - **Purgée** à la compaction, avant la frontière.
  - **Coupe-circuit** `APP_ATELIER_REPLAY_SENT_RIBBON=false`.
- **atelier_messages — mémoire de la trajectoire d'outils** (F-39 / SF-39-03, migration `050`).
  Colonne `tool_trace` (texte, **nullable**) : pour chaque itération du tour, le commentaire de
  l'agent, ses appels d'outils avec leurs arguments et leurs résultats. **Aucune table nouvelle** —
  donnée de **REJEU**, lue en bloc avec l'historique et jamais requêtée, exactement comme
  `terminal_json` (`041`) est la donnée d'**AFFICHAGE**. Elle hérite ainsi de l'isolation `user_id`
  de la table.
  - **Bornée en trois endroits** : résultat d'outil conservé à 4 000 caractères (**la fin**, où se
    trouve le code de sortie), trajectoire d'un tour à 40 000 caractères (étapes les plus anciennes
    abandonnées), rejeu limité aux **5 derniers tours** — au-delà, les tours sont rejoués en texte
    seul, comme avant F-39.
  - **`tool_use` et `tool_result` sont rejoués appariés** : le fournisseur refuse un appel orphelin.
    Une itération sans résultat exploitable est simplement omise.
  - `null` (tour sans outil, ou message antérieur à SF-39-03) ⇒ rejeu en texte seul : non-régression
    complète. Une valeur illisible retombe sur le même comportement, jamais une exception.
- **workspaces — frontière de rejeu du fil** (F-39 / SF-39-04, migration `051`). Colonne
  `chat_thread_started_at` (horodatage, **nullable**) : « repartir à neuf » **ne supprime aucun
  message**, il déplace une frontière — `GET /workspaces/{id}/chat` continue de renvoyer toute la
  conversation, seul l'historique **rejoué au fournisseur** démarre après la frontière. C'est ce qui
  rend le geste réversible. `null` = tout l'historique est rejoué, soit le comportement d'avant F-39
  pour tous les projets existants. Deux routes s'y adossent, toutes deux passant par `requireOwned` :
  `GET .../chat/resume` (état de reprise, `prompt = NONE|IDLE`, seuil d'inactivité **14 jours**,
  constante) et `POST .../chat/restart`.
- **workspaces — résumé de compaction du fil** (F-117 / SF-117-01, migration `107`). Colonne
  `chat_thread_summary` (texte, **nullable**) : quand le **texte rejoué** dépasse un seuil de sécurité
  **sous** la fenêtre du modèle (`app.atelier.compaction.trigger-tokens`, défaut 120 000, heuristique
  caractères/token), `AtelierCompactionService` **résume les tours anciens** (un appel modèle dédié,
  borné, sans outils, via `AiAgentProvider`, isolé `user_id`+`host_id`), garde les tours récents
  entiers, et **injecte ce résumé en tête** de ce qui repart au fournisseur — préfixe stable, donc
  cache de prompt préservé. La compaction **réutilise la frontière `chat_thread_started_at`** (posée
  automatiquement au premier tour récent gardé) : l'affichage garde tout, seul le rejeu est réduit.
  `null` = aucun résumé (comportement d'avant F-117) ; un « nouveau départ » l'efface. Le repli
  réactif (F-117 / SF-117-02) force une compaction et relance une fois quand le fournisseur refuse
  le contexte (400 « prompt too long », traduit en `AgentPromptTooLongException`), au lieu de tuer le
  tour. Consommation agrégée aux compteurs du tour (décompte d'usage existant).
- **workspaces — mode et plan du fil** (F-121 / SF-121-10, migration `129`). Deux colonnes
  **nullables**, à côté de `chat_thread_summary` : `chat_thread_mode` (varchar 16 ; `ANSWER_PLAN`/`ACT`,
  `null` = `ACT`, défaut) restaure le **sélecteur de mode** à l'ouverture du projet ; `chat_thread_plan`
  (texte ; JSON des étapes `title`/`status`) porte le **dernier plan encore actif** posé par `set_plan`
  **ou** `exit_plan_mode` (ExitPlanMode maison, déclaré en Réponse/Plan). Le plan est **réinjecté au
  tour suivant dans la CONSIGNE** (jamais la consigne système → cache de prompt préservé, patron
  F-137/F-148) et **rendu à l'écran** ; un plan **entièrement terminé** n'est pas reporté. `null` =
  aucun plan/mode (comportement d'avant SF-121-10) ; un « nouveau départ » (SF-39-04) efface les deux.
- **workspaces — marqueur de repli d'affichage du nouveau départ** (F-117 / SF-117-05, migration
  `122`). Colonne `chat_history_folded_at` (horodatage, **nullable**) : un « nouveau départ » et la
  compaction automatique posent la **même** frontière `chat_thread_started_at`, qui ne peut donc pas,
  seule, distinguer le geste humain (dont l'ancien fil se **replie** à l'écran derrière « Voir
  l'historique », SF-117-06) de la compaction **silencieuse** (tout gardé affiché). Ce marqueur est
  posé **uniquement** par le restart manuel (`AtelierThreadService.restart`), **jamais** par la
  compaction — **point fixe** : une compaction survenant après un nouveau départ déplace
  `chat_thread_started_at` sans étendre le repli. L'état de reprise expose `foldedTurns` = nombre de
  messages créés avant le marqueur (comptage isolé `user_id`), `0` sans nouveau départ. `null` =
  aucun repli (comportement d'avant SF-117-05). **Non destructif** : pur affichage, rien n'est supprimé.
  Persistance best-effort via `AtelierThreadStateStore` (isolation `findByIdAndUserId`), défaut `NONE`.
  **Aucune table nouvelle** : colonnes ajoutées à `workspaces`.
- **Outillage de la boucle maison — aucune persistance** (F-39 / SF-39-05 et SF-39-06). La panoplie
  déclarée au modèle suit la **capacité de la cible** : en `RUNNER`, `read_file` / `write_file` /
  `edit_file` / `bash` (`list_files` et `search_files` retirés — `ls`, `find` et `grep -n` font
  mieux, et 95 % de l'usage réel mesuré est déjà du `bash`) ; en `SANDBOX`, la panoplie historique
  plus `edit_file`, car il n'y a pas de `bash` là-bas. La **déclaration** est retirée, pas la
  capacité : un `list_files` reçu malgré tout reste relayé. `read_file` rend des lignes **numérotées
  et paginées** (`offset`, `limit` ≤ 2 000) et `edit_file` remplace un passage **exact** — les deux
  calculés **côté gateway** à partir des primitives runner existantes, donc **sans évolution du
  protocole**. Une lecture **tronquée** fait refuser l'édition : réécrire un fragment détruirait la
  fin du fichier, en silence.
- **Transcription d'un tour de la boucle maison — aucune migration** (F-39 / SF-39-17). Le document
  d'affichage `terminal_json` (F-30 / SF-30-09) est désormais écrit **par les deux moteurs** : jusque-là
  seul le chemin **Managed Agents** le persistait, c'est-à-dire **pas celui qui exécute réellement**
  depuis F-38 — un rechargement ne rendait alors que la dernière ligne visible. **Aucune table, aucune
  colonne** : le format existe et l'isolation `user_id` vient de `atelier_messages`.
  - **Bornée à l'écriture** : 200 blocs par tour, 4 000 caractères par sortie, **la fin conservée** —
    c'est là que se trouvent le code de sortie et le message d'erreur ; garder le début mémoriserait la
    question sans la réponse. Même règle que la troncature de `tool_trace` (SF-39-03), et pour la même
    raison. Les blocs écartés sont **comptés et dits** à l'écran, jamais silencieusement perdus.
  - ⚠️ **Chaîne de délais, invariant d'exploitation** : `budget de tour (600 s) < flux SSE (900 s) ≤
    ingress (900 s)`. Un flux SSE reste **silencieux** entre deux événements (pendant un `npm install`,
    pendant que le modèle réfléchit) : un `proxy-read-timeout` plus court que le tour coupe la
    connexion alors que le travail continue côté serveur, et l'écran se fige **sans erreur**. Les
    annotations `nginx.ingress.kubernetes.io/proxy-read-timeout` et `proxy-send-timeout`
    (`k8s/base/ingress/ingress.yaml`) suivent `STREAM_TIMEOUT_MS` d'`AtelierChatController` : les
    changer **ensemble, ou pas du tout**. C'est la boucle qui doit rendre la main la première, en
    disant pourquoi.
  - **Journal serveur, sans contenu** : deux lignes `info` par tour (ouverture, fermeture avec la cause
    d'arrêt) — ni commande, ni sortie, ni chemin de fichier. Une ligne par itération noierait le journal.
- **Explorateur en panneau — aucune persistance** (F-39 / SF-39-18). L'explorateur de fichiers s'ouvre
  **dans** la vue Atelier via un **paramètre de requête**, jamais un segment de route : Angular détruit
  un composant quand la **route** change, et détruire `AtelierComponent` emportait le **flux SSE du tour
  en cours** — l'autorisation d'exécuter (F-33) partait alors dans un flux inexistant et la porte
  tranchait seule en **refus** au bout de `confirm-timeout`. La route dédiée `/atelier/:id/fichiers`
  **survit** (favoris, liens partagés), aucun terminal n'y étant monté. **Aucune table, aucune colonne,
  aucun changement serveur.**
- **atelier_messages — tour interrompu** (F-32 / SF-32-01). **Aucune migration** : la marque d'un tour
  arrêté par l'utilisateur vit dans le document d'affichage `terminal_json` déjà existant (F-30 /
  SF-30-09), sous un champ booléen **additif** `interrupted` — un tour antérieur, qui ne le porte pas,
  se relit exactement comme avant. Le tour interrompu **est persisté** (transcription partielle,
  sérialisée même si aucune commande n'a été lancée) et sa consommation **est décomptée** : il a
  réellement consommé du bac à sable. Écart assumé avec SF-30-09, qui ne persiste que les runs aboutis.
  L'interruption elle-même n'est **aucunement persistée** : `POST /workspaces/{id}/agent/interrupt`
  relaie `user.interrupt` à la session chez le fournisseur, qui s'arrête à une frontière sûre.
- **workspaces — coût facturé de la session** (F-36 / SF-36-02, migration `046`). Colonne
  `agent_list_cost (bigint, non nul, défaut 0)` : coût cumulé de la session en cours, en **unités
  mineures**, tel que le fournisseur le facture (tokens au tarif du modèle servi, recherches web,
  temps de bac à sable). Même rôle que `agent_input_tokens` / `agent_active_seconds` — le fournisseur
  rapporte un **cumul**, seul le **delta** est décompté, sinon la même dépense serait facturée à
  chaque tour. Remise à zéro à l'ouverture d'une session. **Aucune table nouvelle** ; à 0, le
  décompte retombe exactement sur celui d'avant F-36.
  - Le quota reste **libellé en tokens** : le coût est converti en équivalent tokens au tarif de
    référence (`app.atelier.agent.cost.cost-per-million-tokens`), multiplié par un **markup**
    configurable (`markup`, défaut **1,0 = neutre** — les allocations par plan portent déjà la marge).
  - Sans `list_cost` rapporté (ou illisible), **repli** sur le décompte des tokens bruts.
- **Plafond de dépense d'une session — aucune persistance** (F-36 / SF-36-01). Le budget
  (`budget.max_list_cost`) est calculé à l'**ouverture** — `min(quota restant converti, plafond par
  run)`, plancher configurable — et posé chez le fournisseur, qui l'applique en **verrou pré-requête**.
  Il n'est **ni stocké ni modifiable** : le fournisseur refuse d'ajouter un budget à une session déjà
  ouverte, donc une session ouverte avant F-36 n'en a pas (le quota post-run continue de s'y
  appliquer, et « Réinitialiser la sandbox » en rouvre une bornée). Un tour arrêté par ce plafond est
  marqué par un champ **additif** `budgetReached` dans le document `terminal_json` — même patron que
  `interrupted` (F-32) : le tour a eu lieu, il est décompté, et l'écran le dit.
- **Délégation à des sous-agents — aucune persistance** (F-35 / SF-35-01→03). **Aucune migration** :
  la délégation est un **réglage global** (`app.atelier.agent.subagents-enabled`, défaut **true**, et
  `max-subagents`, défaut **3**), pas une propriété de projet — rien à stocker par workspace. La
  capacité est celle du fournisseur (`agent_with_overrides.multiagent: {type: "coordinator", agents:
  [{type: "self"} …]}`) : la Gateway la **relaie** et n'ordonnance rien (Gateway-First).
  - **Bornée par le budget de session** (F-36) et non par un compteur propre : quand la session
    délègue, le plafond passe de `cost.max-run-cost` à `cost.max-run-cost-delegated`, **toujours**
    borné par le quota restant. Les sous-agents étant des **threads d'une même session**, un seul
    conteneur est facturé et le verrou pré-requête les borne tous à la fois.
  - **Relevé d'usage pris au niveau session** (`usage`, `stats.active_seconds`, `list_cost`) : il
    couvre déjà tous les fils. Ne jamais le passer au niveau d'un fil — ce serait sous-compter — ni
    additionner racine et fils — ce serait compter deux fois. Un test fige ce point.
  - **Provenance** : `thread_id` relayé dans le flux SSE (`action` / `action_result`) et persisté
    comme champ **additif** `threadId` du document `terminal_json` — même patron que `interrupted`
    (F-32) et `budgetReached` (F-36). `null` sur un run séquentiel : l'historique antérieur se relit
    exactement comme avant.
  - **Coupe-circuit** : `APP_ATELIER_AGENT_SUBAGENTS_ENABLED=false` — une variable d'environnement,
    sans redéploiement. À `false`, le corps de création de session est strictement celui d'avant F-35.
- **Diff des modifications d'un tour — aucune persistance dédiée** (F-37 / SF-37-01). Le diff unifié
  est calculé **à la resynchronisation**, seul instant où l'ancienne version (encore dans le stockage
  objet) et la nouvelle (téléchargée de la session) coexistent, puis relayé sur l'événement SSE
  `done` (champ **additif** `diffs`) et persisté comme clé **additive** `diffs` du document
  `terminal_json` — même patron que `interrupted` (F-32), `budgetReached` (F-36) et `threadId`
  (F-35). **Aucune table, aucune colonne, aucune migration.** Clé **absente** d'un tour sans
  modification : les tours antérieurs à F-37 se relisent exactement comme avant. Le calcul est écrit
  à la main (plus longue sous-séquence commune sur les lignes) et **borné avant de comparer** —
  préfixe et suffixe communs élagués, puis repli sans comparaison fine au-delà de 2 000 000 de
  cellules — pour qu'un fichier volumineux ne produise jamais de pic mémoire quadratique. Un fichier
  réécrit **à l'identique** est écarté du resync : une session persistante réexpose ses sorties, et
  l'annoncer comme modifié serait faux.
- **Instructions de projet — aucune persistance** (F-34 / SF-34-01). Le `CLAUDE.md` du workspace (repli
  `.atelier/instructions.md`) est lu **à l'ouverture de session** dans la source du projet — stockage
  objet pour un projet `ARCHIVE`, branche montée via l'API GitHub pour un projet `GIT` — et composé au
  prompt plateforme (`agent_with_overrides.system`, plateforme **en tête**). **Aucune table, aucune
  colonne, aucune migration** : les instructions vivent dans les fichiers du projet, et `instructionsPath`
  exposé par `GET /workspaces/{id}` est **dérivé de l'arborescence** déjà chargée, jamais stocké.

- **prompt_templates** — modèle de prompt réutilisable (F-13, migration `031`). Isolé par `user_id`.
  Donnée purement relationnelle, **sans colonne vectorielle** (F-13 n'est pas du RAG) — le backend
  reste une Gateway (aucun appel IA attaché à cette entité).
  - `prompt_templates` : `id (uuid)`, `user_id (uuid)`, `name (varchar 120)`,
    `category (AUDIT|REPORT|OTHER)`, `content (varchar 10000)`, `created_at`, `updated_at`. Index `user_id`.
  - Endpoints **`GET/POST /templates`**, **`GET/PUT/DELETE /templates/{id}`** (authentifiés, isolation
    `user_id` : un modèle d'autrui est indistinct d'un modèle inexistant → 404). Inclus dans l'export et
    la suppression RGPD (F-11).
- **processed_billing_events** — registre d'idempotence des événements de facturation traités (F-21 / SF-21-02,
  migration `033`). Table **purement technique** (aucune donnée utilisateur, aucun secret) : elle n'est **pas**
  filtrée par `user_id`, sa clé est globale au fournisseur.
  - `processed_billing_events` : `event_id (varchar, PK ; id d'événement fournisseur, ex. evt_...)`,
    `processed_at (timestamptz, défaut now())`.
  - Garantit qu'un rachat de tokens (top-up) n'est crédité **qu'une seule fois** même si le webhook Stripe est
    rejoué : `WebhookService` insère le marqueur (gate de contrainte PK) puis appelle
    `QuotaService.creditBonusTokens(userId, tokens)` dans la **même transaction** (montant de tokens autoritatif
    côté serveur via le catalogue `TopUpCatalog`, jamais depuis le payload). Endpoints top-up : **`GET /billing/topups`**,
    **`POST /billing/topup/checkout`** (authentifiés) ; crédit appliqué via le webhook signé **`POST /webhook/stripe`**.

- **governance_packages / governance_package_files** — le **catalogue publié** (F-51 / SF-51-01,
  migration `065`). Un **paquet de gouvernance** apporte quatre choses, et rien d'autre : des
  **règles** (texte ajouté à la consigne système du projet), des **contrôles** (identifiants de
  composants du serveur, branchés sur les crochets de F-50), des **gabarits**, des **skills** et,
  depuis F-92 / SF-92-01, des fichiers de **carte** — les trois derniers étant des fichiers déposés
  sur la machine. **Le genre décide du point de chute** : `SKILL` et `TEMPLATE` dans **chaque
  projet** du poste, `MAP` **une seule fois, à la racine du poste** — là où vit la carte, à côté des
  dossiers de projets.
  - `governance_packages` : `id (uuid)`, `slug (varchar 64, unique, immuable)`, `name (varchar 120)`,
    `summary (varchar 500)`, `rules (text)`, `control_ids (varchar 1000, liste à plat)`,
    `version (int)`, `published (boolean)`, `published_at`, `created_at`, `updated_at`. Index
    `(published)`.
  - `governance_package_files` : `id (uuid)`, `package_id (uuid)`, `sort_order (int)`,
    `path (varchar 255)`, `kind (varchar 16 : SKILL | TEMPLATE | MAP)`, `content (text)`,
    `generated (boolean, défaut true — F-96 / SF-96-01, migration 079)`,
    `known_digests (varchar 1300, nullable — F-96 / SF-96-02, migration 080)`, `created_at`.
    **`MAP` est arrivé sans migration** (F-92 / SF-92-01) : la colonne est un
    `varchar(16)` **sans contrainte de valeur**, et une valeur de plus n'est donc pas un changement
    de schéma.
    **`generated` est la déclaration d'ARTEFACT GÉNÉRÉ** : le produit a écrit ce fichier, il peut
    donc le **mettre à jour** — et **seulement là où il est resté exactement celui qui a été
    déposé** (voir `governance_deposited_files`). À `false`, le paquet pose le fichier une fois et
    n'y revient jamais. Le défaut est `true` sans danger : un fichier que l'utilisateur a touché
    **redevient du contenu utilisateur**, quelle que soit la déclaration.
    **`known_digests` est le registre des empreintes déjà publiées à ce chemin** — une par ligne,
    les plus récentes d'abord, bornées à 20. C'est la **deuxième** façon de reconnaître un artefact
    que personne n'a touché : son contenu est *mot pour mot* l'un de ceux que le produit a publiés
    ici. Sans lui, la mise à jour ne toucherait que les postes activés **après** F-96 — c'est-à-dire
    **pas** ceux qui portent la dette (F-95 a modifié le gabarit `STATE.md`, et les postes déjà
    activés gardent l'ancien). Le registre est **reporté** à travers le « efface puis réécrit » des
    deux chemins d'écriture (semeur et rédaction d'admin), et le contenu remplacé y entre
    automatiquement. Le produit livre en outre les empreintes de ce qu'il a publié **avant** F-96
    dans la ressource `governance/savoir-durable/empreintes-anterieures.txt`. Ce sont des
    **empreintes, pas des contenus** : le registre sert à reconnaître, jamais à restaurer, et un
    contenu non reconnu est **conservé**.
    Index `(package_id, sort_order)`. La colonne s'appelle `sort_order` et non `position` :
    `POSITION` est une fonction SQL standard, donc réservée pour H2.
  - **Pas de `user_id`, et c'est délibéré** : un paquet est un **contenu produit**, comme un plan
    tarifaire — il n'appartient au dossier de personne. L'écriture est réservée à l'admin
    (`AdminService.assertAdmin()`, F-20) ; la lecture publique est bornée aux paquets **publiés**.
  - **Un paquet ne porte pas de code.** Il cite des identifiants de contrôles, et la publication
    **refuse** un identifiant que le registre serveur ne connaît pas. Rien ne charge de script, ne
    lance de processus, ni n'évalue une source reçue : c'est la limite héritée de F-50, et elle écarte
    d'emblée la classe de failles qu'un catalogue de crochets ouvert introduirait.
  - Endpoints **`GET/POST /admin/governance/packages`**, **`PUT/DELETE /admin/governance/packages/{id}`**,
    **`POST /admin/governance/packages/{id}/publish|unpublish`**, **`GET /admin/governance/controls`**
    (ADMIN) et **`GET /governance/packages`** (JWT — catalogue publié, **sans** le contenu des
    fichiers).

- **governance_selections / governance_activations** — le **catalogue personnel** et son application
  (F-51 / SF-51-02, migration `066`). Deuxième étage du catalogue : l'admin publie, **chacun
  compose**.
  - `governance_selections` : `id (uuid)`, `user_id (uuid)`, `package_id (uuid)`,
    `default_applied (boolean)`, `created_at`, `updated_at`. Unicité `(user_id, package_id)`.
    Retenir un paquet **n'active rien** : c'est un geste de bibliothèque. Le seul automatisme est
    `default_applied`, qui fait embarquer le paquet par les projets **à venir** de cet utilisateur.
  - `governance_host_activations` — **l'activation, au grain du POSTE** (F-75 / SF-75-01, migration
    `072`) : `id (uuid)`, `user_id (uuid)`, `host_id (uuid)`, `package_id (uuid)`,
    `applied_version (int)`, `status (varchar 16 : PENDING | APPLIED)`, `applied_at`, `created_at`,
    `updated_at`. Unicité `(user_id, host_id, package_id)`.
    Tant que la ligne existe, les règles du paquet rejoignent la consigne système de **tous les
    projets du poste** et ses contrôles se branchent sur les crochets de F-50 (SF-51-04).
    **Pourquoi le poste et non le projet** : la gouvernance se pose **une fois au niveau de la
    machine** ; ce sont les *artefacts* qui sont par sujet (le `STATE.md` de chaque dossier, la dette
    de promotion). On active une fois sur un client, et **tout dossier ajouté demain sous sa racine
    en hérite**. **Aucune dérogation par dossier** (tranché par le PO le 2026-09-12) : une
    gouvernance qui se contourne au cas par cas cesse d'en être une.
    Le poste **« Hébergé »** (F-71) — les projets sans machine — est gouvernable par le mot réservé
    `hosted` ; en base, ses lignes portent la clé technique `00000000-0000-0000-0000-000000000000`,
    qui **ne sort jamais par l'API** (F-71 : ce poste est une vue, il n'a pas d'identifiant public).
  - `governance_activations` (migration `066`) — **vestige** de l'activation par projet. La table est
    **laissée en place, inchangée**, et la migration `072` en **reporte** le contenu sur le poste de
    chaque projet, dédoublonné, statut repris à `PENDING` (le grain du dépôt a changé : « appliqué »
    signifie désormais « en place dans **tous** les dossiers du poste »). Sa suppression appartient à
    un nettoyage ultérieur — garder l'original est ce qui rend la reprise réversible.
  - `applied_version` **fige** la version appliquée : un poste peut rester en v2 pendant que le
    paquet passe en v3. Rien ne met à jour un poste dans le dos de son propriétaire.
  - `governance_deposited_files` — **l'empreinte de ce qu'on a déposé** (F-96 / SF-96-01, migration
    `079`) : `id (uuid)`, `user_id (uuid)`, `host_id (uuid)`, `workspace_id (uuid)`,
    `package_id (uuid)`, `path (varchar 255)`, `digest (varchar 64)`, `package_version (int)`,
    `created_at`, `updated_at`. Unicité `(user_id, host_id, workspace_id, package_id, path)`.
    **Pourquoi elle existe** : le dépôt n'avait que deux issues — `CREATE` et `KEEP` — et ne gardait
    donc aucune trace ; un skill corrigé n'atteignait **jamais** un poste qui avait déjà l'ancienne
    version. Pour mettre à jour **sans jamais écraser du contenu utilisateur**, il faut répondre à
    une question que rien ne portait : *le fichier présent est-il celui que nous y avions mis ?*
    `governance_host_activations` retient une **version de paquet**, pas un contenu.
    **Une ligne par destination** — le même fichier n'a pas le même sort dans deux dossiers — et la
    **racine du poste** (la carte, F-92) porte la clé réservée
    `00000000-0000-0000-0000-000000000000` dans `workspace_id` : une colonne nulle ne dédoublonnerait
    rien sous PostgreSQL.
    **Une empreinte, pas une copie** : 64 caractères hexadécimaux (sha-256, **fins de ligne
    normalisées** — un runner Windows peut réécrire `\n` en `\r\n` sans que personne n'ait touché au
    fichier), dont on ne peut rien reconstituer. Le contenu de l'utilisateur ne quitte jamais sa
    machine.
    **L'absence d'empreinte n'autorise rien** : un fichier présent sans ligne ici est traité en
    contenu utilisateur — **conservé** —, et l'annonce le dit (`KEEP_LOCAL`, distinct de `KEEP` :
    *un fichier conservé parce qu'il a été modifié n'est pas la même chose qu'un fichier conservé
    parce qu'il était déjà bon*). Les lignes partent avec le poste supprimé.
  - `governance_map_growth` — **ce que la carte a gagné** (F-93 / SF-93-02, migration `078`) :
    `id (uuid)`, `user_id (uuid)`, `host_id (uuid)`, `path (varchar 512)`, `facts (int)`,
    `observed_at`, `first_facts (int)`, `first_seen_at`, `last_gain (int, nullable)`,
    `last_gain_at (nullable)`. Unicité `(user_id, host_id, path)`.
    **Une ligne par fichier de carte, jamais un journal** : la question tient en une phrase —
    « qu'est-ce que la carte a gagné, et quand ? » — et un journal d'observations grossirait sans fin
    pour la même réponse. `first_*` donne le point de départ, `facts`/`observed_at` l'état courant,
    `last_gain*` le dernier gain. **On constate, on ne croit pas sur parole** : ce qui est retenu est
    le **delta observé** du nombre de faits, jamais ce qu'un modèle a déclaré avoir promu — le delta
    vaut quelle que soit la main qui a écrit. Une **première** observation pose une référence et ne
    rend **aucun gain** (une carte déjà pleine le premier jour n'a rien gagné) ; une **diminution**
    met simplement le compte à jour (une carte qu'on élague a été rangée, pas appauvrie) ; une
    lecture **tronquée** n'écrit rien (un compte incomplet n'est pas un compte). L'écriture vit dans
    sa propre transaction et toute panne est absorbée : **un journal de croissance n'empêche jamais
    de lire une carte**.
  - **Isolation** : `user_id` est **en tête** de chaque index d'unicité et aucune méthode de
    repository n'existe sans lui — c'est une propriété des interfaces, pas une précaution des
    appelants. Le **poste** est en outre vérifié comme **possédé** avant toute écriture, et ses
    activations sont effacées avec lui. Supprimer un **dossier**, en revanche, n'éteint plus rien :
    la gouvernance appartient à la machine.
  - **Le dépôt ne détruit jamais rien** (SF-51-03) : il crée ce qui manque et **laisse tel quel** tout
    fichier déjà présent, contenu différent compris. La désactivation retire les règles et les
    contrôles, mais **laisse les fichiers** : ils appartiennent au projet dès qu'ils y sont.
  - Endpoints **`GET /governance/selection`**, **`PUT/DELETE /governance/selection/{packageId}`**,
    **`GET /governance/hosts`** (mes postes gouvernables), **`GET /governance/hosts/{hostRef}`**,
    **`GET /governance/hosts/{hostRef}/{packageId}/preview`** (l'annonce : ce qui sera écrit et où,
    **dossier par dossier**, **sans rien écrire**),
    **`GET /governance/hosts/{hostRef}/{packageId}/file?path=…`** (**lire avant d'accepter**,
    F-75 / SF-75-02 : le contenu apporté par le paquet, et ce que chaque dossier porte **déjà** sous
    ce chemin — puisque le dépôt n'écrase jamais, c'est l'existant qui restera. Seuls les chemins
    **apportés par le paquet** sont lisibles : une lecture de gouvernance, pas un explorateur de
    fichiers. Contenus bornés à 200 000 caractères et dossiers inspectés bornés à 20, coupe et
    omissions **annoncées**), **`POST /governance/hosts/{hostRef}/{packageId}`**,
    **`POST .../{packageId}/apply`**, **`DELETE .../{packageId}`** (JWT, accès Atelier).
    `hostRef` = identifiant d'un poste possédé, ou le mot réservé `hosted`. **Il n'existe plus aucune
    route d'activation par projet** (`/workspaces/{id}/governance**` retirée par F-75).

- **access_codes** — les **codes d'accès à durée limitée** (F-62 / SF-62-01, migration `067`). Un
  code émis par l'ADMIN ouvre à qui le saisit le **droit** d'accès à la Forge pendant 24 h.
  - `access_codes` : `id (uuid)`, `code_hash (varchar 64, unique)`, `label (varchar 120)`,
    `assigned_email (varchar 255, nullable)`, `granted_plan_code (varchar 32)`,
    `granted_space (varchar 16, nullable — FORGE / VIGIE ; nul = tous les espaces, F-107 / SF-107-04, migration 094)`,
    `duration_hours (int)`, `valid_until`, `created_by_user_id (uuid)`,
    `redeemed_by_user_id (uuid, nullable)`, `redeemed_at`, `granted_until`,
    `previous_plan_code (varchar 32)`, `previous_status (varchar 16)`, `created_at`, `updated_at`.
    Index `(redeemed_by_user_id, granted_until)`.
  - **Rien n'est écrit dans `subscriptions`.** Le code ouvre un droit **en surcouche**, à côté du
    plan, sans jamais l'écraser : `plan_code` appartient au webhook Stripe, et un code qui y
    écrirait finirait par changer ce qu'un client paie. C'est aussi ce qui fait qu'il n'y a **rien à
    restaurer** au terme — le plan précédent n'a jamais été quitté. Il est tout de même recopié dans
    `previous_plan_code` / `previous_status` comme **trace**, pour que l'administration lise « ce
    compte reviendra à SOLO » sans recouper deux tables.
  - **L'expiration est une comparaison, pas un événement** : passé `granted_until`, le droit se
    ferme. Aucun job planifié n'existe, délibérément — l'exigence est que le retour survienne « même
    si personne ne se connecte », et un cron peut ne pas tourner là où une comparaison ne le peut
    pas. L'état d'un code (`ISSUED` / `ACTIVE` / `ENDED` / `EXPIRED`) est **dérivé** de ses dates,
    jamais stocké, pour la même raison.
  - **Grâce de tour** (`app.access-code.grace-minutes`, défaut 15) : le contrôle d'accès à la Forge
    tolère le terme + grâce, parce qu'il est rejoué à chaque requête d'un tour (relances du runner,
    flux d'événements) et que fermer à la seconde exacte couperait un tour engagé. La grâce n'ajoute
    aucun jeton.
  - **Aucun quota n'est modifié** : comme l'option Forge de F-40, un code ouvre l'accès, il n'ajoute
    pas de tokens.
  - `code_hash` seul est stocké : le code en clair est renvoyé **une fois** à l'émission, jamais
    persisté ni journalisé.
  - **Isolation** : toute lecture d'un droit filtre sur `redeemed_by_user_id`, en tête de l'index ;
    aucune méthode de repository ne lit un droit sans le nommer. La liste complète est réservée à
    l'ADMIN (`AdminService.assertAdmin()`).
  - Endpoints **`POST/GET /admin/access-codes`** (ADMIN) et **`POST /access-code/redeem`**,
    **`GET /access-code/grant`** (JWT).

- **runner_update_journal** — les **mises à jour du runner** d'un poste : journal **et** état courant (F-111 /
  SF-111-04, migration `104`).
  - `runner_update_journal` : `id (uuid)`, `user_id (uuid, NOT NULL)` — le **propriétaire** du poste, jamais
    l'ADMIN qui a cliqué —, `host_id (uuid, NOT NULL, FK runner_hosts ON DELETE CASCADE)`, `requested_by (uuid,
    NOT NULL)`, `from_version (varchar 64)`, `to_version (varchar 64, NOT NULL)`, `forced (boolean, NOT NULL)`,
    `state (varchar 16 : REQUESTED | DOWNLOADING | WAITING | RESTARTING | SUCCEEDED | FAILED | ROLLED_BACK)`,
    `detail (varchar 500)`, `requested_at`, `updated_at`, `finished_at`. Index `(host_id, requested_at)`.
  - La dernière ligne d'un poste est son état de mise à jour (`active` = non terminale, nouvelles < 10 min).
    Écrite par `RunnerUpdateService` : à la demande (`POST /runner-hosts/{hostId}/runner-update`, propriétaire
    ou ADMIN), sur les trames `update_status` et `ready` du **poste de la session** runner.
  - Colonnes associées sur `runner_hosts` (migration `101`, SF-111-01) : `runner_contract`, `runner_java`,
    `runner_launcher`, `runner_capabilities` — ce que le runner déclare de lui-même dans `ready`.
- **mcp_personal_tokens / mcp_token_hosts / mcp_journal** — les **jetons personnels** MCP, l'**accès
  poste par poste** et le **journal MCP** (F-112 / SF-112-03, migration `105`). Tout est cloisonné par
  `user_id`.
  - `mcp_personal_tokens` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `name (varchar 120, NOT NULL)`,
    `token_hash (varchar 64, NOT NULL, UNIQUE)` — **SHA-256** du secret, jamais le clair —,
    `token_prefix (varchar 24, NOT NULL)` — préfixe affichable `cgmcp_…` —, `scopes (varchar 500, NOT
    NULL)` — périmètres séparés par des espaces —, `created_at (NOT NULL)`, `expires_at (NOT NULL)` —
    **expiration obligatoire**, ≤ 90 j (imposé par le service) —, `last_used_at`, `revoked_at`. Index
    `(user_id, created_at)`. Écrites par `McpPersonalTokenService` ; le secret n'existe qu'à la
    création (rendu **une seule fois**).
  - `mcp_token_hosts` : `token_id (uuid, FK mcp_personal_tokens ON DELETE CASCADE)`, `host_id (uuid,
    FK runner_hosts ON DELETE CASCADE)`, PK `(token_id, host_id)` — les **postes accessibles** par un
    jeton (accès poste par poste ; un poste non listé n'est pas accessible).
  - `mcp_journal` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `client (varchar 200)`, `token_id (uuid)`,
    `auth_kind (varchar 16 : OAUTH | PERSONAL, NOT NULL)`, `tool (varchar 120)`, `host_id (uuid)`,
    `params_summary (varchar 500)` — **les clés des paramètres, jamais leurs valeurs** (cadrage §6.6) —,
    `result (varchar 16 : OK | ERROR | DENIED, NOT NULL)`, `duration_ms (bigint)`, `created_at (NOT
    NULL)`. Index `(user_id, created_at)`. Écrit par un **décorateur d'outils** (`McpServerConfig`) via
    `McpJournalService`, best-effort ; lu par l'utilisateur sur l'écran « IA connectées ».
- **host_commands** — la **file de commandes du poste** (F-284 / SF-284-02, migration `284-02`) : une commande
  déposée par l'API REST (`/api/runner-hosts/{hostId}/commands`, script `tools/poste-exec.sh`), un outil MCP
  ou l'écran, exécutée par le runner **sans tour d'agent**. `id (uuid)`, `user_id`, `host_id`, `workspace_id`
  (projet visé ou terminal du poste : dossier de départ et politique d'autorisation), `origin (REST | MCP |
  ECRAN)`, `client_label`, `command (≤ 8 192)`, `shell (posix | powershell | cmd, nul = celui du poste)`,
  `timeout_ms`, `queue_timeout_ms`, `status (EN_ATTENTE_APPROBATION | EN_ATTENTE | EN_COURS | FAITE | ECHEC |
  EXPIREE | ANNULEE | REFUSEE)`, `notice` (pourquoi elle attend : runner à mettre à jour, poste hors ligne),
  `exit_code`, `duration_ms`, `output` (≤ 30 000 caractères, début + fin, masquée), `output_truncated`,
  `error_code`, `error_message`, `created_at`, `expires_at`, `decided_at`, `started_at`, `finished_at`.
  Index `(status, created_at)` et `(user_id, host_id, created_at)`. Un répartiteur (`HostCommandService`,
  toutes les 3 s) envoie les commandes `EN_ATTENTE` aux postes connectés dont le runner annonce
  `shell_choice`, par la connexion existante (`RunnerCallRouter`) ; la prise est une transition
  conditionnelle (une seule exécution, multi-pods). Approbation, refus, annulation : gestes humains depuis
  l'application. Journal : `runner_audit` (outil `host_command`). Purge à 30 jours.
- **approved_devices** / **unbadged_sightings** — le **mode « appareils approuvés »** (F-289 / SF-289-01, migration
  `289-01`). `approved_devices` : `id`, `user_id` (FK `users`, cascade), `badge_hash` (SHA-256 du cookie
  `__Host-cg_d`, unique — jamais le clair), `label` (≤ 60, renommable), `user_agent` (≤ 400), `origin` (`PREBADGE` |
  `ACTIVATION` | `LINK` | `RECOVERY`), `created_at`, `last_seen_at` (au plus toutes les 5 min), `revoked_at` (retiré =
  badge sans effet). `unbadged_sightings` : `id`, `user_id` (FK cascade), `user_agent_hash`, `user_agent`,
  `last_seen_at`, unique `(user_id, user_agent_hash)` — requête authentifiée venue d'Internet sans badge valide,
  avertissement de l'écran d'activation, purgée à 30 jours. Listes filtrées `user_id`.
- **private_mode_settings** — l'**état du mode privé** (F-289 / SF-289-02, migration `289-02`) : une seule ligne
  (`id` = 1 ; absente = désactivé, l'état au déploiement). `enabled`, `recovery_code_hash` (SHA-256 du code de secours,
  effacé à la désactivation), `activated_at`, `activated_by` (compte qui a activé : propriétaire des appareils
  approuvés par le code de secours), `updated_at`. Lu par `PrivateGateFilter` (cache 3 s par pod) ; la variable
  `APP_PRIVATE_MODE_FORCE_OFF=true` l'emporte (coupure d'urgence).
- **device_enrollment_links** — les **liens d'ajout d'un appareil** (F-289 / SF-289-03, migration `289-03`) : `id`,
  `user_id` (FK `users`, cascade — compte émetteur, propriétaire de l'appareil ajouté), `token_hash` (SHA-256 du jeton
  de l'URL `/api/devices/enroll/<jeton>`, unique), `created_at`, `expires_at` (+10 min), `used_at` (consommation
  atomique, usage unique), `used_device_id`. Purge quotidienne des liens expirés depuis plus d'un jour.
- **background_processes** — les **process de fond des postes** (F-293 / SF-293-01, migration `293-01`) : une ligne
  par (`host_id`, `process_key`) — fichier `CG_PROGRESS` ou commande `run_in_background` suivis par le runner. `user_id`
  (FK `users`, cascade), `host_id` (FK `runner_hosts`, cascade), `workspace_id` (sujet déduit de `runner_audit` par
  `call_id`, même compte et même poste ; nul si inconnu), `source`, `name`, `state` (RUNNING/DONE/FAILED/KILLED/LOST),
  `step`, `done_count`/`total_count`, `unit`, `message`, `exit_code`, `tail` (8 lignes, 2 000 car.), `started_at`,
  `last_signal_at`, `ended_at`, `notified`. Alimentée par `POST /runner/processes` (instantané complet), lue par
  `GET /api/processes` (filtre `user_id`). Purge à l'ingestion des lignes finies depuis plus de 7 jours.
- **workspaces — corbeille et fusion** (F-292 / SF-292-02, migration `292-02`, additive) : `archived_at` (sujet rangé : exclu des listes, lisible par id), `merged_into_id` (sujet fusionné = pierre tombale, chaîne aplatie ; sa conversation reste sur sa ligne pour le rejeu et le rappel), `scope_description` (périmètre déclaré). Corbeille = `archived_at` sans `merged_into_id`, purgée à J+30 par `WorkspaceService.delete` (F-69) ; la suppression d'un sujet emporte ses pierres tombales. Fusion et déplacement de chantier (SF-292-03) : `UPDATE` filtrés `user_id` sur `subject_journey_chantiers`, `subject_journey_plan_versions`, `terminal_actions`, `chantier_snoozes`, `chantier_autonomy_runs`, `subject_routines`. Aucune nouvelle table.
- **promotion_reportee** — la **promotion reportée faute de poste**, persistée (F-93 / SF-93-05,
  migration `106`). Quand la machine est hors ligne pendant un tour, un contrôle de fin de tour
  reporte la promotion au lieu de refuser trois fois une écriture impossible (SF-93-04) ; cette table
  garde ce report pour qu'il soit **réclamé une fois** au premier tour où le runner répond, **quel que
  soit le pod** et après un redémarrage — là où SF-93-04 le gardait en mémoire du processus.
  - `promotion_reportee` : `id (uuid)`, `user_id (uuid, NOT NULL)` — le **propriétaire** du projet —,
    `host_id (uuid, NOT NULL)` — le **poste** hors ligne —, `workspace_id (uuid, NOT NULL, FK
    workspaces ON DELETE CASCADE)`, `elements (text — PostgreSQL / varchar(1000000) — H2 : les
    éléments non rangés, à plat, un par ligne)`, `dette (int, NOT NULL, défaut 0)`, `reported_at (NOT
    NULL)`. Clé **unique `(user_id, host_id, workspace_id)`**, index `(reported_at)`.
  - Écrite/lue par `JpaPromotionReporteeStore` (bean `@Primary` de `PromotionReporteeStore` ; l'autre
    implémentation est en mémoire, pour les tests). Cumul (éléments sans doublon, dette maximale, date
    du premier report), **durée de vie 7 jours**, borne 500 entrées. **Réclamation atomique** : lecture
    sous verrou pessimiste puis suppression dans la même transaction (claim-once multi-pods).
- **runner_hosts** — le **poste** (F-48 / SF-48-01, migration `064`). Une machine connectée, avec
  **une racine**, **un runner** et **un seul appairage** ; les projets deviennent des dossiers sous
  cette racine. C'est le déplacement d'unité de F-48 : jusque-là, chaque dossier exigeait son code
  d'appairage, son runner et sa connexion — pour la même machine et le même utilisateur.
  - `runner_hosts` : `id (uuid)`, `user_id (uuid)`, `name (varchar 100)`, `root_name (varchar 255)`,
    `os (varchar 64)`, `shell (varchar 16)`, `elevated (boolean)`,
    `runner_version (varchar 64)`, `mission_status (varchar 16, NOT NULL, défaut ACTIVE)`,
    `last_seen_at`, `created_at`, `updated_at`. Index `(user_id)`.
  - `runner_version` (F-81 / SF-81-03, migration `076`) est la version du binaire que le runner
    **déclare** dans sa trame `ready`. Elle existe pour que « son runner est-il à jour ? » ait une
    **réponse** — rendue dans la vue d'ensemble du poste, et comparée à la version que la gateway
    distribue elle-même pour écrire une ligne de journal quand le poste est en retard. Elle ne
    **décide** de rien : aucun runner n'est refusé, dégradé ou arrêté sur sa valeur (hors périmètre
    absolu de F-81). Nulle tant qu'aucun runner ne s'est connecté.
  - `mission_status` (F-60 / SF-60-01, migration `067`) est l'état **métier** de la mission —
    `ACTIVE`, `PENDING`, `CLOSED` —, **déclaré par le propriétaire** et jamais déduit. Il est
    indépendant de l'état **technique** (« connecté »), qui se calcule : un poste éteint peut
    porter une mission active en pause, un poste connecté une mission close qu'on n'a pas rangée.
    Le déclarer **ne coupe rien** : ni jeton, ni liaison, ni rattachement de projet, ni journal —
    le coupe-circuit reste `POST /runner-hosts/{id}/kill`. `GET /runner-hosts/overview` rend
    **tous** les postes, clôturés compris : le rangement est une affaire d'écran.
  - Tout ce que la gateway sait de la machine est **déclaré par le runner**, jamais deviné :
    `root_name` n'est que le **dernier segment** de la racine, jamais le chemin absolu. Ces trois
    colonnes viennent de `workspaces` (migrations `052`, `053`, `063`) : elles décrivaient une
    machine, pas un projet.
  - `workspaces` gagne `host_id (uuid, nullable)` et `project_path (varchar 512)` — le chemin du
    projet **relatif à la racine du poste**, chaîne vide pour la racine elle-même.
  - `workspaces` gagne aussi `host_terminal (boolean, non nul, défaut false)` — **F-74 / SF-74-01,
    migration `074`** : vrai pour le **terminal du poste**, la ligne qui n'est pas un projet mais
    le terminal de la machine, posé à sa racine. Un terminal comme les autres **parce que c'est le
    même objet** : la conversation, le fil, la session, la porte de confirmation, le journal, le
    registre des terminaux vivants (F-70), l'usage par tour (F-61) et l'héritage de gouvernance
    (F-75) pendent tous à `workspace_id` et s'appliquent sans une ligne de code de plus. Une table
    dédiée aurait exigé un second chemin pour chacun. Le booléen à `false` par défaut laisse toute
    ligne antérieure et toute lecture existante justes par construction. `listByHost` — donc la
    carte du poste, le contrôle de doublon de F-72 et la garde de suppression de F-69 — rend **les
    projets**, terminal exclu ; et supprimer le poste emporte son terminal.
  - `workspaces` gagne enfin `teams_terminal (boolean, non nul, défaut false)` — **F-89 / SF-89-01,
    migration `078`** : vrai pour le **terminal Teams** du poste, celui où l'on parle de réunions et
    de conversations. **Un second booléen, et non une énumération `kind`** : un `kind` obligerait à
    relire toutes les requêtes existantes pour y ajouter `kind = 'PROJECT'`. **Et non `host_terminal`
    réutilisé** : le terminal du poste ouvre un shell à la racine, celui-ci n'en parle jamais et
    affiche des blocs qu'un terminal de projet n'affichera **jamais** — les confondre ferait
    apparaître des cartes de réunion dans un terminal qui doit rester textuel. Mêmes exclusions que
    le terminal du poste (`listByHost`, suppression avec la machine). C'est **ce drapeau** qui décide
    si l'agent reçoit les outils `teams_*` — avec le droit Teams — et si le fil sait afficher autre
    chose que du texte.
  - **Droit du volet Teams (F-89 / SF-89-01, décision D5 du cadrage)** : `SpaceEntitlementService`,
    espace `VIGIE` (F-107 / SF-107-02 — anciennement `TeamsEntitlementService`), l'ouvre dans exactement deux cas — **option Teams** en cours sur un plan mensuel lui-même en
    cours (`SOLO`, `PRO`, `GOLD`, `BYOK` ; `DAILY` exclu), ou **accès offert** (F-62) en cours.
    **Aucun plan n'inclut Teams** — c'est une option, et rien d'autre —, et **l'option ouvre l'accès
    sans ajouter un jeton** : aucun quota n'est lu ni modifié. Le **montant et le parcours d'achat
    restent à confirmer par le PO** ; aucune colonne de tarif n'est créée.
  - **Images des moments (F-89 / SF-89-02)** : hors base, dans l'abstraction `WorkspaceStorage`,
    sous `teams-moments/{userId}/{workspaceId}/{imageId}.{png|jpg|webp}`. **L'isolation est dans la
    clé** — reconstruite depuis l'utilisateur authentifié, l'identifiant du client n'étant qu'un
    dernier segment — et elles **s'effacent avec le terminal** (décision D2 : les textes et images
    vivent avec le compte rendu). Les **blocs riches** eux-mêmes ne créent aucune table : ils voyagent
    dans `atelier_messages.terminal_json`, qui porte déjà le relevé de tour.
  - **Un poste appartient à un seul utilisateur** : ce n'est pas F-17 (espaces d'équipe, V3), rien
    n'est partagé entre comptes, l'isolation `user_id` reste la règle.
  - Endpoints **`POST/GET /runner-hosts`**, **`GET/PUT/DELETE /runner-hosts/{id}`**,
    **`POST /runner-hosts/{id}/pairing-code|kill`**, **`GET /runner-hosts/{id}/tokens|status`**,
    **`DELETE /runner-hosts/{id}/tokens/{tokenId}`**, **`POST /runner-hosts/{id}/terminal`**
    (F-74 : retrouve ou crée le terminal du poste, **idempotent**, `200`) (JWT, accès Atelier), et
    **`PUT /workspaces/{id}/host`** pour rattacher un projet. Volontairement **hors** du préfixe
    `/runner/**`, qui est la chaîne du protocole runner et refuse tout ce qui n'y est pas listé.
  - **Table rase** (décision du PO, 2026-09-10) : la migration `064` **vide** les trois tables runner
    avant de changer de clef — aucune reprise de données, aucune colonne de transition, aucune double
    lecture. Le seul coût est un ré-appairage.

- **live_terminals** — la **place de terminal vivant** (F-70 / SF-70-01, migration `071`). Une
  ligne = **un onglet de terminal ouvert**, qui tient sa place en la renouvelant (~30 s). Le PO a
  tranché **quatre flux réellement vivants au maximum**, refus explicite au cinquième : quatre flux
  vivants, ce sont **quatre consommations simultanées** — le plafond est un garde-fou de dépense,
  pas une contrainte technique.
  - `live_terminals` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `workspace_id (uuid, NOT NULL)`,
    `session_id (varchar 64, NOT NULL)`, `opened_at`, `last_seen_at`, et — depuis F-76 / SF-76-01,
    migration `075` — l'**aperçu vivant** : `activity (varchar 24)`, `activity_detail (varchar 120)`,
    `preview_lines (varchar 1024)`, `activity_at`. Index **unique** `(user_id, session_id)`, index
    `(user_id, last_seen_at)`.
  - **L'aperçu (F-76)** dit **ce que le terminal fait** — `IDLE` / `THINKING` / `RUNNING` /
    `AWAITING_APPROVAL`, le détail (« npm test ») et ses **dernières lignes**. Il voyage avec le
    **battement de cœur** qui existe déjà : pas d'endpoint de plus, pas de canal de plus, une
    écriture sur une ligne qui est déjà là. Bornes tenues **au serveur** (6 lignes, 160 caractères,
    détail 120) et séquences ANSI retirées — une borne tenue par l'appelant n'est pas une borne.
    **Aucun index** : ces colonnes ne sont jamais un critère de lecture. Ce n'est **pas** un
    historique : la fiche porte le **dernier** aperçu, ce qu'un tour a produit vit dans
    `atelier_messages`. Il meurt avec la place, donc avec l'onglet.
  - **Pourquoi une table et pas un registre en mémoire** : sous HPA, un compteur en mémoire ne
    verrait que les terminaux du pod qui répond, et un garde-fou de dépense qui ne compte qu'un
    replica n'en est pas un. La table est lue par tous les pods et ne passe **pas** par le relais
    inter-pods (SF-38-12/13).
  - **`last_seen_at` est ce qui rend le plafond sûr** : un onglet fermé brutalement n'envoie aucune
    libération ; sa place expire seule au bout du délai de grâce (`PT90S` par défaut, borné à
    [30 s, 10 min]). Sans elle, quatre fermetures brutales condamneraient le compte.
  - **Aucune clé étrangère** vers `workspaces` ni `users` : cohérent avec le reste du domaine
    runner. La purge est explicite (`deleteByUserId` dans `AccountService`), et une place qui
    désignerait un projet disparu n'est jamais rendue nommée (le nom vient d'une lecture
    **par propriétaire**, comme en SF-49-03).
  - Endpoints **`POST/DELETE /workspaces/{id}/terminal/live`** (prendre-ou-tenir / libérer) et
    **`GET /terminals/live`** (JWT). Refus : **409 `terminal_limit_reached`**.
  - Chaque entrée de `GET /terminals/live` porte `teamsTerminal` (F-89 / SF-89-07, **additif**) :
    lu sur les projets **du propriétaire** (`workspaces.teams_terminal`), `false` pour un projet non
    résolu. La mosaïque en peint la tuile de la surface Teams.
  - `GET /runner-hosts/overview` gagne `liveTerminals` (par poste) et `liveTerminal` (par projet),
    champs **additifs** : la vue d'ensemble lit le registre **une fois** par appel.

- **push_subscriptions** — l'**abonnement Web Push** d'un appareil (F-153 / SF-153-02, migration
  `130`). Une ligne = **un appareil du propriétaire** qui a accepté de recevoir une notification
  système (tour **terminé** / **autorisation demandée**), même l'application fermée. C'est le palier 3
  de la « version mobile » : le pilotage à distance existe déjà (F-84), il manquait de quoi **alerter**
  hors écran.
  - `push_subscriptions` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `endpoint (varchar 2000, NOT NULL)`,
    `p256dh (varchar 255, NOT NULL)`, `auth (varchar 255, NOT NULL)`, `created_at`. Index `(user_id)`,
    contrainte **unique** `(user_id, endpoint)` (un ré-abonnement du même appareil ne double pas).
  - **Scellé par `user_id`** : toute lecture filtre le propriétaire — on ne notifie **que** ses
    appareils. `endpoint`/`p256dh`/`auth` sont les paramètres du protocole **Web Push standard**
    (RFC 8291) ; ce ne sont **pas** des secrets de la gateway. La clé **VAPID** (privée) vit en
    **secret d'environnement** (`APP_PUSH_VAPID_PRIVATE`), **jamais en base**, jamais exposée au
    frontend (seule la publique est servie par `GET /push/vapid-public-key`).
  - **Aucune clé étrangère** vers `users` (cohérent avec `live_terminals` / le domaine runner) : purge
    explicite (`deleteByUserId` dans `AccountService`). Un endpoint mort (404/410 du service push) est
    purgé à l'émission (`deleteByEndpoint`).
  - Endpoints **`POST/DELETE /push/subscriptions`** (s'abonner / se désabonner) et
    **`GET /push/vapid-public-key`** (JWT) ; l'identité vient **toujours** du jeton, jamais du corps.

- **user_notifications** — le **centre de notifications** (F-185 / SF-185-04, migration `150`). Une
  ligne = une chose qui a attendu l'utilisateur (réponse prête, autorisation, question, plan à
  approuver, validation, délai écoulé, travail arrêté, poste perdu — catalogue `PushEvent`), inscrite
  par l'émetteur **même sans appareil abonné**. Lue par la cloche de la coquille authentifiée.
  - `user_notifications` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `workspace_id (uuid)`,
    `event (varchar 40, NOT NULL)`, `subject (varchar 200)`, `created_at`, `read_at`. Index
    `(user_id, created_at desc)`.
  - **Scellé par `user_id`** : lecture, marquage et purge portent le compte ; le `subject` (nom du
    terminal, lu par `findByIdAndUserId`) ne sert qu'à l'affichage **dans l'application** — jamais
    dans une charge push (D1 de F-185). Un terminal regardé (`live_terminals.watched_at`, SF-185-03)
    donne une ligne **déjà lue**.
  - **Aucune clé étrangère** ; rétention **30 jours** purgée à l'inscription ; purge explicite à la
    suppression du compte (`AccountService`).
  - Endpoints **`GET /notifications`** (30 dernières + non-lus), **`POST /notifications/{id}/read`**
    (404 pour la ligne d'autrui), **`POST /notifications/read-all`** (JWT).

- **notification_preferences** — les **préférences de notification** d'un compte (F-185 / SF-185-06,
  migration `151`). Une ligne par compte (clé `user_id`), absente = tout sonne.
  - `notification_preferences` : `user_id (uuid, PK)`, `muted_events (varchar 1000)` (codes `PushEvent`
    séparés par des virgules), `quiet_from`, `quiet_to` (`HH:MM`), `time_zone (varchar 64, NOT NULL)`,
    `updated_at`.
  - Règle **D5** dans le code, pas en base : autorisation, question et rappel ne sont **jamais** coupés.
    Un événement coupé ou en heures calmes ne fait pas sonner les appareils mais **reste** dans
    `user_notifications`.
  - Endpoints **`GET/PUT /notifications/preferences`** (JWT, 400 lisible) ; purge à la suppression du
    compte.

- **notification_digests** — le **verrou du récapitulatif quotidien** des attentes à relancer
  (F-185 / SF-185-07, migration `152`). Une ligne `(user_id, digest_day)` (clé primaire composite,
  `created_at`) par compte et par jour où « Des attentes sont à relancer » est parti. Les deux pods
  lancent la tâche planifiée (jours ouvrés, 9 h Paris) ; seule l'insertion gagnante émet. Rétention
  30 jours purgée par le worker ; purge à la suppression du compte. La lecture des attentes
  « Demandé » est transverse (tâche de fond) mais chaque émission porte le `user_id` de l'attente.
  - **Émetteur** branché sur les **deux transitions de tour de F-84** (fin de `chatStreaming`,
    `askPermission`) : charge **neutre** (aucun contenu de tour, nom de projet ou commande — le détail
    n'apparaît qu'après ouverture authentifiée), émission **asynchrone** (jamais bloquante pour le
    tour). Transport **VAPID** provider-agnostique (ne passe **pas** par `AIProvider`), **inactif** tant
    que VAPID n'est pas configuré (repli : le signal in-tab SF-153-01).
- **subject_routines** — **les routines du sujet** (F-183 / SF-183-01, migrations `154`, `155`, `156`) :
  un travail récurrent exécuté sans écran dans le terminal d'un sujet sur poste. `id`, `user_id`,
  `workspace_id` (FK `workspaces`, cascade), `name (80)`, `instruction (4000)`, `cadence`
  (`DAILY | WEEKDAYS | WEEKLY`), `day_of_week (1..7)`, `run_time (HH:mm)`, `time_zone (IANA)`,
  `max_run_usd`, `monthly_budget_usd`, `active`, `proposed` (proposition de l'agent non validée),
  `origin (USER | AGENT)`, `last_slot_at` (dernier créneau consommé — verrou entre pods par `UPDATE`
  conditionnel), `missed_slot_at`, `created_at`, `updated_at`. Toute lecture filtre `user_id` +
  `workspace_id` ; purge à la suppression du compte. Jamais au terminal du poste ni en bac à sable.
- **routine_runs** — **le journal des exécutions** (F-183 / SF-183-02, migrations `155`, `157`) :
  `routine_id` (FK cascade), `user_id`, `workspace_id` (FK cascade), `slot_at`, `trigger_kind`
  (`SCHEDULED | CATCH_UP | MANUAL`), `status` (`RUNNING | DONE | INCOMPLETE | FAILED | INTERRUPTED |
  MISSED_OFFLINE | SKIPPED_BUDGET`), `started_at`, `finished_at`, `cost_usd`, `cap_usd`, `turn_id`,
  `error_code`, `summary (300)`, `attentes_updated`, `acknowledged_at`. **Aucun contenu de tour.**
  Index `(status, started_at)` : la vérification avant déploiement (D5) lit les lignes `RUNNING`
  (requête dans `docs/DEPLOYMENT.md`) ; les orphelines sont closes après 3 h. La dépense du mois
  d'une routine est la somme de `cost_usd` depuis le 1er (fuseau de la routine).
- **jarvis_watches** — **les veilles Jarvis** (F-230 / SF-230-01, migration `185`) : une sonde en lecture
  seule écrite par l'agent sur le poste, lancée aux heures données par le PO, **du lundi au vendredi**
  (imposé). `id`, `user_id`, `workspace_id` (FK `workspaces`, cascade), `chantier_number`, `name (80)`,
  `platform (40)`, `scope (500)`, `probe_command (2000)` (contrôle D5 : aucun littéral de jeton, aucune
  écriture HTTP ni mutation GraphQL), `probe_script_path`, `probe_script_hash` (SHA-256 du script validé —
  modifié, il ne tourne plus), `run_times` (`HH:mm` triées, 1 à 6), `time_zone`, `active`, `proposed`,
  `origin (USER | AGENT)`, `tested_at`/`test_item_count`/`test_summary` (test devant le PO, exigé pour
  activer), `last_slot_at` (verrou entre pods), `missed_slot_at`, `consecutive_failures`, `broken` (2 échecs
  d'affilée), `last_run_at`, `last_run_status`, `monthly_budget_usd` (rédaction IA, saisie en euros),
  `created_at`, `updated_at`. Une veille **n'est pas une routine** : elle lance une commande, jamais un tour
  d'agent. Toute lecture filtre `user_id` (+ `workspace_id`) ; purge à la suppression du compte.
- **jarvis_watch_snapshots** — **le dernier instantané d'une veille** (F-230 / SF-230-02, migration `186`) :
  `user_id`, `watch_id` (FK cascade, unique), `items_json` (liste normalisée `{id, titre, statut, assigne,
  mis_a_jour, dernier_commentaire}`, 500 éléments au plus), `item_count`, `taken_at`. Le passage suivant s'y
  compare : rien n'a bougé ⇒ rien ne se passe.
- **jarvis_watch_runs** — **le journal des passages** (F-230 / SF-230-02, migration `186`) : `user_id`,
  `workspace_id`, `watch_id` (FK cascade), `slot_at`, `trigger_kind` (`SCHEDULED | CATCH_UP | MANUAL`),
  `status` (`BASELINE | NO_CHANGE | CHANGED | FAILED | MISSED_OFFLINE`), `change_count`, `error_code`
  (liste fermée), `duration_ms`, `started_at`, `finished_at`. **Aucun contenu.** Purge à 90 jours.
- **jarvis_watch_alerts** — **les alertes des veilles** (F-230 / SF-230-03, migration `187`) : `user_id`,
  `workspace_id`, `watch_id` (FK cascade), `run_id`, `chantier_number`, `sentence (500)` (rédigée par l'IA via
  `AIProvider` à partir du **diff seul**, ou déterministe si budget/quota/fournisseur font défaut),
  `changes_json`, `change_count`, `ai_written`, `cost_usd`, `opened_at` (mesure D8), `created_at`. Lue par
  Jarvis (F-231) via `GET /api/jarvis/alerts/{id}`. La dépense du mois d'une veille est la somme de
  `cost_usd` depuis le 1er (UTC).
- **jarvis_budgets** — **le plafond de Jarvis d'un compte** (F-244 / SF-244-03, migration `244-jarvis-budgets`) :
  `user_id` (clé), `monthly_cap_eur` (numeric(10,2) ; sans ligne : `app.jarvis.budget.monthly-cap-eur`, 150 €),
  `apply_on_byok` (le plafond bloque aussi en BYOK), `alert_80_sent_month` (`YYYY-MM`, alerte 80 % unique par mois),
  `updated_at`. États NONE / ALERT (80 %) / SOFT (100 % : « Je la lance ? ») / HARD (2 ×) sur le total du mois de
  `jarvis_usage_days`. `GET|PUT /api/jarvis/budget`, `POST /api/jarvis/budget/confirm` sous le seul principal ; purge
  nommée à la suppression du compte.
- **jarvis_usage_days** — **une journée du mode Jarvis par compte** (F-231 / SF-231-01, migration `190`) : `user_id`,
  `usage_day` (unique avec `user_id`), `chars_spoken` + `speech_cost_usd` (la voix de Jarvis : sert le **plafond
  mensuel en euros** `app.jarvis.voice.monthly-budget-eur`), `sessions`, `spoken_seconds`, `wakes` (mesure d'adoption
  D9, SF-231-05, `GET /api/admin/jarvis/measure`), `updated_at`. **Aucun contenu** (ni texte ni audio).
  F-233 / SF-233-04 (migration `197`) : `stt_stream_seconds` + `stt_stream_cost_usd` (l'écoute en flux, comptée à la
  durée de session) ; le plafond mensuel somme lecture **et** écoute. F-233 / SF-233-11 (migration `199`) :
  `conversation_idle_ends` (retours au repos de la conversation mains libres après un long silence, événement `IDLE_END`).
  F-234 / SF-234-11 (migration `234`) : la mesure d'intérêt de l'écran vivant (D16), **sans contenu** — `scenes_shown`,
  `scenes_generic`, `scene_counts` (« S3=12;S5=4 », identifiants de scène seulement, validés par motif),
  `nodes_lit`, `node_touches`, `sober_on`, `show_requests` ; événements `SCENES` / `TOUCH` / `SOBER` de
  `POST /api/jarvis/usage`, lus par `GET /api/admin/jarvis/measure` (`scenes`).
  F-235 / SF-235-01 (migration `235-jarvis-usage-fast-brain`) : `fast_brain_calls`, `fast_brain_cost_usd` — le
  cerveau rapide de Jarvis, son **plafond mensuel propre** `app.jarvis.fast-brain.monthly-budget-eur` (20 €).
  F-239 / SF-239-12 (migration `239-jarvis-usage-opus`) : `opus_turns`, `opus_cost_usd` — les tours Opus nés de
  Jarvis (`via = JARVIS`), comptés à leur fin ; lus en euros par `GET /api/jarvis/costs` (compteur visible).
  F-244 / SF-244-01 (migration `244-jarvis-usage-parts`) : `stt_utterance_seconds` + `stt_utterance_cost_usd` (la
  retranscription, séparée du flux), `dictation_seconds` + `dictation_cost_usd` (la dictée de repli depuis `/jarvis`),
  `mail_cost_usd`, `agenda_cost_usd` (F-242 / F-243). `totalCostUsd()` couvre tout ; l'assiette du plafond voix =
  lecture + flux + retranscription + dictée. Les tours Opus Jarvis **coupés** y sont aussi comptés.
- **jarvis_turn_timings** — **un tour vocal chronométré** (F-233 / SF-233-01, migration `196`) : `user_id`,
  `workspace_id` (nul si sujet d'autrui), `created_at`, `listen_mode` (`BATCH|STREAM|CONV_BATCH|CONV_STREAM`, SF-233-11), `stt_provider`, `tts_provider`,
  `tool_turn`, marques en ms depuis la fin de parole (`speech_ms`, `transcript_ms`, `reaction_ms`, `sent_ms`,
  `first_token_ms`, `first_oral_sentence_ms`, `first_audio_byte_ms`, `first_sound_ms`, `done_ms`), compteurs
  d'interruption (`interruptions_detected|restored|confirmed`, `acknowledgements`, `false_triggers`). **Aucun
  contenu.** Purge à 90 jours. Lu par `GET /api/admin/jarvis/latency` (ADMIN, ses propres tours).
  F-235 / SF-235-07 (migration `235-jarvis-turn-timings-brain`) : `brain` (`FAST|FAST_DELEGATED|OPUS`),
  `fast_model`, `fast_first_token_ms`, `grounding_trips`, `fillers_removed`, `repeats_removed`,
  `imitations_removed`, `forced_delegation`, `delegation_reason` (liste fermée), `correction` — lus par
  `GET /api/admin/jarvis/fast-brain/measure` (ADMIN, ses propres tours). Toujours **sans contenu**.
  F-239 / SF-239-02 (migration `239-jarvis-turn-timings-rejected`) : `rejected_kind` (liste fermée `empty|noise|
  hallucination|no_voice|implausible`) et `rejected_chars` (longueur) — une parole refusée par la porte de parole
  réelle de l'écran, aucun tour lancé. **Jamais le texte.**
  F-240 / SF-240-01 (migration `240-jarvis-turn-timings-spoken`) : `spoken_words`, `spoken_chars`, `spoken_ms`
  (réponse dite, hors annonce), `announce_words` (annonce avant outils), `oral_cut` (garde des 35 mots),
  `invitation` (invitation ciblée « ↪ » dite), `depth_reached` (1 dit, 2 essentiel, 3 détail), `depth_via`
  (`voix|toucher`) — lus par `GET /api/admin/jarvis/latency` (bloc `spoken`). **Jamais le texte.**
- **jarvis_oral_bench_runs** — **un passage du banc de la parole** (F-240 / SF-240-02, migration
  `240-jarvis-oral-bench-runs`) : `user_id`, `started_at`, `status`, `report_json` (longueurs de la ligne 🎙,
  invitations, verdicts du juge, coût ; jeu fictif). ≤ 20 par compte. Lancé par `POST /api/admin/jarvis/oral-bench`
  (ADMIN, plafond 3 €), lu par `GET /api/admin/jarvis/oral-bench/{id}` sous `user_id`.
- **jarvis_audio_captures** — **un énoncé de Jarvis gardé pour le banc d'écoute** (F-239 / SF-239-03, migration
  `239-jarvis-audio-captures`) : `user_id`, `created_at`, `storage_key` (audio WAV dans le stockage objet sous
  `atelier/{userId}/jarvis-captures/`), `seconds`, `listen_mode`, `provider`, `stream_text`, `final_text`,
  `corrected_text` (SF-239-06). **ADMIN seulement, sur interrupteur explicite** (`jarvis_preferences.capture_audio`,
  faux par défaut) ; ≤ 200 par compte, purge à 7 jours, effacement à l'extinction et à la suppression du compte. Lu par
  `GET /api/admin/jarvis/captures` (ses propres captures).
- **jarvis_bench_runs** — **un passage du banc du cerveau rapide** (F-239 / SF-239-13, migration
  `239-jarvis-bench-runs`) : `user_id`, `started_at`, `status`, `report_json` (rapport sans parole du compte). Avant,
  l'état vivait dans la mémoire d'un pod (404 une fois sur deux avec deux replicas). ≤ 20 par compte. Lu par
  `GET /api/admin/jarvis/fast-brain/bench/{id}` sous `user_id`.
- **diagram_renders** — **les schémas conservés** (F-237 / SF-237-03, migration `237-diagram-renders`) : `id`,
  `user_id` (FK `users`, cascade), `workspace_id` (FK `workspaces`, cascade), `call_id` (appel `render_diagram`),
  `chantier_number` (chantier courant au rendu), `engine` (`mermaid|cloud|drawio`), `title`, `spec_json` (la `spec`
  telle que reçue), `code` (Mermaid), `svg_key` / `png_key` / `drawio_key` (S3 `diagrams/{u}/{ws}/{id}.*`, effacés
  avec le sujet), `created_at`. Écrit **après** un rendu réussi, au mieux (jamais une cause d'échec) ; outil et
  description inchangés. Lu par l'index des pièces (`diag:<id>`) et `GET /api/jarvis/pieces/diag:<id>/image|spec`
  sous `user_id`. **F-238 / SF-238-07** (migration `238-diagram-renders-graph`, additive) : `graph_json` (graphe
  d'architecture `ArchitectureGraph` v1, JSON compact ≤ 64 Kio, `null` pour Mermaid), `graph_version` (smallint),
  `node_count` / `zone_count` / `edge_count` (listes sans charger le JSON). Rangé avec la ligne (jamais sans dépôt
  réussi) ou calculé **une fois** à la première lecture `GET /api/jarvis/pieces/diag:<id>/graph` (mise à jour
  conditionnelle `graph_json is null` sous `user_id`).
- **jarvis_voice_choices** — **la voix de Jarvis choisie à l'audition** (F-233 / SF-233-07, migration `198`) :
  `user_id`, `provider` (`openai|elevenlabs`), `voice` (nom ou identifiant), `label` (lettre entendue), `chosen_at`.
  Le plus récent du compte fait foi (`JarvisVoiceService.current(userId)`), sinon la configuration. Purgé à la
  suppression du compte.
- **jarvis_companions** — **un compagnon Android appairé** (F-232 / SF-232-03, migration `194`) : `user_id`, `label`, `pairing_code_hash` + `pairing_expires_at` (code à usage unique, effacé à l'échange), `token_hash` (unique ; jeton dédié qui n'ouvre QUE `GET /api/runner/jarvis/announcements`, en-tête `X-Jarvis-Token`), `paired_at`, `last_seen_at` (échéance glissante 60 j), `revoked_at`, `created_at`. Empreintes SHA-256 seulement. Index `(user_id, via, created_at)` ajouté sur `atelier_messages` pour la relève des annonces.
- **jarvis_state_facts** — **le registre d'état du poste** (F-247 / SF-247-02, migration `247-02`) : une ligne par `user_id` + `host_id` (client) + `object_key` + `attribute`, mise à jour en place ; `value_sealed` / `previous_value_sealed` scellés (`PortraitSeal`), `observed_at` = heure de la sortie d'outil, `source` (`TOUR`, `NOTE`, `RELEVE`, `VEILLE`), `confidence` (`HAUTE`, `MOYENNE`), `object_kind` (dont `ACCESS`, amendement F-248). Index `(user_id, host_id, observed_at desc)`, `(user_id, host_id, object_kind, observed_at desc)`, unique de clé, motifs PostgreSQL pour le préfixe. 10 000 faits / client, purge nocturne (30 j).
- **jarvis_state_settings** — le réglage du registre par client (F-247 / SF-247-02) : ligne absente = tout activé (D3) ; couper purge.
- **jarvis_conversation_captures** — **les captures de conversations lues** (F-247 / SF-247-12, migration `247-12`) : `user_id`, `host_id` (client), `workspace_id`, `deposit_id` (unique par compte : jamais lu deux fois), `platform` (`TEAMS`, `MAIL`, `AUTRE`), `title`, `deposited_at`, `status` (`LUE`, `NON_CONVERSATION`, `ILLISIBLE`), `line_count`, `cost_usd`. L'image n'y est **jamais** : elle ne vit que dans `async_jobs.payload_bytes`, effacée en fin de travail. Index `(user_id, host_id, deposited_at desc)`. Rétention 90 j (réglable), purge à la coupure du client.
- **jarvis_capture_lines** — les messages recopiés d'une capture (F-247 / SF-247-12/13) : `capture_id` (FK, cascade), `user_id`, `host_id`, `workspace_id`, `position`, `speaker` (rapproché des interlocuteurs F-180), `speaker_known`, `said_at` (résolu par la passerelle), `said_at_approx` (« vers »), `text` en clair (D13), `embedding vector(1536)` (PostgreSQL seulement, hnsw). Index `(user_id, host_id, said_at desc)`, `(user_id, workspace_id, said_at desc)`, `(capture_id)`. Hors `atelier_messages` (D14).
- Colonnes ajoutées par F-247 : `jarvis_usage_days.capture_cost_usd`, `notes_cost_usd`, `conversation_reads` ; `jarvis_watches.purpose` (`ALERT`/`STATE`, SF-247-07), `run_times` élargi à 128 ; `jarvis_state_settings.releve_setup_at` (SF-247-08).
- Colonnes ajoutées par F-273 / SF-273-01 (migration `273-01`) : `jarvis_watches.last_error_code` (32, codes fermés `probe_*`/`host_offline`), `last_error_message` (500, extrait de sortie masqué), `last_error_at` — la dernière erreur d'un test ou d'un passage, effacée au succès suivant et à la reproposition.
- **jarvis_state_coverage** — couverture des extracteurs (F-247 / SF-247-04) : `user_id`, `obs_day`, `form`, `calls`, `covered`, `facts` ; aucun contenu.
- **async_jobs** — **la file durable générique** (F-247 / SF-247-03, migration `247-03`) : `kind` libre (`STATE_EXTRACT`…), `priority`, `payload` (références, JSON texte), `payload_bytes` (effacé à toute fin), `status` (`PENDING`→`RUNNING`→`DONE`/`FAILED`/`DROPPED`), bail multi-pod (`lease_owner`, `lease_until`), recul (`available_at`). Prise `FOR UPDATE SKIP LOCKED` (index partiel PostgreSQL). Purge : `DONE` 7 j, `FAILED`/`DROPPED` 30 j.
- **jarvis_state_syncs** — **« Synchroniser » un client** (F-247 / SF-247-16, migration `247-16`) : un passage par client (`user_id`, `host_id`) et sa progression **persistée** (l'écran la relit ; quitter l'écran n'arrête rien) : `status` (`RUNNING`, `DONE`, `CANCELLED`), `phase` (1 historique des tours, 2 captures déjà déposées, 3 relevé du jour), `step` (chaîne de tranches `async_jobs` `STATE_SYNC` : un travail d'étape périmée est abandonné), `note` (`TURN`, `HOST_OFF`, `READING`), curseur `(cursor_at, cursor_id)`, et par phase `pN_status`, `pN_total`, `pN_done`, `pN_facts`, `pN_ms`, `pN_detail` (+ `p2_read`, `p2_cost_usd`). `active_host` = `host_id` tant que le passage est actif : contrainte unique `(user_id, active_host)` = un seul passage actif par client. Index `(user_id, host_id, started_at desc)`. SF-247-17 (migration `247-17`) : phase **4 « Constats sur l'historique »** (jouée juste après l'historique, sans le poste) : `p4_status`, `p4_total` (sorties estimées), `p4_done`, `p4_facts` (écrits), `p4_kept` / `p4_rejected` (garde de citation), `p4_calls`, `p4_errors`, `p4_est_chars`, `p4_est_calls`, `p4_ms`, `p4_cost_usd`, `p4_envelope_eur` (enveloppe ponctuelle du passage, défaut 20 €), `p4_detail`.
- **jarvis_state_notes_seen** — **les sorties déjà constatées** (F-247 / SF-247-17, migration `247-17`) : `user_id`, `host_id`, `fingerprint` (SHA-256 du corps de la sortie, jamais la sortie), `created_at` ; PK `(user_id, host_id, fingerprint)`. Une sortie constatée (rattrapage ou fil de l'eau) n'est jamais relue. `jarvis_usage_days.notes_catchup_cost_usd` : coût du rattrapage, au budget Jarvis, hors plafond mensuel des constats.
- **jarvis_companion_openings** — **les sessions Jarvis émises aux compagnons** (F-232 / SF-232-05, migration `246`) : `user_id`, `companion_id`, `purpose` (`OPEN` ouverture au mot, `UNLOCK` déverrouillage pour un « oui », `RENEW`), `locked` (téléphone verrouillé à l'émission), `created_at`. Mesure seulement : aucun contenu, aucun jeton. Index `(user_id, created_at)`. La session elle-même est un JWT de 30 min à portée `jarvis-compagnon` (claims `cid`, `lk`), bornée par le filtre JWT à `JarvisCompanionScope`.
- **workspaces.jarvis_thread_user_id** — **le fil Jarvis** (F-245 / SF-245-01, migration `245-workspaces-jarvis-thread`)
  : `NULL` pour tout espace ; égal à `user_id` sur l'unique fil Jarvis du compte (contrainte `UNIQUE`). Sans poste,
  cible `SANDBOX`, ni renommable ni supprimable, hors univers, routines et « Hébergé ».
- **workspaces.jarvis_releve_host_id** — **le sujet dédié au relevé** (F-247 / SF-247-18, migration
  `247-18-workspaces-jarvis-releve`) : `NULL` partout ; égal à `host_id` sur l'unique sujet « Jarvis — relevé » du poste
  (contrainte `UNIQUE`), cible `RUNNER` à la racine. La mise en place du relevé y tourne, jamais dans un sujet de travail
  du PO. Hors liste des sujets, `listByHost`, univers et activité de Jarvis ; supprimé avec le poste.
- **atelier_messages — la ligne-lien** (F-245 / SF-245-03, migration `245-atelier-messages-link`) : `role = LINK`
  dans le fil Jarvis quand une délégation part vers un sujet ou un chantier ; `ref_workspace_id` (sujet du même
  `user_id`), `ref_chantier_number`, `ref_message_id` (la réponse d'Opus), `link_status` (`EN_COURS`, `FAIT`,
  `ECHEC`). `NULL` pour tout autre message. Rejouée à Opus en texte court « [Transmis à …] » ; jamais dans la mémoire
  du jour (`via` nul). Lue par `GET /api/jarvis/thread/today` (SF-245-04).
- **atelier_messages.via** — **l'origine d'un message** (F-231 / SF-231-06, migration `191`) : `JARVIS` pour une
  demande dite à la voix dans l'écran Jarvis **et** la réponse de ce tour, `NULL` sinon. Donnée d'affichage : marque
  « 🎙 via Jarvis », encart « Pendant ton absence » (`GET /api/workspaces/{id}/jarvis/absence`), point de situation,
  compteur « À envoyer (n) » (`GET /api/jarvis/to-send`).
- **atelier_messages.brain** — **le cerveau qui a tenu le message** (F-235 / SF-235-04, migration
  `235-atelier-messages-brain`) : `FAST` = échange tenu par le cerveau rapide de Jarvis (parole + réponse), écrit
  dans le fil pour l'écran mais **jamais rejoué** comme un tour (il parvient à Opus par une note du message
  suivant : append-only, cache intact) ; `DELEGATED` = demande d'un tour Opus lancé par une délégation ; `NULL`
  sinon. Exposé par `GET /chat` et l'encart d'absence (SF-235-06) ; le compagnon n'annonce pas les `FAST`.
- **jarvis_preferences** — **les préférences de Jarvis d'un compte** (F-235 / SF-235-09, migration
  `235-jarvis-preferences`) : `user_id` (clé), `humour` (`NONE|LIGHT`, « léger » par défaut sans ligne),
  `updated_at`. Choisit la variante **figée** de la consigne système du cerveau rapide et de la personnalité
  jointe au message des tours Opus vocaux (D18). `GET/PUT /api/jarvis/preferences`. Purgé à la suppression du
  compte.
- **jarvis_portraits** — **le portrait de Jarvis d'un compte** (F-241 / SF-241-01, migration `241-jarvis-portraits`) :
  `user_id` (clé), `sections_enc` (JSON des sept sections datées, **scellé** par `ByokKeyCipher`), `portrait_enabled`
  (D20), `version` (incrémentée à chaque écriture du portrait ou d'un souvenir : clé de rechargement du bloc injecté),
  `updated_at`, `last_interview_at`, `last_checkin_at` (relance D15), `interview_offered_at`, `interview_offers`
  (cadence D13). `/api/jarvis/portrait` sous le seul principal ; **aucun accès administrateur** ; « Tout effacer » et
  la suppression du compte : suppression physique.
- **jarvis_souvenirs** — **les souvenirs du portrait** (F-241 / SF-241-01, même migration) : `id`, `user_id` (index),
  `text_enc` (scellé, 200 caractères au plus en clair), `sensitive`, `noted_on`, `source` (`VOIX|ECRAN|ENTRETIEN`),
  `created_at`. 30 au plus par compte ; numérotés `S<n>` dans le bloc ; jamais enregistrés sans consentement (📌).
- **jarvis_allusions** — **la trace des allusions de Jarvis** (F-241 / SF-241-04, migration `241-jarvis-allusions`) :
  `id`, `user_id` (index avec `at`), `at`, `kind` (`ALLUSION|HUMOUR`), `spontaneous`, `topic_enc`, `phrase_enc`
  (scellés). Les 10 dernières sur 30 j partent dans le **message** du cerveau rapide (jamais la consigne) ; purge à
  60 j ; vidée avec le portrait. `jarvis_turn_timings` gagne `portrait_on`, `portrait_blocked`, `personal_allusion`
  (jamais de texte).
- **jarvis_mail_accounts** — **les boîtes mail reliées à Jarvis** (F-242 / SF-242-01, migration `242-jarvis-mail-accounts`) :
  `id`, `user_id`, `address` (unique par `user_id`), `label`, `provider` (`GOOGLE`), mot de passe d'application
  **chiffré** par `ByokKeyCipher` (`encrypted_data_key`, `cipher_iv`, `ciphertext`, patron `user_git_credentials`),
  `secret_last4`, `status` (`OK|AUTH_FAILED|PAUSED`), `last_ok_at`, `last_error`, `auth_failures`, position de relève
  (`inbox_uidvalidity`, `inbox_last_uid`), `next_poll_at`, `lease_until` (bail entre pods), `created_at`. Deux au plus
  par compte. `/api/jarvis/mail/accounts` (relier = test IMAP + SMTP **avant** écriture ; le secret n'est jamais
  renvoyé) ; « Révoquer » et la suppression du compte effacent la boîte, ses courriers et ses actions.
- **jarvis_mail_items** — **le cache du courrier** (F-242 / SF-242-02, migration `242-jarvis-mail-items`) : `id`,
  `user_id`, `account_id`, `uid`, `uidvalidity` (unique avec `account_id`), `message_id`, `thread_ref`, `sealed`
  (en-têtes + extrait ≤ 2 000 caractères, **scellés** ; le corps complet n'est **jamais** stocké, il est relu par IMAP),
  `received_at`, `has_calendar` (F-243), `bulk` (indice de règle), `flags`, `triage`
  (`A_TRAITER|A_LIRE|A_IGNORER|EN_ATTENTE`), `triage_reason`, `triaged_at`, `briefed_at`, `created_at`. Écrit par la
  relève **serveur** (aucune IA sans neuf) sous le `user_id` de la boîte ; trié par le cerveau rapide (lot sans outil,
  balisage non fiable) ; purge à 30 jours. `jarvis_usage_days` gagne `mail_polls`, `mail_polls_empty`, `mail_fetched`,
  `mail_triage_corrected` (migration `242-jarvis-usage-mail`, compteurs seuls).
- **jarvis_mail_items (F-249 / SF-249-01, migration `249-01`)** — seconde source : `source` (`IMAP` | `DEPOT`),
  `host_id` (le poste = le client d'un mail déposé), `body_sealed` (corps texte ≤ 8 000 caractères **scellé**, seul
  moyen de relire un mail déposé) ; `account_id` devient **nullable** (nul pour un dépôt). Index
  `(user_id, host_id, message_id)` pour le dédoublonnage.
- **jarvis_mail_deposits** — **le journal des dépôts Outlook** (F-249 / SF-249-01, migration `249-01`) : `id`,
  `user_id`, `host_id`, `content_hash` (SHA-256 du fichier ; unique avec `user_id, host_id`), `item_id`, `outcome`
  (`ACCEPTED|DUPLICATE|IGNORED`), `deposited_at`. Aucun nom de fichier, aucun contenu. Purge à 30 jours.
- **jarvis_mail_subject_links** — **les mails déposés rattachés aux sujets** (F-249 / SF-249-03, migration `249-03`) :
  `id`, `user_id`, `item_id`, `workspace_id`, `host_id`, `reason` (`FIL|TICKET|MOTS`, sans IA), `created_at` ; unique
  (`item_id`, `workspace_id`).
- **jarvis_notices** — **les annonces d'interface** (F-249 / SF-249-03, migration `249-03`) : `id`, `user_id`,
  `host_id`, `workspace_id`, `kind` (`MAILS_ON_SUBJECT|MORNING_RECAP|DEPOSIT_REMINDER|MEETING_SOON|IGNORE_OFFER`),
  `dedup_key` (unique par compte : une annonce par sujet qui cumule), `display_text`, `speech_text`, `link`,
  `item_count`, `created_at`, `updated_at`, `expires_at`, `seen_at`, `spoken_at`. **Jamais** un message de conversation.
  Purge 7 jours après échéance. F-272 / SF-272-05 : genre `DELEGATION_DONE`, clé `delegation:<id>` — la réponse d'une
  délégation de Jarvis, dite à la reprise si l'écran ne l'a pas dite (12 h).
- **jarvis_delegations** — **les délégations de Jarvis, partagées entre les pods** (F-272 / SF-272-01, migration
  `272-01`) : `id`, `user_id`, `delegation_id` (unique par compte), `subject_id`, `chantier`, `subject_name`, `label`,
  `demande` (reformulation jointe au message du tour Opus), `link_id` (ligne-lien du fil Jarvis), `created_at`,
  `taken_at` (prise atomique, un seul tour, tous pods), `finished_at`. Balayage chaque minute (offre non prise > 2 min,
  prise non finie > 2 h : close, ligne-lien « échec » / « interrompu »), purge > 7 jours et à la suppression du compte.
  Sans clé étrangère.
  **F-270 / SF-270-01 (migration `272-70`)** : `origin` (`DELEGATION` | `DIRECT` — tour vocal en fond annoncé par l'écran),
  `phase` (`THINKING`, `EXECUTING` au premier outil qui agit sur le poste, `QUEUED` — commande enchaînée, SF-270-04),
  `outcome` (`DONE`, `FAILED`, `CANCELLED`, `WAITING_YES`). Lu par `GET /api/jarvis/works` avec les courses de
  `chantier_autonomy_runs` (lues, jamais recopiées) ; une commande `QUEUED` jamais libérée est abandonnée après 30 min.
- **jarvis_client_mail_settings / jarvis_client_mail_hosts / jarvis_client_mail_reminders** — **le rappel du soir**
  (F-249 / SF-249-05, migration `249-05`) : réglages par compte (`reminder_time` 18:30, `reminder_max` 3,
  `reminder_every_minutes` 45, `weekdays_only`, `meeting_alert_minutes` 10) ; clients actifs (`user_id`, `host_id`
  unique, `reminder_enabled`, créé au premier dépôt) ; rappels du jour (`user_id`, `host_id`, `reminder_day` unique,
  `sent_count` avancé par `UPDATE` conditionnel, `deposited_at` qui fait taire).
- **jarvis_client_meetings / jarvis_meeting_alerts** — **l'agenda des clients et les alertes avant réunion** (F-249 /
  SF-249-04, migration `249-04`) : occurrences (J-1 → J+60) des invitations Outlook/Teams lues sans IA dans les mails
  déposés (`user_id`, `host_id`, `ical_uid`, `recurrence_id`, `starts_at`, `ends_at`, `all_day`, `sealed`, `status`,
  `source_received_at`, `mail_item_id`), fusionnées dans la vue d'agenda F-243 (« Outlook <client> ») ; alertes déjà
  données (`user_id`, `alert_key` = UID|début, unique). Purges : 7 j après la fin, 2 j pour les alertes.
- **jarvis_mail_ignore_offers / jarvis_mail_ignore_rules** — **les mails répétitifs** (F-249 / SF-249-06, migration
  `249-06`) : propositions repérées sans IA (`user_id`, `host_id`, `kind` `SENDER|SUBJECT`, `rule_value`, `sample`,
  `occurrences`, `status` `PENDING|ACCEPTED|DECLINED`, unique par valeur : jamais reproposée) ; règles acceptées
  appliquées **avant toute IA** aux mails déposés du client (`user_id`, `host_id`, `kind`, `rule_value`, `sample`).
- **jarvis_mail_actions** — **les actions de courrier qui engagent** (F-242 / SF-242-06, migration
  `242-jarvis-mail-actions`) : `id`, `user_id`, `account_id`, `workspace_id` (le fil Jarvis), `kind`
  (`SEND|DELETE|ARCHIVE_BULK`), `payload` (scellé), `summary` (la reformulation dite), `status`
  (`PENDING|CONFIRMED|EXECUTED|CANCELLED|EXPIRED|FAILED`), `created_at`, `expires_at` (10 min),
  `confirmed_by_message_id`, `executed_at`, `error`. Exécutée **seulement** si le message suivant de l'utilisateur
  dans ce fil est un « oui » de la liste fermée, vérifié par la passerelle ; aucun point d'accès ne confirme.
- **jarvis_calendar_feeds** — **les agendas lus par Jarvis** (F-243 / SF-243-01, migration `243-jarvis-calendar-feeds`) :
  `id`, `user_id`, `label`, `url_hash` (SHA-256 de l'adresse, unique par `user_id`), adresse iCal secrète **chiffrée**
  par `ByokKeyCipher` (`encrypted_data_key`, `cipher_iv`, `ciphertext`), `secret_last4`, `status` (`OK|BROKEN`),
  `etag`, `last_modified`, `content_hash` (corps inchangé ⇒ aucune analyse), `event_count`, `last_ok_at`, `expanded_at`
  (fenêtre glissante), `last_error`, `next_poll_at`, `lease_until` (bail), `created_at`. Relève serveur 15 min, **sans
  IA** ; garde anti-SSRF (`https://calendar.google.com` seulement) ; l'adresse n'est jamais renvoyée.
- **jarvis_calendar_events** — **le cache des occurrences** (F-243 / SF-243-01, migration `243-jarvis-calendar-events`) :
  `id`, `user_id` (index avec `starts_at`), `feed_id`, `ical_uid`, `recurrence_id`, `starts_at`, `ends_at`, `all_day`,
  `sealed` (titre, lieu, description courte **scellés**), `status` (`CONFIRMED|TENTATIVE`), `created_at`. Fenêtre J-1 →
  J+60 (ical4j : `RRULE`, `EXDATE`, `RECURRENCE-ID`, fuseaux), remplacée en bloc quand le flux change, purge J-7. Lue
  par l'outil `agenda` du cerveau rapide et `GET /api/jarvis/calendar/events` (fusion sans doublon d'`UID`).
  `jarvis_usage_days` gagne `calendar_polls`, `calendar_polls_unchanged` (migration `243-jarvis-usage-calendar`).
- **jarvis_calendar_grants** / **jarvis_calendar_oauth_states** / **jarvis_calendar_actions** — **l'écriture dans
  l'agenda Workspace** (F-243 / SF-243-03, migration `243-jarvis-calendar-grants`) : le droit OAuth (client Internal,
  portée `calendar.events`, jeton de rafraîchissement **chiffré**, `account`, `client_kind`, `scope`, `granted_at`,
  `revoked_at`, unique par `user_id` + `account`) ; le parcours OAuth en cours (empreinte du `state`, `user_id`,
  empreinte du témoin du navigateur, vérificateur PKCE scellé, usage unique, 10 min) ; les poses en attente
  (`grant_id`, `workspace_id` = fil Jarvis, `kind` `CREATE|ACCEPT|DECLINE`, `mail_item_id`, `payload` scellé, `summary`,
  `status`, `expires_at` 10 min, `confirmed_by_message_id`, `google_event_id`), exécutées **seulement** sur un « oui »
  vérifié du message suivant de l'utilisateur dans ce fil (patron `jarvis_mail_actions`) ; `sendUpdates=none`, aucun
  invité.
- **jarvis_calendar_proposals** — **les rendez-vous repérés dans les mails** (F-243 / SF-243-04, migration
  `243-jarvis-calendar-proposals`) : `id`, `user_id`, `account_id`, `mail_item_id`, `personal_box`, `kind`
  (`INVITATION|CANCELLATION|PROPOSAL|ASK`), `ical_uid`, `starts_at`, `ends_at`, `all_day`, `in_calendar` (même `UID`
  déjà lu), `sealed` (titre, lieu, expéditeur), `status` (`OPEN|SAID|DONE|DISMISSED|EXPIRED`), `briefed_at`,
  `created_at`, `expires_at` (début du rendez-vous). `.ics` analysé **sans IA** (invités jamais lus), date écrite
  repérée au tri et résolue par la passerelle ; une proposition à la fois au bref ; **rien n'est posé** depuis cette
  table. Purge avec la boîte et le compte.
- **jarvis_fast_verdicts** — **le verdict d'une réponse provisoire** (F-252 / SF-252-02, migration `252-02`) : `id`,
  `user_id`, `speculation_id` (unique avec `user_id`), `adopted`, `text` (la retranscription de référence), `created_at`.
  Déposé par un pod, lu par celui qui tient le flux (attente ≤ 8 s), consommé puis supprimé ; purge des orphelins > 1 h.
  `jarvis_turn_timings` gagne `prep_ms`, `speculation`, `end_silence_ms`, `anticipations_dropped` (migration `252-01`), puis `empty_diagnostic` (F-253 / SF-253-06, migration `253-06` : cause d'un tour vide, sans contenu).
- **jarvis_listen_traces** — **le journal de l'écoute** (F-233 / SF-233-15, migration `250-01`) : `id`, `user_id`,
  `page_id` (une ouverture de `/jarvis`), `page_version` (empreinte du `main-*.js`), `companion`, `seq`, `at_ms`
  (depuis l'ouverture), `event` (`[a-z0-9_]`), `state`, `mode`, `detail` (≤ 120, liste blanche technique),
  `repeat_count`, `created_at`. **Aucun contenu** (ni texte dit ou entendu, ni audio). Écrit par
  `POST /api/jarvis/listen-trace` (portée compagnon), ≤ 100 événements/lot, ≤ 20 000 lignes/24 h/compte ; lu en SQL
  filtré `user_id` ; purge quotidienne > 7 j.
- **interlocuteurs** — **les interlocuteurs d'un poste** (F-180 / SF-180-03, migration `160`) : une
  personne dont on attend quelque chose, normalisée. `id`, `user_id`, `host_id` (NOT NULL — un terminal
  hébergé garde le texte libre), `display_name (120)`, `normalized_name (120)` (unique par `user_id` +
  `host_id`), `variants` (graphies reconnues, une par ligne, 20 au plus), `role`, `team`, `radar_person_id`
  (lien `radar_people` du même poste), `distinct_from` (« deux personnes »), `created_at`, `updated_at`.
  `terminal_actions.interlocuteur_id` y renvoie (résolution à l'inscription, reprise idempotente au
  démarrage). Toute lecture filtre `user_id` + `host_id` ; purge à la suppression du compte.
- **acces_obtenus** — **le registre des accès** (F-180 / SF-180-04, migration `161`) : ce qui a été obtenu,
  pour ne plus le redemander. `id`, `user_id`, `host_id` (nul pour un terminal hébergé : la portée est alors
  `workspace_id`), `workspace_id`, `system (120)`, `normalized_system`, `account (120)`, `obtained_at`,
  `granted_by (120)`, `interlocuteur_id`, `expires_at`, `subject_id`, `action_id`, `note (300)`, `created_at`,
  `updated_at`. **Aucun secret** : `AccesSecretGuard` refuse tout mot de passe ou jeton avant écriture. Joint
  **compact** au message du tour (jamais à la consigne système). Purge : compte, terminal hébergé supprimé.
- **app_requests** — **le registre des besoins de l'application** (F-205 / SF-205-01, migration `163`) : un bug ou une évolution de l'application signalé depuis un terminal (outil `signaler_besoin`, administrateur). `id`, `user_id`, `workspace_id` (sans clé étrangère : le besoin survit au terminal), `message_id`, `kind` (`BUG | EVOLUTION`), `title (200)`, `description (8000)` (les mots de l'utilisateur), `reformulation`, `observed_context`, `status` (`PROPOSE | EN_ATTENTE | CADRE | REJETE | LIVRE`), `feature_ref` (`F-123`), `created_at`, `updated_at`, `recorded_at`. Lecture : `id + user_id (+ workspace_id)` ; routes `/api/admin/app-requests` ; purge du compte.
- **app_request_attachments** — **les pièces d'un besoin** (F-205 / SF-205-01, migration `163`) : `id`, `request_id` (cascade), `user_id`, `seq`, `name`, `content_type`, `size_bytes`, `source_path` (dépôt du terminal), `storage_key` (`besoins/{id}/{n}-{nom}` dans le stockage objet de la gateway), `copy_status` (`PENDING | COPIED | FAILED`), `copy_error`, `created_at`. Copie asynchrone au clic [Enregistrer] ; objets effacés avec le compte.
- **terminal_actions** (évolutions F-180) : `merged_into_id`, `duplicate_dismissed_at` (158), `categorie`,
  `qui` (159), `interlocuteur_id` (160), `registry_dismissed_at` (161), `due_at` (162), `chantier_number` (180,
  F-227 : le chantier du sujet sous lequel l'attente est rangée ; nul = « au fil de l'eau » ; reprise des attentes
  ouvertes nées sous un seul chantier ouvert).

- **provider_cost_reports** — **la facture du fournisseur, jour par jour** (F-224 / SF-224-02, migration `181`) :
  `id`, `report_day (date)`, `kind` (`COST` = montant facturé du jour, `KEY` = consommation d'une clé API chiffrée à la
  grille), `api_key_id` (vide pour `COST`), `api_key_label`, `amount_usd`, `input_tokens`, `output_tokens`,
  `fetched_at` ; unique `(report_day, kind, api_key_id)`. Donnée de **plateforme** (la facture de l'organisation),
  relue chaque jour par l'API d'administration (clé `APP_ANTHROPIC_ADMIN_KEY`), lue par l'administrateur seul.
- **usage_turns.kind** (migration `181`) : `TOUR` (défaut) ou `ANNEXE` (aide, lecture raisonnée, index de la carte).

- **atelier_turn_measures** — la **mesure par tour** d'agent (F-188 / SF-188-03) : `user_id`, `workspace_id`, `host_id`, `model`, `occurred_at`, `duration_ms`, `iterations`, `stop_cause`, contexte maximal et cumulé par passe, réécriture du cache (1re passe, puis suivantes), totaux de tokens, recherches web, refus et attentes « poste occupé », `chantier_number` (fil, F-221) ; depuis F-229 / SF-229-01 (migration 184), la **divergence du ruban** d'un tour à l'autre : `ribbon_fingerprint` (JSON `[[hachage SHA-256 tronqué à 16 hex, taille], …]`, 4 000 blocs au plus), `prefix_divergence_index`, `prefix_lost_chars`, `prefix_divergence_cause` (8 valeurs fermées) et `replay_cut_chars` — toutes nullables, comparées au tour précédent du même fil (`user_id`, `workspace_id`, `chantier_number`). **Des nombres et des hachages seulement, aucun contenu.** Rétention de 180 jours (purge quotidienne) ; purge à la suppression du compte. Requêtes de lecture : `docs/ops/mesure-par-tour.md`. Depuis F-305 / SF-305-01 (migration `305-01`) : `system_hash` et `tools_hash`, empreintes de la consigne et des outils envoyés, sans contenu.
- **atelier_thread_systems** — la **consigne système figée** d'une conversation (F-305 / SF-305-02, migration `305-02`) : `user_id`, `workspace_id`, `turn_mode` (clé primaire : une par terminal et par mode), `system_text`, `shared_prefix_chars` (partie commune, F-301), `directives_chars` (longueur des directives de la passerelle, qui refigent quand elles changent), `thread_started_at` (frontière de fil), `updated_at`. Renvoyée à l'identique pour que le fournisseur garde le raisonnement ; les changements sont annoncés dans le message du tour. Lecture filtrée par `user_id`, purge avec le terminal et avec le compte. Coupe-circuit : `APP_ATELIER_FREEZE_SYSTEM=false`.

- **runner_pairing_codes / runner_tokens** — identité du runner (F-38 / SF-38-01, migration `047` ;
  clef passée de `workspace_id` à `host_id` par F-48 / SF-48-01, migration `064`).
  Deux tables neuves. Le **runner** est un second type de porteur d'identité, authentifié par jeton
  et non par JWT utilisateur ; il ouvre (SF-38-02) une connexion sortante pour exécuter les outils de
  l'agent sur une machine connectée. **Aucun secret en clair** : seul le `SHA-256 (hex)` du code
  d'appairage et du jeton est stocké.
  - `runner_pairing_codes` : `id (uuid)`, `user_id (uuid)`, `host_id (uuid)`, `code_hash (varchar 64)`,
    `expires_at`, `consumed_at`, `created_at`. Index `code_hash`. Code court, TTL 5 min, usage unique,
    **un seul par machine**.
  - `runner_tokens` : `id (uuid)`, `user_id (uuid)`, `host_id (uuid)`, `token_hash (varchar 64, unique)`,
    `label (varchar 100)`, `expires_at`, `revoked_at`, `last_seen_at`, `created_at`. Index `(user_id, host_id)`.
    TTL 30 j, révocable. Isolation `user_id` sur toutes les lectures/gestions.
  - `RunnerIdentity` vaut `(tokenId, userId, hostId)` : le **projet** ne fait plus partie de
    l'identité, il voyage **par appel** dans le champ `project` de la trame `tool_call`, et donne au
    runner le **dossier de départ** du tour (F-48 / SF-48-02). **Ce n'est plus une borne depuis
    F-73 / SF-73-01** : le confinement a été retiré partout, parce qu'il n'existait déjà pas pour
    `bash` (seul le `cwd` passait par la garde, jamais la commande). Ce qui s'interpose est la porte
    de confirmation, le journal d'audit, le coupe-circuit — et ce que l'application **dit** (ADR-019).
  - Endpoints **`POST /workspaces/{id}/runner/pairing-code`**, **`GET/DELETE /workspaces/{id}/runner/tokens`**
    (JWT, gardés par l'accès Atelier Gold/ADMIN) et **`POST /runner/pair`** (sans JWT : le code d'appairage
    est la credential), ce dernier servi par une **chaîne de sécurité Spring dédiée** `@Order(1)`
    `securityMatcher("/runner/**")` — la chaîne principale reste inchangée (ADR-016).

- **workspaces — cible d'exécution** (F-38 / SF-38-05, décision D1, migration `048`). Le workspace
  d'Atelier gagne une **cible d'exécution** : `SANDBOX` (les outils s'exécutent dans le bac à sable du
  fournisseur ou sur le stockage objet — comportement historique) ou `RUNNER` (les outils s'exécutent
  sur la machine de l'utilisateur, via le canal de SF-38-02 — WebSocket, ou long-polling HTTP en repli
  depuis SF-38-09). Strictement **symétrique de la
  source `ARCHIVE`\|`GIT`** de la migration `043`. **Aucune table nouvelle** : une colonne de dimension
  ajoutée à `workspaces`.
  - Colonne : `execution_target (varchar 16, défaut `SANDBOX`, non nul)`. Le `defaultValue` explicite
    laisse **toutes les lignes existantes dans le comportement d'avant F-38**. Réversible (`dropColumn`).
    **Aucun secret** : le jeton runner vit haché dans `runner_tokens`.
  - En cible `RUNNER`, `AtelierChatService.runLoop` route ses **quatre outils fichiers** (`list_files`,
    `read_file`, `write_file`, `search_files`) vers le runner de l'utilisateur au lieu du stockage objet,
    et expose en plus l'outil **`bash`** (SF-38-07) — jamais en cible `SANDBOX`. Les **Managed Agents sont
    refusés** dans ce mode (D2 : ils exécutent chez Anthropic, impossible à rerouter) → `409
    execution_target_runner`. Le garde-fou « projet Git en lecture seule » ne vaut plus que pour
    `SANDBOX` : un projet `GIT` + `RUNNER` est légitime (le dépôt est cloné sur la machine).
  - **`workspaces.agent_ask_before_bash`** (migration `044`, F-33 ; défaut inversé par la migration
    `073`, F-73) : **`true` par défaut**, et le passage en cible `RUNNER` **n'y touche pas**. La
    décision D7 de SF-38-08 forçait la colonne à `true` à chaque bascule et en refusait la
    désactivation (`409 execution_target_runner`) ; SF-38-20 a rouvert la désactivation, **F-47 /
    SF-47-04** a retiré le forçage et mis le défaut à `false` (ADR-018), puis **F-73 / SF-73-02** a
    **réarmé le défaut** (ADR-019) : ce `false` avait été pris quand le confinement du runner
    paraissait exister — il n'existait pas pour `bash`, et il est retiré. Le forçage à la bascule,
    lui, **reste retiré** : réarmer dans le dos de qui a éteint resterait réarmer dans son dos. La
    porte reste **réglable par projet** ; le **journal d'audit** et le **coupe-circuit** restent non
    désactivables. Le coupe-circuit `POST /workspaces/{id}/runner/kill` **ramène la cible à
    `SANDBOX`**, sans modifier ce réglage.
  - **Limite connue, assumée par le PO (ADR-019)** : cette porte ne couvre que `bash`. Les quatre
    outils fichiers ne demandent rien — un `read_file` sur un `.env` ou `~/.ssh/id_rsa` part chez le
    fournisseur dans le contexte du tour, et **plus aucune exclusion de secrets** ne s'y oppose côté
    runner (`ExclusionRules.DEFAULT_DENY` supprimée ; le filtre restant n'élague que le listage).
  - Endpoint **`PUT /workspaces/{id}/execution-target`** (JWT, accès Atelier, `requireOwned` d'abord :
    **404** sur le workspace d'autrui, **400** sur valeur inconnue) ; `executionTarget` est exposé en champ
    **additif** dans le détail et la liste des workspaces.
  - **Limite de production tracée** : le routage n'utilise que `findLocal()` (la socket runner doit vivre
    sur le pod qui tient le tour) et la porte de confirmation est en mémoire — le mode `RUNNER` suppose
    un **replica unique ou une affinité d'ingress**. `NOTIFY` (plafonné à 8 000 octets) ne peut pas
    relayer du contenu de fichier entre pods.

- **runner_disconnects** — **le journal des ruptures** (F-161 / SF-161-03, migration `134`). Table
  neuve, **une ligne par fermeture de canal**, jamais par battement : un enregistrement toutes les
  30 s et par poste noierait le signal, alors qu'une rupture est rare — c'est ce qui la rend
  intéressante.
  - `runner_disconnects` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `host_id (uuid, NOT NULL)`,
    `cause (varchar 32, NOT NULL)`, `transport (varchar 16, NOT NULL)`, `lived_ms (bigint)`,
    `silent_ms (bigint)`, `close_status (varchar 120)`, `calls_in_flight (int, NOT NULL)`,
    `created_at (timestamptz, NOT NULL)`. Index `(user_id, host_id, created_at)`.
  - **Cinq causes**, toutes déjà distinguées par le code et jusque-là **jetées** : `ARRET_PROPRE`
    (le runner a raccroché, le cas sain), `INACTIVITE` (le long-polling n'interroge plus),
    `REMPLACE` (une reconnexion a pris la place — le poste **revient**, il ne part pas),
    `SOCKET_FERMEE`, `SOCKET_MUETTE`. Les deux **transports** sont séparés parce qu'ils ne tombent
    pas pour les mêmes raisons : un proxy d'entreprise coupe les longs POST bien avant une socket.
  - **Pourquoi une table et pas des logs** : CloudWatch garde les logs quelques jours et ne se
    joint à rien. La question à laquelle il faudra répondre — « ce poste décroche-t-il plus que les
    autres, et à quelle heure ? » — demande de croiser avec `runner_audit` et `usage_turns`.
  - **Ce que la table ne fait pas** : corriger. Le cadrage F-161 §6 refuse de deviner la cause des
    déconnexions ; cette table **mesure**, pour qu'un jour on répare sur des faits.
  - `calls_in_flight` est relevé **avant** la fermeture, qui termine tous les appels en vol : après,
    il n'y aurait plus rien à compter — or c'est le seul chiffre qui dise si la rupture a tué un tour.

- **runner_audit** — journal d'audit du runner (F-38 / SF-38-08, décision D11, migration `049`).
  Table neuve, **une ligne par appel d'outil terminé** sur la machine de l'utilisateur et par appel
  **refusé avant émission** (validation d'action). Clef de corrélation `call_id` = l'identifiant
  `tool_use` du fournisseur : la même clef relie la trame WebSocket, l'événement SSE de confirmation
  et la ligne d'audit.
  - `runner_audit` : `id (uuid)`, `user_id (uuid)`, `workspace_id (uuid, **nullable** depuis F-48)`,
    `host_id (uuid, nullable)`, `token_id (uuid, nullable)`,
    `call_id (varchar 64)`, `tool (varchar 32)`, `target (varchar 1000)`, `outcome (varchar 16)`,
    `error_code (varchar 32)`, `exit_code (int)`, `duration_ms (bigint)`, `bytes (bigint)`,
    `created_at`. Index `(user_id, workspace_id, created_at)` et `(user_id, host_id, created_at)`.
  - Le journal **conserve le projet** (F-48 / SF-48-01) : il doit continuer de dire *quel projet* a
    exécuté quoi, même si le runner appartient désormais à une machine. `workspace_id` devient
    nullable parce que certains gestes visent la machine entière — le coupe-circuit, par exemple ;
    les rattacher à un projet arbitraire serait un mensonge dans le seul document censé dire la
    vérité.
  - **Ce que la table ne contient jamais** : aucun contenu de fichier, aucune sortie de commande,
    aucun message d'erreur du runner (un message peut porter un fragment de chemin de la machine ;
    un code d'erreur, jamais). Les lectures d'amorçage de la consigne système sont **agrégées en une
    seule ligne** (`tool = bootstrap`) plutôt qu'une par fichier.
  - Endpoints **`GET /workspaces/{id}/runner/audit`** (journal, `limit` borné à `[1..200]`),
    **`POST /workspaces/{id}/runner/kill`** (coupe-circuit : révocation de tous les jetons, coupure
    de la liaison, retour en cible `SANDBOX`) et **`POST /workspaces/{id}/chat/confirm`** (réponse à
    une demande d'autorisation de la boucle Assistant) — JWT, gardés par l'accès Atelier.
    L'écriture d'audit est **hors transaction et non bloquante** pour la boucle tool-use.

- **runner_diag_events** — journal de **diagnostic** du runner (F-132 / SF-132-02, migration `114`).
  Table neuve, **un événement de diagnostic structuré et expurgé par ligne**, remonté par le runner
  dans la trame `runner_diag` (SF-132-01) sur le WebSocket existant. On y range des **formes et des
  états** — état du Chrome managé (`REACHABLE`/`LAUNCHED`/`UNREACHABLE`/`NO_BROWSER`), verdict de la
  sonde Teams, cycle de vie de la capture (tailles : octets audio, nb images), ticks de la Vigie,
  erreurs (type + message court). Distinct de `runner_audit` (qui trace les appels d'outils) : ici
  c'est la **plomberie** Vigie/Teams, invisible du serveur jusqu'ici.
  - `runner_diag_events` : `id (uuid)`, `user_id (uuid, NOT NULL)`, `host_id (uuid, NOT NULL)`,
    `level (varchar 8 — DEBUG/INFO/WARN/ERROR)`, `category (varchar 32)`, `code (varchar 64)`,
    `message (varchar 500, nullable)`, `fields (varchar 2000, nullable — JSON compact de scalaires)`,
    `observed_at (timestamptz, nullable — horloge runner)`, `created_at`. Index
    `(user_id, host_id, created_at)` (isolation + tri) et `(created_at)` (purge TTL).
  - **Ce que la table ne contient jamais** (invariant, poste **client/banque**) : aucun secret,
    aucune URL brute (seulement sa **classe**), aucun chemin sensible, aucun contenu Teams —
    l'**expurgation est faite à la source** (runner, SF-132-01). La gateway borne en plus (longueurs).
  - **Stockage borné** : **anneau par poste** (2000 lignes, les plus anciennes supprimées au-delà) +
    **TTL 7 jours** (purge planifiée nocturne, désactivable). Négligeable sur la RDS partagée.
  - **Isolation** : `user_id` et `host_id` viennent de la **session** runner (`RunnerIdentity`),
    jamais d'un champ du message. Toute lecture filtre sur les deux.
  - Endpoint **`GET /runner-hosts/{hostId}/diag`** (JWT, accès runner + poste possédé → **404**
    sinon ; filtres `level`/`since`/`until`, `limit` borné à `[1..500]`). Lisible par l'assistant
    **via la base** (comme `runner_audit`). L'ingestion est **hors du fil runner et non bloquante**.

- **atelier_permission_rules** — politique de permission des outils de la boucle maison (F-121 /
  SF-121-02, migration `075`). Table neuve, **une ligne par règle** allow/ask/deny persistée par
  workspace/utilisateur — c'est ce qui donne au modèle de permission une mémoire qui survit au tour et
  au redémarrage, là où la porte de confirmation d'avant SF-121-02 repartait de zéro à chaque message.
  - `atelier_permission_rules` : `id (uuid)`, `user_id (uuid)`, `workspace_id (uuid)`,
    `tool (varchar 32)`, `command_prefix (varchar 512, nullable)`, `effect (varchar 8 : ALLOW|ASK|DENY)`,
    `created_at`. Index `(user_id, workspace_id)`.
  - `command_prefix` n'a de sens que pour `bash` : c'est le préfixe de commande couvert par la règle
    (« toujours autoriser cette commande » écrit le **premier mot** de la commande). `null` = règle qui
    porte sur **tout l'outil** (par exemple « toujours autoriser edit_file »). Pour `bash`, une règle de
    préfixe l'emporte sur une règle d'outil, et le préfixe le plus long gagne.
  - **Résolution** : au défaut d'une règle, la boucle retombe sur son comportement d'avant — `bash`
    demandé selon `agent_ask_before_bash`, une **édition** selon `app.atelier.ask-before-edit`
    (défaut `false`), le reste exécuté. Isolation `(user_id, workspace_id)` sur toute lecture/écriture.
  - Purge : à la suppression du **compte** (`AccountService`) et du **projet** (`WorkspaceService`).

- **atelier_deposited_files** — fichiers déposés dans un terminal (F-115 / SF-115-01, migration `108`).
  Table neuve, **une ligne par fichier déposé** (glisser / coller / trombone), en attente d'un tour :
  c'est ce qui donne au dépôt une mémoire entre le geste de l'utilisateur et le tour suivant, dont la
  consigne portera le **chemin** (SF-115-03) — jamais le binaire.
  - `atelier_deposited_files` : `id (uuid)`, `user_id (uuid)`, `workspace_id (uuid)`,
    `path (varchar 1024)`, `size_bytes (bigint)`, `created_at`, `consumed_at (nullable)`,
    `message_id (uuid, nullable)` (F-169 / SF-169-02, migration `136`). Index
    `(user_id, workspace_id)` et `(message_id)`.
  - `message_id` (F-169 / SF-169-02) : le message utilisateur (`atelier_messages.id`) auquel ce
    dépôt a été **explicitement joint** quand l'envoi a désigné ses pièces jointes
    (`AtelierChatRequest.attachedDepositIds`). **NULL** pour les dépôts consommés par la **fenêtre
    temporelle** historique (SF-115-03) — le lien fichier ↔ message n'existe que pour un envoi qui l'a
    déclaré. Posé **après** la persistance du message ; sert le rendu des pièces jointes dans la bulle
    au rechargement (`GET /chat` expose `files` = chemin + taille par message). Le binaire ne repasse
    **jamais** par le message (Provider-First : l'agent lit par `read_file`).
  - `path` est le chemin **relatif** où l'agent lira le fichier : `entrees/<nom>` (workspace hébergé,
    octets bruts en S3) ou `.atelier/entrees/<nom>` (poste, écrit par le runner en transfert découpé
    via le nouvel outil `write_file_bytes`). Le « jamais hors de `entrees/` » est garanti **côté
    gateway** (nom assaini + préfixe fixe + `normalizePath` refusant `..`) ; `PathResolver` du runner
    ne confine pas (décision PO 2026-09-12). `consumed_at` vaut `null` tant qu'aucun tour n'a porté le
    chemin dans sa consigne.
  - Bornes du dépôt (réglables `app.atelier.deposit.*`) : 8 Mio hébergé, 100 Mio poste, 20 fichiers ;
    coupe-circuit `RunnerLiveness` (poste hors ligne → refus nommé). Isolation `(user_id, workspace_id)`
    sur toute lecture ; purge à la suppression du **projet** (`WorkspaceService`).

- **poste_billing** — le **TJM par poste** (F-124 / SF-124-01, migration `109`). Table neuve, **au plus
  une ligne par poste** `(user_id, host_id)` : le taux journalier (€ HT/jour) que l'utilisateur facture
  au client installé sur cette machine. C'est la brique de configuration du suivi de revenu ; le
  **cumul** (jours × TJM) est calculé à la volée (SF-124-02), il n'est pas stocké.
  - `poste_billing` : `id (uuid)`, `user_id (uuid, FK users ON DELETE CASCADE)`, `host_id (uuid, FK
    runner_hosts ON DELETE CASCADE)`, `daily_rate_cents (bigint)`, `created_at`, `updated_at`. Index
    **unique** `(host_id)` et index `(user_id, host_id)`.
  - Le montant est tenu en **centimes** — jamais un flottant en base ; borné à 1 000 000 € HT/jour
    (`PosteBilling.MAX_DAILY_RATE_CENTS`), jamais négatif. Isolation par `requireOwned` avant toute
    écriture ; purge garantie par les FK `ON DELETE CASCADE` (ni le poste ni le compte ne laissent de
    TJM orphelin), comme `host_mail_addresses`.

- **activity_settings** — le **réglage de suivi d'activité** d'un utilisateur (F-124 / SF-124-01,
  migration `109`). Table neuve, **au plus une ligne par `user_id`**. Aujourd'hui un seul champ : le
  **mois de départ** du cumul. Absente, le défaut applicatif vaut `2025-09` — le cumul se lit toujours.
  - `activity_settings` : `id (uuid)`, `user_id (uuid, FK users ON DELETE CASCADE)`,
    `start_month (varchar 7, 'YYYY-MM')`, `created_at`, `updated_at`. Index **unique** `(user_id)`.

- **cra_entries** — le **CRA déclaré** (F-124 / SF-124-02, migration `110`). Table neuve, **au plus une
  ligne par `(user_id, host_id, year_month)`** : les jours travaillés déclarés sur un poste pour un
  mois. **Seuls les CRA déclarés sont stockés** ; le « supposé » (mois complet automatique) est calculé
  à la volée par `RevenueService` (aucune ligne — l'absence est signifiante). La table est **l'entrée du
  calcul du cumul** : créée et **lue** en SF-124-02 ; son chemin d'**écriture** (extraction IA du message
  NL par `CraService`/`CraController`, `POST /activity/cra`) est livré en **SF-124-03** — le modèle
  extrait via l'interface `AIProvider` (Provider-First), la Gateway rapproche le nom à un poste possédé
  (inconnu → demandé, jamais deviné), valide (jours ≤ jours ouvrés, 0,5, mois courant par défaut) et
  persiste. Renvoyer un CRA pour un mois **écrase** l'ancien (unicité sur la clé).
  - `cra_entries` : `id (uuid)`, `user_id (uuid, FK users ON DELETE CASCADE)`, `host_id (uuid, FK
    runner_hosts ON DELETE CASCADE)`, `year_month (varchar 7, 'YYYY-MM')`, `days (numeric(4,1)` —
    demi-journées admises), `created_at`, `updated_at`. Index **unique** `(user_id, host_id, year_month)`
    et index `(user_id, host_id)`.
  - **Le calcul du cumul** (`RevenueService`, SF-124-02), par (poste avec TJM, mois) du mois de départ
    au mois courant : CRA déclaré → jours déclarés (**déclaré**) ; sinon mois passé → jours ouvrés du
    mois (lun–ven hors fériés France, calculés — `WorkdayCalendar`/`FrenchHolidays`, **supposé**) ; sinon
    mois courant non déclaré → **0** (un mois inachevé ne gonfle pas le total). Montants en centimes.
    `GET /activity/revenue` rend par poste `{tjmCents, cumulCents, declaredCents, supposedCents}` et les
    totaux tous clients. Aucun appel fournisseur, aucun quota consommé.

- **meetings** — l'**artefact « réunion »** (F-128 / SF-128-01, migration `111`). Table neuve : une
  réunion Teams rejointe et capturée depuis un poste, isolée `(user_id, host_id)`. Le bouton
  **« Rejoindre & capturer »** de la Vigie crée la ligne et ordonne au runner d'ouvrir l'URL **dans le
  Chrome managé** (F-122, tool `teams_meeting_join` — hors catalogue agent, appelé directement par
  `TeamsMeetingService` via `RunnerToolGateway.teamsRead`). **Gateway-First** : le backend orchestre, il
  ne capture ni ne transcrit. **DRAPEAU SF-128-01** : les octets média (audio onglet + micro) sont
  capturés en SF-128-02 ; ici `state=RECORDING` signifie « session ouverte / onglet rejoint ». La
  rétention est **active** (SF-128-07) : au-delà de `retention_days`, les médias lourds (audio + images)
  sont purgés et `media_purged_at` horodaté, l'artefact et le transcript étant conservés.
  - `meetings` : `id (uuid)`, `user_id (uuid, FK users ON DELETE CASCADE)`, `host_id (uuid, FK
    runner_hosts ON DELETE CASCADE)`, `subject_id (uuid, nullable — pointeur vers radar_subjects, sans
    FK, même choix que le registre du Radar)`, `title (varchar 300, nullable)`, `meeting_url (varchar
    2048, **nullable depuis la migration 124** — F-147 / SF-147-02 : une réunion née d'un enregistrement
    déposé n'a pas d'URL de visio ; l'absence EST l'information, et lui inventer une adresse serait un
    mensonge stocké)`, `state (varchar 20 — JOINED/RECORDING/PAUSED/STOPPED/FAILED — JOINED ajouté SF-128-16)`,
    `consent_acknowledged (boolean)`, `in_call (boolean NOT NULL défaut false — SF-128-16, migration 117 :
    vrai si l'utilisateur est réellement en réunion au join ; l'UI n'active « Démarrer l'enregistrement »
    que si vrai)`,
    `retention_days (int, défaut 30, borne applicative [1;365])`, `capture_ref (varchar 200, nullable)`,
    `audio_key (varchar 300, nullable — SF-128-02, migration 112)`, `audio_bytes (bigint, nullable)`,
    `image_count (int, nullable — SF-128-03, migration 113)`,
    `transcript (text — SF-128-04, migration 115, texte horodaté)`, `transcript_status (varchar 20 NOT
    NULL défaut NONE — NONE/PENDING/TRANSCRIBING/TRANSCRIBED/FAILED)`, `transcript_lang (varchar 20,
    nullable)`, `transcript_error (varchar 500, nullable)`,
    `external_transcript (text — SF-128-20a, migration 121 : LA TRANSCRIPTION DU CLIENT apportée par
    l'utilisateur, avec les vrais noms, stockée telle quelle — distincte de transcript ; docx mis à plat)`,
    `external_transcript_source (varchar 200, nullable — libellé, défaut « Transcription externe (client) »)`,
    `external_transcript_format (varchar 10, nullable — TEXT/VTT/DOCX)`, `external_transcript_added_at
    (timestamptz, nullable)`,
    `media_purged_at (timestamptz, nullable — SF-128-07, migration 116 : instant de purge des médias lourds)`,
    `card_promoted_at (timestamptz, nullable — F-147 / SF-147-03, migration 125 : quand les faits durables
    ont été rangés dans la carte du poste ; NULL = le geste reste à faire, et il est rappelé)`,
    `card_facts_written (int, nullable — combien y ont été écrits ; 0 signifie « analysée, rien de durable »
    et compte comme FAITE, sinon la réunion se rappellerait indéfiniment — la boucle supprimée par F-125)`,
    `started_at`, `ended_at (nullable)`, `created_at`, `updated_at`. Index `(user_id, host_id,
    started_at)`. Endpoints `/api/vigie/hosts/{hostId}/meetings` (create=« Rejoindre »/capture-start=
    « Démarrer l'enregistrement », SF-128-16 /stop/pause/resume/list/get),
    remontée du **texte** d'un enregistrement déposé `POST /api/runner/teams/meetings/{meetingId}/local-transcript`
    (F-147 / SF-147-02 — jeton runner, couple compte/poste pris DANS LE JETON, option Teams exigée ; corps
    JSON `{text, failure}` : sans texte, la réunion porte l'échec plutôt que de rester vide en silence),
    lecture des médias `…/{meetingId}/audio` (Range/téléchargement) et `…/{meetingId}/images[/{imageId}]`
    (SF-128-10), transcription `…/{meetingId}/transcribe` (POST, opt-in) + `…/{meetingId}/transcript`
    (GET) (SF-128-04), exploitation `…/{meetingId}/insights` + `…/{meetingId}/ask` (POST) (SF-128-05),
    rangement dans la carte du poste `…/{meetingId}/promote-to-card` (POST) (SF-128-11), push des actions
    vers le Radar `…/{meetingId}/actions-to-radar` (POST) (SF-128-06), purge manuelle
    des médias `…/{meetingId}/media` (DELETE) (SF-128-07),
    transcription externe (client) `…/{meetingId}/external-transcript` (PUT texte / POST fichier /
    GET texte / DELETE) (SF-128-20a) ;
    gardés par le droit Teams + possession du poste + activation Vigie.
  - **Transcription (SF-128-04)** : relais Provider-First `TranscriptionProvider` (impl HTTP compatible
    Whisper, `app.stt.*` **configurable**), **asynchrone** (`TranscriptionWorker` `@Scheduled`),
    **éteinte par défaut** (sans base-url/clé : 503 `stt_not_configured`, aucun octet ne sort). DRAPEAU
    FORT : une fois configuré, l'audio de réunion quitte le poste vers le service STT (sensible en banque).
  - **Exploitation (SF-128-05 ; consolidation SF-128-20b)** : `MeetingExploitationService` (calqué sur
    `RadarManagerAnswerService`) résume/extrait décisions·actions et répond aux questions via l'`AIProvider`.
    Il **consolide jusqu'à trois matières distinctes et balisées** (SF-128-20b) : (1) la **transcription du
    client** (`external_transcript`, SF-128-20a) **prioritaire** — les **vrais noms** n'en viennent que
    d'elle, (2) **notre** transcript (SF-128-04) en complément, (3) les **images clés** en **multimodal**
    (upload Files API → `ProviderAttachment`, ≤6). Les consignes imposent de **tracer la provenance** de
    chaque point et de **signaler les contradictions** (jamais de mélange muet). `MeetingInsights` porte
    `hasTranscript`/`hasExternalTranscript`/`imagesUsed`. Bornes de dépense (troncature par transcription,
    images plafonnées, sortie bornée). Quota + BYOK, contenu = donnée (anti-injection), **rien de persisté**.
  - **Enrichir la carte du poste (SF-128-11)** : `MeetingCardPromotionService` extrait les faits
    **durables** d'une réunion (via l'`AIProvider`, patron SF-128-05) et les **range** dans le bon fichier
    de la carte du poste — destinations = `GovernanceMapDestinations.filesOf` (fichiers `MAP` des paquets
    actifs), écriture read-modify-write via `GovernanceHostFiles` (outils runner **existants**
    `readFile`/`writeFile`, **aucune mise à jour runner**). Geste explicite (`POST …/promote-to-card`) ;
    rien d'écrit si rien de durable / aucune carte active / fichier absent ; rien de persisté.
  - **Actions → engagements Radar (SF-128-06)** : `MeetingActionsToRadarService` pousse les actions
    retenues d'une réunion (SF-128-05) en engagements **`ME_TO_OTHER` (« À faire par moi »)** sur un sujet
    du Radar, avec la **réunion pour preuve** (`RadarEvidence` `TEAMS_MEETING`), **annulables** et remontant
    dans le résumé du matin (F-102). Réutilise le cœur d'engagement `RadarToolExecutor.recordSovereignEngagement`
    (extrait de F-104, partagé avec « Donner la nouvelle ») + `RadarRegistry.recordEvidence` — **pas de
    nouvelle liste de tâches**. Rattachement : `subjectId` de la requête, sinon `meeting.subjectId`, sinon
    `needsSubject` (le consultant désigne un sujet — « le PO reste maître »). Idempotence par
    `extraction_key` ; **aucun appel modèle** (écriture pure), rien de persisté d'autre, aucune migration.
  - **Rétention & purge des médias (SF-128-07)** : `MeetingRetentionWorker` (`@Scheduled`, désactivable)
    → `MeetingRetentionService.purgeExpired` purge les médias lourds (audio + images, via
    `WorkspaceStorage.deletePrefix`) au-delà de `retention_days`, vide `audio_key`/`audio_bytes`/`image_count`
    et horodate `media_purged_at` ; **artefact + transcript conservés**. Idempotent, best-effort, borné.
    Purge manuelle : `DELETE …/media`.
  - **Capture par onglet (Option A, §2bis)** : « Rejoindre & capturer » ordonne au runner
    `teams_meeting_join` (navigue l'onglet Teams du Chrome managé vers l'URL), puis
    `teams_meeting_capture_start` (SF-128-02 : audio onglet + micro mixés, script injecté piloté CDP) ;
    l'arrêt ordonne `teams_meeting_capture_stop` qui remonte l'**audio** (`POST /runner/teams/meetings/{id}/audio`)
    puis les **images clés** du partage (`POST /runner/teams/meetings/{id}/images`) — jeton runner
    (`X-Runner-Token`), isolation re-vérifiée par le contrôleur (`user_id` du jeton + `host_id` du
    terminal Teams possédé + réunion résolue par le triplet). Le média est stocké en objet
    (`teams-meetings/{userId}/{hostId}/{meetingId}/…`), jamais la vidéo pleine. Ces tools runner sont
    **hors du catalogue agent** (commandes d'orchestration de la Vigie, pas des outils du modèle).
    **DRAPEAU** : la capture navigateur est validée sur call réel ; STT (SF-128-04) et exploitation
    (SF-128-05) restent à venir.

- **presentations** — l'**artefact « présentation »** (F-129 / SF-129-02, migration `123`). Table neuve :
  un vrai fichier `.pptx` produit par l'agent sur le terminal (skill `pptx`, SF-129-01) et **capturé**
  dans l'application. Prolonge le patron des pages (F-109) au format PowerPoint. Le fichier vit dans le
  **stockage objet** (`PresentationStore`, préfixe `presentations/{userId}/{presentationId}/…`, réemploi
  de `WorkspaceStorage` — aucun bucket neuf) ; la table n'en porte que la clé et la taille.
  - `presentations` : `id (uuid)`, `user_id (uuid NOT NULL, FK users ON DELETE CASCADE)`,
    `space (varchar 8 — FORGE/VIGIE)`, `host_id (uuid, nullable)`, `workspace_id (uuid, nullable)`,
    `title (varchar 120 NOT NULL)`, `description (varchar 300, nullable)`, `pptx_key (varchar 300 NOT
    NULL)`, `pptx_bytes (bigint NOT NULL)`, `slide_count (int, nullable — nombre d'images du rendu par
    slides, posé par SF-129-03, `null` tant qu'aucun rendu)`, `created_at`, `updated_at`. Index `idx_presentations_place (user_id, host_id,
    space)`. **Isolation** : toute lecture filtre `user_id` (`findByIdAndUserId`) ; un accès croisé est un
    **404**, jamais un 403.
  - **Production/capture** : l'agent écrit un `.pptx` sur le terminal puis appelle l'outil
    `presentation_publish` (`PresentationToolCatalog`/`PresentationToolExecutor`, patron `PageToolExecutor`),
    **sous la garde d'espace** du terminal (droit Forge/Vigie, ouvert d'office à l'ADMIN — `SpaceEntitlementService`).
    La gateway lit le fichier **là où vit le projet** — poste (`read_file_bytes`, par tranches, **outil
    runner existant, aucune mise à jour runner**) ou projet hébergé (`WorkspaceService.readFileBytes`) —,
    valide (extension `.pptx` + en-tête ZIP `PK\x03\x04` + borne `app.presentations.max-pptx-bytes`, défaut
    25 Mo) et range. Accord d'un clic (porte d'autorisation existante). **Gateway-First** : production de
    fichier, **aucun moteur IA** (`AIProvider` non requis). Endpoints `/api/presentations` (GET liste
    `?hostId=&space=`, GET `{id}`, GET `{id}/pptx` téléchargement, GET `{id}/slides/{index}` image PNG,
    DELETE), scellés par `CurrentUser`.
  - **Rendu par slides + visionneuse (SF-129-03, livrée)** : la présentation est **lisible entièrement
    dans l'app**. Le **rendu `.pptx` → une image PNG par slide** tourne **dans le sandbox/terminal** —
    l'agent le produit là où il a produit le `.pptx` (`soffice --headless --convert-to pdf` puis
    `pdftoppm -png`, skill `pptx`) et envoie les PNG **ordonnés** via `presentation_publish` (paramètre
    `slides`). La gateway les lit (`read_file_bytes`, **outil runner existant**), les **borne**
    (`app.presentations.max-slides` défaut 100, `max-slide-bytes` défaut 5 Mo, format **PNG**) ;
    `PresentationService.attachSlides` efface l'ancien rendu, range
    (`presentations/{userId}/{id}/slides/NNNN.png`) et pose `slide_count` ; `GET …/slides/{index}` sert
    l'image PNG (1-based, scellée `user_id`, 404 hors bornes/cross-user). Le front `DeckViewerComponent`
    (overlay) rend la slide courante en grand, les miniatures de toutes les slides, la navigation clavier
    ← →, le plein écran (overlay + Échap) et le téléchargement ; dégradation gracieuse si `slide_count`
    est `null`. **DÉCISION D'INFRA (drapeau)** : **aucun pod LibreOffice permanent** n'est ajouté au
    cluster `legalcase-shared` (à capacité) — cela **amende le cadrage D2** (worker serveur), sur
    instruction PO ; un éventuel worker serveur futur devra être **scale-to-zero, strictement borné et
    validé par le PO** pour la capacité.
  - **Versions (F-280 / SF-280-01, migration `280-01`)** — patron des pages (F-109). Table
    `presentation_versions` : `id (uuid)`, `presentation_id (FK presentations ON DELETE CASCADE)`,
    `user_id (uuid NOT NULL)`, `version (int)`, `pptx_bytes`, `slide_count (null sans rendu)`, `created_at` ;
    unique `(presentation_id, version)`, index `(user_id, presentation_id)`. `presentations.current_version`
    (défaut 1) = la dernière publiée ; `pptx_key`/`pptx_bytes`/`slide_count` reflètent cette version.
    `presentation_publish` avec `presentation_id` crée la **version N+1** immuable (`.pptx` + slides validés
    puis rangés d'un seul geste — `attachSlides` supprimé) sous `presentations/{userId}/{id}/v{N}/…` ;
    `app.presentations.max-versions` (défaut 10) versions conservées, les plus anciennes purgées (ligne +
    objets). Reprise : chaque présentation existante = sa v1 (id de version = id de présentation), objets
    laissés à l'ancienne adresse et relus en repli pour la v1. Lecture : `GET …/versions`,
    `…/slides/{n}?version=N` et `…/pptx?version=N` (`Cache-Control: private, max-age=86400`, contenu
    immuable) ; sans `version` → courante en `no-cache` (**cause du bug `bb2b1f66`** : l'adresse nue était
    gardée une heure par le navigateur, l'ancienne version restait affichée).

- **generated_images** — l'**image décorative générée par IA** (F-142 / SF-142-04, migration `124`).
  Table neuve : le suivi d'une image **décorative** (couverture de deck, ambiance de page) que la
  gateway génère en **relayant** un fournisseur d'images (OpenAI gpt-image / DALL·E). **Cadre d'usage
  strict — décoratif seulement** : jamais un schéma d'architecture, qui reste **diagramme-as-code**
  (SF-142-01/02/03). Le PNG vit dans le **stockage objet** (`GeneratedImageStore`, préfixe
  `generated-images/{userId}/{imageId}/image.png`, réemploi de `WorkspaceStorage` — aucun bucket neuf) ;
  la table n'en porte que la clé, la taille et le coût.
  - `generated_images` : `id (uuid)`, `user_id (uuid NOT NULL, FK users ON DELETE CASCADE)`,
    `space (varchar 8 — FORGE/VIGIE)`, `host_id (uuid, nullable)`, `workspace_id (uuid, nullable)`,
    `prompt (varchar 4000 NOT NULL — la description, donnée de l'utilisateur)`, `size (varchar 16 NOT NULL
    — liste blanche 1024x1024/1536x1024/1024x1536)`, `status (varchar 8 NOT NULL — PENDING/READY/FAILED,
    le statut lisible de la génération)`, `image_key (varchar 300, nullable tant que non READY)`,
    `image_bytes (bigint, nullable)`, `cost_eur (numeric(12,4), nullable — coût journalisé)`,
    `error (varchar 500, nullable — motif d'un échec)`, `created_at`, `updated_at`. Index
    `idx_generated_images_place (user_id, host_id, space)`. **Isolation** : toute lecture filtre `user_id`
    (`findByIdAndUserId`) ; un accès croisé est un **404**, jamais un 403.
  - **Provider Independence** : le code métier dépend de l'interface abstraite **`ImageProvider`** ;
    l'implémentation **`OpenAiImageProvider`** (relais `POST {base-url}/images/generations`, compatible
    OpenAI) est la seule à connaître le fournisseur. Un futur autre fournisseur se branche sans réécriture.
  - **Gateway-First / async borné** : l'agent appelle l'outil **`generate_image`**
    (`ImageToolCatalog`/`ImageToolExecutor`, patron `PresentationToolExecutor`), **sous la garde d'espace**
    du terminal (droit Forge/Vigie, ouvert d'office à l'ADMIN — `SpaceEntitlementService`) + accord d'un
    clic. `ImageGenerationService` borne (prompt, quota compte, nombre par tour), persiste la ligne
    **PENDING** (commitée **avant** l'appel), **relaie** le fournisseur (appel réseau sortant **borné par
    timeout** `app.image.timeout`, hors thread de requête HTTP — jamais un traitement lourd synchrone),
    range le PNG et passe **READY** (ou **FAILED** + motif). Puis l'exécuteur **dépose** le PNG **là où
    vit le projet** — poste (`RunnerToolGateway.writeFileBytes`, **outil runner existant F-115, aucune
    mise à jour runner**) ou projet hébergé (`WorkspaceService.depositHostedFile`) — et rend le **chemin
    insérable** en page (pièce jointe) ou slide (`add_picture`). **Aucun moteur d'images dans le backend**
    (le calcul lourd est chez le fournisseur, Provider-First). **Aucun composant cluster nouveau.**
  - **Clé par secret d'environnement** : `app.image.api-key` (`APP_IMAGE_API_KEY`) vient **exclusivement**
    de l'environnement (jamais dans le repo ni les logs) ; `app.image.base-url` (défaut
    `https://api.openai.com/v1`) et `app.image.model` (défaut `gpt-image-1`) par config — même modèle que
    le STT (F-128) et les embeddings RAG. **Éteint par défaut** : sans clé, aucun octet ne part et l'outil
    répond « non configuré ». Endpoints `/api/generated-images` (GET liste `?hostId=&space=`, GET `{id}`
    statut, GET `{id}/image` PNG, DELETE), scellés par `CurrentUser`. **Aucun composant Angular** (les
    visionneuses page F-109 / slide F-129 affichent déjà l'image insérée).

- **Repli de transport du runner — aucune table** (F-38 / SF-38-09). Le canal runner peut être porté
  par le WebSocket de SF-38-02 **ou** par un long-polling HTTP quand un proxy refuse (ou coupe)
  l'`Upgrade`. **Aucune migration, aucune colonne, aucun type de message nouveau** : les deux
  transports portent les mêmes enveloppes et s'enregistrent avec le **même** record `RunnerConnection`
  (nodeId du pod), de sorte que `GET /workspaces/{id}/runner/status`, `findLocal()` et le routage des
  appels d'outils sont identiques quel que soit le tuyau.
  - Trois endpoints supplémentaires sur la **chaîne dédiée** `/runner/**` (D9, `@Order(1)`) :
    **`POST /runner/poll`** (long-poll ≤ 25 s), **`POST /runner/send`** (une trame ou un lot),
    **`POST /runner/disconnect`**. Ils sont **`permitAll` dans la chaîne runner uniquement** (elle se
    termine par `anyRequest().denyAll()`) et le contrôleur **authentifie lui-même** l'en-tête
    `X-Runner-Token` : refus en **401 générique**, et **jamais** d'`AuthenticatedUser` posé dans le
    `SecurityContext` — un jeton runner n'ouvre aucun endpoint utilisateur. Le jeton ne voyage jamais
    en query (journaux d'accès du proxy et de l'ingress).
  - Le **poll fait office de heartbeat** (`runner_tokens.last_seen_at` rafraîchi à chaque poll et à
    chaque dépôt) ; un canal inactif au-delà de `app.runner.poll.idle-timeout-ms` (90 s) est fermé
    comme une socket coupée (appels en vol terminés en `runner_unavailable`, présence retirée,
    aucun rejeu).
  - **Limite de production inchangée** : le long-polling n'ajoute **aucun** relais inter-pods — un
    canal s'enregistre sur **son** pod, le mode `RUNNER` suppose toujours un replica unique ou une
    affinité d'ingress.

- **Projet qui vit déjà sur la machine — trois colonnes sur `workspaces`, aucune table neuve**
  (F-38 / SF-38-15 migration `052`, SF-38-18 migration `053`, SF-38-27 migration `063`).
  - `workspaces.runner_root_name` (`varchar(255)`, **nullable**) — le **nom** de la racine déclarée
    par le runner à l'appairage, jamais le chemin absolu : la gateway n'apprend pas où le projet vit
    sur la machine, elle sait seulement comment l'appeler à l'écran. C'est le pendant de la source
    `LOCAL` : un projet créé en ne donnant qu'un nom, dont la racine est déclarée par le runner.
  - `workspaces.runner_elevated` (`boolean`, **nullable**, sans défaut) — les **droits** sous
    lesquels le runner tourne, détectés par lui (uid réel, repli sur le nom du compte) et déclarés à
    l'appairage. La gateway ne peut pas les deviner. Nullable **et** sans défaut parce qu'un projet
    antérieur n'a rien déclaré et qu'un runner antérieur à SF-38-18 n'envoie pas le champ — l'absence
    d'information ne doit pas se lire comme « droits ordinaires ». L'écran s'en sert **là où l'on
    autorise une commande** : autoriser `rm -rf build` n'a pas le même poids selon les droits sous
    lesquels elle s'exécutera. **Informatif, jamais une garde** : le runner agit avec les droits du
    compte qui l'a lancé, et démarrer en root n'est pas interdit (usage conteneur).
  - `workspaces.runner_shell` (`varchar(16)`, **nullable**, sans défaut) — le **genre
    d'interpréteur** que le runner a élu au démarrage (`posix`, `powershell` ou `cmd`) et déclaré
    dans sa trame `ready`. La **consigne système** en cible `RUNNER` en dépend : elle dicte au
    modèle une syntaxe d'exploration, et `bash` y est son seul outil pour explorer (SF-39-05) —
    dicter `ls`/`find`/`grep -n` à un poste qui n'a que `cmd.exe` faisait échouer chaque
    exploration. Déclarée dans `ready` et **non** à l'appairage : l'appairage n'a lieu qu'une fois,
    la trame part à chaque connexion. Persistée plutôt que gardée en mémoire parce que la consigne
    est construite par le pod qui sert le message, pas par celui qui porte la socket (HPA
    `min 1 / max 4`). Écriture sous **liste blanche stricte** : une valeur hors des trois genres
    n'entre pas en base.
  - Les trois colonnes suivent l'isolation générale : elles vivent sur `workspaces`, lues et écrites
    sous le `user_id` propriétaire du projet — l'écriture depuis le canal runner se fait sur le
    `workspace_id` de la **session authentifiée**, jamais sur un identifiant lu dans une trame.

- **radar_*** — le **registre du Radar** (F-99 / SF-99-01, migration `081` ; cadrage
  `docs/features/F-99/CADRAGE-le-radar.md` §3-4). Neuf tables, **toutes à `user_id` ET `host_id`
  non nuls** : le Radar d'un poste ne voit jamais celui d'un autre poste, y compris du même
  utilisateur. Aucune clé étrangère (purge explicite, SF-99-05).
  - `radar_subjects` : `name (200)`, `state` (`NEW`, `ADVANCING`, `WAITING`, `BLOCKED`, `DORMANT`,
    `CLOSE_PROPOSED`, `CLOSED`), `next_step (500)`, `due_date`, `last_activity_at`.
  - `radar_subject_aliases` : `subject_id`, `alias`, `normalized` — unique `(user_id, host_id,
    subject_id, normalized)`.
  - `radar_subject_facts` : le **résumé phrase par phrase** (`subject_id`, `position`, `text (500)`).
  - `radar_people` : l'annuaire du poste, unique `(user_id, host_id, source_key)`.
  - `radar_subject_roles` : rôle d'une personne **sur un sujet** (`DECIDES`, `DRIVES`, `EXPERT`,
    `INFORMED`), unique `(user_id, host_id, subject_id, person_id)`.
  - `radar_commitments` : `direction` (`ME_TO_OTHER`, `OTHER_TO_ME`, `INTRODUCTION`), `description`,
    `from/to/other_person_id` (vide = « moi »), `due_date`, `due_deduced`, `status` (`OPEN`, `KEPT`,
    `POSTPONED`, `ABANDONED`), `certainty` (`CERTAIN`, `PROBABLE` — jamais un score),
    `extraction_key` unique par périmètre (idempotence de l'analyse).
  - `radar_evidence` : **la preuve** — `source` (`TEAMS_MESSAGE`, `TEAMS_MEETING`,
    `LOCAL_RECORDING`, `USER_NOTE`, `PASTED_MAIL`), `source_ref`, `occurred_at`, `quote (280)`,
    `deep_link` ; **unique `(user_id, host_id, source, source_ref)`** : une synchro reprise ne duplique
    rien. Des extraits, pas des archives.
  - `radar_evidence_links` : ce que chaque preuve justifie (`target_kind` : `CHRONOLOGY`, `STATE`,
    `NEXT_STEP`, `DUE_DATE`, `SUMMARY`, `COMMITMENT`, `ROLE` ; `target_id`). **Pas de fait sans
    preuve** : le registre (`RadarRegistry`, seule porte d'écriture) refuse toute valeur sans lien.
    Les liens, et non les preuves, portent le sujet : fusion et séparation déplacent des liens.
  - `radar_syncs` : `status`, `started_at`, `finished_at`, `coverage` (JSON, forme fixée par F-100),
    `consumed_tokens`, `reserve_exempt` (booléen ; première synchro d'un client hors réserve — F-107 /
    SF-107-04, migration 094).
  - **Corrections souveraines** (F-99 / SF-99-02, migration `082`) : marques `name_sovereign`,
    `state_sovereign`, `next_step_sovereign`, `due_date_sovereign` sur `radar_subjects` (par champ),
    `sovereign` et `disowned` (« pas moi ») sur `radar_commitments` (pour l'engagement entier). Une
    valeur souveraine n'est **jamais réécrite par une synchro** (`RadarRegistry`). Journal
    `radar_corrections` (`subject_id`, `target_kind`, `target_id`, `action`, `before_values` /
    `after_values` JSON des **seuls champs touchés**, `created_at`, `undone_at`) : toute correction est
    annulable, sauf recouverte par une correction plus récente et active des mêmes champs.
  - **Fusion, séparation, alias** (F-99 / SF-99-03, migration `083`) : `radar_subject_aliases.origin`
    (`SYNC`, `USER`, `MERGE`, `SPLIT`) et `rejected` — un alias refusé est une **consigne de
    rattachement** (« ce nom n'est pas ce sujet ») qu'une synchro ne peut plus proposer ;
    `radar_subjects.merged_into_id` — le sujet absorbé reste comme **trace** (hors listes, écritures de
    synchro redirigées vers la cible). Fusion et séparation **déplacent des liens** (jamais des preuves)
    et sont journalisées (`MERGE`, `SPLIT`) avec la liste exacte de ce qui a bougé, donc annulables.
  - **Clôture d'un sujet** (F-99 / SF-99-04, migration `084`) : sur `radar_subjects`,
    `previous_state`, `close_proposed_at`, `close_rejected_at`, `closed_at`, `dormant_since`,
    `woke_at`, `wake_dismissed_at` ; lien `CLOSE_SIGNAL`. Un signal explicite **propose** (`CLOSE_PROPOSED`),
    l'utilisateur **clôt** (souverain), le silence **met en sommeil** à 21 jours (`RadarDormancyWorker`,
    nuit, balayage par périmètre `(user_id, host_id)`) et **ne clôt jamais** ; une activité postérieure
    à la clôture **réveille** (`woke_at`) sans rouvrir. Gestes journalisés : `CLOSE`, `CONFIRM_CLOSE`,
    `REJECT_CLOSE`, `DISMISS_WAKE`.
  - **Nourrir le Radar** (F-104 / SF-104-01, migration `096`) : `radar_corrections.evidence_id`
    (nullable, index `(user_id, host_id, evidence_id)`) — la **preuve** d'une correction dite par
    l'utilisateur à un agent muni des **outils Radar** (`RadarToolCatalog` / `RadarToolExecutor` :
    `radar_find_subject`, `radar_update_subject`, `radar_close_subject`, `radar_add_engagement`,
    `radar_mark_engagement`, `radar_merge_subjects`). La preuve est la **parole de l'utilisateur**
    (`USER_NOTE`, ou `PASTED_MAIL` daté du courriel), jamais un paramètre du modèle ; chaque écriture est
    une correction souveraine journalisée, marquée de sa preuve, rangée dans la chronologie. Actions
    ajoutées : `CREATE_SUBJECT` et `ADD_COMMITMENT`, annulables tant que l'objet n'a rien reçu d'autre.
    Garde : terminal Teams d'un poste activé dans la Vigie, droit Vigie.
  - **Lien sujet ↔ projet** (F-106 / SF-106-06, migration `097`) : `radar_subject_projects`
    (`user_id`, `host_id`, `subject_id`, `workspace_id`, `origin` `USER`|`PROPOSED`, `state`
    `CONFIRMED`|`PROPOSED`|`REFUSED`, `created_at`) — **unicité `(subject_id, workspace_id)`**, index
    `(user_id, host_id, workspace_id)` et `(user_id, host_id, subject_id)`. Le projet doit appartenir au
    même poste (`WorkspaceService.listByHost`, terminaux exclus). Déclaré sur la page sujet (souverain) ou
    **proposé** par l'analyse (`RadarProjectProposer`, appelé par `RadarExtractionWriter`) quand un
    message qui prouve le sujet nomme un projet ou son dossier (mot entier, ≥ 3 caractères, jamais le nom
    du poste) ; une proposition n'est qu'une question. **Délier = refuser** : la ligne reste `REFUSED` et
    n'est jamais reproposée. API Vigie : `GET|PUT|DELETE /radar/hosts/{hostId}/subjects/{id}/projects[/{workspaceId}]`,
    `GET /radar/hosts/{hostId}/project-subjects` (passerelle « N sujets dans la Vigie » de la Forge).
    Purgé avec le Radar du poste et le compte.
  - **Purge et export** (F-99 / SF-99-05, migration `085`) : `radar_purges` (`reason` : `MISSION_CLOSED`,
    `VIGIE_REMOVED`, `USER_REQUEST`, `HOST_DELETED` ; `purged_at`, `subjects_count`, `evidence_count`) —
    **trace sans contenu**. La purge supprime en masse toutes les lignes `radar_*` du périmètre ; elle
    est déclenchée par l'utilisateur (confirmation explicite, export Markdown proposé avant), par la
    **suppression du poste** (`RadarHostLifecycleListener`, même transaction) et par la **suppression du
    compte** (`AccountService`). Export et purge ne demandent pas le droit d'option : récupérer et
    effacer ses données ne dépend pas d'un abonnement.
  - **File d'analyse** (F-101 / SF-101-01, migration `089`) : `radar_analysis_batches` — les lots
    d'échanges remontés par la synchro (contrat d'entrée : `docs/features/F-101/SF-101-01-la-file-d-analyse.md`),
    unique `(user_id, host_id, batch_key)`, `sync_id`, `status` (`PENDING`, `PROCESSING`, `DONE`,
    `DEFERRED`, `FAILED`, `EXPIRED`), tentatives, échéance, `payload` = **texte brut, mis à NULL dans la
    transaction qui écrit les faits** ou à `expires_at` (7 jours au plus), compteurs (échanges,
    messages, retenus, sujets rattachés / créés) et **six compteurs de jetons** (tri, extraction, cache).
    `radar_analysis_leases` : le **bail** d'analyse d'un poste (`owner`, `leased_until`), unique
    `(user_id, host_id)` — un seul traitement par poste, tous pods confondus. Les deux tables sont
    effacées par la purge du Radar.
  - **Relance due** (F-101 / SF-101-04, migration `090`) : sur `radar_commitments`, `last_evidence_at`
    (preuve la plus récente, tenue par le registre) et `follow_up_due_on` — **recalculé par rappel
    d'entité à chaque écriture** : « j'attends des autres » ouvert et non désavoué → premier jour ouvré
    après l'échéance, sinon 3 jours ouvrés après la dernière preuve ; `NULL` sinon. Index
    `(user_id, host_id, follow_up_due_on)`.
  - **Réglages Radar d'un poste** (F-100 / SF-100-01, migration `086`) : `radar_host_settings`, unique
    `(user_id, host_id)` — `verification` (JSON des quatre cases de la **vérification guidée** : session,
    conversations, réunions, transcriptions ; des compteurs et des états, jamais un titre, un nom ou une
    adresse) et `verified_at`. Effacée par la purge du Radar.
  - **Planification de la synchro du soir** (F-100 / SF-100-02, migration `087`) : sur
    `radar_host_settings`, `enabled`, `client_authorized_at` (autorisation du client confirmée, §14),
    `sync_time` (`HH:mm`, 22:00 par défaut), `time_zone` (IANA, `Europe/Paris` par défaut),
    `last_slot_date` (dernier créneau traité, date locale), `missed_slot_at` (créneau manqué en attente de
    rattrapage) et **`running_sync_id` — le verrou : une seule synchro par poste, pris par mise à jour
    conditionnelle**. Sur `radar_syncs`, `trigger_kind` (`SCHEDULED`, `MANUAL`, `CATCH_UP`),
    `scheduled_for`, `heartbeat_at` (abandon après 15 min sans battement) et `progress` (JSON borné).
  - **Résumé du matin par courriel** (F-110 / SF-110-04, migration `103`) : sur `radar_host_settings`,
    `morning_email` (option par client, `false` par défaut) et `morning_email_sync_id` (dernière synchro du soir
    traitée ; posée à l'activation, puis **prise par mise à jour conditionnelle** — un seul courriel par synchro).
    `RadarMorningMailWorker` → `RadarMorningMail.runOnce()` : droit Vigie + client dans la Vigie, dernière synchro
    `SCHEDULED`/`CATCH_UP` terminée `SUCCEEDED`/`PARTIAL`, analyse posée (ou > 2 h), écartée au-delà de 18 h ;
    courriel `MORNING_SUMMARY` mis en file dans `client_emails` (même transaction que le marqueur) vers
    `resolveRecipient` — phrases et compteurs de `RadarBriefService`, relances dues, lien `/vigie/{hostId}`.
  - **Collecte incrémentale** (F-100 / SF-100-03, migration `088`) : `radar_sync_cursors` — **où la
    collecte en est, par fil et par poste** (`source` `TEAMS` / `DEPOT`, `conversation_ref`, `kind`,
    `cursor_at`), unique `(user_id, host_id, source, conversation_ref)` ; le curseur n'avance qu'une fois le
    lot accepté par la file d'analyse, et ne recule jamais. `radar_thread_rules` — ce que l'utilisateur a
    dit d'un fil (`IGNORE` : ignorer ce fil ; `READ_CHANNEL` : lire ce canal en entier), unique
    `(user_id, host_id, conversation_ref, rule)`, correction souveraine. Les deux sont purgées avec le Radar.

- **pages / page_versions** — les **pages** (F-109 / SF-109-01, migration `098` ; cadrage
  `docs/features/F-109/CADRAGE-F-109-les-pages.md`). `pages` : un document HTML rendu par l'agent,
  rattaché à son **lieu** (`space` `FORGE`|`VIGIE`, `host_id` nullable, `workspace_id` nullable),
  `title` (120), `description` (300), `current_version`. `page_versions` : une ligne par version conservée
  (`version` unique par page, `size_bytes` HTML **et** pièces jointes, `attachment_count`). FK `users`
  et `pages` en cascade ; index `(user_id, host_id, space)`, `(user_id, workspace_id)`, `page_versions(user_id)`.
  **Contenu hors base**, dans le stockage objet de l'Atelier sous `pages/{userId}/{pageId}/v{N}/`
  (`index.html`, `files/{nom}`). Bornes : 8 Mo par version, 500 Mo par compte, 10 versions par page
  (les plus anciennes purgées). **Service en origine opaque** : `Content-Security-Policy: sandbox
  allow-scripts allow-popups` (jamais `allow-same-origin`), `connect-src 'none'`, `form-action 'none'`,
  CDN en liste close (`PageContentPolicy`). L'écran lit une page par **ticket signé** (HMAC, clé dérivée
  du secret JWT, 10 min, non-JWT) sur `GET /p/{jeton}/**` — **la seule route ouverte sans compte**.
  - **Partage et journal** (F-109 / SF-109-05, migration `099`) : `page_shares` (`page_id` FK cascade,
    `user_id`, **`token_hash`** SHA-256 unique — le jeton de 32 octets n'est jamais stocké —, `created_at`,
    `expires_at` 1 à 90 jours, `revoked_at`, `open_count`, `last_opened_at` ; rien du visiteur), servi sur la
    même route publique ; `page_events` (`page_id` FK cascade, `user_id`, `share_id`, `kind`
    `CREATED`|`VERSION`|`SHARED`|`OPENED`|`REVOKED`, `version`, `occurred_at`). Index `(user_id, page_id)`.
    API propriétaire : `POST|GET /pages/{id}/shares`, `DELETE /pages/{id}/shares/{shareId}`, `GET /pages/{id}/journal`.

Voir `docs/spec.md` §4 pour le DDL historique (scaffolding). Le schéma V1 réel est porté par les migrations Liquibase (`db/changelog/migrations/`).

Règle d'isolation des données :
Tout accès aux données filtre obligatoirement sur **`user_id`**
(documents/messages/subscriptions/uploaded_files/usage_counters/usage_turns/user_api_keys/user_git_credentials/prompt_templates/runner_hosts/host_seat_months/live_terminals/runner_tokens/runner_pairing_codes/runner_audit/atelier_permission_rules/atelier_deposited_files/poste_billing/activity_settings/cra_entries/governance_selections/governance_activations/governance_host_activations/governance_map_growth/governance_deposited_files/pages/page_versions/page_shares/page_events via `user_id` ; tables `radar_*` via `user_id` **et** `host_id` ; `meetings` via `user_id` **et** `host_id` ; `runner_diag_events` via `user_id` **et** `host_id` ; `promotion_reportee` via `user_id` + `host_id` + `workspace_id` ; `access_codes` via `redeemed_by_user_id`). Aucun endpoint ne renvoie des données d'un autre utilisateur. (Exceptions documentées : `processed_billing_events` est un registre technique d'idempotence sans donnée utilisateur, clé globale au fournisseur ; `governance_packages` / `governance_package_files` sont un **contenu produit** — comme un plan tarifaire —, écrits par l'admin seul et lus par tous une fois publiés.)

---

# 7 — Règles d'architecture non négociables

- **Layering strict** : Controller → Service → Repository. Pas de logique métier dans les controllers, pas d'accès repository depuis un controller.
- **Isolation des données** : tout accès filtre sur `user_id`. Jamais de requête sans filtre tenant.
- **Traitements longs asynchrones** : OCR PDF (Textract polling) et ingestion embeddings passent par des workers, jamais dans le thread HTTP.
- **Proxy LLM sécurisé** : la clé (plateforme ou BYOK) n'est jamais exposée au client. Clés BYOK stockées chiffrées.
- **Migrations via Liquibase uniquement** : jamais de DDL manuel hors changelog. `ddl-auto: validate`.
- **Auth obligatoire** : tous les endpoints métier sont authentifiés ; gestion 401 → /login côté frontend.
- **Secrets hors du code** : via K8s Secrets / variables d'environnement, jamais commités.

---

# 8 — Questions ouvertes

Les sujets non encore tranchés sont listés dans `docs/OPEN_QUESTIONS.md`.

Décisions impactant l'architecture actuelle :

- OQ-01 : **Tranchée (F-06)** — dimension d'embedding **1536** (`chunks.embedding vector(1536)`), réversible via `app.rag.embedding.dimension`.
- OQ-02 : **Exploitée (F-06)** — pgvector activé (`002`) et utilisé (`011`), DDL vectoriel isolé `dbms=postgresql`.
- OQ-03 : **Tranchée (F-06/F-07)** — index **IVFFlat `lists=100`** (recherche `<->` L2 exploitée par
  F-07 `/ask` ; HNSW = évolution ultérieure, réversible via migration d'index).
- OQ-10 : **Tranchée (F-05/F-06)** — workers intra-backend `@Scheduled` (`OcrPollingWorker`, `IngestionWorker`), réversible vers workers dédiés + file en V2.
- OQ-05 : Fournisseur(s) OAuth et modèle de session/token.
