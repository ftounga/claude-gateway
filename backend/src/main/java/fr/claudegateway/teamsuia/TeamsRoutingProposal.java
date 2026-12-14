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
 * Une proposition de ventilation (F-300 / SF-300-01) : une conversation d'un relevé des non lues du terminal du poste,
 * le sujet proposé et sa source, puis la décision du PO. Mémoire des correspondances et base de la mesure du taux de
 * bonnes propositions.
 */
@Entity
@Table(name = "teams_routing_proposals")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TeamsRoutingProposal {

    /** Dernière décision ou dernier envoi de cette conversation. */
    public static final String SOURCE_MEMORY = "MEMOIRE";
    /** Tickets cités, exclusifs à un sujet. */
    public static final String SOURCE_TICKETS = "TICKETS";
    /** Analyse de l'agent (SF-300-05). */
    public static final String SOURCE_AGENT = "AGENT";
    /** Rien ne se dégage : à ranger. */
    public static final String SOURCE_NONE = "AUCUNE";

    public static final String DECISION_VALIDATED = "VALIDE";
    public static final String DECISION_CORRECTED = "CORRIGE";
    public static final String DECISION_UNFILED = "A_RANGER";
    public static final String DECISION_DIRECT = "DIRECTE";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "host_id", nullable = false, updatable = false)
    private UUID hostId;

    @Column(name = "central_workspace_id", nullable = false, updatable = false)
    private UUID centralWorkspaceId;

    @Column(name = "collection_id", nullable = false, updatable = false)
    private UUID collectionId;

    /** Rang de la conversation dans le relevé. */
    @Column(name = "position", nullable = false, updatable = false)
    private int position;

    @Column(name = "conversation_key", nullable = false, updatable = false, length = 300)
    private String conversationKey;

    @Column(name = "conversation_label", nullable = false, updatable = false, length = 500)
    private String conversationLabel;

    @Column(name = "message_count", nullable = false, updatable = false)
    private int messageCount;

    @Column(name = "proposed_workspace_id")
    private UUID proposedWorkspaceId;

    @Column(name = "source", nullable = false, length = 16)
    private String source;

    @Column(name = "evidence", length = 1000)
    private String evidence;

    @Column(name = "decision", length = 16)
    private String decision;

    @Column(name = "final_workspace_id")
    private UUID finalWorkspaceId;

    /** La carte déposée dans le sujet (SF-300-02). */
    @Column(name = "deposited_collection_id")
    private UUID depositedCollectionId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "decided_at")
    private OffsetDateTime decidedAt;
}
