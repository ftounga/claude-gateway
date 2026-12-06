package fr.claudegateway.teamsuia;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

/** Réglages du raccourci Teams (F-283 / SF-283-04). Toute lecture filtre {@code user_id}. */
public interface TeamsUiaHotkeyRepository extends JpaRepository<TeamsUiaHotkey, UUID> {

    Optional<TeamsUiaHotkey> findByHostIdAndUserId(UUID hostId, UUID userId);
}
