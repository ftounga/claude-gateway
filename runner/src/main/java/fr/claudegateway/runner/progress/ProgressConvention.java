package fr.claudegateway.runner.progress;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * <b>La convention {@code CG_PROGRESS}</b> (F-293 / SF-293-02) : comment un process dit où il en est, sans dépendance.
 *
 * <p>Une ligne = un objet JSON, éventuellement préfixé de {@code CG_PROGRESS } (sur la sortie standard). Tous les
 * champs sont facultatifs : {@code name}, {@code step}, {@code done}, {@code total}, {@code unit}, {@code msg},
 * {@code state} ({@code running}/{@code done}/{@code failed}), {@code exit}, {@code pid}, {@code log}. Une ligne
 * invalide est ignorée seule ; un champ mal typé est ignoré seul.</p>
 *
 * <p>En bonus, la séquence <b>OSC 9;4</b> (ConEmu, Windows Terminal, systemd — le standard de fait des terminaux pour
 * une barre de progression) est lue sur la sortie d'une commande de fond : elle donne un pourcentage.</p>
 */
public final class ProgressConvention {

    /** Préfixe d'une ligne de progression sur la sortie standard. */
    public static final String PREFIX = "CG_PROGRESS";
    /** Variable d'environnement posée par le runner : le dossier où écrire. */
    public static final String DIR_ENV = "CG_PROGRESS_DIR";

    static final int MAX_LINE = 4_096;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** {@code ESC ] 9 ; 4 ; état ; pourcent (BEL | ESC \)}. */
    private static final Pattern OSC_PROGRESS = Pattern.compile("\u001B\\]9;4;([0-4])(?:;(\\d{1,3}))?(?:\u0007|\u001B\\\\)");

    private ProgressConvention() {
    }

    /** Une ligne de la convention, ou rien si elle n'en est pas une. */
    public static Optional<ProgressState> parseLine(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String line = raw.strip();
        if (line.startsWith(PREFIX)) {
            line = line.substring(PREFIX.length()).strip();
        }
        if (line.isEmpty() || line.length() > MAX_LINE || line.charAt(0) != '{') {
            return Optional.empty();
        }
        JsonNode node;
        try {
            node = MAPPER.readTree(line);
        } catch (Exception e) {
            return Optional.empty();
        }
        if (node == null || !node.isObject()) {
            return Optional.empty();
        }
        ProgressState state = new ProgressState(
                text(node, "name", 80),
                text(node, "step", 120),
                count(node, "done"),
                count(node, "total"),
                text(node, "unit", 16),
                text(node, "msg", 200),
                state(node),
                integer(node, "exit"),
                pid(node),
                text(node, "log", 500));
        return state.empty() ? Optional.empty() : Optional.of(state);
    }

    /** Une ligne de sortie standard : seules celles qui portent le préfixe comptent (une sortie JSON n'est pas un signal). */
    public static Optional<ProgressState> parseOutputLine(String raw) {
        if (raw == null || !raw.stripLeading().startsWith(PREFIX)) {
            return Optional.empty();
        }
        return parseLine(raw);
    }

    /**
     * Le contenu d'un fichier de progression, lignes fusionnées dans l'ordre. Une <b>dernière ligne sans saut de
     * ligne</b> est une écriture en cours : ignorée jusqu'à ce qu'elle soit complète.
     */
    public static ProgressState parseContent(String content) {
        ProgressState state = ProgressState.EMPTY;
        if (content == null || content.isEmpty()) {
            return state;
        }
        int end = content.lastIndexOf('\n');
        if (end < 0) {
            return state;
        }
        for (String line : content.substring(0, end).split("\n")) {
            Optional<ProgressState> parsed = parseLine(line);
            if (parsed.isPresent()) {
                state = state.merge(parsed.get());
            }
        }
        return state;
    }

    /** La dernière séquence OSC 9;4 d'un fragment de sortie, traduite, ou rien. */
    public static Optional<ProgressState> parseOsc(String chunk) {
        if (chunk == null || chunk.indexOf('\u001B') < 0) {
            return Optional.empty();
        }
        Matcher m = OSC_PROGRESS.matcher(chunk);
        ProgressState found = null;
        while (m.find()) {
            int st = Integer.parseInt(m.group(1));
            Double pct = m.group(2) == null ? null : Math.min(100.0, Double.parseDouble(m.group(2)));
            found = switch (st) {
                case 1, 4 -> pct == null ? null : new ProgressState(null, null, pct, 100.0, "%", null, null, null,
                        null, null);
                case 2 -> new ProgressState(null, null, pct, pct == null ? null : 100.0, pct == null ? null : "%",
                        "Erreur signalée par la barre de progression", null, null, null, null);
                default -> found;
            };
        }
        return Optional.ofNullable(found);
    }

    // ------------------------------------------------------------------ champs

    private static String text(JsonNode node, String field, int max) {
        JsonNode v = node.get(field);
        if (v == null || !(v.isTextual() || v.isNumber())) {
            return null;
        }
        String s = v.asText().replaceAll("[\\p{Cntrl}&&[^\\t]]", " ").strip();
        if (s.isEmpty()) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static Double count(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null) {
            return null;
        }
        double d;
        if (v.isNumber()) {
            d = v.asDouble();
        } else if (v.isTextual()) {
            try {
                d = Double.parseDouble(v.asText().strip());
            } catch (NumberFormatException e) {
                return null;
            }
        } else {
            return null;
        }
        return Double.isFinite(d) && d >= 0 ? d : null;
    }

    private static Integer integer(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null) {
            return null;
        }
        if (v.isIntegralNumber() && v.canConvertToInt()) {
            return v.asInt();
        }
        if (v.isTextual() && v.asText().strip().matches("-?\\d{1,9}")) {
            return Integer.valueOf(v.asText().strip());
        }
        return null;
    }

    private static Long pid(JsonNode node) {
        JsonNode v = node.get("pid");
        if (v == null) {
            return null;
        }
        long pid;
        if (v.isIntegralNumber()) {
            pid = v.asLong();
        } else if (v.isTextual() && v.asText().strip().matches("\\d{1,10}")) {
            pid = Long.parseLong(v.asText().strip());
        } else {
            return null;
        }
        return pid > 0 ? pid : null;
    }

    private static String state(JsonNode node) {
        JsonNode v = node.get("state");
        if (v == null || !v.isTextual()) {
            return null;
        }
        String s = v.asText().strip().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "running", "done", "failed" -> s;
            default -> null;
        };
    }
}
