package fr.claudegateway.atelier.documents;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

/** Les documents générés (F-281 / SF-281-01) — toujours sous {@code (user_id, workspace_id)}. */
public interface GeneratedDocumentRepository extends JpaRepository<GeneratedDocument, UUID> {

    /** Les documents d'un sujet du compte, le plus récent d'abord. */
    List<GeneratedDocument> findByUserIdAndWorkspaceIdOrderByUpdatedAtDesc(UUID userId, UUID workspaceId);

    /** Les documents du compte dans un ensemble de sujets (l'onglet d'un poste, SF-281-03), le plus récent d'abord. */
    List<GeneratedDocument> findByUserIdAndWorkspaceIdInOrderByUpdatedAtDesc(UUID userId, Collection<UUID> workspaceIds);

    /** Un document de CE compte et de CE sujet, ou vide (inconnu et étranger indiscernables). */
    Optional<GeneratedDocument> findByIdAndUserIdAndWorkspaceId(UUID id, UUID userId, UUID workspaceId);

    /** Le PDF d'une page dans un sujet. */
    Optional<GeneratedDocument> findFirstByUserIdAndWorkspaceIdAndKindAndSourcePageId(UUID userId, UUID workspaceId,
            GeneratedDocumentKind kind, UUID sourcePageId);

    /** Le Word / Excel d'un nom déposé dans un sujet. */
    Optional<GeneratedDocument> findFirstByUserIdAndWorkspaceIdAndKindAndFileName(UUID userId, UUID workspaceId,
            GeneratedDocumentKind kind, String fileName);
}
