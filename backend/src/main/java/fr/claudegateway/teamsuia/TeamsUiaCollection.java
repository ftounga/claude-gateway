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
 * Une lecture de la conversation Teams ouverte, gardée telle qu'elle a été <b>montrée</b> puis <b>envoyée</b>
 * (F-285 / SF-285-01). Les messages ne comptent comme envoyés qu'au passage {@link #STATUS_SENT} ; la carte du fil
 * est rendue depuis cette ligne.
 */
@Entity
@Table(name = "teams_uia_collections")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TeamsUiaCollection {

    /** Aperçu du bouton « Teams » du sujet. */
    public static final String STATUS_PREVIEW = "PREVIEW";
    /** Carte déposée par le raccourci du poste, en attente de validation (SF-285-03). */
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_SENT = "SENT";
    public static final String STATUS_CANCELLED = "CANCELLED";

    public static final String ORIGIN_SUBJECT = "SUJET";
    public static final String ORIGIN_HOTKEY = "RACCOURCI";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Column(name = "conversation_key", nullable = false, updatable = false, length = 300)
    private String conversationKey;

    @Column(name = "title", nullable = false, length = 500)
    private String title;

    @Column(name = "origin", nullable = false, length = 16)
    private String origin;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    /** Vrai : tous les messages visibles sont sélectionnés (« Tout inclure »), pas seulement les nouveaux. */
    @Column(name = "include_all", nullable = false)
    private boolean includeAll;

    /** Messages sélectionnés (ceux qui partiront). */
    @Column(name = "new_count", nullable = false)
    private int newCount;

    @Column(name = "total_count", nullable = false)
    private int totalCount;

    /** Tous les messages visibles, chacun marqué {@code fresh} (JSON). */
    @Column(name = "messages_json", nullable = false, columnDefinition = "text")
    private String messagesJson;

    /** Le bloc envoyé à l'agent (format F-283), {@code null} si rien n'est sélectionné. */
    @Column(name = "block", columnDefinition = "text")
    private String block;

    /** Captures déposées pour cette collecte (JSON), ou {@code null}. */
    @Column(name = "deposits_json", columnDefinition = "text")
    private String depositsJson;

    @Column(name = "image_notice", length = 500)
    private String imageNotice;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "sent_at")
    private OffsetDateTime sentAt;

    /** Encore envoyable (aperçu ou carte en attente). */
    public boolean isOpen() {
        return STATUS_PREVIEW.equals(status) || STATUS_PENDING.equals(status);
    }
}
