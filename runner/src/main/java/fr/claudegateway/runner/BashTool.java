package fr.claudegateway.runner;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Outil {@code bash} du runner (F-38 / SF-38-07) : exécute <b>une vraie commande</b> sur la machine
 * de l'utilisateur, diffuse sa sortie ligne à ligne, rend son code de sortie, et se laisse tuer.
 *
 * <p>C'est la brique la plus sensible du lot. Les gardes, dans l'ordre où elles s'appliquent :</p>
 * <ol>
 *   <li><b>Opt-out machine</b> : sous {@code --no-bash}, l'outil répond {@code unsupported_tool}
 *       et rien n'est exécuté. La capacité n'est alors même pas annoncée à la gateway (contrat §2.1),
 *       qui refuse donc l'appel avant émission — mais le refus qui fait foi est celui d'ici.</li>
 *   <li><b>N commandes à la fois, pas plus</b> (F-195 / SF-195-02) : un sémaphore à N jetons
 *       ({@value #DEFAULT_CONCURRENCY} par défaut, réglable par {@code CLAUDE_RUNNER_BASH_CONCURRENCY},
 *       borné à {@value #MAX_CONCURRENCY}). Avant F-195 il n'en avait qu'un : la gateway ne pouvait
 *       rien paralléliser. Au-delà de N, le refus {@link #BUSY_MESSAGE} est inchangé (contrat F-188).
 *       Chaque appel a son propre {@link ToolContext} : les sorties ne se mélangent pas.</li>
 *   <li><b>Bornes</b> : sortie diffusée plafonnée, délai armé par l'aiguilleur, processus
 *       {@code destroyForcibly} dès que l'appel est abandonné.</li>
 * </ol>
 *
 * <p><b>Ce qu'il n'y a PAS, et ce que disait faussement ce commentaire.</b> Il affirmait jusqu'au
 * 2026-09-12 qu'« une commande ne s'exécute jamais hors de la racine exposée ». C'était vrai de son
 * {@code cwd} et <b>faux de tout le reste</b> : la ligne de commande n'a jamais été inspectée, et
 * {@code cat ../autre-client/.env} s'exécutait sans obstacle. La phrase a induit le product owner en
 * erreur pendant des jours ; elle est remplacée ici par ce qui est vrai. Le {@code cwd} est le
 * <b>répertoire de départ</b> du processus, rien de plus. Une commande va où le compte qui a lancé le
 * runner peut aller.</p>
 *
 * <p>Aucune inspection de la commande n'a été ajoutée en remplacement, et c'est délibéré : un shell
 * ne se confine pas par liste d'interdits — une variable, un {@code eval} ou un encodage en viennent
 * à bout. Seule une mise en conteneur confinerait, au prix de l'usage même du produit. Ce qui
 * s'interpose désormais est la <b>porte de confirmation</b> (armée par défaut depuis F-73), le
 * <b>journal d'audit</b>, le <b>coupe-circuit</b>, et le fait que l'application le <b>dise</b>.</p>
 *
 * <p><b>Threads</b> (piège identifié au cadrage) : {@code stdout} et {@code stderr} sont pompés sur
 * <b>deux threads dédiés</b>. Lire un {@code Process} en bloquant sur le thread du heartbeat ferait
 * passer le runner pour « déconnecté » en pleine exécution. Le thread appelant, lui, ne fait
 * qu'attendre la fin du processus.</p>
 *
 * <p><b>Messages</b> : une erreur ne cite que le chemin <b>demandé</b>, tel qu'il a été écrit —
 * on ne complète jamais avec l'arborescence de la machine.</p>
 */
public final class BashTool {

    /** Longueur maximale d'une ligne de commande acceptée. */
    static final int MAX_COMMAND_CHARS = 8_192;

    /** Taille maximale d'un fragment diffusé (contrat §2.3). */
    static final int MAX_CHUNK_BYTES = 16_384;

    /**
     * Sortie totale diffusée par appel. Au-delà, on cesse d'émettre et on marque {@code truncated} :
     * le processus continue (le tuer changerait son comportement), mais la machine n'inonde pas la
     * socket. La gateway ne garde de toute façon que 131 072 octets (contrat §5).
     */
    static final int MAX_STREAM_BYTES = 262_144;

    private final PathResolver paths;
    private final boolean enabled;
    private final ShellElection shell;
    private final Semaphore slot;
    /** Nombre de commandes de premier plan simultanées accepté (F-195 / SF-195-02). */
    private final int concurrency;
    /**
     * Registre des commandes de fond (F-121 / SF-121-07), partagé par la machine, ou {@code null} quand
     * ce montage n'offre pas l'arrière-plan (tests, chemins historiques) : {@code run_in_background} est
     * alors ignoré et la commande s'exécute en synchrone, exactement comme avant.
     */
    private final BackgroundShells background;

    /**
     * @param paths   résolution du {@code cwd} — dossier de <b>départ</b>, pas une borne (F-73)
     * @param enabled exécution autorisée sur cette machine (vrai sauf {@code --no-bash}, SF-38-19)
     * @param shell   interpréteur élu au démarrage (F-38 / SF-38-27) — l'outil ne choisit plus
     *                lui-même, il exécute sous celui que la machine a réellement
     */
    public BashTool(PathResolver paths, boolean enabled, ShellElection shell) {
        this(paths, enabled, shell, null);
    }

    /**
     * @param background registre des commandes de fond (F-121 / SF-121-07), partagé par tous les projets
     *                  de la machine ; {@code null} = pas d'arrière-plan sur ce montage
     */
    public BashTool(PathResolver paths, boolean enabled, ShellElection shell, BackgroundShells background) {
        this(paths, enabled, shell, background, DEFAULT_CONCURRENCY);
    }

    /**
     * @param concurrency commandes de premier plan simultanées acceptées (F-195 / SF-195-02), ramené
     *                    dans [1, {@value #MAX_CONCURRENCY}]
     */
    public BashTool(PathResolver paths, boolean enabled, ShellElection shell, BackgroundShells background,
            int concurrency) {
        this.concurrency = Math.max(1, Math.min(MAX_CONCURRENCY, concurrency));
        this.slot = new Semaphore(this.concurrency);
        this.paths = paths;
        this.enabled = enabled;
        this.shell = shell;
        this.background = background;
    }

    /** Défaut de commandes simultanées (F-195 / SF-195-02). */
    public static final int DEFAULT_CONCURRENCY = 4;
    /** Plafond absolu de commandes simultanées, quel que soit le réglage (F-195 / SF-195-02). */
    public static final int MAX_CONCURRENCY = 16;
    /** Variable d'environnement qui règle le nombre de commandes simultanées (F-195 / SF-195-02). */
    public static final String CONCURRENCY_ENV = "CLAUDE_RUNNER_BASH_CONCURRENCY";
    /** Préfixe de la capacité annoncée : {@code bash_parallel_<N>} (F-195 / SF-195-02). */
    public static final String PARALLEL_CAPABILITY_PREFIX = "bash_parallel_";
    /** Capacité annoncée : un appel peut choisir son interpréteur, champ {@code shell} (F-284 / SF-284-01). */
    public static final String SHELL_CHOICE_CAPABILITY = "shell_choice";
    /** Préfixe des interpréteurs présents : {@code shell_posix}, {@code shell_powershell}, {@code shell_cmd}. */
    public static final String SHELL_CAPABILITY_PREFIX = "shell_";

    /**
     * Réglage lu dans l'environnement : un entier ramené dans [1, {@value #MAX_CONCURRENCY}] ; absent
     * ou illisible ⇒ {@value #DEFAULT_CONCURRENCY}. Ne lève jamais.
     */
    public static int resolveConcurrency(java.util.Map<String, String> env) {
        String raw = env == null ? null : env.get(CONCURRENCY_ENV);
        if (raw == null || raw.isBlank()) {
            return DEFAULT_CONCURRENCY;
        }
        try {
            return Math.max(1, Math.min(MAX_CONCURRENCY, Integer.parseInt(raw.strip())));
        } catch (NumberFormatException e) {
            return DEFAULT_CONCURRENCY;
        }
    }

    /** Commandes de premier plan simultanées acceptées par ce montage (F-195 / SF-195-02). */
    public int concurrency() {
        return concurrency;
    }

    /** Vrai si cette machine autorise l'exécution de commandes (capacité {@code bash} annoncée). */
    public boolean enabled() {
        return enabled;
    }

    /**
     * Vrai si cette machine sait lancer des commandes <b>en arrière-plan</b> (F-121 / SF-121-07) :
     * l'exécution est autorisée <b>et</b> un registre est monté. Conditionne l'annonce de la capacité
     * {@code bash_background} et l'aiguillage de {@code bash_output}/{@code kill_shell}.
     */
    public boolean backgroundEnabled() {
        return enabled && background != null;
    }

    /** Registre des commandes de fond, ou {@code null} — pour l'aiguilleur {@link ToolRouter}. */
    BackgroundShells background() {
        return background;
    }

    /**
     * Refus d'une commande parce qu'une autre tourne encore. La gateway reconnaît CE texte pour
     * attendre que le poste se libère (F-188 / SF-188-02) : il ne doit pas changer sans elle — un
     * test de contrat les compare.
     */
    public static final String BUSY_MESSAGE = "Une commande est déjà en cours sur ce runner.";

    // ------------------------------------------------------------ basse priorité (F-247 / SF-247-06)

    /** Capacité annoncée : ce poste sait exécuter une commande qui cède la place. */
    public static final String LOW_PRIORITY_CAPABILITY = "low_priority";
    /** Refus d'une commande de basse priorité : le poste travaille, on reviendra plus tard. */
    public static final String BUSY_DEFERRED = "busy_deferred";
    /** Issue d'une commande de basse priorité tuée parce qu'une commande du PO est arrivée. */
    public static final String PREEMPTED = "preempted";
    /** Une sonde ne dure jamais plus de 20 s (porte Z5). */
    static final long LOW_MAX_MS = 20_000;
    /** Pas de relevé de CPU plus fin que ce pas (ms). */
    static final long LOW_POLL_MS = 50;

    /** Une seule commande de basse priorité à la fois (porte Z5). */
    private final Semaphore lowSlot = new Semaphore(1);
    /** Commandes « du PO » en vol (premier plan, preuves) : tant qu'il y en a, la basse priorité est refusée. */
    private final AtomicInteger normalInFlight = new AtomicInteger();
    /** Les processus de basse priorité vivants, et ceux qu'une commande du PO a préemptés. */
    private final java.util.Set<Process> lowProcesses = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Set<Process> preempted = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Vrai si l'entrée demande la basse priorité. */
    static boolean low(JsonNode input) {
        return input != null && "low".equals(input.path("priority").asText(""));
    }

    /** Tue toute commande de basse priorité en cours : le travail du PO passe d'abord (≤ 500 ms). */
    void preemptLow() {
        for (Process p : lowProcesses) {
            preempted.add(p);
            p.descendants().forEach(ProcessHandle::destroyForcibly);
            p.destroyForcibly();
        }
    }

    /** Une autre activité que les commandes (capture, synchro, téléchargement) occupe-t-elle le poste ? */
    private static boolean otherActivity() {
        return RunnerActivity.busy().stream().anyMatch(l -> !RunnerActivity.COMMAND.equals(l));
    }

    /**
     * Exécute la commande décrite par {@code input} et diffuse sa sortie via {@code context}.
     * Ne lève jamais : toute erreur devient un {@link ToolOutcome} porteur d'un code du contrat (§4).
     */
    public ToolOutcome run(JsonNode input, ToolContext context) {
        if (!enabled) {
            return ToolOutcome.error("unsupported_tool",
                    "L'exécution de commandes n'est pas activée sur ce runner.");
        }
        String command;
        Path workingDirectory;
        List<String> line;
        try {
            command = requireCommand(input);
            workingDirectory = resolveWorkingDirectory(input);
            // F-284 / SF-284-01 : l'interpréteur demandé par l'appel, sinon l'élu (ligne d'avant, à l'identique).
            line = shellCommand(input, command);
        } catch (ToolException e) {
            return ToolOutcome.error(e);
        }
        // F-121 / SF-121-07 : un lancement en arrière-plan ne prend PAS le sémaphore « une commande à
        // la fois » (un serveur de dev ne doit pas bloquer un bash de premier plan) et rend la main
        // tout de suite. Ignoré si le montage n'offre pas l'arrière-plan (background == null) : la
        // commande retombe alors en synchrone, exactement comme avant.
        if (low(input)) {
            // F-247 / SF-247-06 (Z4) : la basse priorité ne part jamais quand le poste travaille.
            if (normalInFlight.get() > 0 || otherActivity() || !lowSlot.tryAcquire()) {
                return ToolOutcome.error(BUSY_DEFERRED, "Le poste travaille : relevé remis à plus tard.");
            }
            try {
                return executeLow(line, workingDirectory, context);
            } finally {
                lowSlot.release();
            }
        }
        normalInFlight.incrementAndGet();
        try {
            preemptLow();
            if (background != null && input != null && input.path("background").asBoolean(false)) {
                return startInBackground(command, line, workingDirectory,
                        context == null ? null : context.callId());
            }
            if (!slot.tryAcquire()) {
                // Pas d'exécution concurrente non bornée : N processus au plus (F-195 / SF-195-02).
                return ToolOutcome.error("denied", BUSY_MESSAGE);
            }
            try {
                return execute(line, workingDirectory, context);
            } finally {
                slot.release();
            }
        } finally {
            normalInFlight.decrementAndGet();
        }
    }

    /**
     * F-247 / SF-247-06 — une commande de <b>basse priorité</b> : processus en priorité basse ({@code nice 19}, ou
     * {@code BelowNormal} sous Windows), 20 s au plus, tuée dès qu'une commande du PO arrive ({@link #PREEMPTED}),
     * CPU relevé et remonté. Ne prend pas de jeton du premier plan : elle ne bloque jamais le PO.
     */
    private ToolOutcome executeLow(List<String> commandLine, Path workingDirectory, ToolContext context) {
        List<String> line = lowPriorityLine(commandLine);
        ProcessBuilder builder = new ProcessBuilder(line).directory(workingDirectory.toFile());
        builder.redirectErrorStream(false);
        Process process;
        try {
            process = builder.start();
        } catch (IOException | RuntimeException e) {
            return ToolOutcome.error("exec_failed", "La commande n'a pas pu être démarrée.");
        }
        lowProcesses.add(process);
        if (WINDOWS) {
            belowNormal(process.pid());
        }
        StreamBudget budget = new StreamBudget(context);
        closeQuietly(process.getOutputStream());
        Thread out = pump(process.getInputStream(), "stdout", budget, "runner-bash-low-out");
        Thread err = pump(process.getErrorStream(), "stderr", budget, "runner-bash-low-err");
        long cpuMs = 0;
        boolean cancelled = false;
        boolean timedOut = false;
        long deadline = System.nanoTime() + LOW_MAX_MS * 1_000_000;
        try {
            while (!process.waitFor(LOW_POLL_MS, TimeUnit.MILLISECONDS)) {
                cpuMs = Math.max(cpuMs, cpuOf(process));
                if (System.nanoTime() > deadline) {
                    timedOut = true;
                    break;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            cancelled = true;
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                waitQuietly(process);
            }
            lowProcesses.remove(process);
            join(out);
            join(err);
        }
        boolean wasPreempted = preempted.remove(process);
        if (wasPreempted) {
            return new ToolOutcome(false, null, false, -1, PREEMPTED,
                    "Relevé interrompu : une commande du poste est passée devant.", null, cpuMs);
        }
        if (cancelled) {
            return ToolOutcome.error("cancelled", "Commande interrompue.");
        }
        if (timedOut) {
            return new ToolOutcome(false, null, false, -1, "timeout", "Sonde trop longue (20 s au plus).", null, cpuMs);
        }
        return new ToolOutcome(true, "", budget.truncated(), budget.bytes(), null, null, process.exitValue(), cpuMs);
    }

    static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT)
            .contains("win");

    /** La ligne en priorité basse : {@code nice -n 19} devant, là où {@code nice} existe (POSIX). */
    static List<String> lowPriorityLine(List<String> line) {
        if (WINDOWS) {
            return line;
        }
        for (String nice : new String[] {"/usr/bin/nice", "/bin/nice"}) {
            if (Files.isExecutable(Path.of(nice))) {
                List<String> out = new java.util.ArrayList<>(List.of(nice, "-n", "19"));
                out.addAll(line);
                return out;
            }
        }
        return line;
    }

    /** Sous Windows : passe le processus en {@code BelowNormal}, sans attendre (au mieux). */
    private static void belowNormal(long pid) {
        try {
            new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command",
                    "(Get-Process -Id " + pid + ").PriorityClass='BelowNormal'").redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException | RuntimeException ignored) {
            // la sonde reste bornée en durée et préemptible
        }
    }

    /** Le CPU consommé par un processus et ses descendants, en ms (0 si inconnu). */
    private static long cpuOf(Process process) {
        long total = process.info().totalCpuDuration().map(java.time.Duration::toMillis).orElse(0L);
        for (ProcessHandle child : (Iterable<ProcessHandle>) process.descendants()::iterator) {
            total += child.info().totalCpuDuration().map(java.time.Duration::toMillis).orElse(0L);
        }
        return total;
    }

    /**
     * <b>Captures de preuve</b> (F-212 / SF-212-01) : exécute les commandes de {@code input.commands}
     * à la suite dans un même shell et rend leur relevé (voir {@link ProofRun}). Mêmes gardes que
     * {@link #run} : opt-out machine, dossier de départ vérifié, un jeton du sémaphore pour toute la
     * session (elle compte pour une commande de premier plan). Ne lève jamais.
     */
    public ToolOutcome proofRun(JsonNode input, ToolContext context) {
        if (!enabled) {
            return ToolOutcome.error("unsupported_tool",
                    "L'exécution de commandes n'est pas activée sur ce runner.");
        }
        List<String> commands;
        Path workingDirectory;
        try {
            commands = ProofRun.commands(input);
            workingDirectory = resolveWorkingDirectory(input);
        } catch (ToolException e) {
            return ToolOutcome.error(e);
        }
        normalInFlight.incrementAndGet();
        try {
            preemptLow();
            if (!slot.tryAcquire()) {
                return ToolOutcome.error("denied", BUSY_MESSAGE);
            }
            try {
                return ProofRun.execute(shell, proofHost(), workingDirectory, commands, context);
            } finally {
                slot.release();
            }
        } finally {
            normalInFlight.decrementAndGet();
        }
    }

    /** Le poste vu par les captures, relevé une fois (le nom d'hôte peut coûter une résolution). */
    private volatile ProofHost proofHost;

    private ProofHost proofHost() {
        ProofHost host = proofHost;
        if (host == null) {
            host = ProofHost.detect(shell);
            proofHost = host;
        }
        return host;
    }

    // ------------------------------------------------------------------ arrière-plan

    /**
     * Démarre la commande <b>détachée</b> (F-121 / SF-121-07) : le processus survit à cet appel, sa
     * sortie est bufferisée dans le registre, et l'identifiant rendu ({@code bash_N}) sert ensuite à
     * {@code bash_output} et {@code kill_shell}. Rend la main immédiatement, sans attendre la fin.
     */
    private ToolOutcome startInBackground(String command, List<String> commandLine, Path workingDirectory,
            String callId) {
        ProcessBuilder builder = new ProcessBuilder(commandLine)
                .directory(workingDirectory.toFile());
        builder.redirectErrorStream(false);
        withProgressDir(builder, callId);
        Process process;
        try {
            process = builder.start();
        } catch (IOException | RuntimeException e) {
            return ToolOutcome.error("exec_failed", "La commande n'a pas pu être démarrée.");
        }
        java.util.Optional<String> id = background.register(command, process, callId);
        if (id.isEmpty()) {
            // Registre plein : on ne laisse pas un processus orphelin derrière un refus.
            process.destroyForcibly();
            return ToolOutcome.error("denied",
                    "Trop de commandes en arrière-plan (" + BackgroundShells.MAX_SHELLS
                            + " au plus). Arrête-en une avec kill_shell.");
        }
        return ToolOutcome.ok("Commande lancée en arrière-plan. Identifiant : " + id.get()
                + ". Relis sa sortie avec bash_output, arrête-la avec kill_shell.");
    }

    /**
     * F-293 / SF-293-02 — pose {@code CG_PROGRESS_DIR} dans l'environnement de la commande : le dossier où un process
     * long publie sa progression ({@code <racine>/<appel>}). Un {@code nohup} l'hérite ; le dossier n'est pas créé
     * ici (le script le crée s'il publie : {@code mkdir -p}), pour ne rien laisser derrière les milliers de commandes
     * qui ne publient rien.
     */
    static void withProgressDir(ProcessBuilder builder, String callId) {
        try {
            builder.environment().put(fr.claudegateway.runner.progress.ProgressConvention.DIR_ENV,
                    fr.claudegateway.runner.progress.ProgressPaths.forCall(callId).toString());
        } catch (RuntimeException e) {
            // Environnement non modifiable (politique de sécurité) : la commande part sans, rien d'autre ne change.
        }
    }

    /** Sortie nouvelle d'une commande de fond (F-121 / SF-121-07) ; {@code not_found} si l'id est inconnu. */
    ToolOutcome outputOf(JsonNode input) {
        if (background == null) {
            return ToolOutcome.error("unsupported_tool",
                    "L'arrière-plan n'est pas activé sur ce runner.");
        }
        String id = requireId(input);
        if (id == null) {
            return ToolOutcome.error("invalid_input", "Paramètre requis manquant : bash_id");
        }
        return background.output(id)
                .map(ToolOutcome::ok)
                .orElseGet(() -> ToolOutcome.error("not_found",
                        "Aucune commande en arrière-plan sous cet identifiant."));
    }

    /** Arrête une commande de fond (F-121 / SF-121-07) ; {@code not_found} si l'id est inconnu. */
    ToolOutcome killOf(JsonNode input) {
        if (background == null) {
            return ToolOutcome.error("unsupported_tool",
                    "L'arrière-plan n'est pas activé sur ce runner.");
        }
        String id = requireId(input);
        if (id == null) {
            return ToolOutcome.error("invalid_input", "Paramètre requis manquant : shell_id");
        }
        return background.kill(id)
                .map(ToolOutcome::ok)
                .orElseGet(() -> ToolOutcome.error("not_found",
                        "Aucune commande en arrière-plan sous cet identifiant."));
    }

    /** Arrête TOUTES les commandes de fond en cours (F-308 / SF-308-04) ; ne lève jamais. */
    ToolOutcome killAllShells() {
        if (background == null) {
            return ToolOutcome.error("unsupported_tool",
                    "L'arrière-plan n'est pas activé sur ce runner.");
        }
        return ToolOutcome.ok(background.killAll());
    }

    /** Identifiant de shell de fond, accepté sous {@code bash_id} ou {@code shell_id}, ou {@code null}. */
    private static String requireId(JsonNode input) {
        if (input == null) {
            return null;
        }
        for (String field : new String[] {"bash_id", "shell_id", "id"}) {
            JsonNode value = input.get(field);
            if (value != null && value.isTextual() && !value.asText().isBlank()) {
                String id = value.asText().strip();
                return id.length() <= 64 ? id : null;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ exécution

    private ToolOutcome execute(List<String> commandLine, Path workingDirectory, ToolContext context) {
        ProcessBuilder builder = new ProcessBuilder(commandLine)
                .directory(workingDirectory.toFile());
        builder.redirectErrorStream(false); // stdout et stderr restent distinguables (contrat §2.3)
        withProgressDir(builder, context == null ? null : context.callId());

        Process process;
        try {
            process = builder.start();
        } catch (IOException | RuntimeException e) {
            // Interpréteur absent, droits refusés : la commande n'a jamais tourné.
            return ToolOutcome.error("exec_failed", "La commande n'a pas pu être démarrée.");
        }

        StreamBudget budget = new StreamBudget(context);
        // stdin fermé tout de suite : une commande qui lit l'entrée standard reçoit EOF au lieu de
        // pendre jusqu'au délai — un `cat` sans argument ne doit pas bloquer le tour.
        closeQuietly(process.getOutputStream());
        Thread out = pump(process.getInputStream(), "stdout", budget, "runner-bash-out");
        Thread err = pump(process.getErrorStream(), "stderr", budget, "runner-bash-err");

        boolean cancelled = false;
        int exitCode;
        try {
            exitCode = process.waitFor();
        } catch (InterruptedException e) {
            // Annulation ou délai dépassé : l'aiguilleur a interrompu ce thread. On tue le processus
            // — sinon la commande continuerait sur la machine après la fin de l'appel.
            Thread.currentThread().interrupt();
            cancelled = true;
            exitCode = -1;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                waitQuietly(process);
            }
            join(out);
            join(err);
        }

        if (cancelled) {
            // Le code réel (timeout vs cancelled) est posé par l'aiguilleur, qui sait pourquoi il a
            // interrompu ; ce résultat-ci est ignoré si une trame terminale est déjà partie.
            return ToolOutcome.error("cancelled", "Commande interrompue.");
        }
        return new ToolOutcome(true, "", budget.truncated(), budget.bytes(), null, null, exitCode);
    }

    /**
     * Ligne de commande passée à l'interpréteur <b>élu</b>, sans découpage maison des arguments.
     *
     * <p>Avant SF-38-27, ce choix se faisait ici, sur {@code os.name} : {@code cmd.exe} dès qu'il
     * contenait « win ». La consigne système, elle, dicte {@code ls}/{@code find}/{@code grep -n} —
     * et sur cette cible {@code bash} est le seul outil d'exploration déclaré. Le choix est remonté
     * au démarrage, où l'on peut chercher un bash POSIX <b>et</b> le déclarer à la gateway.</p>
     */
    List<String> shellCommand(String command) {
        return shell.commandLine(command);
    }

    /**
     * Ligne de commande sous l'interpréteur <b>demandé</b> par l'appel (F-284 / SF-284-01), champ
     * facultatif {@code shell} : absent ⇒ l'élu, exactement comme avant. Un genre inconnu, ou absent de la
     * machine, est refusé ({@code invalid_input}) avant tout démarrage de processus.
     */
    List<String> shellCommand(JsonNode input, String command) {
        JsonNode requested = input == null ? null : input.get("shell");
        if (requested == null || requested.isNull()
                || (requested.isTextual() && requested.asText().isBlank())) {
            return shellCommand(command);
        }
        String raw = requested.asText("");
        ShellElection.Kind kind = ShellElection.parseKind(raw);
        if (kind == null) {
            throw new ToolException("invalid_input",
                    "Shell inconnu : " + shorten(raw) + " (posix, powershell ou cmd).");
        }
        ShellElection chosen = shell.forKind(kind);
        if (chosen == null) {
            throw new ToolException("invalid_input",
                    "Le shell " + kind.declared() + " n'est pas disponible sur ce poste.");
        }
        return chosen.commandLine(command);
    }

    /** Genres d'interpréteur disponibles sur ce poste (F-284 / SF-284-01), l'élu compris. */
    java.util.Set<ShellElection.Kind> availableShells() {
        return shell.availableKinds();
    }

    private static String shorten(String value) {
        String stripped = value.strip();
        return stripped.length() <= 32 ? stripped : stripped.substring(0, 32) + "…";
    }

    /**
     * Thread de pompage d'un flux du processus. Découpe sur les fins de ligne quand c'est possible,
     * et coupe de force au-delà de {@link #MAX_CHUNK_BYTES} pour une sortie sans retour à la ligne.
     */
    private Thread pump(InputStream stream, String name, StreamBudget budget, String threadName) {
        Thread thread = new Thread(() -> {
            StringBuilder line = new StringBuilder();
            byte[] buffer = new byte[8_192];
            // Le décodage est fait sur le tampon accumulé : un caractère UTF-8 à cheval sur deux
            // lectures ne doit pas produire de remplacement.
            try (InputStream in = stream) {
                Utf8Accumulator utf8 = new Utf8Accumulator();
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    for (char c : utf8.decode(buffer, read).toCharArray()) {
                        line.append(c);
                        if (c == '\n' || line.length() >= MAX_CHUNK_BYTES / 4) {
                            budget.emit(name, line.toString());
                            line.setLength(0);
                        }
                    }
                    if (budget.exhausted()) {
                        // Plafond atteint : on continue de vider le flux (sinon le processus se
                        // bloquerait sur un tube plein) mais on n'émet plus rien.
                        line.setLength(0);
                    }
                }
            } catch (IOException | RuntimeException e) {
                // Flux coupé (processus tué) : rien de plus à lire, ce n'est pas une erreur d'outil.
            } finally {
                if (line.length() > 0) {
                    budget.emit(name, line.toString());
                }
            }
        }, threadName);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    // ------------------------------------------------------------------- entrées

    private static String requireCommand(JsonNode input) {
        JsonNode value = input == null ? null : input.get("command");
        if (value == null || !value.isTextual()) {
            throw new ToolException("invalid_input", "Paramètre requis manquant : command");
        }
        String command = value.asText().strip();
        if (command.isEmpty()) {
            throw new ToolException("invalid_input", "Paramètre requis manquant : command");
        }
        if (command.length() > MAX_COMMAND_CHARS) {
            throw new ToolException("invalid_input", "Commande trop longue (8192 caractères au plus).");
        }
        if (command.indexOf('\0') >= 0) {
            throw new ToolException("invalid_input", "Commande invalide.");
        }
        return command;
    }

    /**
     * Répertoire <b>de départ</b> du processus : le dossier du projet par défaut, sinon le
     * {@code cwd} demandé — résolu par le {@link PathResolver}, qui accepte un chemin relatif, un
     * chemin absolu ou un {@code ~/…}. Il doit exister et être un dossier, sans quoi la commande
     * échouerait sans qu'on sache pourquoi.
     *
     * <p><b>Ce n'est pas une borne</b> : rien n'empêche la commande de sortir de ce dossier dès sa
     * première ligne, et ce n'était déjà pas le cas avant F-73.</p>
     */
    private Path resolveWorkingDirectory(JsonNode input) {
        JsonNode value = input == null ? null : input.get("cwd");
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            return paths.root();
        }
        PathResolver.Resolved resolved = paths.resolve(value.asText());
        if (!Files.exists(resolved.path())) {
            throw new ToolException("not_found", "Dossier introuvable : " + resolved.display());
        }
        if (!Files.isDirectory(resolved.path())) {
            throw new ToolException("not_a_file", "Le chemin n'est pas un dossier : " + resolved.display());
        }
        return resolved.path();
    }

    // -------------------------------------------------------------------- outils

    private static void closeQuietly(java.io.OutputStream stream) {
        try {
            stream.close();
        } catch (IOException e) {
            // Processus déjà terminé : sans conséquence.
        }
    }

    private static void waitQuietly(Process process) {
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void join(Thread thread) {
        try {
            // Borne courte : les pompes se terminent avec les flux du processus, déjà tué au besoin.
            thread.join(2_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Budget de diffusion d'un appel : compteur {@code seq} <b>partagé</b> entre {@code stdout} et
     * {@code stderr} (l'ordre des {@code seq} est l'ordre réel, c'est ce qui permet à la gateway de
     * reconstituer l'entrelacement) et plafond d'octets diffusés.
     */
    static final class StreamBudget {
        private final ToolContext context;
        private final AtomicInteger emitted = new AtomicInteger();
        private final AtomicBoolean truncated = new AtomicBoolean(false);
        private long bytes;

        StreamBudget(ToolContext context) {
            this.context = context;
        }

        /** Diffuse un fragment si le plafond n'est pas atteint et si l'appel n'est pas abandonné. */
        synchronized void emit(String stream, String chunk) {
            if (chunk == null || chunk.isEmpty()) {
                return;
            }
            long size = chunk.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + size > MAX_STREAM_BYTES) {
                truncated.set(true);
                return;
            }
            bytes += size;
            emitted.incrementAndGet();
            if (!context.cancelled()) {
                context.stream(stream, chunk);
            }
        }

        synchronized boolean exhausted() {
            return truncated.get();
        }

        boolean truncated() {
            return truncated.get();
        }

        synchronized long bytes() {
            return bytes;
        }
    }

    /** Décodeur UTF-8 incrémental : un caractère à cheval sur deux lectures reste intact. */
    private static final class Utf8Accumulator {
        private final java.nio.charset.CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPLACE);
        private java.nio.ByteBuffer pending = java.nio.ByteBuffer.allocate(0);

        String decode(byte[] data, int length) {
            java.nio.ByteBuffer input = java.nio.ByteBuffer.allocate(pending.remaining() + length);
            input.put(pending);
            input.put(data, 0, length);
            input.flip();
            java.nio.CharBuffer out = java.nio.CharBuffer.allocate(input.remaining() + 1);
            decoder.decode(input, out, false);
            pending = java.nio.ByteBuffer.allocate(input.remaining());
            pending.put(input);
            pending.flip();
            out.flip();
            return out.toString();
        }
    }
}
