package fr.claudegateway.atelier;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Une capture qui prolonge un fil</b> (F-282 / SF-282-01) — fonctions pures.
 *
 * <p>Le PO colle des captures Teams ; de nouveaux messages arrivent pendant que l'agent raisonne, il en refait une.
 * Deux faits servent à ne pas tout réanalyser :</p>
 * <ul>
 *   <li>les <b>chemins</b> désignés par les marqueurs résolus de F-201 ({@code [Image #1 = .atelier/entrees/x.png]}),
 *       qui rattachent la capture à la précision qui la porte ;</li>
 *   <li>la <b>note « juste après »</b>, jointe au message (jamais à la consigne système : elle dépend de l'instant,
 *       le préfixe doit rester stable pour le cache F-134).</li>
 * </ul>
 */
public final class CaptureFollowUp {

    /** Un marqueur résolu par l'écran (F-201 / SF-201-02) : {@code [Image #1 = chemin]}, {@code [Vidéo #2 = …]}. */
    private static final Pattern RESOLVED_MARKER =
            Pattern.compile("\\[(?:Image|Vidéo|Fichier) #\\d+ = ([^\\]\\n]{1,1024})\\]");

    /** Un chemin d'image (marqueur, note de dépôt, texte libre). */
    private static final Pattern IMAGE_PATH = Pattern.compile(
            "[\\w./-]+\\.(?:png|jpe?g|gif|webp|bmp|heic|heif|avif|tiff?)\\b", Pattern.CASE_INSENSITIVE);

    private CaptureFollowUp() {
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
     * Vrai si le texte porte une capture : marqueur {@code [Image #N…]} (F-201), ou ligne de note de dépôt
     * ({@code - chemin.png}, F-115 / F-169). Un nom d'image cité en passant dans une phrase ne compte pas.
     */
    public static boolean mentionsImage(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        if (text.contains("[Image #")) {
            return true;
        }
        for (String line : text.split("\n")) {
            String trimmed = line.strip();
            if (trimmed.startsWith("- ") && IMAGE_PATH.matcher(trimmed).find()
                    && isImagePath(trimmed.substring(2).split(" ")[0])) {
                return true;
            }
        }
        return false;
    }

    /** Vrai si ce chemin est celui d'une image (extension). */
    public static boolean isImagePath(String path) {
        if (path == null) {
            return false;
        }
        String lower = path.trim().toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        return dot >= 0 && IMAGE_EXTENSIONS.contains(lower.substring(dot + 1));
    }

    private static final Set<String> IMAGE_EXTENSIONS =
            Set.of("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif", "avif", "tif", "tiff");

    /**
     * La note jointe au message d'une capture arrivée juste après une réponse qui portait déjà sur une capture.
     * Seule la durée varie ; le reste est fixe.
     */
    public static String afterReplyNote(long secondsSinceReply) {
        long seconds = Math.max(0, secondsSinceReply);
        String delay = seconds < 60 ? seconds + " s" : (seconds / 60) + " min " + (seconds % 60) + " s";
        return "[Capture envoyée " + delay + " après ta réponse précédente, qui portait déjà sur une capture : si "
                + "elle prolonge le même fil, c'est une suite — n'analyse que les messages nouveaux.]";
    }

    /**
     * La fenêtre « juste après » est-elle ouverte ? {@code windowSeconds <= 0} la ferme ; un écart négatif (horloges)
     * compte pour zéro.
     */
    public static boolean withinWindow(long secondsSinceReply, long windowSeconds) {
        return windowSeconds > 0 && Math.max(0, secondsSinceReply) <= windowSeconds;
    }
}
