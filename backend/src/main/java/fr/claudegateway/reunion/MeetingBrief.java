package fr.claudegateway.reunion;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.hibernate.annotations.UuidGenerator;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * <b>Une fiche réunion</b> (F-306 / SF-306-01) : le bloc {@code ```fiche-reunion} d'une réponse d'agent, rangé à la fin
 * du tour. La plus récente d'un sujet fait foi.
 *
 * <p><b>Isolation.</b> Toute lecture filtre {@code user_id}.</p>
 */
@Entity
@Table(name = "meeting_briefs")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MeetingBrief {

    @Id
    @GeneratedValue
    @UuidGenerator
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    /** La réponse d'agent d'où vient la fiche. */
    @Column(name = "message_id", updatable = false)
    private UUID messageId;

    @Column(name = "content", nullable = false, length = 8000)
    private String content;

    /** L'heure de la réponse qui porte la fiche. */
    @Column(name = "produced_at", nullable = false, updatable = false)
    private OffsetDateTime producedAt;
}
