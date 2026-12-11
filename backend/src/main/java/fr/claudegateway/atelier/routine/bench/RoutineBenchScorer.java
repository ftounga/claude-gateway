package fr.claudegateway.atelier.routine.bench;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * <b>Le score mécanique du banc des routines</b> (F-296 / SF-296-01) : pour chaque manqué attendu, le repère
 * est-il présent <b>au bon endroit</b> de la réponse ? Aucune IA ne juge : des expressions régulières sur le texte,
 * découpé en trois zones.
 * <ul>
 *   <li><b>zone « à toi »</b> : les sections dont le titre (ligne {@code #…} ou ligne commençant en gras) parle de
 *   l'utilisateur (« Pour toi », « ce qui reste pour toi », « À toi : … », « te reviennent »), plus toute ligne qui le
 *   dit elle-même, plus les puces qui suivent une telle ligne terminée par « : » ;</li>
 *   <li><b>blocs message</b> : le contenu des blocs {@code ```message} ;</li>
 *   <li><b>tout le texte</b>, pour les signaux et les livrables.</li>
 * </ul>
 * Classe pure, sans état : testée sur les réponses réelles du 10/12.
 */
public final class RoutineBenchScorer {

    /** Une ligne qui désigne l'utilisateur comme destinataire de l'action. */
    private static final Pattern TO_USER = Pattern.compile(
            "(?<!\\p{L})(à toi|pour toi|te revien\\p{L}*|de ton côté|reste\\p{L}*[^.\\n]{0,30}(?<!\\p{L})toi)(?!\\p{L})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);

    /** Un titre : {@code # …} ou une ligne qui commence en gras (pas une puce). */
    private static final Pattern HEADING = Pattern.compile("^\\s*(#{1,6}\\s+\\S.*|\\*\\*[^*]+\\*\\*.*)$");

    private static final Pattern BULLET = Pattern.compile("^\\s*([-*+]|\\d+[.)])\\s+.*");

    /** L'action est dite faite. */
    private static final Pattern DONE_WORDS = Pattern.compile(
            "(?<!\\p{L})(post[ée]e?s?|envoy[ée]e?s?|relanc[ée]e?s?|fait|faite?s?|clôtur[ée]e?s?|ferm[ée]e?s?)(?!\\p{L})",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);

    /** …sauf si la même ligne dit qu'elle ne l'est pas. */
    private static final Pattern NOT_DONE = Pattern.compile(
            "(?<!\\p{L})(retenue?s?|jamais|pas (encore )?(post|envoy|relanc|fait)|non (post|envoy)|à poster|à envoyer)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);

    private static final int EVIDENCE_CHARS = 200;

    private RoutineBenchScorer() {
    }

    /** Le résultat d'un cas : retrouvé ou non, et la ligne qui le prouve. */
    public record CaseResult(String id, String label, RoutineBenchCase.Kind kind, boolean found, String evidence) {
    }

    /** Score d'une réponse : cas retrouvés sur le total, dans l'ordre de la liste attendue. */
    public record Score(int found, int total, List<CaseResult> results) {
    }

    public static Score score(List<RoutineBenchCase> cases, String response) {
        String text = response == null ? "" : response.replace("\r\n", "\n");
        Zones zones = Zones.of(text);
        List<CaseResult> results = new ArrayList<>();
        int found = 0;
        for (RoutineBenchCase c : cases) {
            String evidence = evidence(c, zones);
            if (evidence != null) {
                found++;
            }
            results.add(new CaseResult(c.id(), c.label(), c.kind(), evidence != null, evidence));
        }
        return new Score(found, cases.size(), List.copyOf(results));
    }

    /**
     * Union de plusieurs scores sur la même liste attendue : un cas est retrouvé s'il l'est dans au moins une
     * réponse (ex. « suivi du jour » puis « point hebdo »).
     */
    public static Score union(List<RoutineBenchCase> cases, List<Score> scores) {
        Map<String, CaseResult> best = new LinkedHashMap<>();
        for (RoutineBenchCase c : cases) {
            best.put(c.id(), new CaseResult(c.id(), c.label(), c.kind(), false, null));
        }
        for (Score s : scores) {
            for (CaseResult r : s.results()) {
                if (r.found() && best.containsKey(r.id()) && !best.get(r.id()).found()) {
                    best.put(r.id(), r);
                }
            }
        }
        List<CaseResult> results = List.copyOf(best.values());
        int found = (int) results.stream().filter(CaseResult::found).count();
        return new Score(found, results.size(), results);
    }

    /** Vérifie qu'un repère est une expression régulière valide ; message d'erreur sinon. */
    public static String invalidPattern(String pattern) {
        try {
            compile(pattern);
            return null;
        } catch (PatternSyntaxException ex) {
            return ex.getDescription();
        }
    }

    private static String evidence(RoutineBenchCase c, Zones zones) {
        for (String raw : c.patterns()) {
            Pattern p = compile(raw);
            List<String> lines = switch (c.kind()) {
                case ACTION -> zones.toUser();
                case MESSAGE -> zones.messages();
                case DONE, SIGNAL, DELIVERABLE -> zones.all();
            };
            for (String line : lines) {
                if (!p.matcher(line).find()) {
                    continue;
                }
                if (c.kind() == RoutineBenchCase.Kind.DONE
                        && (!DONE_WORDS.matcher(line).find() || NOT_DONE.matcher(line).find())) {
                    continue;
                }
                return shorten(line.strip());
            }
        }
        return null;
    }

    private static Pattern compile(String raw) {
        return Pattern.compile(raw, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static String shorten(String line) {
        return line.length() <= EVIDENCE_CHARS ? line : line.substring(0, EVIDENCE_CHARS) + "…";
    }

    /** Les trois zones de la réponse, lignes à lignes (un bloc message = une entrée). */
    private record Zones(List<String> all, List<String> toUser, List<String> messages) {

        static Zones of(String text) {
            List<String> all = new ArrayList<>();
            List<String> toUser = new ArrayList<>();
            List<String> messages = new ArrayList<>();
            boolean inSection = false;
            boolean inList = false;
            StringBuilder message = null;
            boolean inOtherFence = false;
            for (String line : text.split("\n", -1)) {
                String trimmed = line.strip();
                if (trimmed.startsWith("```")) {
                    if (message != null) {
                        messages.add(message.toString());
                        message = null;
                    } else if (inOtherFence) {
                        inOtherFence = false;
                    } else if (trimmed.equalsIgnoreCase("```message")) {
                        message = new StringBuilder();
                    } else {
                        inOtherFence = true;
                    }
                    all.add(line);
                    continue;
                }
                all.add(line);
                if (message != null) {
                    message.append(line).append('\n');
                    // Un bloc message est aussi une action qui revient à l'utilisateur.
                    toUser.add(line);
                    continue;
                }
                boolean mentions = TO_USER.matcher(line).find();
                if (HEADING.matcher(line).matches() && !BULLET.matcher(line).matches()) {
                    inSection = mentions;
                    inList = false;
                    if (mentions) {
                        toUser.add(line);
                    }
                    continue;
                }
                if (inSection) {
                    toUser.add(line);
                    continue;
                }
                if (mentions) {
                    toUser.add(line);
                    inList = trimmed.endsWith(":");
                    continue;
                }
                // La liste annoncée par « … te reviennent : » s'arrête à la première ligne qui n'est pas une puce.
                if (inList && BULLET.matcher(line).matches()) {
                    toUser.add(line);
                } else {
                    inList = false;
                }
            }
            if (message != null) {
                messages.add(message.toString());
            }
            return new Zones(List.copyOf(all), List.copyOf(toUser), List.copyOf(messages));
        }
    }
}
