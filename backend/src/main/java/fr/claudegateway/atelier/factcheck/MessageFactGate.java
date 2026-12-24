package fr.claudegateway.atelier.factcheck;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.AtelierToolTrace;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.sends.MessageBlockSend;
import fr.claudegateway.atelier.sends.MessageBlockSendRepository;
import fr.claudegateway.atelier.sends.MessageBlocks;

/**
 * <b>La porte des faits avant un message à partir</b> (F-304 / SF-304-01).
 *
 * <p>Rassemble les sources de la fenêtre (une heure par défaut : compromis PO « un fait vivant de plus d'une heure
 * est relu ») — résultats d'outils du tour, résultats d'outils des réponses récentes du terminal, paroles de
 * l'utilisateur — puis laisse {@link MessageFacts} juger, littéralement. Ne lève jamais : une panne de lecture
 * réduit les sources au tour en cours.</p>
 *
 * <p><b>Isolation</b> : le terminal est celui du tour (déjà possédé) ; l'historique est relu par
 * {@code (workspace_id, user_id)}.</p>
 *
 * <p><b>Coupe-circuit</b> : {@code app.atelier.message-check.enabled=false} ⇒ {@link #isActiveFor} faux, la boucle
 * se comporte comme avant F-304.</p>
 */
@Service
public class MessageFactGate {

    private static final Logger log = LoggerFactory.getLogger(MessageFactGate.class);
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    static final String USER_LABEL = "dit par vous";
    /** Les envois comparés aux blocs de la réponse (F-304 / SF-304-02) : 14 jours, 50 au plus. */
    static final long SENT_WINDOW_DAYS = 14;
    static final int MAX_SENT = 50;
    /**
     * Les outils dont le résultat n'est PAS une lecture de la source : {@code recall} rend d'anciens échanges (la parole
     * de l'agent elle-même), les autres renvoient ce que l'agent vient d'écrire.
     */
    private static final java.util.Set<String> NOT_READINGS = java.util.Set.of("recall", "set_plan", "write_file",
            "edit_file", "multi_edit");

    private final AtelierMessageRepository messages;
    private final MessageBlockSendRepository sends;
    private final Clock clock;
    private final boolean enabled;
    private final int windowMinutes;

    public MessageFactGate(AtelierMessageRepository messages, MessageBlockSendRepository sends, Clock clock,
            @Value("${app.atelier.message-check.enabled:true}") boolean enabled,
            @Value("${app.atelier.message-check.window-minutes:60}") int windowMinutes) {
        this.messages = messages;
        this.sends = sends;
        this.clock = clock;
        this.enabled = enabled;
        this.windowMinutes = Math.max(5, Math.min(1440, windowMinutes));
    }

    /** Vrai si la porte s'applique à ce terminal (hors terminal Teams, coupe-circuit levé). */
    public boolean isActiveFor(Workspace workspace) {
        return enabled && workspace != null && !workspace.isTeamsTerminal();
    }

    /** Un appel d'outil du tour en cours : son nom, son résultat, s'il est en erreur. */
    public record TurnCall(String name, String result, boolean error) {
    }

    /**
     * Le verdict de la réponse.
     *
     * @param turnCalls     les appels d'outils du tour en cours
     * @param turnUserTexts la demande du tour et les précisions arrivées en route
     */
    public MessageFacts.Verdict check(UUID userId, Workspace workspace, String reply, List<TurnCall> turnCalls,
            List<String> turnUserTexts) {
        if (!isActiveFor(workspace) || reply == null || !reply.contains("```")) {
            return MessageFacts.Verdict.EMPTY;
        }
        Instant now = clock.instant();
        List<MessageFacts.Source> sources = new ArrayList<>();
        for (String text : turnUserTexts == null ? List.<String>of() : turnUserTexts) {
            if (text != null && !text.isBlank()) {
                sources.add(new MessageFacts.Source(text, USER_LABEL, now));
            }
        }
        // Le tour en cours d'abord, du plus récent au plus ancien : la source citée est la lecture la plus fraîche.
        List<TurnCall> calls = turnCalls == null ? List.of() : turnCalls;
        for (int i = calls.size() - 1; i >= 0; i--) {
            TurnCall call = calls.get(i);
            if (isReading(call.name(), call.result(), call.error())) {
                sources.add(new MessageFacts.Source(call.result(), readLabel(call.name()), now));
            }
        }
        sources.addAll(historySources(userId, workspace, now));
        int offset = PARIS.getRules().getOffset(now).getTotalSeconds() / 3600;
        return MessageFacts.check(reply, sources, alreadySent(userId, workspace, now), offset);
    }

    /**
     * Les messages déjà ENVOYÉS du terminal (F-302 et F-211, non annulés, {@value #SENT_WINDOW_DAYS} jours), avec leur
     * corps relu dans la réponse d'origine (l'extrait sinon). Jamais d'exception.
     */
    private List<MessageFacts.Sent> alreadySent(UUID userId, Workspace workspace, Instant now) {
        if (sends == null) {
            return List.of();
        }
        try {
            List<MessageBlockSend> active = sends.findByUserIdAndWorkspaceIdAndCancelledAtIsNullAndSentAtAfterOrderBySentAtAsc(
                    userId, workspace.getId(), OffsetDateTime.ofInstant(now.minus(java.time.Duration.ofDays(
                            SENT_WINDOW_DAYS)), PARIS));
            if (active.isEmpty()) {
                return List.of();
            }
            List<MessageBlockSend> recent = active.size() > MAX_SENT
                    ? active.subList(active.size() - MAX_SENT, active.size()) : active;
            java.util.Map<UUID, String> contents = new java.util.HashMap<>();
            List<UUID> ids = recent.stream().map(MessageBlockSend::getMessageId).distinct().toList();
            for (AtelierMessage m : messages.findByWorkspaceIdAndUserIdAndIdIn(workspace.getId(), userId, ids)) {
                contents.put(m.getId(), m.getContent());
            }
            List<MessageFacts.Sent> out = new ArrayList<>();
            for (MessageBlockSend send : recent) {
                String body = send.getExcerpt();
                List<MessageBlocks.Block> blocks = MessageBlocks.parse(contents.get(send.getMessageId()));
                if (send.getBlockIndex() >= 0 && send.getBlockIndex() < blocks.size()) {
                    body = blocks.get(send.getBlockIndex()).body();
                }
                if (body != null && !body.isBlank()) {
                    String title = send.getSubject() != null ? "« " + send.getSubject() + " »"
                            : send.getRecipient() != null ? "à " + send.getRecipient() : null;
                    out.add(new MessageFacts.Sent(title,
                            send.getSentAt() == null ? null : send.getSentAt().toInstant(), body));
                }
            }
            return out;
        } catch (RuntimeException ex) {
            log.debug("Contrôle des faits : envois non relus ({})", ex.getClass().getSimpleName());
            return List.of();
        }
    }

    /** Résultats d'outils et paroles de l'utilisateur de la fenêtre, du plus récent au plus ancien. Jamais d'exception. */
    private List<MessageFacts.Source> historySources(UUID userId, Workspace workspace, Instant now) {
        List<MessageFacts.Source> out = new ArrayList<>();
        try {
            OffsetDateTime since = OffsetDateTime.ofInstant(now.minusSeconds(60L * windowMinutes), PARIS);
            List<AtelierMessage> recent = messages
                    .findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(
                            workspace.getId(), userId, since);
            for (AtelierMessage message : recent) {
                Instant at = message.getCreatedAt() == null ? now : message.getCreatedAt().toInstant();
                if ("USER".equals(message.getRole())) {
                    if (message.getContent() != null && !message.getContent().isBlank()) {
                        out.add(new MessageFacts.Source(message.getContent(), USER_LABEL, at));
                    }
                } else if ("ASSISTANT".equals(message.getRole()) && message.getToolTrace() != null) {
                    List<AtelierToolTrace.Step> steps = AtelierToolTrace.fromJson(message.getToolTrace()).steps();
                    for (int s = steps.size() - 1; s >= 0; s--) {
                        List<AtelierToolTrace.Call> stepCalls = steps.get(s).calls() == null ? List.of()
                                : steps.get(s).calls();
                        for (int c = stepCalls.size() - 1; c >= 0; c--) {
                            AtelierToolTrace.Call call = stepCalls.get(c);
                            if (isReading(call.name(), call.result(), call.error())) {
                                out.add(new MessageFacts.Source(call.result(), readLabel(call.name()), at));
                            }
                        }
                    }
                }
            }
        } catch (RuntimeException ex) {
            log.debug("Contrôle des faits : historique non relu ({})", ex.getClass().getSimpleName());
        }
        return out;
    }

    private static boolean isReading(String tool, String result, boolean error) {
        return !error && result != null && !result.isBlank() && (tool == null || !NOT_READINGS.contains(tool));
    }

    static String readLabel(String toolName) {
        return "lu par " + (toolName == null || toolName.isBlank() ? "un outil" : toolName);
    }
}
