package fr.claudegateway.atelier.review;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * <b>La conclusion du relecteur</b> (F-313 / SF-313-01), lue et vérifiée par la passerelle : un constat dont le passage
 * n'est pas dans le message, ou dont la preuve n'est pas dans le dossier remis, est écarté et compté.
 *
 * @param readable  faux si la conclusion n'a pas la forme demandée : le bloc est alors « non relu »
 * @param findings  les constats retenus
 * @param discarded le nombre de constats écartés
 */
public record ReviewVerdict(boolean readable, List<Finding> findings, int discarded) {

    /** Du plus grave au moins grave. */
    public enum Nature { CONTREDIT, NON_SOUTENU, RESERVE_ABSENTE, RIEN }

    /** Un constat : l'affirmation du message, la preuve citée mot pour mot, et une phrase d'explication. */
    public record Finding(Nature nature, String passage, String preuve, String source, String explication) {
    }

    static final String MARKER = "===VERDICT===";
    static final int MAX_FINDINGS = 8;
    private static final int MAX_TEXT = 600;
    private static final int MIN_QUOTE = 2;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ReviewVerdict UNREADABLE = new ReviewVerdict(false, List.of(), 0);

    /** Le constat le plus grave, {@link Nature#RIEN} s'il n'y en a pas. */
    public Nature worst() {
        return findings.stream().map(Finding::nature).min(Enum::compareTo).orElse(Nature.RIEN);
    }

    public String findingsJson() {
        try {
            return MAPPER.writeValueAsString(findings);
        } catch (JsonProcessingException ex) {
            return "[]";
        }
    }

    /** Les constats rangés par {@link #findingsJson()} ; vide si le texte est illisible. */
    public static List<Finding> findingsFrom(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return List.of(MAPPER.readValue(json, Finding[].class));
        } catch (JsonProcessingException ex) {
            return List.of();
        }
    }

    /**
     * Lit la réponse du relecteur.
     *
     * @param message  le bloc relu, objet et destinataire compris
     * @param evidence le dossier de preuves, tel qu'il a été remis
     * @param rest     le reste de la réponse : il ne prouve rien, il ne peut appuyer qu'une réserve absente
     */
    public static ReviewVerdict parse(String answer, String message, String evidence, String rest) {
        int marker = answer == null ? -1 : answer.lastIndexOf(MARKER);
        if (marker < 0) {
            return UNREADABLE;
        }
        String tail = answer.substring(marker + MARKER.length());
        int from = tail.indexOf('{');
        int to = tail.lastIndexOf('}');
        if (from < 0 || to <= from) {
            return UNREADABLE;
        }
        JsonNode constats;
        try {
            constats = MAPPER.readTree(tail.substring(from, to + 1)).path("constats");
        } catch (JsonProcessingException ex) {
            return UNREADABLE;
        }
        if (!constats.isArray()) {
            return UNREADABLE;
        }
        String messageText = normalize(message);
        String evidenceText = normalize(evidence);
        String everything = evidenceText + "\n" + normalize(rest);
        List<Finding> kept = new ArrayList<>();
        int discarded = 0;
        for (JsonNode constat : constats) {
            Nature nature = natureOf(constat.path("nature").asText(""));
            String passage = constat.path("passage").asText("");
            String preuve = constat.path("preuve").asText("");
            boolean supported = nature != null && quoted(passage, messageText)
                    && quoted(preuve, nature == Nature.RESERVE_ABSENTE ? everything : evidenceText);
            if (!supported || kept.size() >= MAX_FINDINGS) {
                discarded++;
                continue;
            }
            kept.add(new Finding(nature, bound(passage), bound(preuve), bound(constat.path("source").asText("")),
                    bound(constat.path("explication").asText(""))));
        }
        return new ReviewVerdict(true, List.copyOf(kept), discarded);
    }

    private static Nature natureOf(String value) {
        return switch (value.strip().toUpperCase(Locale.ROOT)) {
            case "CONTREDIT" -> Nature.CONTREDIT;
            case "NON_SOUTENU" -> Nature.NON_SOUTENU;
            case "RESERVE_ABSENTE" -> Nature.RESERVE_ABSENTE;
            default -> null;
        };
    }

    /** Vrai si chaque morceau de la citation (séparés par « … ») figure dans le texte. */
    private static boolean quoted(String quote, String text) {
        boolean found = false;
        for (String part : quote.split("\\[?(?:…|\\.\\.\\.)]?|\\R")) {
            String wanted = normalize(part);
            if (wanted.isEmpty()) {
                continue;
            }
            if (wanted.length() < MIN_QUOTE || !text.contains(wanted)) {
                return false;
            }
            found = true;
        }
        return found;
    }

    /** Casse, espaces, apostrophes, guillemets et marques de mise en forme ne comptent pas. */
    private static String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).replace('’', '\'').replaceAll("[*_`«»“”\"]", "")
                .replaceAll("[\\s\\u00a0\\u202f]+", " ").strip();
    }

    private static String bound(String text) {
        String clean = text.strip();
        return clean.length() <= MAX_TEXT ? clean : clean.substring(0, MAX_TEXT) + "…";
    }
}
