package fr.claudegateway.runner.exec;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerErrorCodes;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.relay.RunnerCallRouter;

/**
 * Façade métier des outils fichiers exécutés <b>sur la machine de l'utilisateur</b> (F-38 / SF-38-05).
 * C'est le seul point par lequel le domaine (la boucle tool-use de l'Atelier) parle au runner : il
 * ne connaît ni WebSocket, ni trame, ni {@code id} de corrélation — seulement quelques opérations et
 * une issue.
 *
 * <p>Depuis F-48 / SF-48-01, la cible d'un appel est un {@link RunnerTarget} : le <b>poste</b> qui
 * exécute, et le <b>projet</b> qui travaille sous sa racine. Le projet part dans la trame et donne
 * le dossier où le tour démarre — sans le borner (F-73 / SF-73-01).</p>
 *
 * <p>Depuis SF-38-12, elle passe par {@link RunnerCallRouter} et non plus par le dispatcher : c'est
 * le routeur qui sait si la socket du runner vit sur ce pod ou sur un autre. La façade, elle, ne
 * change pas de contrat — un appel rend la même issue, que le runner soit joignable ici ou par un
 * saut interne.
 *
 * <p>Rôle propre de cette classe : appliquer <b>avant émission</b> ce qui n'a aucune raison de
 * traverser le réseau — chemin normalisé en relatif (le runner revérifie et fait foi, D6), contenu
 * d'écriture borné, délais par défaut du contrat (§2.2). Tout le reste est du transport.</p>
 */
@Service
public class RunnerToolGateway {

    /** Délai imposé aux outils fichiers par le contrat de messages §2.2. */
    public static final long FILE_TOOL_TIMEOUT_MS = 30_000L;
    /** Délai <b>par défaut</b> de {@code bash} (contrat §2.2) quand le modèle n'en demande pas. */
    public static final long BASH_TIMEOUT_MS = 120_000L;
    /**
     * Plafond <b>élargi</b> d'un {@code timeout} de {@code bash} demandé par le modèle (F-121 / SF-121-07).
     * Le délai effectif reste par ailleurs borné au budget de tour restant, calculé par l'appelant :
     * une commande de premier plan ne survit jamais à son tour. L'arrière-plan, lui, échappe à cette
     * borne — il rend la main tout de suite (voir {@link #bashBackground}).
     */
    public static final long MAX_BASH_TIMEOUT_MS = 600_000L;
    /**
     * Délai des outils Teams (F-87 / SF-87-03) : plus long que celui des fichiers, parce que la
     * sonde <b>observe</b> le réseau du navigateur pendant quelques secondes avant de conclure.
     */
    public static final long TEAMS_TOOL_TIMEOUT_MS = 20_000L;
    /**
     * Délai des outils Teams qui <b>font défiler</b> (F-88 / SF-88-03) : jusqu'à quarante remontées
     * d'écran, chacune suivie d'une attente de stabilisation. Observer est court ; parcourir ne
     * l'est pas.
     */
    public static final long TEAMS_SCROLLING_TIMEOUT_MS = 60_000L;
    /**
     * Délai du <b>démarrage d'un enregistrement local</b> (F-91 / SF-91-02).
     *
     * <p>Il est long pour une raison précise, et une seule : le premier démarrage peut avoir à
     * <b>rapatrier {@code ffmpeg}</b> (D3 — « c'est une minute d'attente la première fois, pas une
     * panne »). Couper à vingt secondes ferait échouer le premier enregistrement de chaque poste,
     * c'est-à-dire celui qui compte. L'arrêt, lui, garde le délai ordinaire : fermer proprement un
     * conteneur est rapide.</p>
     */
    public static final long TEAMS_CAPTURE_START_TIMEOUT_MS = 360_000L;
    /**
     * Délai des <b>outils fichiers Microsoft 365</b> (F-108 / SF-108-03) : amener l'onglet sur le
     * site, appeler l'API depuis la page, laisser Chrome télécharger (une minute au plus pour un
     * document), puis remettre la vue. Vingt secondes couperaient la plupart des lectures au milieu.
     */
    public static final long TEAMS_FILES_TIMEOUT_MS = 180_000L;
    /**
     * Délai d'un <b>dépôt</b>, d'un <b>remplacement de version</b> ou d'une <b>copie</b>
     * (F-108 / SF-108-04, SF-108-06) : le runner attend jusqu'à quinze minutes que la page ait envoyé
     * le fichier — un dépôt au-delà de 250 Mo passe par une <b>session d'envoi découpée</b> (SF-108-06),
     * plus longue qu'un dépôt d'un bloc.
     */
    public static final long TEAMS_UPLOAD_TIMEOUT_MS = 900_000L;
    /** Plancher : un délai ridicule ferait échouer la commande avant même son démarrage. */
    public static final long MIN_BASH_TIMEOUT_MS = 1_000L;
    /** Longueur maximale d'une ligne de commande acceptée (le runner applique la même borne). */
    public static final int MAX_COMMAND_CHARS = 8_192;
    /** Borne du contenu d'un {@code write_file} (contrat §5) : au-delà on refuse, on ne fragmente pas. */
    public static final int MAX_WRITE_BYTES = 524_288;

    /**
     * Délai d'une tranche de dépôt {@code write_file_bytes} (F-115 / SF-115-01). Plus long qu'un
     * appel de fichier ordinaire : une tranche traverse le réseau vers la machine et y est écrite,
     * et un gros dépôt en enchaîne beaucoup.
     */
    public static final long DEPOSIT_TIMEOUT_MS = 60_000L;
    private static final int MAX_PATH_CHARS = 4_096;
    private static final int MAX_QUERY_CHARS = 1_024;
    /** Délai des outils vidéo : ils rendent la main dès le démarrage du travail (F-190). */
    public static final long VIDEO_TOOL_TIMEOUT_MS = 20_000L;
    /**
     * Délai de la relecture {@code video_render_check} (F-215 / SF-215-03) : synchrone et bornée côté runner
     * (préparation 45 s + lint 90 s + images 240 s) — la gateway attend un peu plus.
     */
    public static final long VIDEO_CHECK_TIMEOUT_MS = 420_000L;
    /** Même borne que le {@code PathResolver} du runner. */
    private static final int MAX_VIDEO_PATH_CHARS = 4_096;

    /**
     * Délai du cycle de vie d'un worktree (F-150 / SF-150-01) : un {@code git worktree add} recopie
     * l'arbre de travail et peut être long sur un gros dépôt — aligné sur le délai de {@code bash}.
     */
    public static final long WORKTREE_TIMEOUT_MS = 120_000L;
    /** Longueur maximale d'un identifiant de tâche (le runner applique la même borne). */
    public static final int MAX_TASK_ID_CHARS = 64;
    private static final java.util.regex.Pattern TASK_ID =
            java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1," + MAX_TASK_ID_CHARS + "}");

    private final RunnerCallRouter router;
    private final ObjectMapper objectMapper;

    public RunnerToolGateway(RunnerCallRouter router, ObjectMapper objectMapper) {
        this.router = router;
        this.objectMapper = objectMapper;
    }

    /** Liste les fichiers du projet sur la machine (exclusions du runner déjà appliquées, SF-38-10). */
    public RunnerCallResult listFiles(RunnerTarget target, String callId) {
        return router.call(target, callId, "list_files", objectMapper.createObjectNode(),
                FILE_TOOL_TIMEOUT_MS);
    }

    /** Lit un fichier du projet sur la machine. */
    public RunnerCallResult readFile(RunnerTarget target, String callId, String path) {
        String rel = normalizePath(path);
        if (rel == null) {
            return invalid("Chemin de fichier invalide.");
        }
        ObjectNode input = objectMapper.createObjectNode();
        input.put("path", rel);
        return router.call(target, callId, "read_file", input, FILE_TOOL_TIMEOUT_MS);
    }

    /**
     * Lit une <b>tranche binaire</b> d'un fichier de la machine (F-110 / SF-110-03) : {@code content} porte les
     * octets en Base64, {@code bytes} la taille totale du fichier, {@code truncated} vaut vrai s'il en reste.
     * Un runner antérieur répond {@code unsupported_tool}.
     */
    public RunnerCallResult readFileBytes(RunnerTarget target, String callId, String path, long offset, int length) {
        String rel = normalizePath(path);
        if (rel == null) {
            return invalid("Chemin de fichier invalide.");
        }
        ObjectNode input = objectMapper.createObjectNode();
        input.put("path", rel);
        input.put("offset", Math.max(0L, offset));
        input.put("length", length);
        return router.call(target, callId, "read_file_bytes", input, FILE_TOOL_TIMEOUT_MS);
    }

    /**
     * Écrit une <b>tranche binaire</b> d'un fichier déposé sur la machine (F-115 / SF-115-01) :
     * {@code content} porte la tranche en Base64, {@code offset} sa position. La tranche à
     * {@code offset == 0} tronque/crée le fichier ; c'est le primitif du transfert découpé d'un gros
     * dépôt vers {@code .atelier/entrees/}, symétrique de {@link #readFileBytes}. Un runner antérieur
     * répond {@code unsupported_tool}.
     */
    public RunnerCallResult writeFileBytes(RunnerTarget target, String callId, String path,
            String base64Chunk, long offset) {
        String rel = normalizePath(path);
        if (rel == null) {
            return invalid("Chemin de fichier invalide.");
        }
        ObjectNode input = objectMapper.createObjectNode();
        input.put("path", rel);
        input.put("content", base64Chunk == null ? "" : base64Chunk);
        input.put("offset", Math.max(0L, offset));
        return router.call(target, callId, "write_file_bytes", input, DEPOSIT_TIMEOUT_MS);
    }

    /** Capacité du runner qui sait insérer dans un fichier avec contrôle d'empreinte (F-311 / SF-311-02). */
    public static final String INSERT_CAPABILITY = "insert_cas";
    /** Code rendu par le runner quand le fichier a changé depuis sa lecture. */
    public static final String CONFLICT = "conflict";

    /** Des octets à insérer à une position du fichier tel qu'il a été lu. */
    public record Insertion(int at, byte[] bytes) {
    }

    /**
     * <b>Insère</b> dans un fichier existant du projet, seulement s'il est encore celui qu'on a lu (F-311 /
     * SF-311-02) : {@code expectedSha256} est l'empreinte de ses octets. Fichier changé ⇒ {@link #CONFLICT}, rien
     * n'est écrit. Un runner antérieur répond {@code unsupported_tool}.
     */
    public RunnerCallResult insertIntoFile(RunnerTarget target, String callId, String path, String expectedSha256,
            java.util.List<Insertion> insertions) {
        String rel = normalizePath(path);
        if (rel == null) {
            return invalid("Chemin de fichier invalide.");
        }
        ObjectNode input = objectMapper.createObjectNode();
        input.put("path", rel);
        input.put("expected_sha256", expectedSha256);
        com.fasterxml.jackson.databind.node.ArrayNode inserts = input.putArray("inserts");
        for (Insertion insertion : insertions) {
            inserts.addObject().put("at", insertion.at())
                    .put("content", java.util.Base64.getEncoder().encodeToString(insertion.bytes()));
        }
        return router.call(target, callId, "insert_into_file", input, FILE_TOOL_TIMEOUT_MS);
    }

    /** Écrit un fichier du projet sur la machine. */
    public RunnerCallResult writeFile(RunnerTarget target, String callId, String path, String content) {
        String rel = normalizePath(path);
        if (rel == null) {
            return invalid("Chemin de fichier invalide.");
        }
        String text = content == null ? "" : content;
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_WRITE_BYTES) {
            return invalid("Contenu trop volumineux : 512 Kio au plus par écriture.");
        }
        ObjectNode input = objectMapper.createObjectNode();
        input.put("path", rel);
        input.put("content", text);
        return router.call(target, callId, "write_file", input, FILE_TOOL_TIMEOUT_MS);
    }

    /**
     * Recherche une chaîne dans les fichiers du projet, en <b>un seul</b> appel : le runner parcourt
     * lui-même l'arborescence. Une recherche par N lectures ferait traverser le réseau à tout le
     * projet, pour un résultat que la machine calcule sur place.
     */
    public RunnerCallResult searchFiles(RunnerTarget target, String callId, String query) {
        String needle = query == null ? "" : query.strip();
        if (needle.isEmpty() || needle.length() > MAX_QUERY_CHARS) {
            return invalid("Terme de recherche invalide.");
        }
        ObjectNode input = objectMapper.createObjectNode();
        input.put("query", needle);
        return router.call(target, callId, "search_files", input, FILE_TOOL_TIMEOUT_MS);
    }

    /**
     * <b>Grep</b> par expression régulière sur l'arbre du projet, en un seul appel (F-121 / SF-121-01) :
     * le runner parcourt lui-même l'arborescence et applique la regex — jamais le shell. La gateway
     * <b>relaie</b> les paramètres reconnus après les avoir bornés ; elle ne réinterprète ni la regex,
     * ni le mode, ni les lignes de contexte (le runner fait foi, comme pour {@code search_files}).
     *
     * @param input paramètres de l'appel : {@code pattern} (requis), {@code path}, {@code include},
     *              {@code ignore_case}, {@code output_mode}, {@code before}/{@code after}/{@code context}
     */
    public RunnerCallResult grep(RunnerTarget target, String callId, com.fasterxml.jackson.databind.JsonNode input) {
        String pattern = input == null ? "" : input.path("pattern").asText("").strip();
        if (pattern.isEmpty() || pattern.length() > MAX_QUERY_CHARS) {
            return invalid("Motif de recherche invalide.");
        }
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("pattern", pattern);
        RunnerCallResult scoped = copyScope(input, payload);
        if (scoped != null) {
            return scoped;
        }
        copyText(input, payload, "include", MAX_QUERY_CHARS);
        copyText(input, payload, "output_mode", 32);
        copyBool(input, payload, "ignore_case");
        copyInt(input, payload, "before");
        copyInt(input, payload, "after");
        copyInt(input, payload, "context");
        return router.call(target, callId, "grep", payload, FILE_TOOL_TIMEOUT_MS);
    }

    /**
     * <b>Glob</b> : les fichiers dont le chemin relatif correspond au motif, triés par date de
     * modification décroissante (F-121 / SF-121-01). Un seul appel, calculé sur la machine.
     *
     * @param input paramètres : {@code pattern} (requis, motif glob), {@code path} (base optionnelle)
     */
    public RunnerCallResult glob(RunnerTarget target, String callId, com.fasterxml.jackson.databind.JsonNode input) {
        String pattern = input == null ? "" : input.path("pattern").asText("").strip();
        if (pattern.isEmpty() || pattern.length() > MAX_QUERY_CHARS) {
            return invalid("Motif glob invalide.");
        }
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("pattern", pattern);
        RunnerCallResult scoped = copyScope(input, payload);
        if (scoped != null) {
            return scoped;
        }
        return router.call(target, callId, "glob", payload, FILE_TOOL_TIMEOUT_MS);
    }

    /**
     * Recopie le sous-arbre {@code path} normalisé en relatif (le runner revérifie, D6), ou rend une
     * issue {@code invalid_input} si le chemin fourni est inexploitable. {@code null} = rien à recopier
     * (pas de portée), l'appel peut continuer sur la racine du projet.
     */
    private RunnerCallResult copyScope(com.fasterxml.jackson.databind.JsonNode input, ObjectNode payload) {
        String scope = input == null ? null : input.path("path").asText(null);
        if (scope == null || scope.isBlank()) {
            return null;
        }
        String rel = normalizePath(scope);
        if (rel == null) {
            return invalid("Répertoire de recherche invalide.");
        }
        payload.put("path", rel);
        return null;
    }

    private static void copyText(com.fasterxml.jackson.databind.JsonNode input, ObjectNode payload,
            String field, int maxChars) {
        String value = input == null ? null : input.path(field).asText(null);
        if (value != null && !value.isBlank()) {
            payload.put(field, value.length() > maxChars ? value.substring(0, maxChars) : value);
        }
    }

    private static void copyBool(com.fasterxml.jackson.databind.JsonNode input, ObjectNode payload,
            String field) {
        com.fasterxml.jackson.databind.JsonNode value = input == null ? null : input.get(field);
        if (value != null && (value.isBoolean() || value.isTextual())) {
            payload.put(field, value.asBoolean(false));
        }
    }

    private static void copyInt(com.fasterxml.jackson.databind.JsonNode input, ObjectNode payload,
            String field) {
        com.fasterxml.jackson.databind.JsonNode value = input == null ? null : input.get(field);
        if (value != null && value.isIntegralNumber()) {
            payload.put(field, value.asInt());
        }
    }

    /**
     * Demande à la machine l'<b>état de sa liaison Teams</b> (F-87 / SF-87-03).
     *
     * <p>Aucun paramètre : la question est « où en est la liaison sur ce poste ». Le runner rend un
     * objet JSON portant l'état, la phrase à lire et, s'il y a lieu, le remède — la ligne de
     * commande à coller pour lancer le navigateur. Le délai est plus long que celui des outils
     * fichiers : la sonde observe le réseau du navigateur pendant quelques secondes.</p>
     */
    public RunnerCallResult teamsStatus(RunnerTarget target, String callId) {
        return router.call(target, callId, "teams_status", objectMapper.createObjectNode(),
                TEAMS_TOOL_TIMEOUT_MS);
    }

    /**
     * Relaie un outil de <b>lecture</b> Teams (F-88 / SF-88-03).
     *
     * <p>Un seul relais pour les sept, et c'est voulu : ils partagent exactement le même contrat —
     * un objet de paramètres que <b>seul le runner</b> sait interpréter, et une enveloppe JSON en
     * retour. La gateway <b>relaie</b> ; elle ne réinterprète ni la période, ni le plafond, ni la
     * conversation demandée. Dupliquer ici la lecture des paramètres créerait une seconde vérité sur
     * ce que « from » veut dire, et les deux finiraient par diverger.</p>
     *
     * <p>Ce que ce relais fait quand même, parce que rien d'autre ne le ferait : <b>borner les
     * chaînes</b> avant émission — une requête de recherche de dix mille caractères n'a aucune
     * chance d'être une vraie question.</p>
     *
     * @param tool nom de l'outil, préfixé {@code teams_} (vérifié)
     */
    public RunnerCallResult teamsRead(RunnerTarget target, String callId, String tool,
            com.fasterxml.jackson.databind.JsonNode input) {
        if (tool == null || !tool.startsWith("teams_")) {
            return invalid("Outil Teams inconnu.");
        }
        ObjectNode payload = objectMapper.createObjectNode();
        if (input != null && input.isObject()) {
            input.fields().forEachRemaining(field -> {
                if (field.getValue() == null || field.getValue().isNull()) {
                    return;
                }
                if (field.getValue().isTextual()) {
                    String value = field.getValue().asText();
                    if (value.length() > MAX_QUERY_CHARS) {
                        value = value.substring(0, MAX_QUERY_CHARS);
                    }
                    payload.put(field.getKey(), value);
                } else if (field.getValue().isNumber() || field.getValue().isBoolean()) {
                    payload.set(field.getKey(), field.getValue());
                }
                // Tout le reste est écarté : un outil de lecture ne prend que des scalaires, et
                // recopier un objet quelconque ferait traverser le réseau à ce qu'on n'a pas lu.
            });
        }
        // F-90 / SF-90-03 — LA SEULE exception au « workspaceId n'est jamais transmis au runner »
        // (RunnerTarget). Les outils de captures font REMONTER des images : la machine doit savoir
        // dans QUEL terminal Teams les déposer. Elle ne le décide pas pour autant — la route de
        // dépôt revérifie que ce terminal appartient bien au compte du jeton présenté, si bien que
        // l'isolation `user_id` tient sans dépendre de ce que le runner affirme. L'exception est
        // donc nommée ici, restreinte à ces deux outils, plutôt que d'ouvrir le champ à tous.
        if (fr.claudegateway.teams.TeamsToolCatalog.MEETING_MOMENTS.equals(tool)
                || fr.claudegateway.teams.TeamsToolCatalog.MOMENTS_STATUS.equals(tool)
                // F-128 / SF-128-02 : l'arrêt de capture REMONTE l'audio ; la machine doit savoir dans
                // quel terminal Teams déposer (revérifié possédé côté route de dépôt — l'isolation tient).
                || fr.claudegateway.teams.TeamsToolCatalog.MEETING_CAPTURE_STOP.equals(tool)) {
            payload.put("workspace_id", String.valueOf(target.workspaceId()));
        }
        return router.call(target, callId, tool, payload, teamsTimeoutFor(tool));
    }

    /**
     * <b>Regarder une vidéo</b> (F-190 / SF-190-01) : relaie {@code video_images} et
     * {@code video_images_status}. Les deux rendent la main tout de suite (le travail tourne sur le
     * poste), d'où le délai court. Seuls les scalaires voyagent ; un chemin garde sa longueur réelle
     * (borne de {@code PathResolver}), le reste est borné comme une requête.
     */
    public RunnerCallResult video(RunnerTarget target, String callId, String tool,
            com.fasterxml.jackson.databind.JsonNode input) {
        if (!fr.claudegateway.atelier.video.VideoToolCatalog.isVideoTool(tool)
                // F-215 / SF-215-02 : le rendu partage ce relais (scalaires seulement, rend la main tout de suite).
                && !fr.claudegateway.atelier.video.VideoRenderToolCatalog.isRenderTool(tool)) {
            return invalid("Outil vidéo inconnu.");
        }
        ObjectNode payload = objectMapper.createObjectNode();
        if (input != null && input.isObject()) {
            input.fields().forEachRemaining(field -> {
                com.fasterxml.jackson.databind.JsonNode value = field.getValue();
                if (value == null || value.isNull()) {
                    return;
                }
                if (value.isTextual()) {
                    int max = java.util.Set.of("path", "dossier", "sortie", "composition").contains(field.getKey())
                            ? MAX_VIDEO_PATH_CHARS : MAX_QUERY_CHARS;
                    String text = value.asText();
                    payload.put(field.getKey(), text.length() > max ? text.substring(0, max) : text);
                } else if (value.isNumber() || value.isBoolean()) {
                    payload.set(field.getKey(), value);
                }
            });
        }
        return router.call(target, callId, tool, payload,
                fr.claudegateway.atelier.video.VideoRenderToolCatalog.CHECK.equals(tool) ? VIDEO_CHECK_TIMEOUT_MS
                        : VIDEO_TOOL_TIMEOUT_MS);
    }

    /**
     * Le délai d'un outil Teams. Lire un fil ou poser une question à l'index demande de
     * <b>faire défiler</b> la page et d'attendre à chaque geste ; observer, non. Allonger le délai
     * de tous ferait mettre une minute à {@code teams_status} pour dire « navigateur non détecté »,
     * ce qui serait une régression de SF-87-03.
     */
    static long teamsTimeoutFor(String tool) {
        if (fr.claudegateway.teams.TeamsToolCatalog.CAPTURE_START.equals(tool)) {
            return TEAMS_CAPTURE_START_TIMEOUT_MS;
        }
        // F-128 / SF-128-01 : rejoindre une réunion charge la page Teams et son écran de pré-jonction —
        // plus long qu'une simple observation, aligné sur le délai des outils fichiers (jusqu'à 3 min).
        if (fr.claudegateway.teams.TeamsToolCatalog.MEETING_JOIN.equals(tool)
                || fr.claudegateway.teams.TeamsToolCatalog.MEETING_CAPTURE_START.equals(tool)) {
            return TEAMS_FILES_TIMEOUT_MS;
        }
        // F-128 / SF-128-02 : l'arrêt récupère les octets audio et les téléverse — long, comme un dépôt.
        if (fr.claudegateway.teams.TeamsToolCatalog.MEETING_CAPTURE_STOP.equals(tool)) {
            return TEAMS_UPLOAD_TIMEOUT_MS;
        }
        if (fr.claudegateway.teams.TeamsToolCatalog.UPLOAD_FILE.equals(tool)
                || fr.claudegateway.teams.TeamsToolCatalog.REPLACE_VERSION.equals(tool)
                // F-108 / SF-108-06 : une copie (surtout inter-site) peut être longue côté serveur.
                || fr.claudegateway.teams.TeamsToolCatalog.COPY.equals(tool)) {
            return TEAMS_UPLOAD_TIMEOUT_MS;
        }
        if (fr.claudegateway.teams.TeamsToolCatalog.isWrite(tool)) {
            return TEAMS_FILES_TIMEOUT_MS;
        }
        if (fr.claudegateway.teams.TeamsToolCatalog.LIST_FILES.equals(tool)
                || fr.claudegateway.teams.TeamsToolCatalog.READ_FILE.equals(tool)
                // F-108 / SF-108-06 : lire un .docx local est rapide, mais reste un outil fichiers.
                || fr.claudegateway.teams.TeamsToolCatalog.READ_DOCX.equals(tool)
                // F-108 / SF-108-05 : localiser, lire le .vtt voisin, constater le démarrage.
                || fr.claudegateway.teams.TeamsToolCatalog.MEETING_RECORDING.equals(tool)) {
            return TEAMS_FILES_TIMEOUT_MS;
        }
        return "teams_read_conversation".equals(tool) || "teams_search".equals(tool)
                ? TEAMS_SCROLLING_TIMEOUT_MS : TEAMS_TOOL_TIMEOUT_MS;
    }

    /**
     * Exécute une commande sur la machine de l'utilisateur (F-38 / SF-38-07).
     *
     * <p>Ce que cette méthode fait <b>avant</b> d'émettre quoi que ce soit : borner la commande,
     * ramener un éventuel {@code cwd} à un chemin relatif (le runner revérifie et fait foi, D6), et
     * clamper le délai. Ce qu'elle ne fait pas : décider si la commande a le droit d'être lancée —
     * c'est la machine qui tranche (opt-out {@code --no-bash}, SF-38-19), et ce sera la validation par
     * commande de SF-38-08 côté gateway.</p>
     *
     * @param timeoutMs délai souhaité, clampé dans {@code [1 000 ; 600 000]} ms (F-121 / SF-121-07)
     * @param onOutput  relais de la sortie au fil de l'eau, ou {@code null}
     */
    public RunnerCallResult bash(RunnerTarget target, String callId, String command, String cwd,
            long timeoutMs, Consumer<String> onOutput) {
        ObjectNode input = objectMapper.createObjectNode();
        RunnerCallResult prepared = prepareBashInput(input, command, cwd);
        if (prepared != null) {
            return prepared;
        }
        long effective = Math.max(MIN_BASH_TIMEOUT_MS, Math.min(MAX_BASH_TIMEOUT_MS, timeoutMs));
        RunnerCallResult result =
                router.call(target, callId, "bash", input, effective, onOutput);
        return RunnerErrorCodes.UNSUPPORTED_TOOL.equals(result.errorCode())
                ? RunnerCallResult.backendError(RunnerErrorCodes.UNSUPPORTED_TOOL,
                        // Le drapeau nommé ici doit être celui qui AGIT : --allow-bash n'a plus
                        // d'effet depuis SF-38-19, et le conseiller envoyait l'utilisateur relancer
                        // une commande qui n'aurait rien changé (SF-38-26, D4).
                        "L'exécution de commandes n'est pas activée sur ce runner. "
                                + "Redémarre-le sans --no-bash pour l'autoriser.")
                : result;
    }

    /**
     * Exécute une commande sous un <b>interpréteur choisi</b> (F-284 / SF-284-02), pour une IA connectée
     * (outil MCP {@code poste_executer}) : mêmes bornes que {@link #bash}, sans relais au fil de l'eau, et
     * le champ {@code shell} posé seulement s'il est donné. L'appelant ne le donne qu'à un runner qui
     * annonce {@code shell_choice} : un runner ancien l'ignorerait et exécuterait sous son shell élu.
     *
     * @param shell     {@code posix}, {@code powershell} ou {@code cmd} ; {@code null} = l'interpréteur du poste
     * @param timeoutMs délai souhaité, clampé dans {@code [1 000 ; 600 000]} ms
     */
    public RunnerCallResult bashInShell(RunnerTarget target, String callId, String command, String shell,
            long timeoutMs) {
        ObjectNode input = objectMapper.createObjectNode();
        RunnerCallResult prepared = prepareBashInput(input, command, null);
        if (prepared != null) {
            return prepared;
        }
        if (shell != null && !shell.isBlank()) {
            input.put("shell", shell);
        }
        long effective = Math.max(MIN_BASH_TIMEOUT_MS, Math.min(MAX_BASH_TIMEOUT_MS, timeoutMs));
        return unsupportedBash(router.call(target, callId, "bash", input, effective, null));
    }

    /**
     * <b>Session de preuve</b> (F-212 / SF-212-03) : relaie {@code proof_run} — 1 à 8 commandes exécutées à
     * la suite dans un même shell du poste. La porte et l'invite ont tranché AVANT, commande par commande
     * (comme {@code bash}) ; ici on borne et on émet. Le relevé revient en {@code content} (JSON).
     *
     * @param timeoutMs délai de toute la session, clampé dans {@code [1 000 ; 600 000]} ms
     */
    public RunnerCallResult proof(RunnerTarget target, String callId, java.util.List<String> commands,
            long timeoutMs) {
        if (commands == null || commands.isEmpty()
                || commands.size() > fr.claudegateway.atelier.proof.ProofToolCatalog.MAX_COMMANDS) {
            return invalid("Il faut 1 à " + fr.claudegateway.atelier.proof.ProofToolCatalog.MAX_COMMANDS
                    + " commandes.");
        }
        ObjectNode input = objectMapper.createObjectNode();
        com.fasterxml.jackson.databind.node.ArrayNode list = input.putArray("commands");
        for (String command : commands) {
            if (command == null || command.isBlank() || command.indexOf('\0') >= 0) {
                return invalid("Chaque commande doit être un texte non vide.");
            }
            if (command.length() > MAX_COMMAND_CHARS) {
                return invalid("Commande trop longue (" + MAX_COMMAND_CHARS + " caractères au plus).");
            }
            list.add(command);
        }
        long effective = Math.max(MIN_BASH_TIMEOUT_MS, Math.min(MAX_BASH_TIMEOUT_MS, timeoutMs));
        return router.call(target, callId, fr.claudegateway.atelier.proof.ProofToolCatalog.RUNNER_TOOL, input,
                effective);
    }

    /**
     * Lance une commande <b>en arrière-plan</b> (F-121 / SF-121-07) : la machine la détache et rend la
     * main tout de suite, avec un identifiant à relire par {@link #bashOutput} et arrêter par
     * {@link #killShell}. Le délai est court par construction — le runner ne fait qu'enregistrer le
     * processus, il ne l'attend pas. Réservé aux postes qui annoncent la capacité {@code bash_background}
     * (la boucle maison ne déclare {@code run_in_background} que là) ; un runner ancien ignorerait le
     * drapeau et bloquerait, d'où le garde-fou de déclaration côté gateway.
     */
    /**
     * F-247 / SF-247-06/07 — une commande de <b>basse priorité</b> (un relevé) : le poste la refuse
     * ({@code busy_deferred}) s'il travaille et la tue ({@code preempted}) dès qu'une commande du PO arrive.
     * À n'envoyer qu'à un runner qui annonce {@code low_priority}.
     */
    public RunnerCallResult bashLow(RunnerTarget target, String callId, String command, long timeoutMs) {
        ObjectNode input = objectMapper.createObjectNode();
        RunnerCallResult prepared = prepareBashInput(input, command, null);
        if (prepared != null) {
            return prepared;
        }
        input.put("priority", "low");
        long effective = Math.max(MIN_BASH_TIMEOUT_MS, Math.min(MAX_BASH_TIMEOUT_MS, timeoutMs));
        return unsupportedBash(router.call(target, callId, "bash", input, effective, null));
    }

    public RunnerCallResult bashBackground(RunnerTarget target, String callId, String command, String cwd) {
        ObjectNode input = objectMapper.createObjectNode();
        RunnerCallResult prepared = prepareBashInput(input, command, cwd);
        if (prepared != null) {
            return prepared;
        }
        input.put("background", true);
        RunnerCallResult result = router.call(target, callId, "bash", input, FILE_TOOL_TIMEOUT_MS, null);
        return unsupportedBash(result);
    }

    /** Relit la sortie nouvelle d'une commande de fond (F-121 / SF-121-07). */
    public RunnerCallResult bashOutput(RunnerTarget target, String callId, String bashId) {
        String id = bashId == null ? "" : bashId.strip();
        if (id.isEmpty() || id.length() > 64) {
            return invalid("Identifiant de commande invalide.");
        }
        ObjectNode input = objectMapper.createObjectNode();
        input.put("bash_id", id);
        return unsupportedBash(router.call(target, callId, "bash_output", input, FILE_TOOL_TIMEOUT_MS, null));
    }

    /** Arrête une commande de fond (F-121 / SF-121-07). */
    public RunnerCallResult killShell(RunnerTarget target, String callId, String shellId) {
        String id = shellId == null ? "" : shellId.strip();
        if (id.isEmpty() || id.length() > 64) {
            return invalid("Identifiant de commande invalide.");
        }
        ObjectNode input = objectMapper.createObjectNode();
        input.put("shell_id", id);
        return unsupportedBash(router.call(target, callId, "kill_shell", input, FILE_TOOL_TIMEOUT_MS, null));
    }

    /** Arrête TOUTES les commandes de fond du poste, enfants compris (F-308 / SF-308-04). */
    public RunnerCallResult killAllShells(RunnerTarget target, String callId) {
        ObjectNode input = objectMapper.createObjectNode();
        return unsupportedBash(router.call(target, callId, "kill_all_shells", input, FILE_TOOL_TIMEOUT_MS, null));
    }

    /** Borne la commande, normalise le {@code cwd}, ou rend une issue {@code invalid_input}. */
    private RunnerCallResult prepareBashInput(ObjectNode input, String command, String cwd) {
        String cmd = command == null ? "" : command.strip();
        if (cmd.isEmpty() || cmd.length() > MAX_COMMAND_CHARS || cmd.indexOf('\0') >= 0) {
            return invalid("Commande invalide ou trop longue.");
        }
        input.put("command", cmd);
        if (cwd != null && !cwd.isBlank()) {
            String rel = normalizePath(cwd);
            if (rel == null) {
                return invalid("Répertoire de travail invalide.");
            }
            input.put("cwd", rel);
        }
        return null;
    }

    /** Reformule un {@code unsupported_tool} en conseil d'activation, comme le fait {@code bash}. */
    private static RunnerCallResult unsupportedBash(RunnerCallResult result) {
        return RunnerErrorCodes.UNSUPPORTED_TOOL.equals(result.errorCode())
                ? RunnerCallResult.backendError(RunnerErrorCodes.UNSUPPORTED_TOOL,
                        "L'exécution de commandes n'est pas activée sur ce runner. "
                                + "Redémarre-le sans --no-bash pour l'autoriser.")
                : result;
    }

    /**
     * Matérialise un <b>worktree git isolé</b> du projet cible, sous la racine du poste (F-150 /
     * SF-150-01). La cible porte le projet dont on tire le worktree ({@link RunnerTarget#projectPath}) ;
     * l'appel ne fait voyager que le {@code taskId}, borné ici (le runner refait foi).
     *
     * <p>Le runner répond {@code ok} avec un contenu JSON {@code {worktreePath, branch}} :
     * {@code worktreePath} est <b>relatif à la racine du poste</b>, donc réutilisable tel quel comme
     * {@code project} des appels de la sous-boucle {@code task}. Un runner antérieur répond
     * {@code unsupported_tool} — {@code task} refusera alors proprement.</p>
     */
    public RunnerCallResult worktreeCreate(RunnerTarget target, String callId, String taskId) {
        String id = safeTaskId(taskId);
        if (id == null) {
            return invalid("Identifiant de tâche invalide.");
        }
        ObjectNode input = objectMapper.createObjectNode();
        input.put("taskId", id);
        return router.call(target, callId, "worktree_create", input, WORKTREE_TIMEOUT_MS);
    }

    /**
     * Démonte le worktree d'une tâche (F-150 / SF-150-01). Idempotent côté runner : un worktree déjà
     * absent est un succès (nettoyage garanti, D9).
     */
    public RunnerCallResult worktreeRemove(RunnerTarget target, String callId, String taskId) {
        String id = safeTaskId(taskId);
        if (id == null) {
            return invalid("Identifiant de tâche invalide.");
        }
        ObjectNode input = objectMapper.createObjectNode();
        input.put("taskId", id);
        return router.call(target, callId, "worktree_remove", input, WORKTREE_TIMEOUT_MS);
    }

    /**
     * Réape les worktrees orphelins sous la racine du poste (F-150 / SF-150-01, D9), en préservant
     * ceux de {@code keep} (tâches encore en vol). Filet complémentaire du reap au démarrage du runner.
     */
    public RunnerCallResult worktreeReap(RunnerTarget target, String callId,
            java.util.Collection<String> keep) {
        ObjectNode input = objectMapper.createObjectNode();
        if (keep != null && !keep.isEmpty()) {
            com.fasterxml.jackson.databind.node.ArrayNode kept = input.putArray("keep");
            for (String candidate : keep) {
                String id = safeTaskId(candidate);
                if (id != null) {
                    kept.add(id);
                }
            }
        }
        return router.call(target, callId, "worktree_reap", input, WORKTREE_TIMEOUT_MS);
    }

    /**
     * <b>Restitution</b> d'une sous-tâche (F-150 / SF-150-05) : committe le worktree sur sa branche et
     * rend {@code {branch, committed, hasChanges, diffStat}}. La branche reste dans le dépôt après le
     * démontage — la reprise est un acte explicite ultérieur (jamais de merge aveugle). Un runner
     * antérieur répond {@code unsupported_tool} : la synthèse remonte alors sans référence branche/diff.
     */
    public RunnerCallResult worktreeFinalize(RunnerTarget target, String callId, String taskId,
            String message) {
        String id = safeTaskId(taskId);
        if (id == null) {
            return invalid("Identifiant de tâche invalide.");
        }
        ObjectNode input = objectMapper.createObjectNode();
        input.put("taskId", id);
        if (message != null && !message.isBlank()) {
            input.put("message", message.length() > MAX_COMMAND_CHARS
                    ? message.substring(0, MAX_COMMAND_CHARS) : message);
        }
        return router.call(target, callId, "worktree_finalize", input, WORKTREE_TIMEOUT_MS);
    }

    /** Identifiant de tâche sûr, ou {@code null} : {@code [A-Za-z0-9_-]}, borné. Le runner refait foi. */
    static String safeTaskId(String taskId) {
        if (taskId == null) {
            return null;
        }
        String trimmed = taskId.trim();
        return TASK_ID.matcher(trimmed).matches() ? trimmed : null;
    }

    private static RunnerCallResult invalid(String message) {
        return RunnerCallResult.backendError(RunnerErrorCodes.INVALID_INPUT, message);
    }

    /**
     * Chemin relatif sûr, ou {@code null} s'il est inexploitable. Mêmes règles que le stockage objet :
     * séparateur {@code /}, ni chemin absolu, ni {@code ..}, ni segment vide. Le runner refera cette
     * vérification (résolution canonique, liens symboliques compris) et c'est la sienne qui fait foi.
     */
    static String normalizePath(String path) {
        if (path == null) {
            return null;
        }
        String normalized = path.replace('\\', '/').trim();
        if (normalized.isEmpty() || normalized.startsWith("/") || normalized.length() > MAX_PATH_CHARS
                || normalized.indexOf('\0') >= 0) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (String segment : normalized.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) {
                continue;
            }
            if (segment.equals("..")) {
                return null;
            }
            parts.add(segment);
        }
        return parts.isEmpty() ? null : String.join("/", parts);
    }
}
