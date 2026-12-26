package fr.claudegateway.atelier.promptsource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerTargets;
import fr.claudegateway.runner.exec.RunnerToolGateway;

/**
 * <b>Le cache des sources de la consigne</b> : la copie de travail, côté gateway, des fichiers que
 * {@code buildSystemPrompt} relit à <b>chaque</b> message sur le runner (F-148 / SF-148-06).
 *
 * <p><b>Pourquoi une copie.</b> Amorcer la consigne sur le runner coûte jusqu'à ~19 allers-retours
 * avant le premier mot du modèle — {@code CLAUDE.md}, {@code STATE.md}/{@code PLAN-ACTION.md} du
 * sujet, le listage, puis chaque skill du catalogue —, pour un contenu qui ne change presque jamais
 * d'un tour à l'autre. On le relit donc une fois la réponse partie : le tour en cours ne paie rien,
 * le suivant trouve tout prêt. C'est le geste <b>exact</b> de {@link fr.claudegateway.governance.map}
 * ({@code HostMapStore}).</p>
 *
 * <p><b>Rien n'est jamais détruit par un échec.</b> Machine muette, fichier illisible, droits
 * refusés : l'ancienne copie reste et continue de servir.</p>
 *
 * <p><b>Étranglé.</b> Une rafale de tours sur le même projet ne déclenche qu'un rafraîchissement par
 * fenêtre : au-delà, on sait déjà que rien n'a eu le temps de changer.</p>
 *
 * <p><b>Isolation.</b> Toute lecture et toute écriture portent {@code user_id} <b>et</b>
 * {@code workspace_id} ; c'est aussi la clé d'unicité en base. {@code host_id} est rangé pour la
 * purge.</p>
 *
 * <p><b>Cache de prompt (F-134) préservé.</b> Le contenu servi est byte-identique à la lecture
 * directe tant que l'empreinte ne change pas — le préfixe reste donc stable d'un tour à l'autre.</p>
 */
@Service
public class PromptSourceStore {

    private static final Logger log = LoggerFactory.getLogger(PromptSourceStore.class);

    /**
     * Délai minimal entre deux rafraîchissements d'un même projet. Comme pour la carte, il ne protège
     * pas contre la perte d'information (un tour dure bien plus) : il protège la machine du client
     * contre une rafale de lectures quand plusieurs terminaux travaillent en parallèle.
     */
    static final Duration MIN_INTERVAL = Duration.ofSeconds(30);

    /** Borne du contenu gardé par fichier : au-delà, la copie n'est plus une copie. */
    static final int MAX_CONTENT_CHARS = 400_000;

    /**
     * Chemin réservé sous lequel l'arborescence est rangée : une barre oblique en tête, ce qu'un
     * chemin <b>relatif</b> issu de {@code listFiles} n'a jamais — donc aucune collision possible avec
     * un vrai fichier, et aucun octet nul (interdit dans un {@code text} PostgreSQL). Son contenu est
     * le listage brut, une ligne par chemin, tel que {@code safeTree} le découpe.
     */
    static final String TREE_PATH = "/__prompt_source_tree__";

    /**
     * Chemin réservé sous lequel l'<b>instantané d'environnement git</b> est rangé (F-121 / SF-121-21).
     * Même garantie d'absence de collision que {@link #TREE_PATH} — barre oblique en tête. Son contenu
     * est le sous-bloc git déjà mis en forme (branche + statut court, ou « non »), embarqué verbatim
     * dans le bloc « Environnement » de la consigne système. <b>Figé (write-once)</b> : le statut git
     * change à chaque édition ; le rafraîchir casserait le cache de préfixe (F-134) à chaque tour
     * d'écriture. Il est donc capturé une seule fois et servi stable — la sémantique « instantané au
     * démarrage, non rafraîchi » de Claude Code.
     */
    public static final String ENV_PATH = "/__prompt_source_env__";

    /**
     * Chemin réservé où se range le {@code GOUVERNANCE.md} de la <b>racine du poste</b>, vu depuis un
     * <b>sujet</b> (F-177 / SF-177-01, décision D1). Le fichier vit au-dessus du dossier du sujet : il
     * ne peut pas se ranger sous son chemin relatif ({@code GOUVERNANCE.md} désigne déjà celui du
     * sujet). Un chemin absolu ne peut entrer en collision avec aucun fichier relatif réel.
     */
    public static final String HOST_GOVERNANCE_PATH = "/__host_governance__";

    /** Nom du fichier de règles du client, au poste comme au sujet (F-177 / SF-177-01). */
    public static final String GOVERNANCE_FILE = "GOUVERNANCE.md";

    /**
     * Dossier des <b>agents nommés</b> (F-182 / SF-182-01), relatif à la racine d'un sujet ou du poste.
     * Un agent est un fichier {@code .claude/agents/<nom>.md}, sans sous-dossier.
     */
    public static final String AGENTS_DIR = ".claude/agents/";

    /** Plafond d'agents rangés par origine (sujet, poste) : au-delà, le catalogue n'est plus lisible. */
    public static final int MAX_AGENT_FILES = 20;

    /**
     * Chemin réservé de l'<b>index des agents de la racine du poste</b> (F-182 / SF-182-01) : une ligne par
     * agent ({@code .claude/agents/<nom>.md}). Le contenu de chacun se range sous
     * {@code HOST_AGENTS_PATH + "/" + chemin}. Barre oblique en tête : aucune collision avec un vrai fichier
     * relatif. Ligne absente = jamais relu (on lit alors en direct) ; contenu vide = aucun agent.
     */
    public static final String HOST_AGENTS_PATH = "/__host_agents__";

    /** Code exact du runner pour un fichier absent : la seule issue qui retire une copie rangée. */
    static final String NOT_FOUND = "not_found";

    /** Sentinelle rangée quand le répertoire n'est pas un dépôt git : n'interroge plus git ensuite. */
    static final String ENV_NO_GIT = "Dépôt git : non";

    /** Lignes de statut git conservées dans l'instantané : au-delà, le bloc n'est plus « court ». */
    static final int MAX_GIT_STATUS_LINES = 15;

    /** Fenêtre bornée de la commande git de capture (clampée par le gateway bash). */
    static final long GIT_PROBE_TIMEOUT_MS = 15_000L;

    private final RunnerToolGateway runnerToolGateway;
    private final PromptSourceFileRepository files;

    /** Dernier rafraîchissement par projet — en mémoire : le perdre ne coûte qu'une lecture de plus. */
    private final Map<UUID, Instant> lastRefresh = new ConcurrentHashMap<>();

    public PromptSourceStore(RunnerToolGateway runnerToolGateway, PromptSourceFileRepository files) {
        this.runnerToolGateway = runnerToolGateway;
        this.files = files;
    }

    /** Vrai si le cache de ce projet est amorcé (au moins une ligne rangée). */
    @Transactional(readOnly = true)
    public boolean isPrimed(UUID userId, UUID workspaceId) {
        if (userId == null || workspaceId == null) {
            return false;
        }
        return files.existsByUserIdAndWorkspaceId(userId, workspaceId);
    }

    /**
     * Contenu rangé d'un fichier, ou vide.
     *
     * <p><b>Absent du cache = traité comme absent de la machine</b> : le vide rendu ici a la même
     * sémantique que celui de {@code readOptional}, si bien que le préfixe est identique à la lecture
     * directe.</p>
     */
    @Transactional(readOnly = true)
    public Optional<String> read(UUID userId, UUID workspaceId, String path) {
        if (userId == null || workspaceId == null || path == null) {
            return Optional.empty();
        }
        return files.findByUserIdAndWorkspaceIdAndPath(userId, workspaceId, path)
                .map(PromptSourceFile::getContent)
                .filter(content -> content != null);
    }

    /** L'arborescence rangée, ligne par ligne, ou une liste vide — au format de {@code safeTree}. */
    @Transactional(readOnly = true)
    public List<String> tree(UUID userId, UUID workspaceId) {
        return read(userId, workspaceId, TREE_PATH)
                .map(content -> content.isEmpty() ? List.<String>of() : List.of(content.split("\n")))
                .orElseGet(List::of);
    }

    /**
     * Range le contenu d'un fichier que la passerelle vient elle-même d'écrire (F-311 / SF-311-03) : le tour suivant le
     * voit sans attendre une relecture. Sans effet sur un projet qui n'a pas encore de copie.
     */
    public void remember(UUID userId, Workspace workspace, String path, String content) {
        if (isPrimed(userId, workspace.getId())) {
            store(userId, workspace, path, content);
        }
    }

    /**
     * Relit les sources de la consigne de ce projet et les range.
     *
     * <p>Appelée <b>hors du chemin critique</b> d'un tour. Ne lève jamais : un cache en panne doit
     * coûter une consigne un peu ancienne, jamais un tour raté. N'agit que sur cible {@code RUNNER} —
     * en {@code SANDBOX}, les fichiers vivent dans le stockage objet et ne coûtent aucun aller-retour.</p>
     *
     * @param coreFiles      fichiers toujours relus ({@code CLAUDE.md}, {@code STATE.md}, {@code PLAN-ACTION.md})
     * @param skillPathFilter prédicat retenant les chemins de skills dans l'arborescence
     * @param maxSkills      plafond de skills rangés (aligné sur le catalogue annoncé)
     */
    public void refresh(UUID userId, Workspace workspace, List<String> coreFiles,
            Predicate<String> skillPathFilter, int maxSkills) {
        if (userId == null || workspace == null || !workspace.isRunnerTarget()
                || workspace.getHostId() == null || workspace.getId() == null) {
            return;
        }
        if (!claimRefresh(workspace.getId())) {
            return;
        }
        RunnerTarget target = RunnerTargets.of(workspace);

        // 1) L'arborescence, d'abord : elle sert au catalogue de skills et se range comme une ligne.
        List<String> tree = List.of();
        try {
            RunnerCallResult listed = runnerToolGateway.listFiles(target, UUID.randomUUID().toString());
            if (listed.ok()) {
                String content = listed.content() == null ? "" : listed.content();
                store(userId, workspace, TREE_PATH, content);
                tree = content.isEmpty() ? List.of() : List.of(content.split("\n"));
            }
            // Pas ok = machine muette : on ne touche à RIEN, la copie précédente reste et sert.
        } catch (RuntimeException ex) {
            log.debug("Arborescence non rafraîchie ({})", ex.getClass().getSimpleName());
        }

        // 2) Les fichiers cœur, puis les skills du catalogue (bornés), puis les agents nommés du sujet
        //    (F-182 / SF-182-01, bornés) — au terminal du poste, ceux de la racine passent par 2 ter.
        List<String> paths = new ArrayList<>(coreFiles == null ? List.of() : coreFiles);
        if (skillPathFilter != null && maxSkills > 0) {
            tree.stream().filter(skillPathFilter).limit(maxSkills).forEach(paths::add);
        }
        if (!workspace.isHostTerminal()) {
            tree.stream().filter(PromptSourceStore::isAgentPath).limit(MAX_AGENT_FILES).forEach(paths::add);
        }
        for (String path : paths) {
            if (path == null || path.isBlank()) {
                continue;
            }
            try {
                RunnerCallResult read = runnerToolGateway.readFile(target,
                        UUID.randomUUID().toString(), path);
                if (read.ok()) {
                    store(userId, workspace, path, read.content() == null ? "" : read.content());
                }
                // Pas ok = absent ou illisible : on ne range rien, on ne détruit rien.
            } catch (RuntimeException ex) {
                log.debug("Source de consigne non lue ({})", ex.getClass().getSimpleName());
            }
        }

        // 2 bis) F-177 / SF-177-01 — le GOUVERNANCE.md de la RACINE DU POSTE, vu depuis un sujet : lu à la
        //    racine (chemin de projet vide), rangé sous un chemin réservé. Seul un « absent » exact retire
        //    la copie : une règle supprimée ne doit pas continuer de s'appliquer ; une machine muette, si.
        refreshHostGovernance(userId, workspace);

        // 2 ter) F-182 / SF-182-01 — les agents nommés de la RACINE DU POSTE : index + contenus, rangés sous
        //    un chemin réservé, pour que le catalogue ne coûte aucun aller-retour au tour suivant.
        refreshHostAgents(userId, workspace);

        // 3) L'instantané d'environnement git, figé (write-once) : capturé une seule fois, servi stable
        //    ensuite pour ne pas casser le préfixe (F-134). Voir ENV_PATH.
        captureEnvSnapshot(userId, workspace, target);
    }

    /**
     * Relit le {@code GOUVERNANCE.md} de la racine du poste pour un <b>sujet</b> (F-177 / SF-177-01).
     * Sans effet au terminal du poste (son propre {@code GOUVERNANCE.md} <i>est</i> celui de la racine,
     * déjà relu comme fichier cœur). Ne lève jamais.
     */
    public void refreshHostGovernance(UUID userId, Workspace workspace) {
        if (!isSubjectOfHost(workspace)) {
            return;
        }
        try {
            RunnerTarget root = new RunnerTarget(workspace.getHostId(), workspace.getId(), "");
            RunnerCallResult read = runnerToolGateway.readFile(root, UUID.randomUUID().toString(),
                    GOVERNANCE_FILE);
            if (read == null) {
                return;
            }
            if (read.ok()) {
                store(userId, workspace, HOST_GOVERNANCE_PATH, read.content() == null ? "" : read.content());
            } else if (NOT_FOUND.equals(read.errorCode())) {
                files.findByUserIdAndWorkspaceIdAndPath(userId, workspace.getId(), HOST_GOVERNANCE_PATH)
                        .ifPresent(files::delete);
            }
        } catch (RuntimeException ex) {
            log.debug("Règles du poste non relues ({})", ex.getClass().getSimpleName());
        }
    }

    /**
     * Relit les <b>agents nommés de la racine du poste</b> (F-182 / SF-182-01) et range leur index et leur
     * contenu sous {@link #HOST_AGENTS_PATH}. Un dossier absent (code exact {@code not_found}) vide l'index :
     * un agent supprimé ne doit plus être proposé. Une machine muette ne touche à rien. Ne lève jamais ;
     * aucun contenu n'est journalisé.
     */
    public void refreshHostAgents(UUID userId, Workspace workspace) {
        if (userId == null || workspace == null || workspace.getHostId() == null || workspace.getId() == null
                || !workspace.isRunnerTarget()) {
            return;
        }
        try {
            RunnerTarget agentsDir = new RunnerTarget(workspace.getHostId(), workspace.getId(),
                    AGENTS_DIR.substring(0, AGENTS_DIR.length() - 1));
            RunnerCallResult listed = runnerToolGateway.listFiles(agentsDir, UUID.randomUUID().toString());
            if (listed == null) {
                return;
            }
            if (!listed.ok()) {
                if (NOT_FOUND.equals(listed.errorCode())) {
                    store(userId, workspace, HOST_AGENTS_PATH, "");
                }
                return;
            }
            List<String> index = new ArrayList<>();
            String content = listed.content() == null ? "" : listed.content();
            for (String line : content.split("\n")) {
                String path = AGENTS_DIR + relative(line);
                if (isAgentPath(path) && index.size() < MAX_AGENT_FILES) {
                    index.add(path);
                }
            }
            RunnerTarget root = new RunnerTarget(workspace.getHostId(), workspace.getId(), "");
            List<String> kept = new ArrayList<>();
            for (String path : index) {
                RunnerCallResult read = runnerToolGateway.readFile(root, UUID.randomUUID().toString(), path);
                if (read != null && read.ok()) {
                    store(userId, workspace, HOST_AGENTS_PATH + "/" + path,
                            read.content() == null ? "" : read.content());
                    kept.add(path);
                } else if (read != null && !NOT_FOUND.equals(read.errorCode())
                        && read(userId, workspace.getId(), HOST_AGENTS_PATH + "/" + path).isPresent()) {
                    kept.add(path); // Illisible maintenant : la copie précédente continue de servir.
                }
            }
            store(userId, workspace, HOST_AGENTS_PATH, String.join("\n", kept));
        } catch (RuntimeException ex) {
            log.debug("Agents du poste non relus ({})", ex.getClass().getSimpleName());
        }
    }

    /**
     * L'index rangé des agents de la racine du poste (F-182 / SF-182-01), ou vide s'il n'a jamais été relu
     * (l'appelant lit alors en direct). Une liste vide signifie « aucun agent ».
     */
    @Transactional(readOnly = true)
    public Optional<List<String>> hostAgentPaths(UUID userId, UUID workspaceId) {
        return read(userId, workspaceId, HOST_AGENTS_PATH)
                .map(content -> content.isBlank() ? List.<String>of()
                        : content.lines().map(String::strip).filter(PromptSourceStore::isAgentPath).toList());
    }

    /** Le contenu rangé d'un agent de la racine du poste (F-182 / SF-182-01), ou vide. */
    @Transactional(readOnly = true)
    public Optional<String> readHostAgent(UUID userId, UUID workspaceId, String path) {
        return read(userId, workspaceId, HOST_AGENTS_PATH + "/" + path);
    }

    /**
     * Vrai si {@code path} désigne un agent nommé : {@code .claude/agents/<nom>.md}, sans sous-dossier
     * (F-182 / SF-182-01).
     */
    public static boolean isAgentPath(String path) {
        if (path == null) {
            return false;
        }
        String normalized = relative(path);
        if (!normalized.startsWith(AGENTS_DIR)) {
            return false;
        }
        String rest = normalized.substring(AGENTS_DIR.length());
        return rest.length() > 3 && !rest.contains("/")
                && rest.toLowerCase(java.util.Locale.ROOT).endsWith(".md");
    }

    /** Un chemin de listage normalisé : barres obliques, sans {@code ./} de tête ni blancs. */
    private static String relative(String raw) {
        String normalized = raw == null ? "" : raw.strip().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return normalized;
    }

    /**
     * Vrai si ce projet est un <b>sujet</b> sous la racine d'un poste : rattaché à une machine, avec un
     * chemin de projet non vide, et pas le terminal du poste (dont la racine est le dossier même).
     */
    public static boolean isSubjectOfHost(Workspace workspace) {
        if (workspace == null || workspace.getHostId() == null || workspace.isHostTerminal()) {
            return false;
        }
        String projectPath = workspace.getProjectPath();
        return projectPath != null && !projectPath.isBlank();
    }

    /**
     * Range directement le {@code GOUVERNANCE.md} de la racine du poste pour <b>tous</b> les projets
     * amorcés de ce poste (F-177 / SF-177-02) : une règle appliquée depuis un terminal doit valoir au
     * tour suivant de <b>n'importe quel</b> sujet du poste, sans attendre que chacun se rafraîchisse.
     * Le terminal du poste reçoit le contenu sous son propre chemin ({@code GOUVERNANCE.md}).
     */
    @Transactional
    public void putHostGovernance(UUID userId, List<Workspace> workspacesOfHost, String content) {
        if (userId == null || workspacesOfHost == null || content == null) {
            return;
        }
        for (Workspace workspace : workspacesOfHost) {
            if (workspace == null || workspace.getId() == null || !userId.equals(workspace.getUserId())
                    || !isPrimed(userId, workspace.getId())) {
                continue; // Un projet non amorcé relit en direct : rien à préparer pour lui.
            }
            if (workspace.isHostTerminal()) {
                store(userId, workspace, GOVERNANCE_FILE, content);
            } else if (isSubjectOfHost(workspace)) {
                store(userId, workspace, HOST_GOVERNANCE_PATH, content);
            }
        }
    }

    /**
     * Range un <b>agent du poste</b> validé (F-182 / SF-182-03) pour tous les projets amorcés du poste : son
     * contenu, et son chemin dans l'index des agents du poste — seulement là où l'index existe déjà (sinon le
     * catalogue relit en direct, et un index partiel masquerait les autres agents).
     */
    @Transactional
    public void putHostAgent(UUID userId, List<Workspace> workspacesOfHost, String path, String content) {
        if (userId == null || workspacesOfHost == null || !isAgentPath(path) || content == null) {
            return;
        }
        for (Workspace workspace : workspacesOfHost) {
            if (workspace == null || workspace.getId() == null || !userId.equals(workspace.getUserId())
                    || !isPrimed(userId, workspace.getId())) {
                continue;
            }
            Optional<String> index = read(userId, workspace.getId(), HOST_AGENTS_PATH);
            if (index.isEmpty()) {
                continue;
            }
            store(userId, workspace, HOST_AGENTS_PATH + "/" + path, content);
            if (index.get().lines().map(String::strip).noneMatch(path::equals)) {
                store(userId, workspace, HOST_AGENTS_PATH, index.get().isBlank() ? path : index.get() + "\n" + path);
            }
        }
    }

    /**
     * Range un <b>agent du sujet</b> validé (F-182 / SF-182-03) : son contenu, et son chemin dans
     * l'arborescence rangée, pour que le catalogue le voie au tour suivant. Sans effet hors projet amorcé.
     */
    @Transactional
    public void putSubjectAgent(UUID userId, Workspace workspace, String path, String content) {
        if (userId == null || workspace == null || workspace.getId() == null || !isAgentPath(path)
                || content == null || !userId.equals(workspace.getUserId()) || !isPrimed(userId, workspace.getId())) {
            return;
        }
        store(userId, workspace, path, content);
        List<String> tree = tree(userId, workspace.getId());
        if (tree.stream().map(String::strip).noneMatch(path::equals)) {
            List<String> grown = new ArrayList<>(tree);
            grown.add(path);
            store(userId, workspace, TREE_PATH, String.join("\n", grown));
        }
    }

    /**
     * Range directement un fichier d'un projet amorcé (F-177 / SF-177-02) — après une écriture validée
     * par l'utilisateur, pour que le tour suivant la voie sans attendre le rafraîchissement post-tour.
     * Sans effet sur un projet non amorcé ou d'un autre utilisateur.
     */
    @Transactional
    public void putFile(UUID userId, Workspace workspace, String path, String content) {
        if (userId == null || workspace == null || workspace.getId() == null || path == null
                || content == null || !userId.equals(workspace.getUserId())
                || !isPrimed(userId, workspace.getId())) {
            return;
        }
        store(userId, workspace, path, content);
    }

    /**
     * Capture <b>une seule fois</b> l'instantané git du projet (F-121 / SF-121-21) et le range mis en
     * forme au chemin réservé {@link #ENV_PATH}. Déjà rangé → on ne touche à rien (figé). Répertoire
     * non git → sentinelle {@link #ENV_NO_GIT} figée (on cesse d'interroger git). Échec de transport →
     * rien n'est rangé, le prochain refresh réessaiera. Ne lève jamais.
     */
    void captureEnvSnapshot(UUID userId, Workspace workspace, RunnerTarget target) {
        try {
            if (read(userId, workspace.getId(), ENV_PATH).isPresent()) {
                return; // Figé : déjà capturé.
            }
            String cwd = workspace.getProjectPath();
            RunnerCallResult probe = runnerToolGateway.bash(target, UUID.randomUUID().toString(),
                    "git status --short --branch", cwd, GIT_PROBE_TIMEOUT_MS, output -> { });
            if (probe == null || !probe.ok()) {
                return; // Transport en échec : ne rien figer, on réessaiera.
            }
            String rendered = renderGitSnapshot(probe.content());
            store(userId, workspace, ENV_PATH, rendered);
        } catch (RuntimeException ex) {
            log.debug("Instantané d'environnement non capturé ({})", ex.getClass().getSimpleName());
        }
    }

    /**
     * Met en forme la sortie de {@code git status --short --branch} en sous-bloc git de la consigne.
     * Une sortie sans ligne {@code ## <branche>} (répertoire non git) rend la sentinelle {@link
     * #ENV_NO_GIT}.
     */
    static String renderGitSnapshot(String rawOutput) {
        String output = rawOutput == null ? "" : rawOutput;
        String[] lines = output.split("\n", -1);
        String branchLine = null;
        List<String> statusLines = new ArrayList<>();
        for (String line : lines) {
            // Le retour trait est ôté, mais PAS l'espace de tête : dans `git status --short`, la
            // première colonne (statut de l'index) peut être un espace significatif (« M » = modifié
            // dans la copie de travail). Le stripper effacerait cette information.
            String trimmedRight = line.replace("\r", "");
            while (trimmedRight.endsWith(" ")) {
                trimmedRight = trimmedRight.substring(0, trimmedRight.length() - 1);
            }
            if (trimmedRight.isBlank()) {
                continue;
            }
            if (branchLine == null && trimmedRight.strip().startsWith("## ")) {
                branchLine = trimmedRight.strip().substring(3);
            } else {
                statusLines.add(trimmedRight);
            }
        }
        if (branchLine == null) {
            return ENV_NO_GIT; // Pas de dépôt git ici.
        }
        // La ligne de branche de --branch est « main...origin/main » : on ne garde que le nom local.
        int marker = branchLine.indexOf("...");
        String branch = (marker >= 0 ? branchLine.substring(0, marker) : branchLine).strip();
        StringBuilder block = new StringBuilder();
        block.append("Dépôt git : oui (branche : ").append(branch).append(")\n");
        block.append("État git (instantané au démarrage, non rafraîchi en cours de session) :\n");
        if (statusLines.isEmpty()) {
            block.append("(arbre de travail propre)");
        } else {
            int shown = Math.min(statusLines.size(), MAX_GIT_STATUS_LINES);
            for (int i = 0; i < shown; i++) {
                block.append(statusLines.get(i));
                if (i < shown - 1) {
                    block.append('\n');
                }
            }
            if (statusLines.size() > shown) {
                block.append("\n… et ").append(statusLines.size() - shown).append(" autre(s) ligne(s)");
            }
        }
        return block.toString();
    }

    // -------------------------------------------------------------- internes

    /**
     * Vrai si l'on prend la main pour rafraîchir ce projet maintenant. Le jeton est posé <b>avant</b>
     * la lecture : deux tours qui finissent en même temps ne doivent pas partir tous les deux.
     */
    private boolean claimRefresh(UUID workspaceId) {
        Instant now = Instant.now();
        Instant previous = lastRefresh.get(workspaceId);
        if (previous != null && Duration.between(previous, now).compareTo(MIN_INTERVAL) < 0) {
            return false;
        }
        lastRefresh.put(workspaceId, now);
        return true;
    }

    /**
     * Range un fichier.
     *
     * <p>Un contenu inchangé (même empreinte) n'est pas réécrit : seule {@code observed_at} bouge.
     * C'est ce qui garantit un préfixe byte-stable tant que la source ne change pas.</p>
     */
    void store(UUID userId, Workspace workspace, String path, String rawContent) {
        String content = rawContent.length() > MAX_CONTENT_CHARS
                ? rawContent.substring(0, MAX_CONTENT_CHARS)
                : rawContent;
        String digest = digestOf(content);
        PromptSourceFile existing = files
                .findByUserIdAndWorkspaceIdAndPath(userId, workspace.getId(), path).orElse(null);
        if (existing != null && digest.equals(existing.getDigest())) {
            existing.setObservedAt(OffsetDateTime.now());
            files.save(existing);
            return;
        }
        PromptSourceFile file = existing != null ? existing : PromptSourceFile.builder()
                .userId(userId).hostId(workspace.getHostId()).workspaceId(workspace.getId())
                .path(path).build();
        file.setContent(content);
        file.setDigest(digest);
        file.setObservedAt(OffsetDateTime.now());
        files.save(file);
    }

    private static String digestOf(String content) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            // SHA-256 est requis par la plateforme : ce chemin n'existe pas en pratique. On rend une
            // empreinte qui ne collera jamais, ce qui force la réécriture — jamais un silence.
            return String.valueOf(content.hashCode());
        }
    }
}
