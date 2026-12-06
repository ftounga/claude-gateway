package fr.claudegateway.teamsuia;

import java.time.OffsetDateTime;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Un message Teams déjà envoyé à un sujet (F-283 / SF-283-03) : la mémoire qui fait que le bouton « Teams » ne
 * renvoie que les messages nouveaux. Une ligne par (sujet, conversation, identifiant de message).
 */
@Entity
@Table(name = "teams_uia_sent_messages")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TeamsUiaSentMessage {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Column(name = "conversation_key", nullable = false, updatable = false, length = 300)
    private String conversationKey;

    @Column(name = "message_id", nullable = false, updatable = false, length = 200)
    private String messageId;

    @Column(name = "sent_at", nullable = false, updatable = false)
    private OffsetDateTime sentAt;
}
