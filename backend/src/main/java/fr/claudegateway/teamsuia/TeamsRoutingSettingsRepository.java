package fr.claudegateway.teamsuia;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

/** Mode de ventilation par poste (F-300 / SF-300-02) ; toute lecture filtre {@code user_id}. */
public interface TeamsRoutingSettingsRepository extends JpaRepository<TeamsRoutingSettings, UUID> {

    Optional<TeamsRoutingSettings> findByHostIdAndUserId(UUID hostId, UUID userId);
}
