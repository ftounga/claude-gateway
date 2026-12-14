package fr.claudegateway.atelier.skills;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Le contrat de sortie déclaré par un skill</b> (F-296 / SF-296-06, SF-296-07) — lu dans son en-tête. Forme
 * globale, qui s'applique à toute invocation du skill :
 * <pre>
 * sortie:
 *   controle: python3 ~/dev/rapport/controle.py
 *   actions: ~/dev/rapport/livrables/{date}/actions.md
 *   pages: [Vue d'ensemble, Dossier]
 * </pre>
 * Forme <b>par déclencheur</b> (SF-296-07), pour un skill à plusieurs modes :
 * <pre>
 * sortie:
 *   suivi du jour: {controle: python3 c.py, actions: ~/a/{date}/actions.md, pages: [Vue d'ensemble]}
 *   point hebdo:
 *     controle: python3 c.py
 *     pages: [Vue d'ensemble, Dossier]
 * </pre>
 * <ul>
 *   <li>{@code controle} : une commande lancée sur le poste en fin de tour ; code de sortie 0 exigé ;</li>
 *   <li>{@code actions} : un fichier, une action par ligne, catégorie en tête ou par titre de section ;</li>
 *   <li>{@code pages} : les pages à publier pendant le tour (titres).</li>
 * </ul>
 * <p>Le contrat d'un déclencheur l'emporte sur la forme globale. Un tour lancé par un déclencheur sans contrat, et
 * sans forme globale, n'a pas de contrat ; une invocation {@code /nom} n'a que la forme globale. {@code {date}} est
 * remplacé par la date du jour ({@code AAAA-MM-JJ}). Pur, ne lève jamais.</p>
 */
public record SkillOutputContract(String control, String actionsFile, List<String> pages) {

    /** Longueur maximale d'une commande de contrôle ou d'un chemin. */
    public static final int MAX_VALUE_CHARS = 500;
    /** Plafond de pages déclarées. */
    public static final int MAX_PAGES = 10;

    private static final Pattern SUB_KEY = Pattern.compile("^(\\s+)([^:\\s][^:]*?)\\s*:(?:\\s+(.*)|\\s*)$");
    private static final Pattern TOP_KEY = Pattern.compile("^([A-Za-zÀ-ÿ_-]+)\\s*:.*$");

    public SkillOutputContract {
        pages = pages == null ? List.of() : List.copyOf(pages);
    }

    /** Vrai si le contrat déclare au moins une vérification. */
    public boolean declared() {
        return control != null || actionsFile != null || !pages.isEmpty();
    }

    /**
     * Le même contrat, {@code {sujets}} remplacé dans la commande de contrôle par {@code subjects} (F-301 /
     * SF-301-02) : les sujets suivis par ce lancement, séparés par des virgules, pour que le contrôle ne réclame
     * qu'eux. Valeur déjà rendue sûre par l'appelant ({@code SubjectSelection.commandValue}).
     */
    public SkillOutputContract withSubjects(String subjects) {
        if (control == null || !control.contains("{sujets}")) {
            return this;
        }
        return new SkillOutputContract(control.replace("{sujets}", subjects == null ? "" : subjects), actionsFile,
                pages);
    }

    /** Le chemin du fichier d'actions pour {@code day}. */
    public String actionsFileFor(LocalDate day) {
        return actionsFile == null ? null : actionsFile.replace("{date}", day.toString());
    }

    /** Le contrat global du skill de contenu {@code body}, ou vide. */
    public static Optional<SkillOutputContract> parse(String body) {
        return parse(body, null);
    }

    /**
     * Le contrat qui s'applique au tour : celui du déclencheur {@code trigger} s'il est déclaré, sinon la forme
     * globale, sinon vide. {@code trigger} {@code null} (invocation {@code /nom}) : la forme globale seule.
     */
    public static Optional<SkillOutputContract> parse(String body, String trigger) {
        Map<String, Builder> blocks = blocks(body);
        Builder chosen = null;
        if (trigger != null) {
            chosen = blocks.get(SkillTriggers.key(trigger));
        }
        if (chosen == null) {
            chosen = blocks.get("");
        }
        if (chosen == null) {
            return Optional.empty();
        }
        SkillOutputContract contract = chosen.build();
        return contract.declared() ? Optional.of(contract) : Optional.empty();
    }

    /** Les déclencheurs qui ont un contrat propre (clés normalisées). */
    public static List<String> triggers(String body) {
        return blocks(body).keySet().stream().filter(k -> !k.isEmpty()).toList();
    }

    /** Clé {@code ""} = forme globale ; sinon la clé normalisée du déclencheur. */
    private static Map<String, Builder> blocks(String body) {
        Map<String, Builder> blocks = new LinkedHashMap<>();
        if (body == null || body.isBlank()) {
            return blocks;
        }
        List<String> lines = body.lines().toList();
        int i = 0;
        while (i < lines.size() && lines.get(i).isBlank()) {
            i++;
        }
        if (i >= lines.size() || !lines.get(i).strip().equals("---")) {
            return blocks;
        }
        boolean inSortie = false;
        int baseIndent = -1;
        Builder nested = null;
        int nestedIndent = -1;
        String listKey = null;
        Builder listOwner = null;
        for (i = i + 1; i < lines.size(); i++) {
            String raw = lines.get(i);
            if (raw.strip().equals("---")) {
                break;
            }
            if (!inSortie) {
                Matcher top = TOP_KEY.matcher(raw);
                inSortie = top.matches() && top.group(1).toLowerCase(Locale.ROOT).equals("sortie");
                continue;
            }
            if (raw.isBlank()) {
                continue;
            }
            if (!Character.isWhitespace(raw.charAt(0))) {
                // Fin du bloc `sortie:` : une clé de premier niveau.
                break;
            }
            int indent = indentOf(raw);
            String stripped = raw.strip();
            if (stripped.startsWith("- ") && "pages".equals(listKey) && listOwner != null) {
                listOwner.addPage(stripped.substring(2));
                continue;
            }
            Matcher sub = SUB_KEY.matcher(raw);
            if (!sub.matches()) {
                break;
            }
            listKey = null;
            String name = sub.group(2).strip();
            String value = sub.group(3) == null ? null : sub.group(3).strip();
            if (value != null && value.isEmpty()) {
                value = null;
            }
            if (baseIndent < 0) {
                baseIndent = indent;
            }
            if (nested != null && indent > nestedIndent) {
                // Sous-clé d'un déclencheur déclaré en bloc.
                if (nested.set(name, value)) {
                    listKey = "pages";
                    listOwner = nested;
                }
                continue;
            }
            nested = null;
            if (isField(name)) {
                Builder global = blocks.computeIfAbsent("", k -> new Builder());
                if (global.set(name, value)) {
                    listKey = "pages";
                    listOwner = global;
                }
                continue;
            }
            String trigger = SkillTriggers.key(clean(name));
            if (trigger.isEmpty()) {
                continue;
            }
            Builder own = blocks.computeIfAbsent(trigger, k -> new Builder());
            if (value == null) {
                nested = own;
                nestedIndent = indent;
            } else {
                own.inline(value);
            }
        }
        return blocks;
    }

    private static boolean isField(String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "controle", "contrôle", "control", "actions", "pages" -> true;
            default -> false;
        };
    }

    private static int indentOf(String raw) {
        int n = 0;
        while (n < raw.length() && Character.isWhitespace(raw.charAt(n))) {
            n++;
        }
        return n;
    }

    /** Un contrat en cours de lecture. */
    private static final class Builder {
        private String control;
        private String actions;
        private final List<String> pages = new ArrayList<>();

        /** Pose un champ ; vrai si c'est {@code pages} sans valeur (une liste suit). */
        boolean set(String name, String value) {
            String v = clean(value);
            switch (name.toLowerCase(Locale.ROOT)) {
                case "controle", "contrôle", "control" -> control = bounded(v);
                case "actions" -> actions = bounded(v);
                case "pages" -> {
                    if (v == null) {
                        return true;
                    }
                    splitInline(v).forEach(this::addPage);
                }
                default -> {
                    // clé inconnue : ignorée
                }
            }
            return false;
        }

        /** Lit {@code {controle: …, actions: …, pages: [a, b]}}. */
        void inline(String value) {
            String v = value.strip();
            if (v.startsWith("{") && v.endsWith("}")) {
                v = v.substring(1, v.length() - 1);
            }
            for (String part : splitTopLevel(v)) {
                int colon = part.indexOf(':');
                if (colon > 0) {
                    set(part.substring(0, colon).strip(), part.substring(colon + 1).strip());
                }
            }
        }

        void addPage(String raw) {
            String page = clean(raw);
            if (page != null && pages.size() < MAX_PAGES && !pages.contains(page)) {
                pages.add(page);
            }
        }

        SkillOutputContract build() {
            return new SkillOutputContract(control, actions, pages);
        }
    }

    /** Coupe sur les virgules de premier niveau (hors {@code [...]} et {@code {...}}). */
    private static List<String> splitTopLevel(String v) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        for (char c : v.toCharArray()) {
            if (c == '[' || c == '{') {
                depth++;
            } else if ((c == ']' || c == '}') && depth > 0) {
                depth--;
            } else if (c == ',' && depth == 0) {
                parts.add(cur.toString());
                cur.setLength(0);
                continue;
            }
            cur.append(c);
        }
        if (!cur.isEmpty()) {
            parts.add(cur.toString());
        }
        return parts;
    }

    private static List<String> splitInline(String value) {
        String v = value.strip();
        if (v.startsWith("[") && v.endsWith("]")) {
            v = v.substring(1, v.length() - 1);
        }
        return List.of(v.split("[,;|]"));
    }

    private static String clean(String raw) {
        if (raw == null) {
            return null;
        }
        String v = raw.strip();
        if ((v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2)
                || (v.startsWith("'") && v.endsWith("'") && v.length() >= 2)) {
            v = v.substring(1, v.length() - 1).strip();
        }
        v = v.replace("«", "").replace("»", "").strip();
        return v.isEmpty() ? null : v;
    }

    private static String bounded(String value) {
        return value == null || value.length() > MAX_VALUE_CHARS ? null : value;
    }
}
