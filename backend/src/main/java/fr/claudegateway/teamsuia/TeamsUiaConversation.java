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
 * @param messages    messages visibles (ou remontés, F-298)
 * @param history     F-298 : ce que le runner a fait pour remonter l'historique ; {@code null} pour une lecture de
 *                    l'écran
 */
public record TeamsUiaConversation(String title, String windowTitle, int nodes, long durationMs,
        List<Message> messages, History history) {

    public TeamsUiaConversation {
        messages = messages == null ? List.of() : List.copyOf(messages);
    }

    /** Lecture de l'écran (F-283), sans historique. */
    public TeamsUiaConversation(String title, String windowTitle, int nodes, long durationMs, List<Message> messages) {
        this(title, windowTitle, nodes, durationMs, messages, null);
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

    /**
     * F-298 / SF-298-01 — la remontée de l'historique.
     *
     * @param scope    portée demandée ({@code last_read}, {@code today}, {@code last50}, {@code screen})
     * @param steps    pas de défilement faits
     * @param stop     raison d'arrêt ({@code known}, {@code floor}, {@code max}, {@code steps}, {@code time},
     *                 {@code top}, {@code gap}, {@code no_scroll}, {@code error})
     * @param scrolled Teams a défilé
     * @param restored la vue a été remise en bas
     * @param notice   phrase à montrer quand l'historique n'a pas pu être remonté (runner ancien), sinon {@code null}
     */
    public record History(String scope, int steps, String stop, boolean scrolled, boolean restored,
            String notice) {
    }
}
