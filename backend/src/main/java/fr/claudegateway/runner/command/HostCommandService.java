package fr.claudegateway.runner.command;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.permission.AtelierPermissionService;
import fr.claudegateway.atelier.permission.PermissionEffect;
import fr.claudegateway.mcp.McpSecretFilter;
import fr.claudegateway.push.PushEvent;
import fr.claudegateway.push.PushNotificationService;
import fr.claudegateway.runner.RunnerStatusService;
import fr.claudegateway.runner.audit.RunnerAuditOutcome;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerTargets;
import fr.claudegateway.runner.exec.RunnerToolGateway;
import fr.claudegateway.runner.host.RunnerHostNotFoundException;
import fr.claudegateway.runner.host.RunnerHostService;
import jakarta.annotation.PreDestroy;

/**
 * <b>La file de commandes du poste</b> (F-284 / SF-284-02) : une commande déposée (API REST, outil MCP,
 * écran) est exécutée par le runner <b>sans tour d'agent</b> — elle part telle quelle, la sortie revient
 * telle quelle.
 *
 * <p><b>Même autorisation que l'Atelier (D4)</b> : la commande vise un projet du poste, ou à défaut le
 * <b>terminal du poste</b> ; sa règle {@code bash} la plus spécifique ({@link AtelierPermissionService}),
 * sinon son réglage {@code agent_ask_before_bash}, tranche. {@code DENY} refuse, {@code ASK} met la commande
 * en attente d'un humain ({@link #approve} / {@link #deny}, depuis l'application), {@code ALLOW} la met en
 * file. Aucune méthode appelée par un outil MCP ne tranche une approbation.</p>
 *
 * <p><b>Livraison par la connexion existante (D3)</b> : le répartiteur ({@link #dispatch}) envoie chaque
 * commande en file à son poste <b>connecté</b> dont le runner annonce {@code shell_choice}, comme un appel
 * {@code bash} ordinaire ({@link RunnerToolGateway#bashInShell} → routeur multi-pods). La prise est
 * atomique : deux pods ne l'exécutent jamais deux fois. Le runner ne touche jamais la base.</p>
 */
@Service
public class HostCommandService {

    private static final Logger log = LoggerFactory.getLogger(HostCommandService.class);

    /** Outil inscrit au journal du poste ({@code runner_audit.tool}). */
    public static final String AUDIT_TOOL = "host_command";
    /** Capacité du runner qui sait recevoir la file : le choix du shell (SF-284-01). */
    public static final String CAPABILITY = "shell_choice";
    public static final long DEFAULT_TIMEOUT_MS = RunnerToolGateway.BASH_TIMEOUT_MS;
    public static final long DEFAULT_QUEUE_TIMEOUT_MS = 3_600_000L;
    static final long MIN_QUEUE_TIMEOUT_MS = 60_000L;
    static final long MAX_QUEUE_TIMEOUT_MS = 86_400_000L;
    /** Sortie gardée (D6) : 20 000 caractères du début, 10 000 de la fin, la marque des omis entre. */
    public static final int MAX_OUTPUT_CHARS = 30_000;
    static final int HEAD_CHARS = 20_000;
    static final int TAIL_CHARS = 10_000;
    /** Marge au-delà du délai avant de lire une exécution sans nouvelles comme perdue (pod redémarré). */
    static final long LOST_GRACE_MS = 120_000L;
    static final String NOTICE_UPDATE = "Mettez à jour le runner de ce poste : il ne sait pas encore "
            + "recevoir la file de commandes. La commande partira dès qu'il sera à jour.";
    static final String NOTICE_OFFLINE = "Poste hors ligne : la commande partira à sa reconnexion.";
    private static final int RECENT_LIMIT = 20;
    private static final int DISPATCH_BATCH = 100;
    private static final List<String> SHELLS = List.of("posix", "powershell", "cmd");

    private final HostCommandRepository repository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceService workspaceService;
    private final AtelierPermissionService permissionService;
    private final RunnerHostService hostService;
    private final RunnerStatusService statusService;
    private final RunnerToolGateway gateway;
    private final RunnerAuditService auditService;
    private final McpSecretFilter secretFilter;
    private final ObjectProvider<PushNotificationService> pushNotifications;
    private final long approvalTtlMs;
    private final ExecutorService executor;

    /** Le dossier d'un sujet à sa première utilisation (F-292 / SF-292-06) ; {@code null} = formes historiques. */
    private fr.claudegateway.atelier.sujets.SubjectFolderFirstUse subjectFolderFirstUse;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSubjectFolderFirstUse(fr.claudegateway.atelier.sujets.SubjectFolderFirstUse firstUse) {
        this.subjectFolderFirstUse = firstUse;
    }

    public HostCommandService(HostCommandRepository repository, WorkspaceRepository workspaceRepository,
            WorkspaceService workspaceService, AtelierPermissionService permissionService,
            RunnerHostService hostService, RunnerStatusService statusService, RunnerToolGateway gateway,
            RunnerAuditService auditService, McpSecretFilter secretFilter,
            ObjectProvider<PushNotificationService> pushNotifications,
            @Value("${app.host-commands.approval-ttl-ms:600000}") long approvalTtlMs,
            @Value("${app.host-commands.max-concurrent:8}") int maxConcurrent) {
        this.repository = repository;
        this.workspaceRepository = workspaceRepository;
        this.workspaceService = workspaceService;
        this.permissionService = permissionService;
        this.hostService = hostService;
        this.statusService = statusService;
        this.gateway = gateway;
        this.auditService = auditService;
        this.secretFilter = secretFilter;
        this.pushNotifications = pushNotifications;
        this.approvalTtlMs = approvalTtlMs > 0 ? approvalTtlMs : 600_000L;
        AtomicInteger counter = new AtomicInteger();
        this.executor = Executors.newFixedThreadPool(Math.max(1, maxConcurrent), runnable -> {
            Thread thread = new Thread(runnable, "host-command-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /**
     * Une demande de dépôt.
     *
     * @param projectId        projet visé, {@code null} = le terminal du poste
     * @param shell            {@code posix}, {@code powershell}, {@code cmd} (alias {@code bash}, {@code sh},
     *                         {@code pwsh}) ; {@code null} = l'interpréteur du poste
     * @param timeoutMs        délai d'exécution ; {@code null} = 120 s ; borné à [1 s ; 600 s]
     * @param queueTimeoutMs   délai laissé au poste pour la prendre ; {@code null} = 1 h ; borné à [1 min ; 24 h]
     */
    public record Submission(UUID userId, UUID hostId, UUID projectId, String command, String shell,
            Long timeoutMs, Long queueTimeoutMs, HostCommandOrigin origin, String clientLabel) {
    }

    /**
     * Dépose une commande et la tranche selon la politique du projet (ou du terminal du poste).
     *
     * @throws HostCommandException 400 (argument invalide, shell absent), 404 (projet introuvable)
     * @throws fr.claudegateway.runner.host.RunnerHostNotFoundException poste inconnu ou d'autrui (404)
     */
    public HostCommand submit(Submission submission) {
        UUID userId = submission.userId();
        String cmd = submission.command() == null ? "" : submission.command().strip();
        if (cmd.isEmpty()) {
            throw new HostCommandException(HttpStatus.BAD_REQUEST, "La commande est vide.");
        }
        if (cmd.length() > RunnerToolGateway.MAX_COMMAND_CHARS || cmd.indexOf('\0') >= 0) {
            throw new HostCommandException(HttpStatus.BAD_REQUEST, "Commande invalide ou trop longue ("
                    + RunnerToolGateway.MAX_COMMAND_CHARS + " caractères au plus).");
        }
        hostService.requireOwned(userId, submission.hostId());
        String shell = normalizeShell(submission.shell());
        Set<String> caps = hostService.declaredCapabilities(submission.hostId());
        if (shell != null && caps.contains(CAPABILITY) && !caps.contains("shell_" + shell)) {
            throw new HostCommandException(HttpStatus.BAD_REQUEST, shellMissing(shell, caps));
        }
        Workspace workspace = targetWorkspace(userId, submission.hostId(), submission.projectId());

        OffsetDateTime now = OffsetDateTime.now();
        long timeout = clamp(submission.timeoutMs(), DEFAULT_TIMEOUT_MS,
                RunnerToolGateway.MIN_BASH_TIMEOUT_MS, RunnerToolGateway.MAX_BASH_TIMEOUT_MS);
        long queueTimeout = clamp(submission.queueTimeoutMs(), DEFAULT_QUEUE_TIMEOUT_MS,
                MIN_QUEUE_TIMEOUT_MS, MAX_QUEUE_TIMEOUT_MS);
        HostCommand command = HostCommand.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .hostId(submission.hostId())
                .workspaceId(workspace.getId())
                .origin(submission.origin() == null ? HostCommandOrigin.REST : submission.origin())
                .clientLabel(shorten(submission.clientLabel(), 120))
                .command(cmd)
                .shell(shell)
                .timeoutMs(timeout)
                .queueTimeoutMs(queueTimeout)
                .createdAt(now)
                .build();

        PermissionEffect effect = permissionService.ruleFor(userId, workspace.getId(), "bash", cmd)
                .orElse(workspace.isAgentAskBeforeBash() ? PermissionEffect.ASK : PermissionEffect.ALLOW);
        switch (effect) {
            case DENY -> {
                command.setStatus(HostCommandStatus.REFUSEE);
                command.setDecidedAt(now);
                command.setErrorMessage("Refusée par une règle de permission du projet.");
                repository.save(command);
                audit(command, null, RunnerAuditOutcome.DENIED);
            }
            case ASK -> {
                command.setStatus(HostCommandStatus.EN_ATTENTE_APPROBATION);
                command.setExpiresAt(now.plusNanos(approvalTtlMs * 1_000_000L));
                repository.save(command);
                PushNotificationService push = pushNotifications.getIfAvailable();
                if (push != null) {
                    push.notify(userId, workspace.getId(), PushEvent.AUTHORIZATION_REQUESTED, "/postes");
                }
            }
            default -> {
                command.setStatus(HostCommandStatus.EN_ATTENTE);
                command.setDecidedAt(now);
                command.setExpiresAt(now.plusNanos(queueTimeout * 1_000_000L));
                repository.save(command);
                dispatchSoon(command.getId());
            }
        }
        return command;
    }

    /** Une commande du compte, états périmés résolus. */
    public Optional<HostCommand> find(UUID userId, UUID id) {
        if (userId == null || id == null) {
            return Optional.empty();
        }
        return repository.findByIdAndUserId(id, userId).map(this::settle);
    }

    /** Une commande du compte <b>sur ce poste</b>. */
    public HostCommand require(UUID userId, UUID hostId, UUID id) {
        return repository.findByIdAndUserIdAndHostId(id, userId, hostId).map(this::settle)
                .orElseThrow(() -> new HostCommandException(HttpStatus.NOT_FOUND, "Commande introuvable."));
    }

    /** Les 20 dernières commandes du poste (poste possédé). */
    public List<HostCommand> list(UUID userId, UUID hostId) {
        hostService.requireOwned(userId, hostId);
        return repository.findByUserIdAndHostIdOrderByCreatedAtDesc(userId, hostId, PageRequest.of(0, RECENT_LIMIT))
                .stream().map(this::settle).toList();
    }

    /**
     * Attend que la commande ait fini (ou ne puisse plus avancer sans un humain), au plus {@code waitMs}.
     */
    public Optional<HostCommand> await(UUID userId, UUID id, long waitMs) {
        long deadline = System.currentTimeMillis() + Math.max(0L, waitMs);
        Optional<HostCommand> current = find(userId, id);
        while (current.isPresent() && inFlight(current.get().getStatus())
                && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(Math.min(250L, Math.max(1L, deadline - System.currentTimeMillis())));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
            current = find(userId, id);
        }
        return current;
    }

    /** <b>Geste humain</b> (application) : approuve, la commande entre en file. */
    public HostCommand approve(UUID userId, UUID hostId, UUID id) {
        require(userId, hostId, id);
        OffsetDateTime now = OffsetDateTime.now();
        if (repository.transition(id, userId, HostCommandStatus.EN_ATTENTE_APPROBATION, HostCommandStatus.EN_ATTENTE,
                now) == 0) {
            throw new HostCommandException(HttpStatus.CONFLICT, "Cette commande n'attend plus d'approbation.");
        }
        HostCommand command = reload(id, userId);
        command.setExpiresAt(now.plusNanos(command.getQueueTimeoutMs() * 1_000_000L));
        repository.save(command);
        dispatchSoon(id);
        return command;
    }

    /** <b>Geste humain</b> (application) : refuse. Rien ne part sur le poste. */
    public HostCommand deny(UUID userId, UUID hostId, UUID id) {
        require(userId, hostId, id);
        if (repository.transition(id, userId, HostCommandStatus.EN_ATTENTE_APPROBATION, HostCommandStatus.REFUSEE,
                OffsetDateTime.now()) == 0) {
            throw new HostCommandException(HttpStatus.CONFLICT, "Cette commande n'attend plus d'approbation.");
        }
        HostCommand command = reload(id, userId);
        command.setErrorMessage("Refusée dans l'application.");
        repository.save(command);
        audit(command, null, RunnerAuditOutcome.DENIED);
        return command;
    }

    /** Annule une commande qui n'est pas encore partie. */
    public HostCommand cancel(UUID userId, UUID hostId, UUID id) {
        HostCommand current = require(userId, hostId, id);
        OffsetDateTime now = OffsetDateTime.now();
        if (current.getStatus() != HostCommandStatus.EN_ATTENTE
                && current.getStatus() != HostCommandStatus.EN_ATTENTE_APPROBATION) {
            throw new HostCommandException(HttpStatus.CONFLICT, "Cette commande est déjà partie ou terminée.");
        }
        if (repository.transition(id, userId, current.getStatus(), HostCommandStatus.ANNULEE, now) == 0) {
            throw new HostCommandException(HttpStatus.CONFLICT, "Cette commande est déjà partie ou terminée.");
        }
        HostCommand command = reload(id, userId);
        command.setNotice(null);
        repository.save(command);
        audit(command, null, RunnerAuditOutcome.CANCELLED);
        return command;
    }

    // ------------------------------------------------------------------ répartition

    /** Toutes les 3 s : les commandes en file partent vers leurs postes ; les attentes échues expirent. */
    @Scheduled(fixedDelayString = "${app.host-commands.dispatch-ms:3000}", initialDelay = 10_000L)
    public void dispatch() {
        try {
            for (HostCommand waiting : repository.findByStatusOrderByCreatedAtAsc(
                    HostCommandStatus.EN_ATTENTE_APPROBATION, PageRequest.of(0, DISPATCH_BATCH))) {
                isolated(waiting, () -> settle(waiting));
            }
            for (HostCommand queued : repository.findByStatusOrderByCreatedAtAsc(HostCommandStatus.EN_ATTENTE,
                    PageRequest.of(0, DISPATCH_BATCH))) {
                isolated(queued, () -> dispatchOne(queued));
            }
        } catch (RuntimeException ex) {
            log.warn("Répartition de la file de commandes impossible : {}", ex.getMessage());
        }
    }

    /**
     * Une commande en échec ne bloque pas les suivantes : la file est prise de la plus ancienne à la plus
     * récente, une seule erreur ne doit pas l'arrêter. Un poste supprimé entre-temps clôt sa commande.
     */
    private void isolated(HostCommand command, Runnable step) {
        try {
            try {
                step.run();
            } catch (RunnerHostNotFoundException ex) {
                fail(command, "host_not_found", "Le poste n'existe plus.");
            }
        } catch (RuntimeException ex) {
            log.warn("Commande du poste non répartie (commande={}) : {}", command.getId(), ex.getMessage());
        }
    }

    private void dispatchSoon(UUID id) {
        executor.execute(() -> repository.findById(id).ifPresent(command -> {
            try {
                dispatchOne(command);
            } catch (RuntimeException ex) {
                log.warn("Répartition immédiate impossible (commande={}) : {}", id, ex.getMessage());
            }
        }));
    }

    /** Envoie une commande en file à son poste s'il peut la prendre ; sinon dit pourquoi elle attend. */
    void dispatchOne(HostCommand command) {
        if (command.getStatus() != HostCommandStatus.EN_ATTENTE) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now();
        if (command.getExpiresAt() != null && now.isAfter(command.getExpiresAt())) {
            expire(command, "Le poste n'a pas pris la commande dans le délai d'attente.");
            return;
        }
        boolean connected = statusService.hostStatus(command.getUserId(), command.getHostId()).connected();
        if (!connected) {
            note(command, NOTICE_OFFLINE);
            return;
        }
        Set<String> caps = hostService.declaredCapabilities(command.getHostId());
        if (!caps.contains(CAPABILITY)) {
            note(command, NOTICE_UPDATE);
            return;
        }
        if (!caps.contains("bash")) {
            fail(command, "unsupported_tool",
                    "L'exécution de commandes n'est pas activée sur ce poste (runner lancé avec --no-bash).");
            return;
        }
        if (command.getShell() != null && !caps.contains("shell_" + command.getShell())) {
            fail(command, "invalid_input", shellMissing(command.getShell(), caps));
            return;
        }
        if (repository.transition(command.getId(), command.getUserId(), HostCommandStatus.EN_ATTENTE,
                HostCommandStatus.EN_COURS, command.getDecidedAt() == null ? now : command.getDecidedAt()) == 0) {
            return; // Un autre pod l'a prise, ou elle a été annulée entre-temps.
        }
        HostCommand running = reload(command.getId(), command.getUserId());
        running.setStartedAt(now);
        running.setNotice(null);
        repository.save(running);
        executor.execute(() -> run(running.getId(), running.getUserId()));
    }

    /** Envoie la commande au runner et range son issue. Ne lève jamais. */
    void run(UUID id, UUID userId) {
        HostCommand command = repository.findByIdAndUserId(id, userId).orElse(null);
        if (command == null || command.getStatus() != HostCommandStatus.EN_COURS) {
            return;
        }
        RunnerTarget target = new RunnerTarget(command.getHostId(), command.getWorkspaceId(), "");
        RunnerCallResult result;
        try {
            Optional<Workspace> workspace = workspaceRepository.findByIdAndUserId(command.getWorkspaceId(), userId);
            if (workspace.isEmpty()) {
                result = RunnerCallResult.backendError("invalid_input", "Le projet n'existe plus.");
            } else {
                target = RunnerTargets.of(workspace.get());
                RunnerTarget project = target;
                java.util.function.Supplier<RunnerCallResult> send = () -> gateway.bashInShell(project,
                        callId(command), command.getCommand(), command.getShell(), command.getTimeoutMs());
                result = send.get();
                if (subjectFolderFirstUse != null) {
                    // F-292 / SF-292-06 : première commande d'un sujet préparé poste éteint.
                    result = subjectFolderFirstUse.rescue(userId, workspace.get(), project, result, true, send)
                            .result();
                }
            }
        } catch (RuntimeException ex) {
            log.warn("Commande du poste non aboutie (commande={}) : {}", id, ex.getMessage());
            result = RunnerCallResult.backendError("runner_protocol_error", "La commande n'a pas pu aboutir.");
        }
        try {
            record(command, result);
            auditService.recordCall(userId, target, callId(command), AUDIT_TOOL, auditTarget(command), result);
        } catch (RuntimeException ex) {
            log.warn("Issue d'une commande du poste non rangée (commande={}) : {}", id, ex.getMessage());
        }
    }

    private void record(HostCommand command, RunnerCallResult result) {
        String raw = result.streamed() == null || result.streamed().isEmpty()
                ? (result.content() == null ? "" : result.content())
                : result.streamed();
        Bounded bounded = bound(secretFilter.maskString(raw));
        command.setExitCode(result.exitCode());
        command.setDurationMs(result.durationMs());
        command.setOutput(bounded.text());
        command.setOutputTruncated(bounded.cut() || result.truncated() || result.streamTruncated());
        command.setErrorCode(result.ok() ? null : shorten(result.errorCode(), 32));
        command.setErrorMessage(result.ok() ? null : shorten(secretFilter.maskString(result.errorMessage()), 500));
        command.setFinishedAt(OffsetDateTime.now());
        // L'état terminal en dernier : qui le voit doit trouver le résultat et l'erreur déjà posés.
        command.setStatus(result.ok() ? HostCommandStatus.FAITE : HostCommandStatus.ECHEC);
        repository.save(command);
    }

    /** Purge quotidienne des commandes de plus de 30 jours. */
    @Scheduled(cron = "${app.host-commands.purge-cron:0 50 3 * * *}")
    public void purge() {
        try {
            int purged = repository.purgeBefore(OffsetDateTime.now().minusDays(30));
            if (purged > 0) {
                log.info("Commandes de poste purgées : {}", purged);
            }
        } catch (RuntimeException ex) {
            log.warn("Purge des commandes de poste impossible : {}", ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ interne

    /** Le projet visé (possédé, rattaché à ce poste), ou le terminal du poste. */
    private Workspace targetWorkspace(UUID userId, UUID hostId, UUID projectId) {
        if (projectId == null) {
            return workspaceService.openHostTerminal(userId, hostId);
        }
        Workspace workspace = workspaceRepository.findByIdAndUserId(projectId, userId)
                .orElseThrow(() -> new HostCommandException(HttpStatus.NOT_FOUND, "Projet introuvable."));
        if (!hostId.equals(workspace.getHostId()) || !workspace.isRunnerTarget()) {
            throw new HostCommandException(HttpStatus.BAD_REQUEST, "Ce projet n'est pas rattaché à ce poste.");
        }
        return workspace;
    }

    /** Résout les états périmés : attente échue ⇒ expirée ; exécution sans nouvelles ⇒ échec. */
    private HostCommand settle(HostCommand command) {
        OffsetDateTime now = OffsetDateTime.now();
        boolean waiting = command.getStatus() == HostCommandStatus.EN_ATTENTE_APPROBATION
                || command.getStatus() == HostCommandStatus.EN_ATTENTE;
        if (waiting && command.getExpiresAt() != null && now.isAfter(command.getExpiresAt())) {
            return expire(command, command.getStatus() == HostCommandStatus.EN_ATTENTE_APPROBATION
                    ? "Personne ne l'a approuvée dans le délai."
                    : "Le poste n'a pas pris la commande dans le délai d'attente.");
        }
        if (command.getStatus() == HostCommandStatus.EN_COURS && command.getStartedAt() != null
                && now.isAfter(command.getStartedAt().plusNanos((command.getTimeoutMs() + LOST_GRACE_MS) * 1_000_000L))) {
            command.setStatus(HostCommandStatus.ECHEC);
            command.setErrorCode("lost");
            command.setErrorMessage("Exécution interrompue sans résultat (serveur redémarré ou poste perdu).");
            command.setFinishedAt(now);
            repository.save(command);
        }
        return command;
    }

    private HostCommand expire(HostCommand command, String message) {
        if (repository.transition(command.getId(), command.getUserId(), command.getStatus(),
                HostCommandStatus.EXPIREE, OffsetDateTime.now()) == 0) {
            return repository.findByIdAndUserId(command.getId(), command.getUserId()).orElse(command);
        }
        HostCommand expired = reload(command.getId(), command.getUserId());
        expired.setErrorMessage(message);
        expired.setNotice(null);
        repository.save(expired);
        audit(expired, null, RunnerAuditOutcome.TIMEOUT);
        return expired;
    }

    private void fail(HostCommand command, String code, String message) {
        if (repository.transition(command.getId(), command.getUserId(), HostCommandStatus.EN_ATTENTE,
                HostCommandStatus.ECHEC, OffsetDateTime.now()) == 0) {
            return;
        }
        HostCommand failed = reload(command.getId(), command.getUserId());
        failed.setErrorCode(code);
        failed.setErrorMessage(message);
        failed.setNotice(null);
        failed.setFinishedAt(OffsetDateTime.now());
        repository.save(failed);
        audit(failed, null, RunnerAuditOutcome.ERROR);
    }

    /** Pose le motif d'attente, seulement s'il change (le répartiteur repasse toutes les 3 s). */
    private void note(HostCommand command, String notice) {
        if (!notice.equals(command.getNotice())) {
            command.setNotice(notice);
            repository.save(command);
        }
    }

    private void audit(HostCommand command, Workspace workspace, RunnerAuditOutcome outcome) {
        RunnerTarget target = workspace == null
                ? new RunnerTarget(command.getHostId(), command.getWorkspaceId(), "")
                : RunnerTargets.of(workspace);
        auditService.recordDenied(command.getUserId(), target, callId(command), AUDIT_TOOL, auditTarget(command),
                outcome);
    }

    private HostCommand reload(UUID id, UUID userId) {
        return repository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new HostCommandException(HttpStatus.NOT_FOUND, "Commande introuvable."));
    }

    private static boolean inFlight(HostCommandStatus status) {
        return status == HostCommandStatus.EN_ATTENTE || status == HostCommandStatus.EN_COURS;
    }

    /** Genre normalisé, {@code null} si absent. */
    static String normalizeShell(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.strip().toLowerCase(Locale.ROOT);
        String normalized = switch (value) {
            case "bash", "sh" -> "posix";
            case "pwsh" -> "powershell";
            default -> value;
        };
        if (!SHELLS.contains(normalized)) {
            throw new HostCommandException(HttpStatus.BAD_REQUEST, "Shell inconnu : " + shorten(raw.strip(), 32)
                    + " (posix, powershell ou cmd).");
        }
        return normalized;
    }

    private static String shellMissing(String shell, Set<String> caps) {
        Set<String> present = new TreeSet<>();
        caps.stream().filter(c -> c.startsWith("shell_") && !CAPABILITY.equals(c))
                .forEach(c -> present.add(c.substring("shell_".length())));
        return "Le shell " + shell + " n'est pas disponible sur ce poste"
                + (present.isEmpty() ? "." : " (disponibles : " + String.join(", ", present) + ").");
    }

    /** Sortie bornée proprement (D6) : le début et la fin, la marque des caractères omis entre les deux. */
    static Bounded bound(String raw) {
        String text = raw == null ? "" : raw;
        if (text.length() <= MAX_OUTPUT_CHARS) {
            return new Bounded(text, false);
        }
        int omitted = text.length() - HEAD_CHARS - TAIL_CHARS;
        return new Bounded(text.substring(0, HEAD_CHARS)
                + "\n… [" + omitted + " caractères omis] …\n"
                + text.substring(text.length() - TAIL_CHARS), true);
    }

    record Bounded(String text, boolean cut) {
    }

    static String callId(HostCommand command) {
        return "hc-" + command.getId();
    }

    /** Cible du journal du poste : l'origine et la commande. Jamais la sortie. */
    static String auditTarget(HostCommand command) {
        String origin = command.getOrigin() == null ? "REST" : command.getOrigin().name();
        String who = command.getClientLabel() == null ? origin : origin + " " + command.getClientLabel();
        return "[" + who + "] " + command.getCommand();
    }

    private static long clamp(Long value, long fallback, long min, long max) {
        long v = value == null || value <= 0 ? fallback : value;
        return Math.max(min, Math.min(max, v));
    }

    private static String shorten(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
