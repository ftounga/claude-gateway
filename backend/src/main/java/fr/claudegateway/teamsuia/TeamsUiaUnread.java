package fr.claudegateway.teamsuia;

import java.util.List;

/**
 * F-299 / SF-299-01 — les conversations Teams non lues d'un poste, telles que le runner les lit (liste) puis les
 * relève (parcours), par l'accessibilité Windows.
 */
public final class TeamsUiaUnread {

    private TeamsUiaUnread() {
    }

    /**
     * Une conversation non lue de la liste.
     *
     * @param type {@code person}, {@code group} ou {@code meeting}
     */
    public record Entry(String label, String type, boolean mention) {
    }

    /**
     * La liste, lue sans rien ouvrir.
     *
     * @param originTitle     la conversation ouverte, où Teams reviendra
     * @param originFound     elle a été retrouvée dans la liste (sinon le relevé sera refusé)
     * @param overCap         non lues au-delà du plafond
     * @param hidden          non lues masquées derrière « Voir plus »
     * @param channels        canaux non lus (jamais ouverts)
     * @param estimateSeconds durée estimée du relevé (Teams au premier plan)
     */
    public record Listing(String originTitle, boolean originFound, List<Entry> conversations, int overCap, int hidden,
            int channels, int estimateSeconds) {

        public Listing {
            conversations = conversations == null ? List.of() : List.copyOf(conversations);
        }
    }

    /**
     * Une conversation relevée (ou son échec, nommé).
     *
     * @param conversation la lecture (F-298), {@code null} en cas d'échec
     */
    public record Group(String label, String type, boolean mention, boolean ok, String error,
            TeamsUiaConversation conversation) {
    }

    /**
     * Le relevé.
     *
     * @param originTitle   la conversation d'origine
     * @param restored      Teams est revenu dessus (vérifié par le titre)
     * @param budgetSkipped non lues non relevées faute de temps
     */
    public record Sweep(String originTitle, boolean restored, List<Group> groups, int overCap, int hidden,
            int channels, List<String> budgetSkipped, long durationMs) {

        public Sweep {
            groups = groups == null ? List.of() : List.copyOf(groups);
            budgetSkipped = budgetSkipped == null ? List.of() : List.copyOf(budgetSkipped);
        }
    }
}
