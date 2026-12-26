package fr.claudegateway.atelier.releve;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * <b>La sortie d'une commande, lue comme une liste d'éléments</b> (F-314 / SF-314-01) : une ligne = un élément ; après
 * une tabulation, un groupe facultatif. C'est ici, et nulle part ailleurs, que le total se calcule. Une sortie douteuse
 * (erreur mêlée à la liste, ligne de total) est refusée : un relevé partiel n'est pas un relevé. Pur.
 */
public final class CountListing {

    static final int MAX_ELEMENTS = 5_000;
    static final int MAX_ELEMENT_CHARS = 300;
    /** Au-delà, la deuxième colonne est un détail (une adresse), pas un groupe. */
    static final int MAX_GROUPS = 12;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern ERROR_LINE = Pattern.compile("(?i)^(?:traceback \\(most recent|curl: \\(|jq: error|"
            + "(?:/\\S*/)?(?:ba|z|da)?sh: |fatal: |(?:error|erreur|warning|avertissement)\\b\\s*:|at line:\\d|"
            + ".*: command not found$|.*: (?:permission denied|no such file or directory)$).*");
    private static final Pattern TOTAL_LINE = Pattern.compile("(?i)^(?:total|nombre|count)\\b[^\\t]{0,40}?[:=]?\\s*\\d+$");

    /** Un élément compté, et son groupe ({@code null} sans groupe). */
    public record Element(@JsonProperty("e") String text, @JsonProperty("g") String group) {
    }

    /** Une liste lue, ou la raison de son refus. */
    public record Reading(List<Element> elements, int duplicates, String refusal) {

        public boolean refused() {
            return refusal != null;
        }
    }

    private CountListing() {
    }

    static Reading read(String output) {
        Map<String, String> kept = new LinkedHashMap<>();
        int duplicates = 0;
        String[] lines = (output == null ? "" : output).split("\\r?\\n|\\r");
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].isBlank()) {
                continue;
            }
            String line = lines[i].strip();
            if (ERROR_LINE.matcher(line).matches()) {
                return refused("la ligne " + (i + 1) + " de la sortie est une erreur, pas un élément");
            }
            if (TOTAL_LINE.matcher(line).matches()) {
                return refused("la ligne " + (i + 1) + " de la sortie est un total, pas un élément");
            }
            String[] columns = lines[i].split("\\t", 3);
            String element = columns[0].strip();
            if (element.isEmpty()) {
                return refused("la ligne " + (i + 1) + " de la sortie n'a pas d'élément avant la tabulation");
            }
            String group = columns.length > 1 && !columns[1].isBlank() ? columns[1].strip() : null;
            if (kept.containsKey(element)) {
                duplicates++;
            } else if (kept.size() >= MAX_ELEMENTS) {
                return refused("plus de " + MAX_ELEMENTS + " éléments");
            } else {
                kept.put(element, group);
            }
        }
        boolean grouped = kept.values().stream().filter(java.util.Objects::nonNull).distinct().count() <= MAX_GROUPS;
        List<Element> elements = new ArrayList<>(kept.size());
        kept.forEach((text, group) -> elements.add(new Element(cut(text), grouped && group != null ? cut(group) : null)));
        return new Reading(List.copyOf(elements), duplicates, null);
    }

    private static Reading refused(String reason) {
        return new Reading(List.of(), 0, reason);
    }

    /** Le total de chaque groupe, dans l'ordre d'apparition ; vide sans groupe. */
    static Map<String, Integer> groups(List<Element> elements) {
        Map<String, Integer> totals = new LinkedHashMap<>();
        for (Element element : elements) {
            if (element.group() != null) {
                totals.merge(element.group(), 1, Integer::sum);
            }
        }
        return totals;
    }

    static String toJson(List<Element> elements) {
        try {
            return MAPPER.writeValueAsString(elements);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Éléments du relevé non sérialisables", ex);
        }
    }

    static List<Element> fromJson(String json) {
        try {
            return json == null ? List.of() : MAPPER.readValue(json, new TypeReference<List<Element>>() { });
        } catch (JsonProcessingException ex) {
            return List.of();
        }
    }

    private static String cut(String text) {
        return text.length() > MAX_ELEMENT_CHARS ? text.substring(0, MAX_ELEMENT_CHARS) : text;
    }
}
