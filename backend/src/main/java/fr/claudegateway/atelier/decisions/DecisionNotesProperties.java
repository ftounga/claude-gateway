package fr.claudegateway.atelier.decisions;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Réglages du rangement des décisions (F-311). Un seul constructeur (compact) : un second casserait le démarrage.
 *
 * @param enabled        coupe-circuit : faux ⇒ rien n'est relevé ni écrit, ce qui attend reste en attente
 * @param detectModel    modèle qui relève les décisions d'un échange (mesuré : cadrage F-311 §5)
 * @param reconcileModel modèle qui compare une note à la fiche
 */
@ConfigurationProperties(prefix = "app.atelier.decision-notes")
public record DecisionNotesProperties(Boolean enabled, String detectModel, String reconcileModel) {

    public DecisionNotesProperties {
        if (enabled == null) {
            enabled = Boolean.TRUE;
        }
        if (detectModel == null || detectModel.isBlank()) {
            detectModel = "claude-opus-5-5";
        }
        if (reconcileModel == null || reconcileModel.isBlank()) {
            reconcileModel = "claude-sonnet-5-5";
        }
    }

    public boolean isEnabled() {
        return Boolean.TRUE.equals(enabled);
    }
}
