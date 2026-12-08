package fr.claudegateway.privatemode;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.util.AntPathMatcher;

/**
 * <b>L'inventaire des accès sans badge</b> (F-289 / SF-289-02, cadrage §9) : les chemins que la garde laisse passer
 * sans badge parce qu'ils s'authentifient AUTREMENT (jeton, signature, secret) ou servent un artefact signé. Pur.
 *
 * <p>Chemins relatifs au context-path ({@code /api} retiré). « Exempté » ne veut jamais dire « bavard » : la garde
 * enveloppe ces requêtes, et tout refus de la suite (≥ 400) devient la 404 neutre.</p>
 *
 * <p>Un chemin portant {@code ;}, {@code %}, {@code ..} ou {@code //} n'est jamais exempté : aucune astuce
 * d'encodage ne peut faire passer une route ordinaire pour une route machine.</p>
 */
public final class PrivateGateExemptions {

    /** Pourquoi un chemin passe sans badge. */
    public enum Category {
        /** Runner : jeton du poste, code d'appairage, jeton du compagnon, ou artefact signé (Ed25519). */
        RUNNER,
        /** Relais interne entre pods : secret partagé. */
        RELAY,
        /** Webhook Stripe : signature. */
        PAYMENT_WEBHOOK,
        /** MCP, côté machine : jeton d'accès ou client OAuth. */
        MCP,
        /** Délivrance d'un badge par lien à usage unique ou code de secours. */
        BADGE_ISSUING
    }

    private record Rule(String method, String pattern, Category category) {
    }

    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    /** {@code null} = toute méthode. */
    private static final List<Rule> RULES = List.of(
            new Rule(null, "/runner/**", Category.RUNNER),
            new Rule(null, "/internal/**", Category.RELAY),
            new Rule("POST", "/webhook/**", Category.PAYMENT_WEBHOOK),
            new Rule(null, "/mcp", Category.MCP),
            new Rule(null, "/mcp/**", Category.MCP),
            new Rule("POST", "/oauth2/token", Category.MCP),
            new Rule("POST", "/oauth2/revoke", Category.MCP),
            new Rule("POST", "/oauth2/introspect", Category.MCP),
            new Rule("GET", "/oauth2/jwks", Category.MCP),
            new Rule("POST", "/connect/register", Category.MCP),
            new Rule("GET", "/.well-known/oauth-authorization-server", Category.MCP),
            new Rule("GET", "/.well-known/oauth-authorization-server/**", Category.MCP),
            new Rule("GET", "/.well-known/openid-configuration", Category.MCP),
            new Rule("GET", "/.well-known/oauth-protected-resource", Category.MCP),
            new Rule("GET", "/.well-known/oauth-protected-resource/**", Category.MCP),
            new Rule(null, "/devices/enroll/*", Category.BADGE_ISSUING),
            new Rule(null, "/devices/recover/*", Category.BADGE_ISSUING));

    private PrivateGateExemptions() {
    }

    /** La catégorie d'exemption de cette requête, ou vide si elle exige un badge. */
    public static Optional<Category> of(String method, String path) {
        if (method == null || path == null || path.isEmpty() || suspicious(path)) {
            return Optional.empty();
        }
        String m = method.toUpperCase(Locale.ROOT);
        for (Rule rule : RULES) {
            if ((rule.method() == null || rule.method().equals(m)) && MATCHER.match(rule.pattern(), path)) {
                return Optional.of(rule.category());
            }
        }
        return Optional.empty();
    }

    private static boolean suspicious(String path) {
        return path.contains(";") || path.contains("%") || path.contains("..") || path.contains("//")
                || path.contains("\\");
    }
}
