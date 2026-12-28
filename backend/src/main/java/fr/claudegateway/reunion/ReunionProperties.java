package fr.claudegateway.reunion;

import java.time.Duration;
import java.util.Locale;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Réglages de la réponse en réunion (F-306 / SF-306-02, cadrage D5). Un seul constructeur (compact) : un second
 * casserait le démarrage.
 *
 * @param model   modèle de la réponse (défaut Sonnet 5.5 : rapide, et juste sur une lecture de fiche)
 * @param effort  effort de réflexion ; vide ou inconnu ⇒ {@code low}. Jamais vide : un effort vide a déjà cassé
 *                l'Atelier sur Bedrock (SF-277-03)
 * @param timeout délai de la réponse, au-delà duquel l'écran renvoie à la fiche
 */
@ConfigurationProperties(prefix = "app.reunion")
public record ReunionProperties(String model, String effort, Duration timeout) {

    public static final String DEFAULT_MODEL = "claude-sonnet-5-5";
    public static final String DEFAULT_EFFORT = "low";
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(20);
    private static final Set<String> EFFORTS = Set.of("low", "medium", "high");

    public ReunionProperties {
        model = model == null || model.isBlank() ? DEFAULT_MODEL : model.strip();
        String level = effort == null ? "" : effort.strip().toLowerCase(Locale.ROOT);
        effort = EFFORTS.contains(level) ? level : DEFAULT_EFFORT;
        timeout = timeout == null || timeout.isZero() || timeout.isNegative() ? DEFAULT_TIMEOUT : timeout;
    }
}
