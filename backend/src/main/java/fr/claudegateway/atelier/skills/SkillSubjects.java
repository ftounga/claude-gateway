package fr.claudegateway.atelier.skills;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Les sujets déclarés par un skill</b> (F-296 / SF-296-05) — lus dans son en-tête :
 * <pre>
 * sujets: [reporting-securite, appsec, mercury]
 * </pre>
 * ou en liste YAML ({@code - nom} sous la clé). Un sujet désigne un terminal du poste, par son nom ou par le dernier
 * segment de son dossier. Sans clé {@code sujets:} : liste vide, le skill tourne en un seul tour comme avant. Pur, ne
 * lève jamais.
 */
public final class SkillSubjects {

    /** Plafond de sujets déclarés (chaque sujet coûte un tour). */
    public static final int MAX_SUBJECTS = 20;

    private static final Pattern TOP_KEY = Pattern.compile("^([A-Za-zÀ-ÿ_-]+)\\s*:\\s*(.*)$");

    private SkillSubjects() {
    }

    /** Les sujets déclarés par le skill de contenu {@code body}, dans l'ordre, sans doublon. */
    public static List<String> parse(String body) {
        List<String> subjects = new ArrayList<>();
        if (body == null || body.isBlank()) {
            return subjects;
        }
        List<String> lines = body.lines().toList();
        int i = 0;
        while (i < lines.size() && lines.get(i).isBlank()) {
            i++;
        }
        if (i >= lines.size() || !lines.get(i).strip().equals("---")) {
            return subjects;
        }
        boolean inList = false;
        for (i = i + 1; i < lines.size(); i++) {
            String raw = lines.get(i);
            if (raw.strip().equals("---")) {
                break;
            }
            if (inList) {
                String stripped = raw.strip();
                if (stripped.startsWith("- ") && !raw.isEmpty() && Character.isWhitespace(raw.charAt(0))) {
                    add(subjects, stripped.substring(2));
                    continue;
                }
                if (raw.isBlank()) {
                    continue;
                }
                inList = false;
            }
            Matcher top = TOP_KEY.matcher(raw);
            if (!top.matches()) {
                continue;
            }
            String key = top.group(1).toLowerCase(Locale.ROOT);
            if (!key.equals("sujets") && !key.equals("subjects")) {
                continue;
            }
            String value = top.group(2).strip();
            if (value.isEmpty()) {
                inList = true;
            } else {
                if (value.startsWith("[") && value.endsWith("]")) {
                    value = value.substring(1, value.length() - 1);
                }
                for (String part : value.split("[,;|]")) {
                    add(subjects, part);
                }
            }
        }
        return subjects;
    }

    private static void add(List<String> subjects, String raw) {
        if (raw == null) {
            return;
        }
        String v = raw.strip();
        if ((v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2)
                || (v.startsWith("'") && v.endsWith("'") && v.length() >= 2)) {
            v = v.substring(1, v.length() - 1).strip();
        }
        v = v.replace("«", "").replace("»", "").strip();
        if (!v.isEmpty() && v.length() <= 120 && subjects.size() < MAX_SUBJECTS
                && subjects.stream().noneMatch(v::equalsIgnoreCase)) {
            subjects.add(v);
        }
    }
}
