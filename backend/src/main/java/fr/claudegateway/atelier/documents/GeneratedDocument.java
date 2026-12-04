package fr.claudegateway.atelier.documents;

import java.time.OffsetDateTime;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * <b>Un document généré dans un sujet</b> (F-281 / SF-281-01) : un PDF imprimé depuis une page, ou un Word / Excel
 * construit par la gateway. Les octets vivent dans le stockage objet, par version
 * ({@link GeneratedDocumentVersion}) ; la ligne porte ce qui se liste. {@link #userId} est la racine de l'isolation.
 */
@Entity
@Table(name = "generated_documents")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GeneratedDocument {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 8, updatable = false)
    private GeneratedDocumentKind kind;

    @Column(name = "title", nullable = false, length = 120)
    private String title;

    /** Le nom déposé dans le projet (Office), ou le nom proposé au téléchargement (PDF). */
    @Column(name = "file_name", nullable = false, length = 255, updatable = false)
    private String fileName;

    /** La page d'origine d'un PDF, ou {@code null}. */
    @Column(name = "source_page_id", updatable = false)
    private UUID sourcePageId;

    @Column(name = "current_version", nullable = false)
    private int currentVersion;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;
}
