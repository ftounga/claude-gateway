package fr.claudegateway.presentations;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.hibernate.annotations.CreationTimestamp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * <b>Une version publiée d'une présentation</b> (F-280 / SF-280-01) : un {@code .pptx} et son rendu par slides,
 * <b>immuables</b> une fois rangés — d'où des adresses de lecture versionnées que le navigateur peut garder sans
 * risque. Patron {@code PageVersion} (F-109). {@code user_id} scelle toute lecture.
 */
@Entity
@Table(name = "presentation_versions")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PresentationVersion {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "presentation_id", nullable = false, updatable = false)
    private UUID presentationId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "version", nullable = false, updatable = false)
    private int version;

    @Column(name = "pptx_bytes", nullable = false, updatable = false)
    private long pptxBytes;

    /** Nombre de slides rendues pour cette version, ou {@code null} sans rendu. */
    @Column(name = "slide_count", updatable = false)
    private Integer slideCount;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;
}
