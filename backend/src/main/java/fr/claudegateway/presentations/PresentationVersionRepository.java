package fr.claudegateway.presentations;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/** Persistance des versions de présentations (F-280 / SF-280-01). Toute lecture filtre {@code user_id}. */
@Repository
public interface PresentationVersionRepository extends JpaRepository<PresentationVersion, UUID> {

    /** Versions conservées d'une présentation, la plus ancienne d'abord (isolation {@code user_id}). */
    List<PresentationVersion> findByPresentationIdAndUserIdOrderByVersionAsc(UUID presentationId, UUID userId);

    /** Une version précise d'une présentation (isolation {@code user_id}). */
    Optional<PresentationVersion> findByPresentationIdAndUserIdAndVersion(UUID presentationId, UUID userId,
            int version);
}
