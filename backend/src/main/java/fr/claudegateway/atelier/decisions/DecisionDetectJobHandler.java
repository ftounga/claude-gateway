package fr.claudegateway.atelier.decisions;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.promptsource.PromptSourceStore;
import fr.claudegateway.atelier.situation.SituationService;
import fr.claudegateway.mcp.McpSecretFilter;
import fr.claudegateway.shared.jobs.AsyncJobHandler;
import fr.claudegateway.shared.jobs.AsyncJobQueue;

/**
 * <b>Relit un échange et range ses décisions en base</b> (F-311 / SF-311-01), hors du temps de réponse. Tout est relu
 * sous le {@code user_id} du travail. Rejouer un échange déjà relevé n'appelle pas le modèle et n'ajoute rien.
 */
@Component
public class DecisionDetectJobHandler implements AsyncJobHandler {

    private static final Logger log = LoggerFactory.getLogger(DecisionDetectJobHandler.class);
    public static final String KIND = "DECISION_DETECT";
    static final String STATE_FILE = "STATE.md";

    private final AtelierMessageRepository messages;
    private final WorkspaceRepository workspaces;
    private final DecisionNoteRepository notes;
    private final PromptSourceStore promptSources;
    private final DecisionModelClient model;
    private final McpSecretFilter secrets;
    private final DecisionNotesProperties properties;

    DecisionDetectJobHandler(AtelierMessageRepository messages, WorkspaceRepository workspaces,
            DecisionNoteRepository notes, PromptSourceStore promptSources, DecisionModelClient model,
            McpSecretFilter secrets, DecisionNotesProperties properties) {
        this.messages = messages;
        this.workspaces = workspaces;
        this.notes = notes;
        this.promptSources = promptSources;
        this.model = model;
        this.secrets = secrets;
        this.properties = properties;
    }

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public int concurrency() {
        return 2;
    }

    @Override
    public boolean active() {
        return properties.isEnabled();
    }

    @Override
    public Outcome handle(AsyncJobQueue.Job job) {
        UUID userId = job.userId();
        AtelierMessage reply;
        try {
            reply = messages.findByIdAndUserId(UUID.fromString(job.payload()), userId).orElse(null);
        } catch (IllegalArgumentException e) {
            return Outcome.drop("payload");
        }
        if (reply == null || reply.getContent() == null || reply.getContent().isBlank()) {
            return Outcome.drop("no_reply");
        }
        Workspace terminal = workspaces.findByIdAndUserId(reply.getWorkspaceId(), userId).orElse(null);
        if (terminal == null || !terminal.isRunnerTarget() || terminal.getHostId() == null) {
            return Outcome.drop("no_host");
        }
        if (notes.existsByUserIdAndMessageId(userId, reply.getId())) {
            return Outcome.done();
        }
        Optional<DecisionDetection.Exchange> exchange = exchange(userId, terminal, reply);
        if (exchange.isEmpty()) {
            return Outcome.drop("not_a_human_turn");
        }
        Map<String, Workspace> subjects = subjects(userId, terminal);
        Map<String, String> described = new TreeMap<>();
        subjects.forEach((name, w) -> described.put(name, DecisionDetection.describe(
                promptSources.read(userId, w.getId(), STATE_FILE).orElse(null))));

        DecisionModelClient.Answer answer = model.ask(userId, terminal.getId(), terminal.getHostId(),
                properties.detectModel(), DecisionDetection.SYSTEM,
                DecisionDetection.message(described, exchange.get()));
        List<DecisionDetection.Found> found = DecisionDetection.check(answer.text(), exchange.get(),
                subjects.keySet(), secrets::maskString);
        save(userId, terminal, subjects, reply, found);
        return Outcome.done(answer.costUsd());
    }

    /** Les sujets du poste où une note peut se ranger, par nom ; un nom porté deux fois n'en désigne aucun. */
    private Map<String, Workspace> subjects(UUID userId, Workspace terminal) {
        Map<String, Workspace> byName = new TreeMap<>();
        List<String> twice = new ArrayList<>();
        for (Workspace w : workspaces.findByUserIdAndHostIdAndHostTerminalFalseAndTeamsTerminalFalse(userId,
                terminal.getHostId())) {
            if (w.isArchived() || !w.isRunnerTarget() || w.getName() == null || w.getName().isBlank()) {
                continue;
            }
            if (byName.putIfAbsent(w.getName().strip(), w) != null) {
                twice.add(w.getName().strip());
            }
        }
        twice.forEach(byName::remove);
        return byName;
    }

    /** L'échange que clôt cette réponse : demandes et précisions du même fil, et la réponse d'avant. */
    private Optional<DecisionDetection.Exchange> exchange(UUID userId, Workspace terminal, AtelierMessage reply) {
        List<AtelierMessage> before = messages
                .findTop60ByWorkspaceIdAndUserIdAndCreatedAtLessThanEqualOrderByCreatedAtDesc(terminal.getId(), userId,
                        reply.getCreatedAt())
                .stream().filter(m -> !m.getId().equals(reply.getId())).toList();
        DecisionDetection.Exchange sameLane = exchange(terminal, reply, before,
                m -> Objects.equals(m.getChantierNumber(), reply.getChantierNumber()));
        DecisionDetection.Exchange x = sameLane != null ? sameLane : exchange(terminal, reply, before, m -> true);
        return x == null || SituationService.isAutomatic(x.userText()) ? Optional.empty() : Optional.of(x);
    }

    private static DecisionDetection.Exchange exchange(Workspace terminal, AtelierMessage reply,
            List<AtelierMessage> before, Predicate<AtelierMessage> lane) {
        List<String> asked = new ArrayList<>();
        String previous = "";
        for (AtelierMessage m : before) {
            if (!lane.test(m) || m.getContent() == null) {
                continue;
            }
            if ("ASSISTANT".equals(m.getRole())) {
                previous = m.getContent();
                break;
            }
            if ("USER".equals(m.getRole())) {
                asked.add(0, m.getContent());
            }
        }
        return asked.isEmpty() ? null : new DecisionDetection.Exchange(
                terminal.getName() == null ? "" : terminal.getName(), reply.getCreatedAt(), previous,
                String.join("\n", asked), reply.getContent());
    }

    private void save(UUID userId, Workspace terminal, Map<String, Workspace> subjects, AtelierMessage reply,
            List<DecisionDetection.Found> found) {
        List<DecisionNote> rows = new ArrayList<>();
        for (DecisionDetection.Found f : found) {
            Workspace target = subjects.getOrDefault(f.subject(), terminal);
            rows.add(DecisionNote.builder().userId(userId).hostId(terminal.getHostId())
                    .sourceWorkspaceId(terminal.getId()).targetWorkspaceId(target.getId())
                    .messageId(reply.getId()).position(rows.size()).kind(f.kind()).body(f.body())
                    .oldValue(f.oldValue()).quote(f.quote()).saidBy(f.saidBy()).doubtful(f.doubtful())
                    .status(DecisionNote.Status.A_ECRIRE).saidAt(reply.getCreatedAt())
                    .createdAt(OffsetDateTime.now()).build());
        }
        if (rows.isEmpty()) {
            return;
        }
        try {
            notes.saveAllAndFlush(rows);
            log.info("Décisions relevées : {} (sujets : {})", rows.size(),
                    rows.stream().map(DecisionNote::getTargetWorkspaceId).distinct().count());
        } catch (DataIntegrityViolationException e) {
            log.debug("Échange déjà relevé par un autre passage");
        }
    }
}
