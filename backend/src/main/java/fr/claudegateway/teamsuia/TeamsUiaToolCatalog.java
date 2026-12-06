package fr.claudegateway.teamsuia;

import java.util.List;
import java.util.Map;

import fr.claudegateway.agent.AgentTool;

/**
 * <b>Lire la conversation Teams ouverte</b>, outil de l'agent de la Forge (F-283 / SF-283-05) : « regarde ce que
 * David vient de m'écrire ». Même lecture que le bouton du sujet (SF-283-02), en <b>lecture seule</b> : rien n'est
 * écrit dans Teams, et la mémoire des messages déjà envoyés au sujet (SF-283-03) n'est ni lue ni modifiée.
 *
 * <p><b>Coût</b> : définition courte et FIXE (préfixe caché), déclarée selon une propriété stable du poste
 * (capacité {@code teams-uia}) ; rien de volatil dans la consigne système.</p>
 */
public final class TeamsUiaToolCatalog {

    public static final String TOOL = "teams_conversation_ouverte";
    /** Messages rendus par défaut (les plus récents). */
    public static final int DEFAULT_MESSAGES = 30;
    public static final int MAX_MESSAGES = 200;

    private static final AgentTool DEFINITION = new AgentTool(TOOL,
            "Lit, sur le poste, la conversation Microsoft Teams actuellement ouverte à l'écran (accessibilité "
                    + "Windows, lecture seule) : titre, puis chaque message visible — auteur, heure, texte exact, "
                    + "liens. Utilise-le quand l'utilisateur te demande de regarder ce qu'on vient de lui écrire "
                    + "dans Teams. Seule la conversation ouverte est lisible : si ce n'est pas la bonne, demande "
                    + "à l'utilisateur de l'ouvrir. nombre : messages les plus récents (défaut "
                    + DEFAULT_MESSAGES + ", au plus " + MAX_MESSAGES + "). Tu ne vois pas les images.",
            Map.of("type", "object",
                    "properties", Map.of("nombre", Map.of("type", "integer", "minimum", 1, "maximum", MAX_MESSAGES)),
                    "required", List.of()));

    private TeamsUiaToolCatalog() {
    }

    public static boolean isTool(String name) {
        return TOOL.equals(name);
    }

    /** La définition, identique d'un tour à l'autre. */
    public static AgentTool tool() {
        return DEFINITION;
    }

    /** Le texte rendu au modèle : le bloc (format du bouton du sujet), limité aux {@code nombre} plus récents. */
    public static String render(TeamsUiaConversation conversation, int requested) {
        int n = requested <= 0 ? DEFAULT_MESSAGES : Math.min(requested, MAX_MESSAGES);
        List<TeamsUiaConversation.Message> all = conversation.messages() == null ? List.of()
                : conversation.messages();
        List<TeamsUiaConversation.Message> recent = all.size() > n ? all.subList(all.size() - n, all.size()) : all;
        String title = conversation.title() == null || conversation.title().isBlank() ? "sans titre"
                : conversation.title();
        String block = TeamsUiaBlockFormatter.format(title, recent, false);
        return all.size() > recent.size()
                ? block + "\n(" + (all.size() - recent.size()) + " message(s) plus ancien(s) visibles non rendus)"
                : block;
    }
}
