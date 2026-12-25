package fr.claudegateway.atelier.factcheck;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import fr.claudegateway.atelier.sends.SentDetector;

/**
 * <b>Les conversations Teams déjà lues, retrouvées dans un texte</b> (F-312) : le bloc que
 * {@link fr.claudegateway.teamsuia.TeamsUiaBlockFormatter} pose dans le message d'un sujet, ou que l'outil
 * {@code teams_conversation_ouverte} rend à l'agent. Pur, tolérant : ce qui n'est pas reconnu est ignoré.
 */
public final class TeamsExcerpts {

    /** Début d'un bloc ; sert aussi à trouver les messages qui en portent un. */
    public static final String MARK = "Conversation Teams « ";

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final Pattern HEADER = Pattern.compile("(?m)^Conversation Teams « (.+?) » — \\d+ ");
    private static final Pattern LINE = Pattern.compile(
            "(?m)^— (.+?)(?:, (\\d{2})/(\\d{2}) (\\d{2}):(\\d{2}))? :$");
    private static final Pattern PARENTHESES = Pattern.compile("\\([^)]*\\)");
    private static final Pattern SEPARATORS = Pattern.compile("[,;/&]|\\s(?:et|and)\\s");

    private static final String PERSON = "[\\p{L}'’.-]+(?: [\\p{L}'’.-]+){1,3}";
    private static final Pattern PEOPLE_TITLE = Pattern.compile(PERSON + "(?:\\s*, " + PERSON + ")*");

    private TeamsExcerpts() {
    }

    /** Un message lu : auteur, « Moi » ou non, instant ({@code null} si Teams ne le donnait pas), texte. */
    public record Line(String author, boolean mine, Instant at, String text) {
    }

    /**
     * Une conversation lue.
     *
     * @param title    son titre Teams
     * @param readAt   quand elle a été lue
     * @param terminal le terminal qui l'a reçue, {@code null} pour le terminal courant
     */
    public record Conversation(String title, Instant readAt, String terminal, List<Line> lines) {
    }

    public static List<Conversation> parse(String text, Instant readAt, String terminal) {
        List<Conversation> out = new ArrayList<>();
        if (text == null || !text.contains(MARK)) {
            return out;
        }
        Matcher header = HEADER.matcher(text);
        List<int[]> starts = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        while (header.find()) {
            starts.add(new int[] {header.start(), header.end()});
            titles.add(header.group(1).strip());
        }
        for (int i = 0; i < starts.size(); i++) {
            int end = i + 1 < starts.size() ? starts.get(i + 1)[0] : text.length();
            out.add(new Conversation(titles.get(i), readAt, terminal,
                    lines(text.substring(starts.get(i)[1], end), readAt)));
        }
        return out;
    }

    private static List<Line> lines(String block, Instant readAt) {
        List<Line> out = new ArrayList<>();
        Matcher m = LINE.matcher(block);
        String author = null;
        Instant at = null;
        int from = 0;
        while (m.find()) {
            if (author != null) {
                out.add(line(author, at, block.substring(from, m.start())));
            }
            author = m.group(1).strip();
            at = m.group(2) == null ? null : instant(m, readAt);
            from = m.end();
        }
        if (author != null) {
            out.add(line(author, at, block.substring(from)));
        }
        return out;
    }

    private static Line line(String author, Instant at, String text) {
        return new Line(author, "Moi".equals(author), at, text.strip());
    }

    /** Teams ne donne pas l'année dans le bloc : la dernière date possible avant la lecture. */
    private static Instant instant(Matcher m, Instant readAt) {
        try {
            int year = LocalDate.ofInstant(readAt, PARIS).getYear();
            Instant at = at(year, m);
            return at.isAfter(readAt.plusSeconds(86_400)) ? at(year - 1, m) : at;
        } catch (DateTimeException ex) {
            return null;
        }
    }

    private static Instant at(int year, Matcher m) {
        return LocalDate.of(year, Integer.parseInt(m.group(3)), Integer.parseInt(m.group(2)))
                .atTime(Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5))).atZone(PARIS).toInstant();
    }

    // ------------------------------------------------------------------ personnes

    /** Les personnes d'un « À : » ou d'un titre de conversation, chacune en mots normalisés ; vide si aucune. */
    static List<Set<String>> people(String names) {
        List<Set<String>> out = new ArrayList<>();
        if (names == null) {
            return out;
        }
        for (String part : SEPARATORS.split(PARENTHESES.matcher(names).replaceAll(" "))) {
            Set<String> words = new HashSet<>();
            for (String word : SentDetector.normalize(part).split(" ")) {
                if (word.length() >= 2) {
                    words.add(word);
                }
            }
            if (!words.isEmpty()) {
                out.add(words);
            }
        }
        return out;
    }

    /** « Paul » et « DURAND Paul » : l'un contient l'autre. Deux noms complets différents ne se confondent pas. */
    static boolean samePerson(Set<String> a, Set<String> b) {
        return a.containsAll(b) || b.containsAll(a);
    }

    /** Vrai si les deux listes ont au moins une personne en commun. */
    static boolean overlap(String a, String b) {
        List<Set<String>> right = people(b);
        return people(a).stream().anyMatch(x -> right.stream().anyMatch(y -> samePerson(x, y)));
    }

    /** Vrai si le titre nomme exactement ces destinataires : une conversation directe, pas un groupe plus large. */
    static boolean isDirectWith(String title, String recipient) {
        List<Set<String>> to = people(recipient);
        List<Set<String>> in = people(title);
        return !to.isEmpty() && to.size() == in.size()
                && to.stream().allMatch(x -> in.stream().anyMatch(y -> samePerson(x, y)));
    }

    /**
     * Le titre s'il nomme des personnes (« DURAND Paul, MARTIN Zoé »), {@code null} s'il nomme un sujet ou un canal :
     * on ne sait alors pas à qui le message est allé.
     */
    static String namedPeople(String title) {
        return title != null && PEOPLE_TITLE.matcher(PARENTHESES.matcher(title).replaceAll("").strip()).matches()
                ? title : null;
    }

    /** Vrai si l'auteur d'un message est l'un de ces destinataires. */
    static boolean isFrom(String author, String recipient) {
        return overlap(author, recipient);
    }
}
