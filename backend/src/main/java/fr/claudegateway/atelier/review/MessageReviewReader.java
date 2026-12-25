package fr.claudegateway.atelier.review;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;

import fr.claudegateway.atelier.WorkspaceService;

/**
 * Ce que l'écran a le droit de voir des relectures (F-313 / SF-313-02) : <b>rien</b> en observation ; en mode actif, les
 * blocs signalés et ceux en cours de relecture. Un verdict né en observation n'est jamais montré.
 *
 * <p><b>Isolation</b> : {@code requireOwned} d'abord, puis lecture sous {@code (user_id, workspace_id)}.</p>
 */
@Service
public class MessageReviewReader {

    static final Duration WINDOW = Duration.ofDays(14);
    /** Au-delà, une relecture en cours est perdue (serveur arrêté) : on ne l'attend plus. */
    static final Duration STALE = Duration.ofMinutes(10);

    private final WorkspaceService workspaces;
    private final MessageReviewRepository reviews;
    private final MessageReviewProperties properties;
    private final Clock clock;

    public MessageReviewReader(WorkspaceService workspaces, MessageReviewRepository reviews,
            MessageReviewProperties properties, Clock clock) {
        this.workspaces = workspaces;
        this.reviews = reviews;
        this.properties = properties;
        this.clock = clock;
    }

    /** L'état des relectures d'un terminal. */
    public record Reviews(boolean active, List<Item> reviews) {
    }

    /** Un bloc signalé, ou en cours de relecture ({@code pending}, sans constat). */
    public record Item(UUID messageId, int blockIndex, boolean pending, List<ReviewVerdict.Finding> findings) {
    }

    public Reviews list(UUID userId, UUID workspaceId) {
        workspaces.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        if (!Boolean.TRUE.equals(properties.enabled())
                || properties.modeValue() != MessageReviewProperties.Mode.ACTIF) {
            return new Reviews(false, List.of());
        }
        Instant now = clock.instant();
        List<Item> items = reviews.findByUserIdAndWorkspaceIdAndModeAndCreatedAtAfterOrderByCreatedAtAsc(userId,
                        workspaceId, MessageReviewProperties.Mode.ACTIF,
                        OffsetDateTime.ofInstant(now.minus(WINDOW), ZoneOffset.UTC)).stream()
                .map(row -> new Item(row.getMessageId(), row.getBlockIndex(),
                        row.getStatus() == MessageReview.Status.EN_COURS
                                && row.getCreatedAt().toInstant().isAfter(now.minus(STALE)),
                        row.getStatus() == MessageReview.Status.RELU ? ReviewVerdict.findingsFrom(row.getFindings())
                                : List.of()))
                .filter(item -> item.pending() || !item.findings().isEmpty())
                .toList();
        return new Reviews(true, items);
    }
}
