package fr.claudegateway.atelier.decisions;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Active la liaison de {@link DecisionNotesProperties} (F-311 / SF-311-01). */
@Configuration
@EnableConfigurationProperties(DecisionNotesProperties.class)
class DecisionNotesConfig {
}
