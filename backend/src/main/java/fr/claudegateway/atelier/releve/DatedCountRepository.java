package fr.claudegateway.atelier.releve;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/** Les relevés datés (F-314 / SF-314-01). Toute lecture est filtrée {@code user_id}. */
@Repository
public interface DatedCountRepository extends JpaRepository<DatedCount, UUID> {

    /** Les relevés récents d'un poste, le dernier d'abord. */
    List<DatedCount> findTop200ByUserIdAndHostIdAndTakenAtAfterOrderByTakenAtDesc(UUID userId, UUID hostId,
            OffsetDateTime after);

    /** Les relevés récents d'un terminal sans poste, le dernier d'abord. */
    List<DatedCount> findTop200ByUserIdAndWorkspaceIdAndTakenAtAfterOrderByTakenAtDesc(UUID userId, UUID workspaceId,
            OffsetDateTime after);
}
