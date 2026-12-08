package fr.claudegateway.privatemode;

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
 * Un <b>appareil approuvé</b> (F-289 / SF-289-01) : un navigateur qui porte un badge d'appareil.
 *
 * <p>Seule l'empreinte SHA-256 du badge est stockée ({@link #badgeHash}) : le clair vit dans le cookie du
 * navigateur, nulle part ailleurs. {@link #revokedAt} non nul = appareil retiré, son badge n'ouvre plus rien.
 * Appartient à un compte ({@code user_id}) ; toute lecture de liste filtre dessus.</p>
 */
@Entity
@Table(name = "approved_devices")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ApprovedDevice {

    @Id
    @GeneratedValue
    @UuidGenerator
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "badge_hash", nullable = false, updatable = false, length = 64, unique = true)
    private String badgeHash;

    @Column(name = "label", nullable = false, length = 60)
    private String label;

    @Column(name = "user_agent", length = 400)
    private String userAgent;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", nullable = false, updatable = false, length = 16)
    private DeviceOrigin origin;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "last_seen_at", nullable = false)
    private OffsetDateTime lastSeenAt;

    @Column(name = "revoked_at")
    private OffsetDateTime revokedAt;

    /** Vrai tant que l'appareil n'a pas été retiré. */
    public boolean isActive() {
        return revokedAt == null;
    }
}
