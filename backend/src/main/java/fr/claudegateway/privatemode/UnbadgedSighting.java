package fr.claudegateway.privatemode;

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
 * Un <b>appareil vu sans badge</b> (F-289 / SF-289-01) : une requête authentifiée d'un compte est arrivée sans badge
 * valide, depuis ce User-Agent. Sert d'avertissement à l'activation du mode privé (« cet appareil sera coupé »).
 * Une ligne par (compte, empreinte du User-Agent) ; effacée quand ce User-Agent reçoit son badge.
 */
@Entity
@Table(name = "unbadged_sightings")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UnbadgedSighting {

    @Id
    @GeneratedValue
    @UuidGenerator
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "user_agent_hash", nullable = false, updatable = false, length = 64)
    private String userAgentHash;

    @Column(name = "user_agent", length = 400)
    private String userAgent;

    @Column(name = "last_seen_at", nullable = false)
    private OffsetDateTime lastSeenAt;
}
