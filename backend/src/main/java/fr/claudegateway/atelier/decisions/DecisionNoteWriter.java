package fr.claudegateway.atelier.decisions;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import fr.claudegateway.agent.AgentTurnMode;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.live.HostTurnActivity;
import fr.claudegateway.atelier.permission.AtelierPermissionService;
import fr.claudegateway.atelier.permission.PermissionEffect;
import fr.claudegateway.atelier.promptsource.PromptSourceStore;
import fr.claudegateway.runner.RunnerStatusService;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerErrorCodes;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerTargets;
import fr.claudegateway.runner.exec.RunnerToolGateway;
import fr.claudegateway.runner.exec.RunnerToolGateway.Insertion;
import fr.claudegateway.runner.host.RunnerHostNotFoundException;
import fr.claudegateway.runner.host.RunnerHostService;
import jakarta.annotation.PreDestroy;

/**
 * <b>Écrit les décisions relevées dans la fiche de leur sujet</b> (F-311 / SF-311-03), une seule fois et sans rien
 * écraser. Tant que le poste ne peut pas recevoir l'écriture, la note attend et dit pourquoi. Le poste fait autorité :
 * la fiche est relue en direct, et l'insertion est refusée si elle a changé entre-temps.
 */
@Service
public class DecisionNoteWriter {

    private static final Logger log = LoggerFactory.getLogger(DecisionNoteWriter.class);
    static final String STATE = "STATE.md";
    static final String PLAN = "PLAN-ACTION.md";
    static final String AUDIT_TOOL = "decision_note";
    static final String OFFLINE = "poste hors ligne";
    static final String UPDATE = "mettre à jour le runner du poste";
    static final String READ_ONLY = "mode plan, lecture seule";
    static final String BUSY = "un tour est en cours sur le poste";
    static final String UNREADABLE = "fiche illisible pour l'instant";
    /** Quinze notes de 700 caractères tiennent dans la borne d'écriture du runner. */
    static final int BATCH = 15;
    static final int MAX_FICHE_BYTES = 2 * 1024 * 1024;
    private static final int CHUNK = 393_216;
    static final Duration QUIET = Duration.ofSeconds(60);
    static final Duration LEASE = Duration.ofMinutes(5);
    /** Au-delà, on n'attend plus que le sujet concerné : un poste jamais au repos ne doit pas bloquer une note. */
    static final Duration MAX_WAIT = Duration.ofHours(2);
    static final int COMPARE_ATTEMPTS = 5;
    static final int WRITE_ATTEMPTS = 8;
    private static final List<String> WRITE_TOOLS = List.of("write_file", "edit_file", "multi_edit");
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private final DecisionNoteRepository notes;
    private final WorkspaceRepository workspaces;
    private final RunnerStatusService status;
    private final RunnerHostService hosts;
    private final HostTurnActivity activity;
    private final AtelierPermissionService permissions;
    private final RunnerToolGateway gateway;
    private final RunnerAuditService audit;
    private final PromptSourceStore promptSources;
    private final DecisionModelClient model;
    private final StaleDeliverables deliverables;
    private final DecisionNotesProperties properties;
    private final boolean askBeforeEdit;
    private final boolean scheduled;
    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "decision-notes-writer");
        thread.setDaemon(true);
        return thread;
    });

    DecisionNoteWriter(DecisionNoteRepository notes, WorkspaceRepository workspaces, RunnerStatusService status,
            RunnerHostService hosts, HostTurnActivity activity, AtelierPermissionService permissions,
            RunnerToolGateway gateway, RunnerAuditService audit, PromptSourceStore promptSources,
            DecisionModelClient model, StaleDeliverables deliverables, DecisionNotesProperties properties,
            @Value("${app.atelier.ask-before-edit:false}") boolean askBeforeEdit,
            @Value("${app.jobs.enabled:true}") boolean scheduled) {
        this.notes = notes;
        this.workspaces = workspaces;
        this.status = status;
        this.hosts = hosts;
        this.activity = activity;
        this.permissions = permissions;
        this.gateway = gateway;
        this.audit = audit;
        this.promptSources = promptSources;
        this.model = model;
        this.deliverables = deliverables;
        this.properties = properties;
        this.askBeforeEdit = askBeforeEdit;
        this.scheduled = scheduled;
    }

    @PreDestroy
    void stop() {
        executor.shutdown();
    }

    /** Toutes les 30 s, hors du fil du planificateur. Éteint avec la file durable (tests). */
    @Scheduled(fixedDelayString = "${app.atelier.decision-notes.sweep-ms:30000}", initialDelay = 45_000L)
    void schedule() {
        if (scheduled && properties.isEnabled() && running.compareAndSet(false, true)) {
            executor.execute(() -> {
                try {
                    sweep();
                } catch (RuntimeException e) {
                    log.warn("Rangement des décisions interrompu ({})", e.getClass().getSimpleName());
                } finally {
                    running.set(false);
                }
            });
        }
    }

    /** Un passage sur tous les sujets en attente ; l'échec d'un sujet n'arrête pas les autres. */
    void sweep() {
        for (DecisionNoteRepository.Waiting w : notes.waiting(OffsetDateTime.now(), PageRequest.of(0, 500))) {
            try {
                write(w.getUserId(), w.getTargetWorkspaceId());
            } catch (RuntimeException e) {
                log.warn("Fiche non complétée (sujet={}) : {}", w.getTargetWorkspaceId(),
                        e.getClass().getSimpleName());
            }
        }
    }

    /** Écrit ce qui attend pour un sujet. */
    void write(UUID userId, UUID subjectId) {
        OffsetDateTime now = OffsetDateTime.now();
        List<DecisionNote> waiting = notes.toWrite(userId, subjectId, now, PageRequest.of(0, 100));
        if (waiting.isEmpty()) {
            return;
        }
        Workspace subject = workspaces.findByIdAndUserId(subjectId, userId).orElse(null);
        if (subject == null || subject.isArchived() || !subject.isRunnerTarget() || subject.getHostId() == null) {
            settle(waiting, DecisionNote.Status.NON_ECRITE, "le sujet n'est plus sur un poste");
            return;
        }
        String wait;
        try {
            wait = reasonToWait(userId, subject, waiting, now);
        } catch (RunnerHostNotFoundException e) {
            settle(waiting, DecisionNote.Status.NON_ECRITE, "le poste n'existe plus");
            return;
        }
        if (wait != null) {
            say(waiting, wait);
            return;
        }
        if (!mayWrite(userId, subject)) {
            settle(waiting, DecisionNote.Status.NON_ECRITE, "les permissions du sujet demandent un accord pour écrire");
            return;
        }
        Map<UUID, Workspace> sources = sources(userId, waiting);
        List<DecisionNote> held = waiting.stream().filter(n -> readOnly(sources.get(n.getSourceWorkspaceId())))
                .toList();
        say(held, READ_ONLY);
        List<DecisionNote> batch = waiting.stream().filter(n -> !held.contains(n)).limit(BATCH).toList();
        if (batch.isEmpty() || notes.lease(batch.stream().map(DecisionNote::getId).toList(), now.plus(LEASE), now)
                != batch.size()) {
            return; // Un autre pod s'en occupe ; un bail partiel expire de lui-même.
        }
        complete(userId, subject, batch, sources);
    }

    private String reasonToWait(UUID userId, Workspace subject, List<DecisionNote> waiting, OffsetDateTime now) {
        if (!status.hostStatus(userId, subject.getHostId()).connected()) {
            return OFFLINE;
        }
        if (!hosts.declaredCapabilities(subject.getHostId()).contains(RunnerToolGateway.INSERT_CAPABILITY)) {
            return UPDATE;
        }
        if (readOnly(subject)) {
            return READ_ONLY;
        }
        boolean patient = waiting.get(0).getCreatedAt().isAfter(now.minus(MAX_WAIT));
        boolean busy = patient ? activity.hostBusy(userId, subject.getHostId(), QUIET, true)
                : activity.subjectBusy(userId, subject.getId());
        return busy ? BUSY : null;
    }

    private static boolean readOnly(Workspace workspace) {
        return workspace != null && AgentTurnMode.ANSWER_PLAN.name().equals(workspace.getChatThreadMode());
    }

    /** L'agent devrait-il demander, ou s'abstenir ? Alors la passerelle n'écrit pas non plus. */
    private boolean mayWrite(UUID userId, Workspace subject) {
        return WRITE_TOOLS.stream().allMatch(tool -> permissions.ruleFor(userId, subject.getId(), tool, null)
                .orElse(askBeforeEdit ? PermissionEffect.ASK : PermissionEffect.ALLOW) == PermissionEffect.ALLOW);
    }

    private Map<UUID, Workspace> sources(UUID userId, List<DecisionNote> batch) {
        Map<UUID, Workspace> out = new HashMap<>();
        batch.stream().map(DecisionNote::getSourceWorkspaceId).distinct()
                .forEach(id -> workspaces.findByIdAndUserId(id, userId).ifPresent(w -> out.put(id, w)));
        return out;
    }

    // ------------------------------------------------------------------ la fiche

    private void complete(UUID userId, Workspace subject, List<DecisionNote> batch, Map<UUID, Workspace> sources) {
        RunnerTarget target = RunnerTargets.of(subject);
        RunnerCallResult[] failure = new RunnerCallResult[1];
        Optional<byte[]> raw = read(target, STATE, failure);
        if (raw.isEmpty()) {
            String code = failure[0].errorCode();
            if ("not_found".equals(code)) {
                settle(batch, DecisionNote.Status.NON_ECRITE, "ce sujet n'a pas de fiche STATE.md");
            } else if ("too_large".equals(code)) {
                settle(batch, DecisionNote.Status.NON_ECRITE, "fiche trop volumineuse");
            } else {
                retry(batch, UNREADABLE);
            }
            return;
        }
        FicheText fiche;
        try {
            fiche = FicheText.of(raw.get());
        } catch (IllegalArgumentException e) {
            settle(batch, DecisionNote.Status.NON_ECRITE, e.getMessage());
            return;
        }

        List<DecisionNote> fresh = new ArrayList<>();
        for (DecisionNote note : batch) {
            DecisionNote.Status present = alreadyThere(fiche, note, sources);
            if (present == null) {
                fresh.add(note);
            } else {
                settle(List.of(note), present, null);
            }
        }
        if (fresh.isEmpty()) {
            return;
        }
        List<String> stateLines = fiche.lines().stream().map(FicheText.Line::text).toList();
        List<DecisionReconciliation.Verdict> verdicts = compare(userId, subject, fresh, stateLines, target);
        if (verdicts == null) {
            retry(fresh, "comparaison à la fiche à refaire");
            return;
        }

        Map<DecisionNote, String> added = new LinkedHashMap<>();
        Set<Integer> stale = new TreeSet<>();
        List<DecisionNote> already = new ArrayList<>();
        Set<DecisionNote> plan = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (int i = 0; i < fresh.size(); i++) {
            DecisionNote note = fresh.get(i);
            if (verdicts.get(i).already()) {
                already.add(note);
                continue;
            }
            added.put(note, fiche.writable(line(note, sources)));
            for (int number : verdicts.get(i).stale()) {
                if (number <= stateLines.size()) {
                    stale.add(number - 1);
                } else {
                    plan.add(note);
                }
            }
        }
        if (!added.isEmpty() && !insert(userId, subject, target, fiche, added, stale)) {
            return;
        }
        settle(already, DecisionNote.Status.DEJA_NOTEE, null);
        if (!added.isEmpty()) {
            List<DecisionNote> written = List.copyOf(added.keySet());
            settle(written, DecisionNote.Status.ECRITE, null);
            nameDeliverables(userId, subject, written, sources, plan);
        }
    }

    /** Écrit, ou range la raison de l'échec et rend faux. */
    private boolean insert(UUID userId, Workspace subject, RunnerTarget target, FicheText fiche,
            Map<DecisionNote, String> added, Set<Integer> stale) {
        List<String> newestFirst = new ArrayList<>(added.values());
        Collections.reverse(newestFirst);
        String mark = "(corrigé le " + DAY.format(OffsetDateTime.now().atZoneSameInstant(PARIS)) + ", voir « "
                + FicheText.SECTION + " »)";
        // Le runner accepte vingt insertions : la section, et au plus dix-neuf marques.
        List<Insertion> insertions = fiche.insertions(newestFirst, stale.stream().limit(19).toList(), mark);
        String callId = "decision-" + UUID.randomUUID();
        RunnerCallResult result = gateway.insertIntoFile(target, callId, STATE, fiche.sha256(), insertions);
        try {
            audit.recordCall(userId, target, callId, AUDIT_TOOL, STATE, result);
        } catch (RuntimeException e) {
            log.debug("Écriture non journalisée ({})", e.getClass().getSimpleName());
        }
        List<DecisionNote> batch = List.copyOf(added.keySet());
        if (result.ok()) {
            log.info("Fiche complétée (sujet={}) : {} note(s), {} ligne(s) marquée(s)", subject.getId(), batch.size(),
                    stale.size());
            try {
                promptSources.remember(userId, subject, STATE, fiche.after(insertions));
            } catch (RuntimeException e) {
                log.debug("Copie de la fiche non rangée ({})", e.getClass().getSimpleName());
            }
            return true;
        }
        if (RunnerToolGateway.CONFLICT.equals(result.errorCode())) {
            retry(batch, "la fiche vient de changer");
        } else if (RunnerErrorCodes.UNSUPPORTED_TOOL.equals(result.errorCode())) {
            retry(batch, UPDATE);
        } else if (result.errorCode() != null && result.errorCode().startsWith("runner_")) {
            retry(batch, OFFLINE);
        } else if (batch.stream().allMatch(n -> n.getAttempts() + 1 >= WRITE_ATTEMPTS)) {
            settle(batch, DecisionNote.Status.NON_ECRITE, "le poste refuse l'écriture de la fiche");
        } else {
            retry(batch, "le poste n'a pas pu écrire la fiche");
        }
        return false;
    }

    /** Le verdict du modèle ; {@code null} = à refaire. Après plusieurs pannes, tout est nouveau plutôt que perdu. */
    private List<DecisionReconciliation.Verdict> compare(UUID userId, Workspace subject, List<DecisionNote> fresh,
            List<String> stateLines, RunnerTarget target) {
        List<DecisionReconciliation.Source> sources = new ArrayList<>();
        sources.add(new DecisionReconciliation.Source(STATE, stateLines));
        read(target, PLAN, new RunnerCallResult[1]).ifPresent(bytes -> {
            try {
                sources.add(new DecisionReconciliation.Source(PLAN,
                        FicheText.of(bytes).lines().stream().map(FicheText.Line::text).toList()));
            } catch (IllegalArgumentException e) {
                log.debug("Plan non comparé ({})", e.getMessage());
            }
        });
        try {
            DecisionModelClient.Answer answer = model.ask(userId, subject.getId(), subject.getHostId(),
                    properties.reconcileModel(), DecisionReconciliation.SYSTEM,
                    DecisionReconciliation.message(fresh, sources));
            return DecisionReconciliation.read(answer.text(), fresh.size(), sources);
        } catch (RuntimeException e) {
            log.warn("Comparaison à la fiche en échec ({})", e.getClass().getSimpleName());
            return fresh.stream().allMatch(n -> n.getAttempts() >= COMPARE_ATTEMPTS)
                    ? Collections.nCopies(fresh.size(), DecisionReconciliation.Verdict.NEW) : null;
        }
    }

    /** La fiche porte-t-elle déjà ce texte ? Notre propre ligne : une réponse perdue après une écriture réussie. */
    private static DecisionNote.Status alreadyThere(FicheText fiche, DecisionNote note, Map<UUID, Workspace> sources) {
        String ours = fiche.writable(line(note, sources));
        String body = DecisionDetection.normalize(fiche.writable(note.getBody()));
        DecisionNote.Status found = null;
        for (FicheText.Line l : fiche.lines()) {
            if (l.text().startsWith(ours)) {
                return DecisionNote.Status.ECRITE;
            }
            if (body.length() >= 20 && DecisionDetection.normalize(l.text()).contains(body)) {
                found = DecisionNote.Status.DEJA_NOTEE;
            }
        }
        return found;
    }

    /** La ligne d'une note, toujours la même pour une note donnée. */
    static String line(DecisionNote note, Map<UUID, Workspace> sources) {
        Workspace source = sources.get(note.getSourceWorkspaceId());
        StringBuilder b = new StringBuilder("- ")
                .append(MINUTE.format(note.getSaidAt().atZoneSameInstant(PARIS))).append(" : ").append(note.getBody());
        if (note.getOldValue() != null) {
            b.append(" — remplace : « ").append(note.getOldValue()).append(" »");
        }
        b.append(note.getSaidBy() == DecisionNote.SaidBy.UTILISATEUR ? " (dit par l'utilisateur" : " (relevé par l'agent");
        if (source != null && source.getName() != null) {
            b.append(", terminal « ").append(DecisionDetection.oneLine(source.getName())).append(" »");
        }
        return b.append(')').append(note.isDoubtful() ? " [sujet à confirmer]" : "").toString();
    }

    private void nameDeliverables(UUID userId, Workspace subject, List<DecisionNote> written,
            Map<UUID, Workspace> sources, Set<DecisionNote> plan) {
        Map<UUID, Workspace> places = new LinkedHashMap<>();
        places.put(subject.getId(), subject);
        sources.values().stream().filter(w -> subject.getHostId().equals(w.getHostId()))
                .forEach(w -> places.putIfAbsent(w.getId(), w));
        List<List<String>> found = deliverables.find(userId, written, places.values());
        List<DecisionNote> changed = new ArrayList<>();
        for (int i = 0; i < written.size(); i++) {
            List<String> names = new ArrayList<>(plan.contains(written.get(i)) ? List.of(PLAN) : List.of());
            names.addAll(found.get(i));
            StringBuilder kept = new StringBuilder();
            for (String name : names) {
                if (kept.length() + name.length() + 1 <= 2_000) {
                    kept.append(kept.isEmpty() ? "" : "\n").append(name);
                }
            }
            if (!kept.isEmpty()) {
                written.get(i).setStaleDeliverables(kept.toString());
                changed.add(written.get(i));
            }
        }
        notes.saveAll(changed);
    }

    /** Les octets d'un fichier du sujet, ou vide avec l'échec dans {@code failure[0]}. */
    private Optional<byte[]> read(RunnerTarget target, String path, RunnerCallResult[] failure) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            RunnerCallResult part = gateway.readFileBytes(target, "decision-" + UUID.randomUUID(), path, out.size(),
                    CHUNK);
            if (part.ok() && part.bytes() != null && part.bytes() > MAX_FICHE_BYTES) {
                part = RunnerCallResult.backendError("too_large");
            }
            if (!part.ok()) {
                failure[0] = part;
                return Optional.empty();
            }
            byte[] bytes = Base64.getDecoder().decode(part.content());
            out.writeBytes(bytes);
            if (!part.truncated() || bytes.length == 0) {
                return Optional.of(out.toByteArray());
            }
        }
    }

    // ------------------------------------------------------------------ l'état des notes

    private void settle(List<DecisionNote> done, DecisionNote.Status as, String reason) {
        for (DecisionNote n : done) {
            n.setStatus(as);
            n.setReason(reason);
            n.setLeaseUntil(null);
            n.setSettledAt(OffsetDateTime.now());
        }
        notes.saveAll(done);
    }

    /** La note attend : dire pourquoi, sans écrire en base quand rien ne change. */
    private void say(List<DecisionNote> waiting, String reason) {
        List<DecisionNote> changed = waiting.stream().filter(n -> !reason.equals(n.getReason())).toList();
        changed.forEach(n -> n.setReason(reason));
        notes.saveAll(changed);
    }

    /** Nouvel essai, de plus en plus tard : 1, 2, 4… jusqu'à 60 min. */
    private void retry(List<DecisionNote> batch, String reason) {
        for (DecisionNote n : batch) {
            n.setReason(reason);
            n.setLeaseUntil(OffsetDateTime.now().plusMinutes(Math.min(60, 1L << Math.min(6, n.getAttempts()))));
            n.setAttempts(n.getAttempts() + 1);
        }
        notes.saveAll(batch);
    }
}
