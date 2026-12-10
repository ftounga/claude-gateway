package fr.claudegateway.runner.process;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.push.PushEvent;
import fr.claudegateway.push.PushNotificationService;
import fr.claudegateway.runner.RunnerIdentity;
import fr.claudegateway.runner.audit.RunnerAuditRepository;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;

/**
 * <b>Les process de fond des postes</b> (F-293 / SF-293-01) : la gateway range l'instantané que pousse chaque runner,
 * retrouve le sujet de l'appel qui a lancé le process, notifie la fin d'un long process, et rend à l'écran ce qui
 * tourne.
 *
 * <p><b>Isolation</b> : l'ingestion n'écrit que pour le compte et le poste <b>du jeton</b> ; le sujet n'est déduit que
 * d'une ligne {@code runner_audit} du même compte et du même poste ; la lecture filtre toujours {@code user_id}.</p>
 */
@Service
public class BackgroundProcessService {

    private static final Logger log = LoggerFactory.getLogger(BackgroundProcessService.class);

    /** Entrées rangées par instantané, au plus. */
    static final int MAX_ENTRIES = 30;
    static final int MAX_TAIL_LINES = 8;
    static final int MAX_TAIL_LINE = 240;
    static final int MAX_TAIL = 2_000;
    /** Un process plus court ne notifie pas sa fin : on l'a vu finir. */
    static final Duration NOTIFY_MIN_DURATION = Duration.ofMinutes(2);
    /** Ce que l'écran montre d'un process fini. */
    static final Duration VISIBLE_AFTER_END = Duration.ofHours(24);
    /** Rétention d'un process fini. */
    static final Duration RETENTION = Duration.ofDays(7);
    /** Fenêtre de recherche du sujet d'un appel. */
    static final Duration CALL_WINDOW = Duration.ofHours(48);

    static final String LOST_MESSAGE = "Perdu de vue : le runner a redémarré ou le suivi s'est arrêté.";

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9:._@/-]{1,200}");
    private static final Pattern CALL_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\t]]");

    private final BackgroundProcessRepository repository;
    private final RunnerAuditRepository audit;
    private final RunnerHostRepository hosts;
    private final WorkspaceRepository workspaces;
    private final PushNotificationService push;
    private final Clock clock;

    public BackgroundProcessService(BackgroundProcessRepository repository, RunnerAuditRepository audit,
            RunnerHostRepository hosts, WorkspaceRepository workspaces, @Nullable PushNotificationService push,
            Clock clock) {
        this.repository = repository;
        this.audit = audit;
        this.hosts = hosts;
        this.workspaces = workspaces;
        this.push = push;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ ingestion

    /**
     * Range l'instantané du poste du jeton. Les entrées invalides sont ignorées une à une ; un process en cours absent
     * de l'instantané passe {@link BackgroundProcessState#LOST}.
     *
     * @return le nombre d'entrées rangées
     */
    @Transactional
    public int ingest(RunnerIdentity identity, ProcessSnapshot snapshot) {
        UUID userId = identity.userId();
        UUID hostId = identity.hostId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Map<String, BackgroundProcess> known = repository.findByUserIdAndHostId(userId, hostId).stream()
                .collect(Collectors.toMap(BackgroundProcess::getProcessKey, Function.identity(), (a, b) -> a));
        List<ProcessSnapshot.Entry> entries = snapshot.processes() == null ? List.of() : snapshot.processes();
        Set<String> seen = new HashSet<>();
        List<BackgroundProcess> toNotify = new ArrayList<>();
        int stored = 0;
        for (ProcessSnapshot.Entry entry : entries) {
            if (stored >= MAX_ENTRIES) {
                break;
            }
            String key = entry == null ? null : clean(entry.key(), 200);
            if (key == null || !KEY.matcher(key).matches() || !seen.add(key)) {
                continue;
            }
            BackgroundProcess process = known.get(key);
            boolean wasRunning = process == null || process.getState() == BackgroundProcessState.RUNNING;
            if (process == null) {
                process = BackgroundProcess.builder()
                        .id(UUID.randomUUID())
                        .userId(userId)
                        .hostId(hostId)
                        .processKey(key)
                        .firstSeenAt(now)
                        .startedAt(entry.startedAt() != null && !entry.startedAt().isAfter(now)
                                ? entry.startedAt() : now)
                        .build();
            }
            apply(process, entry, now);
            attribute(process, now);
            process.setUpdatedAt(now);
            repository.save(process);
            if (wasRunning && process.getState().ended() && !process.isNotified()) {
                toNotify.add(process);
            }
            stored++;
        }
        for (BackgroundProcess process : known.values()) {
            if (process.getState() == BackgroundProcessState.RUNNING && !seen.contains(process.getProcessKey())) {
                process.setState(BackgroundProcessState.LOST);
                process.setMessage(LOST_MESSAGE);
                process.setEndedAt(now);
                process.setUpdatedAt(now);
                repository.save(process);
                toNotify.add(process);
            }
        }
        for (BackgroundProcess process : toNotify) {
            notifyEnd(process);
        }
        repository.purgeEnded(userId, hostId, now.minus(RETENTION));
        return stored;
    }

    private void apply(BackgroundProcess process, ProcessSnapshot.Entry entry, OffsetDateTime now) {
        process.setSource(BackgroundProcessSource.parse(entry.source()));
        String name = clean(entry.name(), 80);
        process.setName(name != null ? name : process.getName() != null ? process.getName()
                : clean(process.getProcessKey(), 80));
        String callId = clean(entry.callId(), 64);
        if (callId != null && CALL_ID.matcher(callId).matches()) {
            process.setCallId(callId);
        }
        BackgroundProcessState state = BackgroundProcessState.parse(entry.state());
        if (state == BackgroundProcessState.RUNNING && process.getState() != null && process.getState().ended()) {
            // Un process fini ne « reprend » pas : un instantané en retard ne le ressuscite pas.
            state = process.getState();
        }
        process.setState(state);
        process.setStep(clean(entry.step(), 120));
        process.setDone(count(entry.done()));
        process.setTotal(count(entry.total()));
        process.setUnit(clean(entry.unit(), 16));
        process.setMessage(clean(entry.message(), 200));
        process.setExitCode(entry.exitCode());
        process.setTail(tail(entry.tail()));
        OffsetDateTime signal = entry.lastSignalAt() != null && !entry.lastSignalAt().isAfter(now)
                ? entry.lastSignalAt() : (process.getLastSignalAt() != null ? process.getLastSignalAt() : now);
        process.setLastSignalAt(signal);
        if (state.ended()) {
            OffsetDateTime ended = entry.endedAt() != null && !entry.endedAt().isAfter(now) ? entry.endedAt() : now;
            process.setEndedAt(process.getEndedAt() != null ? process.getEndedAt() : ended);
        }
    }

    /** Retrouve le sujet de l'appel qui a lancé le process (même compte, même poste), tant qu'il manque. */
    private void attribute(BackgroundProcess process, OffsetDateTime now) {
        if (process.getWorkspaceId() != null || process.getCallId() == null) {
            return;
        }
        try {
            List<UUID> found = audit.findWorkspaceOfCall(process.getUserId(), process.getHostId(),
                    process.getCallId(), now.minus(CALL_WINDOW), PageRequest.of(0, 1));
            if (!found.isEmpty()) {
                process.setWorkspaceId(found.get(0));
            }
        } catch (RuntimeException e) {
            log.debug("Sujet d'un process introuvable : {}", e.getClass().getSimpleName());
        }
    }

    private void notifyEnd(BackgroundProcess process) {
        process.setNotified(true);
        repository.save(process);
        // Arrêté par un geste (kill_shell) : on le sait déjà, rien à notifier.
        if (push == null || process.getState() == BackgroundProcessState.KILLED) {
            return;
        }
        OffsetDateTime end = process.getEndedAt() != null ? process.getEndedAt() : OffsetDateTime.now(clock);
        if (Duration.between(process.getStartedAt(), end).compareTo(NOTIFY_MIN_DURATION) < 0) {
            return;
        }
        PushEvent event = process.getState() == BackgroundProcessState.DONE
                ? PushEvent.PROCESS_DONE : PushEvent.PROCESS_FAILED;
        String url = process.getWorkspaceId() != null ? "/atelier/" + process.getWorkspaceId() : "/forge/voir";
        push.notify(process.getUserId(), process.getWorkspaceId(), event, url);
    }

    // ------------------------------------------------------------------ lecture

    /**
     * Ce que l'écran montre au compte : en cours, ou finis depuis moins de 24 h ; en cours d'abord, puis les plus
     * récents. {@code hostId} et {@code workspaceId} filtrent s'ils sont donnés (un identifiant d'un autre compte ne
     * rend rien : le filtre {@code user_id} vient d'abord).
     */
    @Transactional(readOnly = true)
    public List<BackgroundProcessView> list(UUID userId, @Nullable UUID hostId, @Nullable UUID workspaceId) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<BackgroundProcess> visible = repository.findVisible(userId, now.minus(VISIBLE_AFTER_END)).stream()
                .filter(p -> hostId == null || hostId.equals(p.getHostId()))
                .filter(p -> workspaceId == null || workspaceId.equals(p.getWorkspaceId()))
                .sorted(ORDER)
                .toList();
        Map<UUID, String> hostNames = new HashMap<>();
        Map<UUID, String> workspaceNames = new HashMap<>();
        for (BackgroundProcess p : visible) {
            hostNames.computeIfAbsent(p.getHostId(), id -> hosts.findByIdAndUserId(id, userId)
                    .map(RunnerHost::getName).orElse(null));
            if (p.getWorkspaceId() != null) {
                workspaceNames.computeIfAbsent(p.getWorkspaceId(), id -> workspaces.findByIdAndUserId(id, userId)
                        .map(Workspace::getName).orElse(null));
            }
        }
        return visible.stream()
                .map(p -> BackgroundProcessView.of(p, hostNames.get(p.getHostId()),
                        p.getWorkspaceId() == null ? null : workspaceNames.get(p.getWorkspaceId())))
                .toList();
    }

    /** En cours d'abord ; puis le dernier signe le plus récent. */
    static final Comparator<BackgroundProcess> ORDER = Comparator
            .comparing((BackgroundProcess p) -> p.getState() != BackgroundProcessState.RUNNING)
            .thenComparing(BackgroundProcess::getLastSignalAt, Comparator.nullsLast(Comparator.reverseOrder()));

    // ------------------------------------------------------------------ normalisation

    static String clean(String raw, int max) {
        if (raw == null) {
            return null;
        }
        String value = CONTROL.matcher(raw).replaceAll(" ").strip();
        if (value.isEmpty()) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    static Double count(Double raw) {
        return raw == null || raw.isNaN() || raw.isInfinite() || raw < 0 ? null : raw;
    }

    static String tail(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return null;
        }
        List<String> kept = lines.stream().filter(Objects::nonNull)
                .map(l -> clean(l, MAX_TAIL_LINE))
                .filter(Objects::nonNull)
                .toList();
        if (kept.size() > MAX_TAIL_LINES) {
            kept = kept.subList(kept.size() - MAX_TAIL_LINES, kept.size());
        }
        String joined = String.join("\n", kept);
        if (joined.isEmpty()) {
            return null;
        }
        return joined.length() <= MAX_TAIL ? joined : joined.substring(joined.length() - MAX_TAIL);
    }
}
