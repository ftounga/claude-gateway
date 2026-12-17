package fr.claudegateway.ai.bedrock;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Le second canal d'accès à Claude, par AWS Bedrock (F-277, ADR-022).
 *
 * <p>Un seul constructeur (le canonique) : un second constructeur sur un record lié casse le démarrage
 * de Spring. Les tests passent par {@link #defaults()}.</p>
 *
 * @param mode          {@code off} (Anthropic seul), {@code auto} (Anthropic d'abord, bascule sur Bedrock) ou
 *                      {@code bedrock} (forcé) — lu par l'aiguillage (SF-277-02)
 * @param region        région AWS de l'appel ({@code eu-west-3})
 * @param baseUrl       point d'entrée ; vide ⇒ {@code https://bedrock-runtime.<region>.amazonaws.com}
 * @param modelPrefix   préfixe du profil d'inférence ({@code global.anthropic.} : prix de l'API Anthropic)
 * @param modelOverrides profils dont le nom ne suit pas la règle (ex. {@code claude-haiku-4-5})
 * @param allowedBetas  bêtas Anthropic acceptées par Bedrock ; les autres ne sont pas transmises
 * @param openMinutes   durée du disjoncteur après une panne de crédit ou de clé (SF-277-02)
 * @param fallbackRoutes routes de secours d'un modèle surchargé, dans l'ordre, {@code profil@région} (SF-277-05)
 * @param routeHoldMinutes temps passé sur une route de secours avant de réessayer la route normale (SF-277-05)
 * @param agentMaxAttempts essais d'un appel de la boucle d'agent sur ce canal (SF-277-05)
 */
@ConfigurationProperties(prefix = "app.ai.bedrock")
public record BedrockProperties(
        String mode,
        String region,
        String baseUrl,
        String modelPrefix,
        Map<String, String> modelOverrides,
        List<String> allowedBetas,
        Integer openMinutes,
        Map<String, List<String>> fallbackRoutes,
        Integer routeHoldMinutes,
        Integer agentMaxAttempts) {

    public static final String DEFAULT_REGION = "eu-west-3";
    public static final String DEFAULT_PREFIX = "global.anthropic.";
    /** Contrôle de liaison du raisonnement : accepté par Bedrock depuis (au plus tard) le 2026-12-17 (SF-277-04). */
    public static final String BINDING_CONTROLS_BETA = "thinking-binding-controls-2026-08-01";
    /** Vérifiées par un vrai appel le 2026-11-26 (cadrage F-277 §2), la dernière le 2026-12-17. */
    public static final List<String> DEFAULT_BETAS = List.of("context-management-2025-06-27",
            "mid-conversation-output-config-2026-07-01", "thinking-display-updates-2026-08-18",
            BINDING_CONTROLS_BETA);
    /** Profils dont le nom n'est pas {@code prefixe + id} (liste {@code list-inference-profiles} du 2026-11-26). */
    public static final Map<String, String> DEFAULT_OVERRIDES = Map.of(
            "claude-haiku-4-5", "global.anthropic.claude-haiku-4-5-20251001-v1:0",
            "claude-sonnet-4-5", "global.anthropic.claude-sonnet-4-5-20250929-v1:0",
            "claude-opus-4-5", "global.anthropic.claude-opus-4-5-20251101-v1:0",
            "claude-opus-4-6", "global.anthropic.claude-opus-4-6-v1");

    /**
     * Le même modèle par un autre accès d'abord, un modèle de repli ensuite (SF-277-05). Vérifiées par un vrai appel
     * le 2026-12-17, pendant une panne d'Opus 5.5 sur {@code global.} et {@code eu.}.
     */
    public static final Map<String, List<String>> DEFAULT_ROUTES = Map.of(
            "claude-opus-5-5", List.of("us.anthropic.claude-opus-5-5@us-east-1",
                    "global.anthropic.claude-opus-5@eu-west-3"),
            "claude-sonnet-5-5", List.of("us.anthropic.claude-sonnet-5-5@us-east-1"),
            "claude-haiku-5-5", List.of("us.anthropic.claude-haiku-5-5@us-east-1"));
    /** Essais sur ce canal : 15 à 30 s d'attente en tout, une surcharge brève passe inaperçue. */
    public static final int DEFAULT_AGENT_MAX_ATTEMPTS = 6;

    /** Une route d'appel : profil d'inférence et région. */
    public record Route(String profile, String region) {
        /** Vrai si cette route sert le modèle demandé (et non un modèle de repli). */
        public boolean serves(String model) {
            return model != null && (profile.endsWith("anthropic." + model)
                    || profile.contains("anthropic." + model + "-20"));
        }
    }

    /** Mode de l'aiguillage (SF-277-02). */
    public enum Mode { OFF, AUTO, BEDROCK }

    public BedrockProperties {
        if (mode == null || mode.isBlank()) {
            mode = "off";
        }
        if (region == null || region.isBlank()) {
            region = DEFAULT_REGION;
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "https://bedrock-runtime." + region + ".amazonaws.com";
        }
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        if (modelPrefix == null || modelPrefix.isBlank()) {
            modelPrefix = DEFAULT_PREFIX;
        }
        modelOverrides = modelOverrides == null || modelOverrides.isEmpty() ? DEFAULT_OVERRIDES
                : Map.copyOf(modelOverrides);
        allowedBetas = allowedBetas == null ? DEFAULT_BETAS
                : allowedBetas.stream().map(String::strip).filter(b -> !b.isEmpty()).toList();
        if (openMinutes == null || openMinutes < 1) {
            openMinutes = 15;
        }
        fallbackRoutes = fallbackRoutes == null ? DEFAULT_ROUTES : Map.copyOf(fallbackRoutes);
        if (routeHoldMinutes == null || routeHoldMinutes < 1) {
            routeHoldMinutes = 5;
        }
        if (agentMaxAttempts == null || agentMaxAttempts < 1) {
            agentMaxAttempts = DEFAULT_AGENT_MAX_ATTEMPTS;
        }
    }

    /** Réglages par défaut (mode {@code off}) — tests et repli. */
    public static BedrockProperties defaults() {
        return new BedrockProperties(null, null, null, null, null, null, null, null, null, null);
    }

    /** Même réglage, autre mode — tests. */
    public BedrockProperties withMode(String newMode) {
        return new BedrockProperties(newMode, region, baseUrl, modelPrefix, modelOverrides, allowedBetas,
                openMinutes, fallbackRoutes, routeHoldMinutes, agentMaxAttempts);
    }

    /** Le mode lu ; une valeur inconnue vaut {@code off} (jamais de bascule involontaire). */
    public Mode failoverMode() {
        try {
            return Mode.valueOf(mode.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return Mode.OFF;
        }
    }

    /** Profil d'inférence Bedrock d'un identifiant de modèle Anthropic. */
    public String profileFor(String model) {
        String id = model == null ? "" : model.strip();
        String override = modelOverrides.get(id);
        if (override != null && !override.isBlank()) {
            return override;
        }
        // Un identifiant déjà qualifié (profil ou ARN) passe tel quel.
        if (id.startsWith(modelPrefix) || id.startsWith("arn:") || id.contains(".anthropic.")) {
            return id;
        }
        return modelPrefix + id;
    }

    /** Les routes d'un modèle : la route normale, puis ses secours. Une entrée mal formée est ignorée. */
    public List<Route> routesFor(String model) {
        List<Route> routes = new java.util.ArrayList<>();
        routes.add(new Route(profileFor(model), region));
        for (String entry : fallbackRoutes.getOrDefault(model == null ? "" : model.strip(), List.of())) {
            String value = entry == null ? "" : entry.strip();
            int at = value.lastIndexOf('@');
            if (at > 0 && value.substring(at + 1).matches("[a-z0-9-]+")) {
                Route route = new Route(value.substring(0, at), value.substring(at + 1));
                if (!routes.contains(route)) {
                    routes.add(route);
                }
            }
        }
        return List.copyOf(routes);
    }

    /** Point d'entrée d'une région : le réglage {@code base-url} pour la région normale, celui d'AWS ailleurs. */
    public String baseUrlFor(String routeRegion) {
        return region.equals(routeRegion) ? baseUrl : "https://bedrock-runtime." + routeRegion + ".amazonaws.com";
    }

    /** Temps passé sur une route de secours. */
    public Duration routeHold() {
        return Duration.ofMinutes(routeHoldMinutes);
    }

    /** Durée d'ouverture du disjoncteur. */
    public Duration openDuration() {
        return Duration.ofMinutes(openMinutes);
    }
}
