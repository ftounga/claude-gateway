package fr.claudegateway.atelier;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Les sujets choisis au lancement</b> (F-301 / SF-301-02) — fonctions pures.
 *
 * <p>Au clic d'une routine qui déclare {@code sujets:}, l'écran propose de cocher les sujets à suivre. La sélection
 * voyage <b>avec le texte</b>, entre deux marques invisibles (U+2062), comme la carte Teams (F-285) : elle traverse la
 * file des précisions et le relais vers le pod pair sans changer aucun protocole. Elle est lue puis retirée avant
 * toute persistance et tout envoi au modèle.</p>
 *
 * <p>Ce que l'agent fait d'un sujet suivi ne change pas : sa demande de passage est la même. Un sujet non suivi
 * n'est pas passé, par choix de l'utilisateur, et l'agrégation le dit.</p>
 */
public final class SubjectSelection {

    /** Marque invisible qui encadre la sélection dans le texte transporté. */
    public static final String MARK = "⁢";
    private static final String SEPARATOR = "|";
    private static final Pattern REF = Pattern.compile(MARK + "sujets=([^" + MARK + "\\n]*)" + MARK);
    /** Un nom substituable dans une commande bash sans échappement (variable {@code {sujets}}). */
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]+");

    private SubjectSelection() {
    }

    /** Le texte transporté, sélection posée en fin ; {@code null} ou liste vide : le texte tel quel. */
    public static String attach(String text, List<String> subjects) {
        if (subjects == null || subjects.isEmpty()) {
            return text;
        }
        List<String> clean = subjects.stream().filter(s -> s != null && !s.isBlank())
                .map(s -> s.replace(MARK, "").replace(SEPARATOR, "").replace("\n", " ").strip())
                .filter(s -> !s.isEmpty()).toList();
        if (clean.isEmpty()) {
            return text;
        }
        return (text == null ? "" : text) + MARK + "sujets=" + String.join(SEPARATOR, clean) + MARK;
    }

    /** La sélection portée par le texte, ou {@code null} s'il n'en porte pas (= tous les sujets). */
    public static List<String> of(String text) {
        if (text == null || !text.contains(MARK)) {
            return null;
        }
        Matcher matcher = REF.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        List<String> names = Arrays.stream(matcher.group(1).split(Pattern.quote(SEPARATOR)))
                .map(String::strip).filter(s -> !s.isEmpty()).toList();
        return names.isEmpty() ? null : names;
    }

    /** Le texte sans sélection ni marque. */
    public static String strip(String text) {
        if (text == null || !text.contains(MARK)) {
            return text;
        }
        return REF.matcher(text).replaceAll("").replace(MARK, "");
    }

    /**
     * Vrai si le sujet déclaré {@code subject} désigne ce terminal : par son nom, sinon par le dernier segment de son
     * dossier (casse ignorée) — la même règle que le lanceur des passages (F-296 / SF-296-05).
     */
    public static boolean designates(String subject, String workspaceName, String projectPath) {
        if (subject == null || subject.isBlank()) {
            return false;
        }
        String wanted = subject.strip().toLowerCase(Locale.ROOT);
        if (workspaceName != null && workspaceName.strip().toLowerCase(Locale.ROOT).equals(wanted)) {
            return true;
        }
        return wanted.equals(lastSegment(projectPath));
    }

    /**
     * Le terminal que désigne un sujet parmi {@code candidates} (terminaux du compte sur le poste) : par son nom
     * d'abord, sinon par le dernier segment de son dossier ; terminaux fusionnés ou archivés exclus (F-296 /
     * SF-296-05).
     */
    public static java.util.Optional<Workspace> resolve(List<Workspace> candidates, String subject) {
        String wanted = subject.strip().toLowerCase(Locale.ROOT);
        java.util.Optional<Workspace> byName = candidates.stream()
                .filter(w -> w.getMergedIntoId() == null && w.getArchivedAt() == null)
                .filter(w -> w.getName() != null && w.getName().strip().toLowerCase(Locale.ROOT).equals(wanted))
                .findFirst();
        if (byName.isPresent()) {
            return byName;
        }
        return candidates.stream()
                .filter(w -> w.getMergedIntoId() == null && w.getArchivedAt() == null)
                .filter(w -> wanted.equals(lastSegment(w.getProjectPath())))
                .findFirst();
    }

    static String lastSegment(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        String p = path.strip().replace('\\', '/');
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p.substring(p.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * Répartition des sujets déclarés.
     *
     * @param followed les sujets suivis, dans l'ordre de la déclaration (sujet de lancement compris)
     * @param skipped  les sujets non suivis par choix de l'utilisateur ; vide = tous suivis
     * @param ignored  vrai si une sélection était portée mais ne désignait aucun sujet déclaré (tous suivis)
     */
    public record Choice(List<String> followed, List<String> skipped, boolean ignored) {

        public boolean partial() {
            return !skipped.isEmpty();
        }
    }

    /**
     * Répartit {@code declared} selon {@code chosen}. {@code chosen} {@code null} ou vide : tous suivis. Le sujet de
     * lancement ({@code launch} vrai) est toujours suivi. Une sélection qui ne désigne aucun sujet déclaré est ignorée.
     */
    public static Choice apply(List<String> declared, List<String> chosen,
            java.util.function.Predicate<String> launch) {
        List<String> all = declared == null ? List.of() : List.copyOf(declared);
        if (chosen == null || chosen.isEmpty()) {
            return new Choice(all, List.of(), false);
        }
        List<String> followed = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        boolean anyChosen = false;
        for (String subject : all) {
            boolean picked = chosen.stream().anyMatch(c -> c.strip().equalsIgnoreCase(subject.strip()));
            anyChosen |= picked;
            if (picked || (launch != null && launch.test(subject))) {
                followed.add(subject);
            } else {
                skipped.add(subject);
            }
        }
        if (!anyChosen) {
            return new Choice(all, List.of(), true);
        }
        return new Choice(List.copyOf(followed), List.copyOf(skipped), false);
    }

    /** Le paragraphe joint à la note d'agrégation quand des sujets n'ont pas été suivis ; vide sinon. */
    public static String aggregationNote(Choice choice) {
        if (choice == null || !choice.partial()) {
            return "";
        }
        int total = choice.followed().size() + choice.skipped().size();
        String followed = String.join(", ", choice.followed());
        String skipped = String.join(", ", choice.skipped());
        return "--- Choix de l'utilisateur au lancement : suivi sur " + choice.followed().size() + " sujets sur " + total
                + " (" + followed + "). Non suivis aujourd'hui, sans passage et par son choix : " + skipped
                + ". Dis-le dans ta réponse, en une ligne : « suivi sur " + choice.followed().size() + " sujets sur "
                + total + " : " + followed + " ; non suivis aujourd'hui : " + skipped + " ». Ne les relis pas et ne "
                + "les compte pas comme manqués. ---";
    }

    /** La ligne de trace du choix ; {@code null} si tous les sujets sont suivis. */
    public static String label(Choice choice) {
        if (choice == null || !choice.partial()) {
            return null;
        }
        return "sujets choisis : " + choice.followed().size() + " sur "
                + (choice.followed().size() + choice.skipped().size()) + " · non suivis : "
                + String.join(", ", choice.skipped());
    }

    /**
     * La valeur de {@code {sujets}} dans la commande de contrôle : les sujets suivis séparés par des virgules. Un nom
     * qui ne serait pas sûr dans une commande bash (autre chose que lettres, chiffres, {@code . _ -}) est omis.
     */
    public static String commandValue(List<String> followed) {
        if (followed == null) {
            return "";
        }
        return String.join(",", followed.stream().map(String::strip)
                .filter(s -> SAFE_NAME.matcher(s).matches()).toList());
    }

    /** Les noms omis par {@link #commandValue} (pour le journal). */
    public static List<String> unsafeNames(List<String> followed) {
        if (followed == null) {
            return List.of();
        }
        return followed.stream().map(String::strip).filter(s -> !SAFE_NAME.matcher(s).matches()).toList();
    }
}
