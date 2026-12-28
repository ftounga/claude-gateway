package fr.claudegateway.atelier.releve;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.hibernate.annotations.UuidGenerator;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * <b>Un relevé daté</b> (F-314 / SF-314-01) : ce qui est compté, avec quels critères, quand, par quelle commande, et les
 * éléments comptés. Le total est calculé par la passerelle depuis les éléments. Jamais recompté après coup.
 *
 * <p><b>Isolation.</b> Toute lecture filtre {@code user_id}, puis le poste ou le terminal.</p>
 */
@Entity
@Table(name = "dated_counts")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatedCount {

    @Id
    @GeneratedValue
    @UuidGenerator
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Column(name = "host_id", updatable = false)
    private UUID hostId;

    /** Ce qui est compté : « sites de prod joignables en direct ». */
    @Column(name = "subject", nullable = false, length = 200, updatable = false)
    private String subject;

    @Column(name = "criteria", nullable = false, length = 1000, updatable = false)
    private String criteria;

    @Column(name = "command", nullable = false, columnDefinition = "text", updatable = false)
    private String command;

    @Column(name = "total", nullable = false, updatable = false)
    private int total;

    /** Les éléments, en JSON ({@link CountListing#toJson}). */
    @Column(name = "elements", nullable = false, columnDefinition = "text", updatable = false)
    private String elements;

    @Enumerated(EnumType.STRING)
    @Column(name = "change_kind", nullable = false, length = 16, updatable = false)
    private CountDelta.Kind changeKind;

    @Column(name = "taken_at", nullable = false, updatable = false)
    private OffsetDateTime takenAt;

    /** L'écart en clair avec le relevé précédent (SF-314-03) ; {@code null} pour un premier relevé. */
    @Column(name = "change_note", columnDefinition = "text", updatable = false)
    private String changeNote;

    /** Les envois déjà signalés pour ce total, séparés par des virgules (SF-314-02). Seule colonne modifiable. */
    @Column(name = "flagged_sends", columnDefinition = "text")
    private String flaggedSends;
}
