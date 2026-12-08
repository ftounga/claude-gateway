package fr.claudegateway.privatemode;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Réglages du mode privé (F-289 / SF-289-02).
 *
 * @param forceOff coupure d'urgence ({@code APP_PRIVATE_MODE_FORCE_OFF=true}) : lue au démarrage, elle rend la garde
 *                 inopérante quel que soit l'état en base — le recours quand plus aucun appareil n'est approuvé et que
 *                 le code de secours est perdu (procédure : {@code docs/ops/mode-prive.md}).
 */
@ConfigurationProperties(prefix = "app.private-mode")
public record PrivateModeProperties(boolean forceOff) {
}
