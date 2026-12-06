package fr.claudegateway.teamsuia;

import java.util.ArrayList;
import java.util.List;

/**
 * Le bloc inséré dans le message du sujet (F-283 / SF-283-03) : le titre de la conversation, puis chaque message —
 * auteur, heure, texte exact, liens absents du texte. Pur.
 */
public final class TeamsUiaBlockFormatter {

    /** Taille maximale du bloc ; au-delà, les messages les plus anciens sont omis. */
    static final int MAX_BLOCK_CHARS = 60_000;

    private TeamsUiaBlockFormatter() {
    }

    /**
     * @param title    titre de la conversation
     * @param messages messages à mettre, dans l'ordre d'affichage
     * @param fresh    vrai si ce sont les messages nouveaux (« nouveaux messages »), faux pour « Tout insérer »
     */
    public static String format(String title, List<TeamsUiaConversation.Message> messages, boolean fresh) {
        List<String> parts = new ArrayList<>();
        for (TeamsUiaConversation.Message message : messages) {
            parts.add(messageBlock(message));
        }
        int omitted = 0;
        while (parts.size() > 1 && total(parts) > MAX_BLOCK_CHARS) {
            parts.remove(0);
            omitted++;
        }
        int count = messages.size();
        StringBuilder out = new StringBuilder("Conversation Teams « ").append(title).append(" » — ").append(count)
                .append(count > 1 ? (fresh ? " nouveaux messages" : " messages") : (fresh ? " nouveau message" : " message"));
        if (omitted > 0) {
            out.append(" (").append(omitted).append(" plus ancien(s) omis)");
        }
        for (String part : parts) {
            out.append('\n').append(part);
        }
        String text = out.toString();
        return text.length() > MAX_BLOCK_CHARS ? text.substring(0, MAX_BLOCK_CHARS) + "…" : text;
    }

    private static String messageBlock(TeamsUiaConversation.Message message) {
        String author = message.author() == null || message.author().isBlank()
                ? (message.mine() ? "Moi" : "Inconnu") : message.author();
        StringBuilder out = new StringBuilder("— ").append(author);
        String when = when(message);
        if (when != null) {
            out.append(", ").append(when);
        }
        out.append(" :\n").append(message.text() == null ? "" : message.text());
        List<String> extra = message.links().stream()
                .filter(link -> message.text() == null || !message.text().contains(link)).toList();
        if (!extra.isEmpty()) {
            out.append("\nLiens : ").append(String.join(" ", extra));
        }
        if (message.hasImage()) {
            out.append("\n[image dans le message]");
        }
        return out.toString();
    }

    /** « 2026-12-02T10:39 » ⇒ « 02/12 10:39 » ; sinon la date telle que Teams l'affiche. */
    static String when(TeamsUiaConversation.Message message) {
        String iso = message.timestampIso();
        if (iso != null && iso.length() >= 16 && iso.charAt(10) == 'T') {
            return iso.substring(8, 10) + "/" + iso.substring(5, 7) + " " + iso.substring(11, 16);
        }
        return message.timestamp() == null || message.timestamp().isBlank() ? null : message.timestamp();
    }

    private static int total(List<String> parts) {
        int sum = 0;
        for (String part : parts) {
            sum += part.length() + 1;
        }
        return sum;
    }
}
