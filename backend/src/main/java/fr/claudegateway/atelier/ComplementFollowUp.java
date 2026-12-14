package fr.claudegateway.atelier;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Un complément qui prolonge la demande</b> (F-282) — fonctions pures.
 *
 * <p>Pendant que l'agent raisonne, ou juste après sa réponse, arrive ce qui « aurait dû être dans la première
 * demande » : une capture refaite, un nouveau message de la même personne, un mail arrivé entre-temps, du texte
 * collé, un fichier. Générique, jamais propre à Teams. Deux faits servent à ne pas tout réanalyser :</p>
 * <ul>
 *   <li>les <b>chemins</b> désignés par les marqueurs résolus de F-201 ({@code [Image #1 = .atelier/entrees/x.png]},
 *       {@code [Fichier #1 = …]}, {@code [Vidéo #1 = …]}), qui rattachent la pièce à la précision qui la porte
 *       (SF-282-01) ;</li>
 *   <li>la <b>suite indiquée par l'utilisateur</b> (SF-282-04, retour PO du 06/12) : c'est lui qui la dit, par le
 *       bouton « ↪ Suite » — jamais un délai ni une devinette du modèle. Sa note est jointe au message, jamais à la
 *       consigne système (le préfixe doit rester stable pour le cache F-134).</li>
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
     * La marque <b>« suite indiquée par l'utilisateur »</b> (F-282 / SF-282-04) : un séparateur invisible (U+2063) posé
     * en tête du texte par le contrôleur quand la requête porte {@code continuation: true}. Elle voyage avec le texte —
     * file des précisions, coalescence, relais vers le pod pair, tour de suite ouvert par une précision — sans changer
     * aucun protocole, et elle est retirée avant toute persistance, tout envoi au modèle et toute publication.
     */
    public static final String CONTINUATION_MARK = "\u2063";

    /**
     * La note jointe <b>au message</b> d'un nouveau tour marqué « suite » (jamais à la consigne système : préfixe
     * stable, F-134). Fixe : affirmative, c'est l'utilisateur qui l'a dit.
     */
    public static final String CONTINUATION_NOTE = "[Suite de ta réponse précédente, indiquée par l'utilisateur : "
            + "n'analyse que ce qui est nouveau et dis ce que ça change, sans refaire l'analyse complète ni répéter ce "
            + "que tu as déjà dit. Commence par « Suite du fil : ».]";

    /** La ligne jointe sous une interjection marquée « suite » (F-282 / SF-282-04). Fixe. */
    public static final String STEER_CONTINUATION_NOTE = "[Complément de la demande en cours, indiqué par "
            + "l'utilisateur : n'analyse que ce qui est nouveau et dis ce que ça change, sans refaire l'analyse "
            + "complète. Commence par « Suite du fil : ».]";

    /**
     * Le texte tel qu'il voyage : toute marque saisie est retirée (un texte ne se marque jamais lui-même), puis la
     * marque est posée en tête si l'utilisateur a indiqué une suite.
     */
    public static String forTransport(String text, boolean continuation) {
        String clean = withoutMark(text);
        return continuation && clean != null ? CONTINUATION_MARK + clean : clean;
    }

    /**
     * Le texte porte-t-il la marque ? Cherchée partout : deux précisions coalescées (F-121 / SF-121-11) dont l'une
     * était marquée forment une suite.
     */
    public static boolean isContinuation(String text) {
        return text != null && text.contains(CONTINUATION_MARK);
    }

    /**
     * Le texte sans aucune marque ({@code null} reste {@code null}) : ni la marque « suite », ni la marque de carte
     * Teams (F-285 / SF-285-01, {@link TeamsCardRef}), ni la sélection de sujets (F-301 / SF-301-02,
     * {@link SubjectSelection}) — tous les chemins qui retirent l'une retirent les autres.
     */
    public static String withoutMark(String text) {
        // F-301 / SF-301-02 : la sélection de sujets voyage aussi avec le texte ; retirée par le même chemin.
        return text == null ? null
                : SubjectSelection.strip(TeamsCardRef.strip(text.replace(CONTINUATION_MARK, "")));
    }
}
