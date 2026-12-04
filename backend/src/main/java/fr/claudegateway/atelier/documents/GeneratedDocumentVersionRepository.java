package fr.claudegateway.atelier.documents;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

/** Les versions des documents générés (F-281 / SF-281-01) — toujours sous {@code user_id}. */
public interface GeneratedDocumentVersionRepository extends JpaRepository<GeneratedDocumentVersion, UUID> {

    /** Les versions d'un document, la plus récente d'abord. */
    List<GeneratedDocumentVersion> findByDocumentIdAndUserIdOrderByVersionDesc(UUID documentId, UUID userId);

    /** Une version précise. */
    Optional<GeneratedDocumentVersion> findByDocumentIdAndUserIdAndVersion(UUID documentId, UUID userId, int version);

    /** Le nombre de versions d'un document. */
    long countByDocumentIdAndUserId(UUID documentId, UUID userId);
}
