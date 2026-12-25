package fr.claudegateway.atelier;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Seuils du contexte d'un tour (F-310 / SF-310-02) : quand le fournisseur retire d'anciens résultats d'outils, et
 * quand le fil est résumé sur sa taille <b>réelle</b>. Réglables sans livraison ; les défauts sont les valeurs d'avant.
 *
 * <p>À régler <b>ensemble</b> : repousser le nettoyage sans activer {@code summaryTriggerTokens} laisse le contexte
 * grossir jusqu'à la fenêtre du modèle. Mesures et valeurs étudiées : {@code docs/ops/F-310-contexte-long-fil.md}.</p>
 *
 * @param clearTriggerTokens     contexte d'entrée au-delà duquel les anciens résultats d'outils sont retirés
 * @param clearKeepToolResults   derniers résultats toujours gardés
 * @param clearAtLeastTokens     retrait minimal : en deçà, rien n'est retiré (chaque retrait réécrit le cache)
 * @param summaryTriggerTokens   taille réelle de la conversation rejouée (rubans et images compris, hors consigne et
 *                               outils) au-delà de laquelle le fil est résumé. {@code 0} : la règle d'avant
 *                               ({@code app.atelier.compaction.trigger-tokens}, texte et trajectoires)
 */
@ConfigurationProperties(prefix = "app.atelier.context")
public record AtelierContextProperties(Integer clearTriggerTokens, Integer clearKeepToolResults,
        Integer clearAtLeastTokens, Integer summaryTriggerTokens) {

    public static final int DEFAULT_CLEAR_TRIGGER_TOKENS = 200_000;
    public static final int DEFAULT_CLEAR_KEEP_TOOL_RESULTS = 3;
    public static final int DEFAULT_CLEAR_AT_LEAST_TOKENS = 20_000;

    public AtelierContextProperties {
        // Une faute de configuration ne doit ni retirer tous les résultats, ni couper le garde-fou.
        clearTriggerTokens = positiveOr(clearTriggerTokens, DEFAULT_CLEAR_TRIGGER_TOKENS);
        clearKeepToolResults = positiveOr(clearKeepToolResults, DEFAULT_CLEAR_KEEP_TOOL_RESULTS);
        clearAtLeastTokens = positiveOr(clearAtLeastTokens, DEFAULT_CLEAR_AT_LEAST_TOKENS);
        summaryTriggerTokens = positiveOr(summaryTriggerTokens, 0);
    }

    private static int positiveOr(Integer value, int fallback) {
        return value == null || value <= 0 ? fallback : value;
    }
}
