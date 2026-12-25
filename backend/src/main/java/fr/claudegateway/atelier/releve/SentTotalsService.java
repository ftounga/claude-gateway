package fr.claudegateway.atelier.releve;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.sends.MessageBlockSend;
import fr.claudegateway.atelier.sends.MessageBlockSendRepository;
import fr.claudegateway.atelier.sends.MessageBlocks;

/**
 * <b>Retrouver les messages déjà envoyés qui portaient un ancien total</b> (F-314 / SF-314-02), dans tous les terminaux
 * du poste. N'envoie rien, ne lève jamais.
 *
 * <p><b>Isolation</b> : relevés, terminaux, envois et réponses sont lus sous {@code user_id}.</p>
 */
@Service
public class SentTotalsService {

    private static final Logger log = LoggerFactory.getLogger(SentTotalsService.class);
    static final long SENT_DAYS = 14;
    static final int MAX_SENT = 200;

    private final DatedCountService datedCounts;
    private final DatedCountRepository counts;
    private final MessageBlockSendRepository sends;
    private final AtelierMessageRepository messages;
    private final WorkspaceRepository workspaces;

    public SentTotalsService(DatedCountService datedCounts, DatedCountRepository counts, MessageBlockSendRepository sends,
            AtelierMessageRepository messages, WorkspaceRepository workspaces) {
        this.datedCounts = datedCounts;
        this.counts = counts;
        this.sends = sends;
        this.messages = messages;
        this.workspaces = workspaces;
    }

    /**
     * La section à joindre à la réponse d'un tour qui a relevé ; chaîne vide sinon.
     *
     * @param turnStart le début du tour : seuls ses relevés déclenchent la recherche
     */
    public String sectionFor(UUID userId, Workspace workspace, Instant turnStart, String reply) {
        if (!datedCounts.isActiveFor(workspace)) {
            return "";
        }
        try {
            List<DatedCount> recent = datedCounts.recent(userId, workspace);
            List<DatedCount> fresh = recent.stream().filter(c -> workspace.getId().equals(c.getWorkspaceId())
                    && !c.getTakenAt().toInstant().isBefore(turnStart)).toList();
            if (fresh.isEmpty()) {
                return "";
            }
            List<SentTotals.Outdated> outdated = SentTotals.find(fresh, recent, sent(userId, workspace)).stream()
                    .filter(o -> !flagged(recent, o.count()).contains(o.sent().id().toString())).toList();
            if (outdated.isEmpty()) {
                return "";
            }
            String section = SentTotals.section(outdated, reply);
            remember(outdated);
            log.info("Messages envoyés avec un ancien total : {} (workspace={})", outdated.size(), workspace.getId());
            return section;
        } catch (RuntimeException ex) {
            log.warn("Messages envoyés non relus ({}, workspace={})", ex.getClass().getSimpleName(), workspace.getId());
            return "";
        }
    }

    /** Les envois déjà signalés pour cet objet : une fois suffit, sauf nouveau changement de méthode. */
    private static Set<String> flagged(List<DatedCount> recent, DatedCount count) {
        Set<String> ids = new HashSet<>();
        recent.stream().filter(c -> c.getFlaggedSends() != null && CountWords.sameSubject(c.getSubject(), count.getSubject())
                && (count.getChangeKind() != CountDelta.Kind.METHOD || c.getTotal() == count.getTotal()))
                .forEach(c -> ids.addAll(Arrays.asList(c.getFlaggedSends().split(","))));
        return ids;
    }

    private void remember(List<SentTotals.Outdated> outdated) {
        for (SentTotals.Outdated o : outdated) {
            DatedCount count = o.count();
            Set<String> ids = new LinkedHashSet<>(count.getFlaggedSends() == null ? List.of()
                    : Arrays.asList(count.getFlaggedSends().split(",")));
            ids.add(o.sent().id().toString());
            count.setFlaggedSends(String.join(",", ids));
        }
        counts.saveAll(outdated.stream().map(SentTotals.Outdated::count).distinct().toList());
    }

    /** Les messages partis du poste, corps relu dans la réponse d'origine (l'extrait sinon), le plus ancien d'abord. */
    private List<SentTotals.Sent> sent(UUID userId, Workspace workspace) {
        Set<UUID> ids = new LinkedHashSet<>(List.of(workspace.getId()));
        if (workspace.getHostId() != null) {
            workspaces.findByUserIdAndHostId(userId, workspace.getHostId()).forEach(w -> ids.add(w.getId()));
        }
        OffsetDateTime since = OffsetDateTime.now().minusDays(SENT_DAYS);
        List<MessageBlockSend> active = sends.findByUserIdAndWorkspaceIdInAndCancelledAtIsNull(userId, ids).stream()
                .filter(s -> s.getSentAt() != null && s.getSentAt().isAfter(since))
                .sorted(Comparator.comparing(MessageBlockSend::getSentAt)).toList();
        active = active.subList(Math.max(0, active.size() - MAX_SENT), active.size());
        Map<UUID, String> contents = new HashMap<>();
        for (UUID id : ids) {
            List<UUID> replies = active.stream().filter(s -> id.equals(s.getWorkspaceId())).map(MessageBlockSend::getMessageId)
                    .distinct().toList();
            if (!replies.isEmpty()) {
                for (AtelierMessage m : messages.findByWorkspaceIdAndUserIdAndIdIn(id, userId, replies)) {
                    contents.put(m.getId(), m.getContent());
                }
            }
        }
        List<SentTotals.Sent> out = new ArrayList<>();
        for (MessageBlockSend send : active) {
            List<MessageBlocks.Block> blocks = MessageBlocks.parse(contents.get(send.getMessageId()));
            String body = send.getBlockIndex() >= 0 && send.getBlockIndex() < blocks.size()
                    ? blocks.get(send.getBlockIndex()).body() : send.getExcerpt();
            if (body != null && !body.isBlank()) {
                out.add(new SentTotals.Sent(send.getId(), send.getRecipient(), send.getSentAt(), body));
            }
        }
        return out;
    }
}
