package fr.claudegateway.atelier;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Un complément qui prolonge la demande</b> (F-282 / SF-282-01) — fonctions pures.
 *
 * <p>Pendant que l'agent raisonne, ou juste après sa réponse, arrive ce qui « aurait dû être dans la première
 * demande » : une capture refaite, un nouveau message de la même personne, un mail arrivé entre-temps, du texte
 * collé, un fichier. Générique, jamais propre à Teams. Deux faits servent à ne pas tout réanalyser :</p>
 * <ul>
 *   <li>les <b>chemins</b> désignés par les marqueurs résolus de F-201 ({@code [Image #1 = .atelier/entrees/x.png]},
 *       {@code [Fichier #1 = …]}, {@code [Vidéo #1 = …]}), qui rattachent la pièce à la précision qui la porte ;</li>
 *   <li>la <b>note « juste après »</b>, jointe au message (jamais à la consigne système : elle dépend de l'instant,
 *       le préfixe doit rester stable pour le cache F-134).</li>
 * </ul>
 */
public final class ComplementFollowUp {

    /** Un marqueur résolu par l'écran (F-201 / SF-201-02) : {@code [Image #1 = chemin]}, {@code [Vidéo #2 = …]}. */
    private static final Pattern RESOLVED_MARKER =
            Pattern.compile("\\[(?:Image|Vidéo|Fichier) #\\d+ = ([^\\]\\n]{1,1024})\\]");

    private ComplementFollowUp() {
    }

    /** Les chemins désignés par les marqueurs résolus du texte, dans l'ordre, sans doublon. */
    public static Set<String> markedPaths(String text) {
        Set<String> paths = new LinkedHashSet<>();
        if (text == null || text.isEmpty()) {
            return paths;
        }
        Matcher matcher = RESOLVED_MARKER.matcher(text);
        while (matcher.find()) {
            String path = matcher.group(1).trim();
            if (!path.isEmpty()) {
                paths.add(path);
            }
        }
        return paths;
    }

    /**
     * La note jointe au message envoyé juste après une réponse. Conditionnelle : l'agent juge si c'est un complément
     * de la même demande ou une demande nouvelle. Seule la durée varie ; le reste est fixe.
     */
    public static String afterReplyNote(long secondsSinceReply) {
        long seconds = Math.max(0, secondsSinceReply);
        String delay = seconds < 60 ? seconds + " s" : (seconds / 60) + " min " + (seconds % 60) + " s";
        return "[Message envoyé " + delay + " après ta réponse précédente. S'il complète la demande à laquelle tu "
                + "viens de répondre (nouveau message de la même personne, mail arrivé entre-temps, capture, fichier "
                + "ou texte collé du même fil), c'est une SUITE : n'analyse que ce qui est nouveau et dis ce que ça "
                + "change, sans refaire l'analyse complète. Sinon, traite-le comme une demande nouvelle.]";
    }

    /**
     * La fenêtre « juste après » est-elle ouverte ? {@code windowSeconds <= 0} la ferme ; un écart négatif (horloges)
     * compte pour zéro.
     */
    public static boolean withinWindow(long secondsSinceReply, long windowSeconds) {
        return windowSeconds > 0 && Math.max(0, secondsSinceReply) <= windowSeconds;
    }
}
