package fr.claudegateway.atelier.review;

import java.math.BigDecimal;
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
 * <b>La relecture d'un bloc message/mail</b> (F-313 / SF-313-01). Repère {@code (message_id, block_index)}, le même que
 * « Marquer envoyé ». Le message n'est jamais modifié.
 *
 * <p><b>Isolation.</b> Toute lecture filtre {@code (user_id, workspace_id)}.</p>
 */
@Entity
@Table(name = "message_reviews")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MessageReview {

    /** Où en est la relecture. Une ligne {@code EN_COURS} de plus de dix minutes se compte non relue. */
    public enum Status { EN_COURS, RELU, NON_RELU }

    /** Pourquoi un bloc n'a pas été relu. */
    public enum Reason { SANS_PREUVE, PANNE, TRONQUE, ILLISIBLE, FILE_PLEINE }

    @Id
    @GeneratedValue
    @UuidGenerator
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Column(name = "message_id", nullable = false, updatable = false)
    private UUID messageId;

    @Column(name = "block_index", nullable = false, updatable = false)
    private int blockIndex;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason", length = 16)
    private Reason reason;

    /** Le constat le plus grave ; {@code null} tant que le bloc n'est pas relu. */
    @Enumerated(EnumType.STRING)
    @Column(name = "verdict", length = 20)
    private ReviewVerdict.Nature verdict;

    /** Les constats retenus, en JSON ({@link ReviewVerdict.Finding}). */
    @Column(name = "findings", length = 100_000)
    private String findings;

    @Column(name = "findings_count", nullable = false)
    private int findingsCount;

    /** Constats écartés parce que leur citation est introuvable. */
    @Column(name = "discarded_count", nullable = false)
    private int discardedCount;

    /** Le mode au moment de la relecture : l'écran ne montre jamais un verdict né en observation. */
    @Enumerated(EnumType.STRING)
    @Column(name = "mode", nullable = false, length = 12, updatable = false)
    private MessageReviewProperties.Mode mode;

    @Column(name = "model", length = 64)
    private String model;

    @Column(name = "prompt_version", nullable = false, length = 16, updatable = false)
    private String promptVersion;

    @Column(name = "evidence_pieces", nullable = false)
    private int evidencePieces;

    @Column(name = "evidence_chars", nullable = false)
    private int evidenceChars;

    /** Vrai si le dossier n'a pas pu tout porter (pièce coupée ou laissée de côté). */
    @Column(name = "evidence_cut", nullable = false)
    private boolean evidenceCut;

    @Column(name = "input_tokens", nullable = false)
    private long inputTokens;

    @Column(name = "output_tokens", nullable = false)
    private long outputTokens;

    /** Coût fournisseur en dollars, comme {@code usage_turns} ; {@code null} en BYOK ou sans appel. */
    @Column(name = "provider_cost_usd", precision = 12, scale = 6)
    private BigDecimal providerCostUsd;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "finished_at")
    private OffsetDateTime finishedAt;
}
