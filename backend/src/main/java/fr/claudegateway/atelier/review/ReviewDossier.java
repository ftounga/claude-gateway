package fr.claudegateway.atelier.review;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Le dossier de preuves d'un message</b> (F-313 / SF-313-01) : parmi les sorties d'outils et les paroles de
 * l'utilisateur, celles qui parlent des mêmes choses que le message, rendues dans l'ordre du temps.
 *
 * <p>Une pièce est retenue par les mots qu'elle partage avec le message, un mot rare pesant plus qu'un mot présent
 * partout. Une pièce courte est donnée entière, une longue par extraits ; <b>toute coupure est écrite</b>, sans quoi
 * le relecteur prendrait une omission pour une absence. Pur et déterministe.</p>
 */
public final class ReviewDossier {

    /** Une pièce jusqu'à cette taille est donnée entière : un compte ne se vérifie que sur la liste complète. */
    static final int FULL_PIECE_CHARS = 6_000;
    /** Taille maximale des extraits d'une pièce plus longue. */
    static final int EXCERPT_CHARS = 6_000;
    static final int COMMAND_CHARS = 800;
    static final int LINE_CHARS = 600;
    static final int HEAD_LINES = 6;
    static final int TAIL_LINES = 3;
    static final int AROUND = 2;
    static final String CUT = "[… lignes non montrées …]";

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(PARIS);

    private static final Pattern URL = Pattern.compile("https?://\\S+");
    /** Ticket, adresse, identifiant composé, nombre, mot d'au moins cinq lettres. */
    private static final Pattern TERM = Pattern.compile("[A-Za-z][A-Za-z0-9]+-\\d+|\\d{1,3}(?:\\.\\d{1,3}){2,3}"
            + "|[\\p{L}\\d]+(?:[-_./][\\p{L}\\d]+)+|\\d+|\\p{L}{5,}");
    private static final Set<String> COMMON = Set.of("bonjour", "merci", "cordialement", "salut", "cette", "faire",
            "avant", "après", "aussi", "entre", "encore", "toujours", "votre", "notre", "leurs", "elles", "comme",
            "point", "message", "besoin", "peux-tu", "pouvez-vous", "est-ce", "depuis", "actuellement", "maintenant",
            "quand", "alors", "tous", "toutes", "chaque", "quelques", "plusieurs", "autre", "autres", "possible");

    private ReviewDossier() {
    }

    /**
     * Une preuve candidate.
     *
     * @param source      « bash », « parole de l'utilisateur »…
     * @param command     ce qui a été demandé à l'outil, ou {@code null}
     * @param currentTurn vrai si la pièce vient de l'échange qui a produit le message
     */
    public record Piece(String source, Instant at, String command, String output, boolean error,
            boolean currentTurn) {
    }

    /**
     * Le dossier remis au relecteur.
     *
     * @param text   les pièces retenues, dans l'ordre du temps ; vide si aucune
     * @param pieces nombre de pièces retenues
     * @param cut    vrai si une pièce utile a été coupée ou laissée de côté
     */
    public record Dossier(String text, int pieces, boolean cut) {
    }

    private record Rendered(Piece piece, String text, boolean cut) {
    }

    /** Les pièces utiles au message, dans la limite de {@code maxChars}. */
    public static Dossier of(String message, List<Piece> candidates, int maxChars) {
        Set<String> terms = terms(message);
        List<Set<String>> hits = new ArrayList<>();
        Map<String, Integer> spread = new HashMap<>();
        for (Piece piece : candidates) {
            Set<String> found = terms(nullToEmpty(piece.command()) + "\n" + nullToEmpty(piece.output()));
            found.retainAll(terms);
            hits.add(found);
            found.forEach(term -> spread.merge(term, 1, Integer::sum));
        }
        record Scored(int index, double score) {
        }
        List<Scored> scored = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            double score = candidates.get(i).currentTurn() ? 0.5 : 0;
            for (String term : hits.get(i)) {
                score += (isPrecise(term) ? 2.0 : 1.0) / spread.get(term);
            }
            if (score > 0) {
                scored.add(new Scored(i, score));
            }
        }
        // À score égal, la plus récente d'abord : c'est elle qui fait foi.
        scored.sort(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparing(Comparator.comparingInt(Scored::index).reversed()));
        Map<Integer, Rendered> kept = new java.util.TreeMap<>();
        int total = 0;
        boolean cut = false;
        for (Scored candidate : scored) {
            Rendered rendered = render(candidates.get(candidate.index()), hits.get(candidate.index()));
            if (total + rendered.text().length() > maxChars) {
                cut = true;
                continue;
            }
            total += rendered.text().length();
            cut |= rendered.cut();
            kept.put(candidate.index(), rendered);
        }
        StringBuilder text = new StringBuilder();
        int number = 0;
        for (Rendered rendered : kept.values()) {
            text.append("[P").append(++number).append("] ").append(rendered.text()).append('\n');
        }
        return new Dossier(text.toString(), kept.size(), cut);
    }

    private static Rendered render(Piece piece, Set<String> hits) {
        StringBuilder text = new StringBuilder(piece.source());
        if (piece.at() != null) {
            text.append(" — ").append(STAMP.format(piece.at()));
        }
        text.append(piece.currentTurn() ? " (échange en cours)" : "").append(piece.error() ? " — EN ERREUR" : "")
                .append('\n');
        boolean cut = false;
        String command = nullToEmpty(piece.command()).strip();
        if (!command.isEmpty()) {
            cut = command.length() > COMMAND_CHARS;
            text.append("demande : ").append(cut ? command.substring(0, COMMAND_CHARS) + " " + CUT : command)
                    .append('\n');
        }
        String output = nullToEmpty(piece.output()).strip();
        if (output.length() > FULL_PIECE_CHARS) {
            cut = true;
            output = excerpt(output, hits);
        }
        text.append(output).append('\n');
        return new Rendered(piece, text.toString(), cut);
    }

    /** Les premières et dernières lignes, et celles qui parlent du message, chacune avec ses voisines. */
    private static String excerpt(String output, Set<String> hits) {
        String[] lines = output.split("\n", -1);
        TreeSet<Integer> keep = new TreeSet<>();
        for (int i = 0; i < Math.min(HEAD_LINES, lines.length); i++) {
            keep.add(i);
        }
        for (int i = Math.max(0, lines.length - TAIL_LINES); i < lines.length; i++) {
            keep.add(i);
        }
        for (int i = 0; i < lines.length; i++) {
            Set<String> found = terms(lines[i]);
            found.retainAll(hits);
            if (!found.isEmpty()) {
                for (int j = Math.max(0, i - AROUND); j <= Math.min(lines.length - 1, i + AROUND); j++) {
                    keep.add(j);
                }
            }
        }
        StringBuilder text = new StringBuilder();
        int previous = -1;
        for (int i : keep) {
            if (i > previous + 1) {
                text.append(CUT).append('\n');
            }
            String line = lines[i].length() > LINE_CHARS ? around(lines[i], hits) : lines[i];
            if (text.length() + line.length() > EXCERPT_CHARS) {
                return text.append(CUT).toString();
            }
            text.append(line).append('\n');
            previous = i;
        }
        return text.toString();
    }

    /** Une ligne très longue (JSON d'un seul tenant) : les fenêtres autour des mots du message. */
    private static String around(String line, Set<String> hits) {
        int span = 150;
        List<int[]> windows = new ArrayList<>();
        windows.add(new int[] {0, Math.min(line.length(), span)});
        Matcher matcher = TERM.matcher(line);
        while (matcher.find()) {
            if (!hits.contains(matcher.group().toLowerCase(Locale.ROOT))) {
                continue;
            }
            int from = Math.max(0, matcher.start() - span);
            int to = Math.min(line.length(), matcher.end() + span);
            int[] last = windows.get(windows.size() - 1);
            if (from <= last[1]) {
                last[1] = Math.max(last[1], to);
            } else {
                windows.add(new int[] {from, to});
            }
        }
        StringBuilder text = new StringBuilder();
        for (int[] window : windows) {
            if (text.length() + window[1] - window[0] > EXCERPT_CHARS / 2) {
                break;
            }
            text.append(text.isEmpty() ? "" : " " + CUT + " ").append(line, window[0], window[1]);
        }
        return text.append(' ').append(CUT).toString();
    }

    /** Les mots porteurs d'un texte, en minuscules. */
    static Set<String> terms(String text) {
        Set<String> terms = new LinkedHashSet<>();
        Matcher matcher = TERM.matcher(URL.matcher(nullToEmpty(text)).replaceAll(" "));
        while (matcher.find()) {
            String term = matcher.group().toLowerCase(Locale.ROOT);
            if (!COMMON.contains(term)) {
                terms.add(term);
            }
        }
        return terms;
    }

    /** Un nombre de deux chiffres et plus, un ticket, une adresse : plus parlant qu'un mot. */
    private static boolean isPrecise(String term) {
        return term.length() > 1 && term.chars().anyMatch(Character::isDigit);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
