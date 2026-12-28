package fr.claudegateway.reunion;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Le contrôle d'une réponse en réunion</b> (F-306 / SF-306-02) : chaque nombre de la réponse doit figurer dans ce que
 * le modèle a lu, et un fait doit porter une date. Aucune IA ne juge ; un écart se signale, il n'est jamais corrigé en
 * silence. Pur et déterministe.
 */
final class AnswerCheck {

    static final int MAX_REPORTED = 5;

    /** Un nombre, ses milliers compris : {@code 1 250}, {@code 1,250}, {@code 1250}. */
    private static final Pattern NUMBER =
            Pattern.compile("\\d+(?:[ \\u00A0\\u202F.,]\\d{3}(?!\\d))*");
    private static final Pattern RUN = Pattern.compile("\\d+");
    private static final Pattern DATED =
            Pattern.compile("(?iu)\\b\\d{1,2}[/.-]\\d{1,2}\\b|\\b\\d{4}-\\d{2}-\\d{2}\\b|date inconnue");

    private AnswerCheck() {
    }

    /** Vrai si la réponse dit d'emblée que l'information manque. */
    static boolean missing(String answer) {
        return answer.replaceAll("^[\\s«\"*_]+", "").toLowerCase(Locale.ROOT)
                .startsWith(ReunionPrompt.NOT_IN_BRIEF.toLowerCase(Locale.ROOT));
    }

    static boolean dated(String answer) {
        return DATED.matcher(answer).find();
    }

    /** Les nombres de la réponse absents de ce que le modèle a lu, dans l'ordre, au plus {@link #MAX_REPORTED}. */
    static List<String> unknownNumbers(String answer, String read) {
        Set<String> known = new HashSet<>();
        Matcher numbers = NUMBER.matcher(read);
        while (numbers.find()) {
            known.add(joined(numbers.group()));
        }
        Matcher runs = RUN.matcher(read);
        while (runs.find()) {
            known.add(plain(runs.group()));
        }
        Set<String> unknown = new LinkedHashSet<>();
        Matcher said = NUMBER.matcher(answer);
        while (said.find()) {
            boolean ok = known.contains(joined(said.group()))
                    || RUN.matcher(said.group()).results().allMatch(run -> known.contains(plain(run.group())));
            if (!ok) {
                unknown.add(said.group());
            }
        }
        return unknown.stream().limit(MAX_REPORTED).toList();
    }

    private static String joined(String number) {
        return plain(number.replaceAll("\\D", ""));
    }

    private static String plain(String digits) {
        String stripped = digits.replaceFirst("^0+", "");
        return stripped.isEmpty() ? "0" : stripped;
    }
}
