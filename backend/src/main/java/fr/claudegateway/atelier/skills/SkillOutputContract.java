package fr.claudegateway.atelier.skills;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Le contrat de sortie déclaré par un skill</b> (F-296 / SF-296-06) — lu dans son en-tête :
 * <pre>
 * sortie:
 *   controle: python3 ~/dev/reporting-securite/notes/registre/controle_suivi.py
 *   actions: ~/dev/reporting-securite/livrables/{date}/actions-franck.md
 *   pages: [Vue 360 sécurité, Dossier]
 * </pre>
 * <ul>
 *   <li>{@code controle} : une commande lancée sur le poste en fin de tour ; code de sortie 0 exigé ;</li>
 *   <li>{@code actions} : un fichier, une action par ligne, catégorie en tête ({@code message : …}) ;</li>
 *   <li>{@code pages} : les pages à publier pendant le tour (titres).</li>
 * </ul>
 * <p>{@code {date}} est remplacé par la date du jour ({@code AAAA-MM-JJ}). Sans clé {@code sortie:}, aucun
 * contrat : le comportement reste celui d'avant. Pur, ne lève jamais.</p>
 */
public record SkillOutputContract(String control, String actionsFile, List<String> pages) {

    /** Longueur maximale d'une commande de contrôle ou d'un chemin. */
    public static final int MAX_VALUE_CHARS = 500;
    /** Plafond de pages déclarées. */
    public static final int MAX_PAGES = 10;

    private static final Pattern SUB_KEY = Pattern.compile("^(\\s+)([A-Za-zÀ-ÿ_-]+)\\s*:\\s*(.*)$");
    private static final Pattern TOP_KEY = Pattern.compile("^([A-Za-zÀ-ÿ_-]+)\\s*:.*$");

    public SkillOutputContract {
        pages = pages == null ? List.of() : List.copyOf(pages);
    }

    /** Vrai si le contrat déclare au moins une vérification. */
    public boolean declared() {
        return control != null || actionsFile != null || !pages.isEmpty();
    }

    /** Le chemin du fichier d'actions pour {@code day}. */
    public String actionsFileFor(LocalDate day) {
        return actionsFile == null ? null : actionsFile.replace("{date}", day.toString());
    }

    /** Le contrat déclaré par le skill de contenu {@code body}, ou vide. */
    public static Optional<SkillOutputContract> parse(String body) {
        if (body == null || body.isBlank()) {
            return Optional.empty();
        }
        List<String> lines = body.lines().toList();
        int i = 0;
        while (i < lines.size() && lines.get(i).isBlank()) {
            i++;
        }
        if (i >= lines.size() || !lines.get(i).strip().equals("---")) {
            return Optional.empty();
        }
        String control = null;
        String actions = null;
        List<String> pages = new ArrayList<>();
        boolean inSortie = false;
        String listKey = null;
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
            Matcher sub = SUB_KEY.matcher(raw);
            String stripped = raw.strip();
            if (stripped.startsWith("- ") && Character.isWhitespace(raw.charAt(0)) && "pages".equals(listKey)) {
                addPage(pages, stripped.substring(2));
                continue;
            }
            if (!sub.matches()) {
                // Fin du bloc `sortie:` : une clé de premier niveau ou autre chose.
                break;
            }
            String key = sub.group(2).toLowerCase(Locale.ROOT);
            String value = clean(sub.group(3));
            listKey = null;
            switch (key) {
                case "controle", "contrôle", "control" -> control = bounded(value);
                case "actions" -> actions = bounded(value);
                case "pages" -> {
                    if (value == null) {
                        listKey = "pages";
                    } else {
                        splitInline(value).forEach(p -> addPage(pages, p));
                    }
                }
                default -> {
                    // clé inconnue : ignorée
                }
            }
        }
        SkillOutputContract contract = new SkillOutputContract(control, actions, pages);
        return contract.declared() ? Optional.of(contract) : Optional.empty();
    }

    private static List<String> splitInline(String value) {
        String v = value.strip();
        if (v.startsWith("[") && v.endsWith("]")) {
            v = v.substring(1, v.length() - 1);
        }
        return List.of(v.split("[,;|]"));
    }

    private static void addPage(List<String> pages, String raw) {
        String page = clean(raw);
        if (page != null && pages.size() < MAX_PAGES && !pages.contains(page)) {
            pages.add(page);
        }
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
