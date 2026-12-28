package fr.claudegateway.atelier.decisions;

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
 * <b>Une décision relevée dans un échange</b> (F-311 / SF-311-01), et ce qu'elle est devenue dans la fiche du sujet
 * qu'elle concerne. Toute lecture filtre {@code user_id}.
 */
@Entity
@Table(name = "decision_notes")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DecisionNote {

    public static final int MAX_BODY = 400;
    public static final int MAX_OLD_VALUE = 200;
    public static final int MAX_QUOTE = 400;
    public static final int MAX_REASON = 300;

    /** Ce que la note dit. */
    public enum Kind {
        DECISION, CORRECTION, RESPONSABLE, ECHEANCE
    }

    /** Qui l'a dit : l'utilisateur, ou l'agent qui l'a mesuré ou rapporté. */
    public enum SaidBy {
        UTILISATEUR, AGENT
    }

    /** Ce qu'elle est devenue. */
    public enum Status {
        /** Attend son tour d'écriture ; {@code reason} dit pourquoi si cela dure. */
        A_ECRIRE,
        /** Écrite dans la fiche par la passerelle. */
        ECRITE,
        /** La fiche la portait déjà. */
        DEJA_NOTEE,
        /** Ne sera pas écrite ; {@code reason} dit pourquoi. */
        NON_ECRITE
    }

    @Id
    @GeneratedValue
    @UuidGenerator
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "host_id", nullable = false, updatable = false)
    private UUID hostId;

    /** Le terminal où l'échange a eu lieu. */
    @Column(name = "source_workspace_id", nullable = false, updatable = false)
    private UUID sourceWorkspaceId;

    /** Le sujet que la note concerne. */
    @Column(name = "target_workspace_id", nullable = false, updatable = false)
    private UUID targetWorkspaceId;

    /** La réponse de l'agent qui clôt l'échange. */
    @Column(name = "message_id", nullable = false, updatable = false)
    private UUID messageId;

    @Column(name = "position", nullable = false, updatable = false)
    private int position;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 16)
    private Kind kind;

    @Column(name = "body", nullable = false, length = MAX_BODY)
    private String body;

    @Column(name = "old_value", length = MAX_OLD_VALUE)
    private String oldValue;

    /** Le passage de l'échange qui prouve la note. */
    @Column(name = "quote", nullable = false, length = MAX_QUOTE)
    private String quote;

    @Enumerated(EnumType.STRING)
    @Column(name = "said_by", nullable = false, length = 16)
    private SaidBy saidBy;

    /** Le sujet n'était pas certain : la note est rangée au terminal courant et le dit. */
    @Column(name = "doubtful", nullable = false)
    private boolean doubtful;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private Status status;

    @Column(name = "reason", length = MAX_REASON)
    private String reason;

    /** Les livrables qui portent encore l'ancienne valeur, un par ligne. */
    @Column(name = "stale_deliverables", length = 2000)
    private String staleDeliverables;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    /** Un pod s'occupe de cette note jusqu'à cet instant. */
    @Column(name = "lease_until")
    private OffsetDateTime leaseUntil;

    @Column(name = "said_at", nullable = false, updatable = false)
    private OffsetDateTime saidAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "settled_at")
    private OffsetDateTime settledAt;
}
