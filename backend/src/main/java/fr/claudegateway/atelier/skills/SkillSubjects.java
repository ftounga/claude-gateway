package fr.claudegateway.atelier.skills;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Les sujets déclarés par un skill</b> (F-296 / SF-296-05, SF-296-08) — lus dans son en-tête. Forme globale :
 * <pre>
 * sujets: [rapport, appsec, mercury]
 * </pre>
 * ou en liste YAML ({@code - nom} sous la clé). Forme <b>par déclencheur</b> (SF-296-08), alignée sur {@code sortie:} :
 * <pre>
 * sujets:
 *   suivi du jour: [rapport, appsec]
 *   point hebdo:
 *     - rapport
 *     - appsec
 * </pre>
 * <p>La liste du déclencheur l'emporte sur la forme globale ; un déclencheur absent, sans forme globale, ne lance
 * aucun passage ; une invocation {@code /nom} ({@code trigger} {@code null}) n'applique que la forme globale. Un sujet
 * désigne un terminal du poste, par son nom ou par le dernier segment de son dossier. Pur, ne lève jamais.</p>
 */
public final class SkillSubjects {

    /** Plafond de sujets déclarés (chaque sujet coûte un tour). */
    public static final int MAX_SUBJECTS = 20;

    private static final Pattern TOP_KEY = Pattern.compile("^([A-Za-zÀ-ÿ_-]+)\\s*:\\s*(.*)$");
    private static final Pattern SUB_KEY = Pattern.compile("^(\\s+)([^:\\s-][^:]*?)\\s*:(?:\\s+(.*)|\\s*)$");

    private SkillSubjects() {
    }

    /** Les sujets de la forme globale (forme d'avant SF-296-08). */
    public static List<String> parse(String body) {
        return parse(body, null);
    }

    /**
     * Les sujets qui s'appliquent au tour : ceux du déclencheur {@code trigger} s'il en a, sinon la forme globale,
     * sinon aucun. {@code trigger} {@code null} (invocation {@code /nom}) : la forme globale seule.
     */
    public static List<String> parse(String body, String trigger) {
        Map<String, List<String>> lists = lists(body);
        if (trigger != null) {
            List<String> own = lists.get(SkillTriggers.key(clean(trigger)));
            if (own != null) {
                return own;
            }
        }
        return lists.getOrDefault("", new ArrayList<>());
    }

    /** Clé {@code ""} = forme globale ; sinon la clé normalisée du déclencheur. */
    private static Map<String, List<String>> lists(String body) {
        Map<String, List<String>> lists = new LinkedHashMap<>();
        if (body == null || body.isBlank()) {
            return lists;
        }
        List<String> lines = body.lines().toList();
        int i = 0;
        while (i < lines.size() && lines.get(i).isBlank()) {
            i++;
        }
        if (i >= lines.size() || !lines.get(i).strip().equals("---")) {
            return lists;
        }
        boolean inBlock = false;
        List<String> current = null;
        int currentIndent = 0;
        for (i = i + 1; i < lines.size(); i++) {
            String raw = lines.get(i);
            if (raw.strip().equals("---")) {
                break;
            }
            if (inBlock) {
                if (raw.isBlank()) {
                    continue;
                }
                if (Character.isWhitespace(raw.charAt(0))) {
                    String stripped = raw.strip();
                    int indent = raw.length() - raw.stripLeading().length();
                    if (stripped.startsWith("- ")) {
                        // Sous un déclencheur (plus indenté que lui) : sa liste ; sinon la liste globale.
                        add(current != null && indent > currentIndent ? current
                                : lists.computeIfAbsent("", k -> new ArrayList<>()), stripped.substring(2));
                        continue;
                    }
                    Matcher sub = SUB_KEY.matcher(raw);
                    if (sub.matches()) {
                        String trigger = SkillTriggers.key(clean(sub.group(2)));
                        if (trigger.isEmpty()) {
                            current = null;
                            continue;
                        }
                        List<String> own = lists.computeIfAbsent(trigger, k -> new ArrayList<>());
                        String value = sub.group(3);
                        if (value != null && !value.isBlank()) {
                            addInline(own, value);
                            current = null;
                        } else {
                            current = own;
                            currentIndent = indent;
                        }
                    }
                    continue;
                }
                inBlock = false;
                current = null;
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
                inBlock = true;
                current = null;
            } else {
                addInline(lists.computeIfAbsent("", k -> new ArrayList<>()), value);
            }
        }
        return lists;
    }

    private static void addInline(List<String> subjects, String value) {
        String v = value.strip();
        if (v.startsWith("[") && v.endsWith("]")) {
            v = v.substring(1, v.length() - 1);
        }
        for (String part : v.split("[,;|]")) {
            add(subjects, part);
        }
    }

    private static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        String v = raw.strip();
        if ((v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2)
                || (v.startsWith("'") && v.endsWith("'") && v.length() >= 2)) {
            v = v.substring(1, v.length() - 1).strip();
        }
        return v.replace("«", "").replace("»", "").strip();
    }

    private static void add(List<String> subjects, String raw) {
        if (raw == null) {
            return;
        }
        String v = clean(raw);
        if (!v.isEmpty() && v.length() <= 120 && subjects.size() < MAX_SUBJECTS
                && subjects.stream().noneMatch(v::equalsIgnoreCase)) {
            subjects.add(v);
        }
    }
}
