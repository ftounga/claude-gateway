package fr.claudegateway.runner.process;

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
 * Un <b>process de fond</b> suivi par le runner d'un poste (F-293 / SF-293-01) : un script qui publie sa
 * progression selon la convention {@code CG_PROGRESS}, ou une commande {@code run_in_background}. Une ligne par
 * (poste, clé) ; cloisonnée par {@link #userId}. Le sujet ({@link #workspaceId}) est déduit de l'appel d'outil qui
 * l'a lancé, et peut rester inconnu (script lancé à la main).
 */
@Entity
@Table(name = "background_processes")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BackgroundProcess {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "host_id", nullable = false, updatable = false)
    private UUID hostId;

    /** Le sujet du tour qui a lancé le process, ou {@code null} (inconnu, lancé hors de l'agent). */
    @Column(name = "workspace_id")
    private UUID workspaceId;

    /** Clé stable donnée par le runner : {@code file:<appel>/<nom>} ou {@code bg:<id>@<début>}. */
    @Column(name = "process_key", nullable = false, updatable = false, length = 200)
    private String processKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 16)
    private BackgroundProcessSource source;

    @Column(name = "call_id", length = 64)
    private String callId;

    @Column(name = "name", nullable = false, length = 80)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 16)
    private BackgroundProcessState state;

    @Column(name = "step", length = 120)
    private String step;

    @Column(name = "done_count")
    private Double done;

    @Column(name = "total_count")
    private Double total;

    @Column(name = "unit", length = 16)
    private String unit;

    @Column(name = "message", length = 200)
    private String message;

    @Column(name = "exit_code")
    private Integer exitCode;

    /** Les dernières lignes (sortie ou journal), séparées par {@code \n}, bornées à 2 000 caractères. */
    @Column(name = "tail", length = 2000)
    private String tail;

    @Column(name = "started_at", nullable = false)
    private OffsetDateTime startedAt;

    /** Le dernier signe du process (ligne publiée, sortie) : sert à dire « silencieux depuis N min ». */
    @Column(name = "last_signal_at", nullable = false)
    private OffsetDateTime lastSignalAt;

    @Column(name = "ended_at")
    private OffsetDateTime endedAt;

    @Column(name = "first_seen_at", nullable = false, updatable = false)
    private OffsetDateTime firstSeenAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    /** Vrai une fois la fin (ou l'échec) notifiée : une seule notification par process. */
    @Column(name = "notified", nullable = false)
    private boolean notified;
}
