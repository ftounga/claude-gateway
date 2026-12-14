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
 * Le mode de ventilation de Teams d'un poste (F-300 / SF-300-02). Aucune ligne : ventilation validée par le PO, pas de
 * traitement enchaîné.
 */
@Entity
@Table(name = "teams_routing_settings")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TeamsRoutingSettings {

    @Id
    @Column(name = "host_id", nullable = false, updatable = false)
    private UUID hostId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    /** Vrai : les propositions sont déposées sans écran de validation (décision DIRECTE). */
    @Column(name = "direct", nullable = false)
    private boolean direct;

    /** Vrai : le traitement par sujet s'enchaîne après le dépôt (SF-300-04). */
    @Column(name = "auto_process", nullable = false)
    private boolean autoProcess;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;
}
