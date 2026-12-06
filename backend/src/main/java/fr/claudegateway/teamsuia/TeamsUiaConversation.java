package fr.claudegateway.teamsuia;

import java.util.List;

/**
 * La conversation Teams ouverte sur un poste, telle que le runner l'a lue par l'accessibilité Windows
 * (F-283 / SF-283-02). Ordre d'affichage ; {@code id} = identifiant stable du message dans Teams.
 *
 * @param title       titre de la conversation (« David Martin », « Projet X | Général »)
 * @param windowTitle titre brut de la fenêtre Teams
 * @param nodes       nœuds lus
 * @param durationMs  durée de la lecture sur le poste
 * @param messages    messages visibles
 */
public record TeamsUiaConversation(String title, String windowTitle, int nodes, long durationMs,
        List<Message> messages) {

    public TeamsUiaConversation {
        messages = messages == null ? List.of() : List.copyOf(messages);
    }

    /**
     * Un message.
     *
     * @param mine         vrai pour un message envoyé par l'utilisateur
     * @param timestamp    date telle que Teams l'affiche (« mercredi 2 décembre 2026 10:39 »)
     * @param timestampIso même date en {@code yyyy-MM-ddTHH:mm}, ou {@code null} si illisible
     * @param hasImage     le message contient une image, que l'accessibilité ne décrit pas
     */
    public record Message(String id, String author, boolean mine, String timestamp, String timestampIso,
            String text, List<String> links, boolean hasImage) {

        public Message {
            links = links == null ? List.of() : List.copyOf(links);
        }
    }
}
