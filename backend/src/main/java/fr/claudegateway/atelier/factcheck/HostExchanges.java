package fr.claudegateway.atelier.factcheck;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.sends.MessageBlockSend;
import fr.claudegateway.atelier.sends.MessageBlockSendRepository;
import fr.claudegateway.atelier.sends.MessageBlocks;

/**
 * <b>Ce qui a été échangé avec les collègues depuis un poste</b> (F-312 / SF-312-01) : messages envoyés et
 * conversations Teams lues, dans <b>tous les terminaux</b> du poste. Un message part d'un terminal, la relance d'un
 * autre : regarder le seul terminal courant laissait partir des doublons.
 *
 * <p><b>Isolation</b> : les terminaux sont ceux du couple ({@code user_id}, {@code host_id}) ; chaque lecture filtre
 * encore {@code user_id}. Un autre poste n'est jamais lu. Terminal sans poste : lui seul.</p>
 *
 * <p>Ne lève jamais : une panne rend une liste vide, le tour continue.</p>
 */
@Service
public class HostExchanges {

    private static final Logger log = LoggerFactory.getLogger(HostExchanges.class);
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    static final long WINDOW_DAYS = 14;
    static final int MAX_SENT = 200;
    static final int MAX_CAPTURES = 60;

    private final WorkspaceRepository workspaces;
    private final AtelierMessageRepository messages;
    private final MessageBlockSendRepository sends;
    private final boolean hostWide;

    public HostExchanges(WorkspaceRepository workspaces, AtelierMessageRepository messages,
            MessageBlockSendRepository sends,
            @Value("${app.atelier.message-check.host-wide:true}") boolean hostWide) {
        this.workspaces = workspaces;
        this.messages = messages;
        this.sends = sends;
        this.hostWide = hostWide;
    }

    /**
     * Les échanges du poste.
     *
     * @param sent          messages partis : envois marqués ou détectés, et messages « Moi » vus dans Teams
     * @param conversations conversations Teams lues, la plus récente d'abord
     */
    public record Exchanges(List<MessageFacts.Sent> sent, List<TeamsExcerpts.Conversation> conversations) {

        public static final Exchanges EMPTY = new Exchanges(List.of(), List.of());
    }

    public Exchanges of(UUID userId, Workspace workspace, Instant now) {
        try {
            Map<UUID, String> terminals = terminals(userId, workspace);
            OffsetDateTime since = OffsetDateTime.ofInstant(now.minus(Duration.ofDays(WINDOW_DAYS)), PARIS);
            List<TeamsExcerpts.Conversation> conversations = conversations(userId, terminals, since);
            // Un même message « Moi » revient dans plusieurs captures : gardé une fois, la plus récente.
            Set<MessageFacts.Sent> sent = new LinkedHashSet<>(marked(userId, terminals, since));
            for (TeamsExcerpts.Conversation c : conversations) {
                for (TeamsExcerpts.Line line : c.lines()) {
                    if (line.mine() && (line.at() == null || !line.at().isBefore(since.toInstant()))) {
                        sent.add(new MessageFacts.Sent("vu dans Teams, « " + c.title() + " »", line.at(), line.text(),
                                TeamsExcerpts.namedPeople(c.title()), c.terminal()));
                    }
                }
            }
            return new Exchanges(List.copyOf(sent), conversations);
        } catch (RuntimeException ex) {
            log.warn("Contrôle des faits : échanges du poste non relus ({})", ex.getClass().getSimpleName());
            return Exchanges.EMPTY;
        }
    }

    /** Les terminaux du poste et leur nom ; {@code null} pour le terminal courant, qu'on ne nomme pas. */
    private Map<UUID, String> terminals(UUID userId, Workspace workspace) {
        Map<UUID, String> out = new HashMap<>();
        if (hostWide && workspace.getHostId() != null) {
            for (Object[] row : workspaces.findTerminalNamesOfHost(userId, workspace.getHostId())) {
                out.put((UUID) row[0], (String) row[1]);
            }
        }
        out.put(workspace.getId(), null);
        return out;
    }

    private List<MessageFacts.Sent> marked(UUID userId, Map<UUID, String> terminals, OffsetDateTime since) {
        List<MessageBlockSend> recent = sends
                .findByUserIdAndWorkspaceIdInAndCancelledAtIsNullAndSentAtAfterOrderBySentAtDesc(userId,
                        terminals.keySet(), since, Limit.of(MAX_SENT));
        if (recent.isEmpty()) {
            return List.of();
        }
        Map<UUID, String> contents = new HashMap<>();
        for (AtelierMessage m : messages.findByUserIdAndWorkspaceIdInAndIdIn(userId, terminals.keySet(),
                recent.stream().map(MessageBlockSend::getMessageId).distinct().toList())) {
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
                out.add(new MessageFacts.Sent(title, send.getSentAt() == null ? null : send.getSentAt().toInstant(),
                        body, send.getRecipient(), terminals.get(send.getWorkspaceId())));
            }
        }
        return out;
    }

    private List<TeamsExcerpts.Conversation> conversations(UUID userId, Map<UUID, String> terminals,
            OffsetDateTime since) {
        List<TeamsExcerpts.Conversation> out = new ArrayList<>();
        for (Object[] row : messages.findUserTextsContaining(userId, terminals.keySet(), since, TeamsExcerpts.MARK,
                Limit.of(MAX_CAPTURES))) {
            out.addAll(TeamsExcerpts.parse((String) row[2], ((OffsetDateTime) row[1]).toInstant(),
                    terminals.get((UUID) row[0])));
        }
        return List.copyOf(out);
    }
}
