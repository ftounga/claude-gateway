package fr.claudegateway.privatemode;

import org.springframework.data.jpa.repository.JpaRepository;

/** L'état du mode privé (une seule ligne). */
public interface PrivateModeSettingsRepository extends JpaRepository<PrivateModeSettings, Integer> {
}
