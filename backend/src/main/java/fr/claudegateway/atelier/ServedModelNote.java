package fr.claudegateway.atelier;

import java.util.Collection;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * La note de fin de réponse quand un autre modèle a répondu à la place du modèle demandé (F-277 / SF-277-05) : panne
 * de ce modèle, ou refus replié. Un changement de modèle n'est jamais silencieux.
 */
final class ServedModelNote {

    private ServedModelNote() {
    }

    /** La note, ou une chaîne vide si seul le modèle demandé a servi (variante datée comprise). */
    static String of(String requested, Collection<String> served) {
        if (requested == null || requested.isBlank() || served == null) {
            return "";
        }
        String others = served.stream()
                .filter(model -> model != null && !model.isBlank() && !sameModel(requested, model))
                .map(ServedModelNote::label).distinct().collect(Collectors.joining(", "));
        return others.isEmpty() ? "" : "\n\n_" + label(requested)
                + " n'a pas pu répondre à tout : une partie de ce travail a été faite par " + others + "._";
    }

    private static boolean sameModel(String requested, String served) {
        return served.equals(requested) || served.startsWith(requested + "-20");
    }

    /** {@code claude-opus-5-5} → « Opus 5.5 ». */
    private static String label(String model) {
        String[] parts = model.replaceFirst("^claude-", "").replaceFirst("-20\\d{6}.*$", "").split("-", 2);
        String name = parts[0].isEmpty() ? model : parts[0].substring(0, 1).toUpperCase(Locale.ROOT) + parts[0].substring(1);
        return parts.length == 1 ? name : name + " " + parts[1].replace('-', '.');
    }
}
