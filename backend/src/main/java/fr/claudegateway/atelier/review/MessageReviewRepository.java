package fr.claudegateway.atelier.review;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/** Les relectures de messages (F-313). Toute lecture est filtrée {@code user_id} et {@code workspace_id}. */
@Repository
public interface MessageReviewRepository extends JpaRepository<MessageReview, UUID> {

    List<MessageReview> findByUserIdAndWorkspaceIdAndMessageIdOrderByBlockIndexAsc(UUID userId, UUID workspaceId,
            UUID messageId);

    /** Les relectures d'un terminal nées dans un mode donné, depuis un instant. */
    List<MessageReview> findByUserIdAndWorkspaceIdAndModeAndCreatedAtAfterOrderByCreatedAtAsc(UUID userId,
            UUID workspaceId, MessageReviewProperties.Mode mode, java.time.OffsetDateTime after);
}
