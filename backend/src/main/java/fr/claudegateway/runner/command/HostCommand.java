package fr.claudegateway.runner.command;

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
 * Une commande de la <b>file du poste</b> (F-284 / SF-284-02) : déposée par l'API REST, un outil MCP ou
 * l'écran, exécutée par le runner <b>sans tour d'agent</b>. Cloisonnée par {@link #userId}.
 */
@Entity
@Table(name = "host_commands")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class HostCommand {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "host_id", nullable = false, updatable = false)
    private UUID hostId;

    /** Projet visé, ou terminal du poste : dossier de départ et politique d'autorisation (D4). */
    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", nullable = false, length = 16, updatable = false)
    private HostCommandOrigin origin;

    /** Nom lisible de qui a déposé (client MCP, script) — affiché à l'approbation. */
    @Column(name = "client_label", length = 120, updatable = false)
    private String clientLabel;

    /** La commande, telle que déposée : c'est elle que l'humain approuve. */
    @Column(name = "command", nullable = false, updatable = false, columnDefinition = "text")
    private String command;

    /** Interpréteur demandé ({@code posix}, {@code powershell}, {@code cmd}) ; {@code null} = celui du poste. */
    @Column(name = "shell", length = 16, updatable = false)
    private String shell;

    @Column(name = "timeout_ms", nullable = false, updatable = false)
    private long timeoutMs;

    /** Délai laissé au poste pour prendre la commande, une fois autorisée. */
    @Column(name = "queue_timeout_ms", nullable = false, updatable = false)
    private long queueTimeoutMs;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private HostCommandStatus status;

    /** Pourquoi elle attend encore (runner à mettre à jour, poste hors ligne), en clair. */
    @Column(name = "notice", length = 300)
    private String notice;

    @Column(name = "exit_code")
    private Integer exitCode;

    @Column(name = "duration_ms")
    private Long durationMs;

    /** Sortie bornée (début + fin) et passée au filtre de secrets. */
    @Column(name = "output", columnDefinition = "text")
    private String output;

    @Column(name = "output_truncated", nullable = false)
    private boolean outputTruncated;

    @Column(name = "error_code", length = 32)
    private String errorCode;

    @Column(name = "error_message", length = 500)
    private String errorMessage;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    /** Échéance de l'état courant (approbation, ou prise par le poste) : au-delà, {@code EXPIREE}. */
    @Column(name = "expires_at")
    private OffsetDateTime expiresAt;

    @Column(name = "decided_at")
    private OffsetDateTime decidedAt;

    @Column(name = "started_at")
    private OffsetDateTime startedAt;

    @Column(name = "finished_at")
    private OffsetDateTime finishedAt;
}
