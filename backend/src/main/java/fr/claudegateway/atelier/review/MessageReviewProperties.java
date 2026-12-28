package fr.claudegateway.atelier.review;

import java.util.Locale;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Les réglages du relecteur indépendant (F-313 / SF-313-01). Un réglage aberrant retombe sur le défaut : une faute de
 * frappe n'empêche pas le démarrage, et un mode inconnu reste en {@link Mode#OBSERVATION} — jamais affiché par erreur.
 *
 * @param enabled          coupe-circuit : {@code false} ⇒ aucun appel, aucune ligne
 * @param mode             {@code OBSERVATION} (enregistre, ne montre rien) ou {@code ACTIF}
 * @param model            modèle du relecteur ; vide ⇒ celui de la Forge ({@code app.atelier.model})
 * @param maxTokens        plafond de sortie d'une relecture, raisonnement compris
 * @param maxEvidenceChars plafond du dossier de preuves
 * @param evidenceHours    ancienneté maximale d'une preuve
 */
@ConfigurationProperties(prefix = "app.atelier.message-review")
public record MessageReviewProperties(Boolean enabled, String mode, String model, Integer maxTokens,
        Integer maxEvidenceChars, Integer evidenceHours) {

    /** Ce que le PO voit : rien (observation), ou un avertissement avant l'envoi (actif). */
    public enum Mode { OBSERVATION, ACTIF }

    static final int DEFAULT_MAX_TOKENS = 8_000;
    static final int DEFAULT_MAX_EVIDENCE_CHARS = 120_000;
    static final int DEFAULT_EVIDENCE_HOURS = 72;

    public MessageReviewProperties {
        enabled = enabled == null || enabled;
        mode = mode != null && Mode.ACTIF.name().equals(mode.trim().toUpperCase(Locale.ROOT))
                ? Mode.ACTIF.name() : Mode.OBSERVATION.name();
        model = model == null || model.isBlank() ? null : model.trim();
        maxTokens = within(maxTokens, 1_000, 32_000, DEFAULT_MAX_TOKENS);
        maxEvidenceChars = within(maxEvidenceChars, 5_000, 300_000, DEFAULT_MAX_EVIDENCE_CHARS);
        evidenceHours = within(evidenceHours, 1, 168, DEFAULT_EVIDENCE_HOURS);
    }

    private static int within(Integer value, int min, int max, int fallback) {
        return value == null || value < min || value > max ? fallback : value;
    }

    public Mode modeValue() {
        return Mode.valueOf(mode);
    }
}
