package fr.claudegateway.atelier.releve;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** <b>L'écart entre deux relevés du même objet</b> (F-314 / SF-314-01) : ajoutés, retirés, méthode changée. Pur. */
public record CountDelta(Kind kind, List<String> added, List<String> removed, boolean criteriaChanged,
        boolean commandChanged) {

    /** Ce qui sépare un relevé du précédent. */
    public enum Kind {
        /** Aucun relevé antérieur du même objet. */
        FIRST,
        /** Mêmes éléments. */
        SAME,
        /** Même critère, même commande, autres éléments : la réalité a bougé. */
        EVOLUTION,
        /** Critère ou commande changés, autres éléments : l'ancien total était compté autrement. */
        METHOD
    }

    static final CountDelta FIRST = new CountDelta(Kind.FIRST, List.of(), List.of(), false, false);
    private static final int NAMED = 15;

    static CountDelta between(DatedCount previous, String criteria, String command, List<CountListing.Element> current) {
        if (previous == null) {
            return FIRST;
        }
        Set<String> before = texts(CountListing.fromJson(previous.getElements()));
        Set<String> after = texts(current);
        List<String> added = after.stream().filter(e -> !before.contains(e)).toList();
        List<String> removed = before.stream().filter(e -> !after.contains(e)).toList();
        boolean criteriaChanged = !sameCriteria(previous.getCriteria(), criteria);
        boolean commandChanged = !sameCommand(previous.getCommand(), command);
        Kind kind = added.isEmpty() && removed.isEmpty() ? Kind.SAME
                : criteriaChanged || commandChanged ? Kind.METHOD : Kind.EVOLUTION;
        return new CountDelta(kind, added, removed, criteriaChanged, commandChanged);
    }

    /** Vrai si les deux relevés ont compté de la même façon : seule la réalité peut les séparer. */
    static boolean sameMethod(DatedCount a, DatedCount b) {
        return sameCriteria(a.getCriteria(), b.getCriteria()) && sameCommand(a.getCommand(), b.getCommand());
    }

    private static boolean sameCriteria(String a, String b) {
        return norm(a).equals(norm(b));
    }

    private static boolean sameCommand(String a, String b) {
        return a.strip().equals(b.strip());
    }

    /** « + 2 ajoutés (a, b) ; − 1 retiré (c) ; critères changés » */
    String describe() {
        StringBuilder text = new StringBuilder();
        if (kind == Kind.SAME) {
            text.append("mêmes éléments");
        }
        append(text, added, "+ ", " ajouté");
        append(text, removed, "− ", " retiré");
        text.append(criteriaChanged ? " ; critères changés" : " ; mêmes critères");
        return text.append(commandChanged ? " ; commande changée" : " ; même commande").toString();
    }

    private static void append(StringBuilder text, List<String> elements, String sign, String word) {
        if (elements.isEmpty()) {
            return;
        }
        text.append(text.isEmpty() ? "" : " ; ").append(sign).append(elements.size()).append(word)
                .append(elements.size() > 1 ? "s" : "").append(" (").append(named(elements)).append(')');
    }

    static String named(List<String> elements) {
        String names = String.join(", ", elements.subList(0, Math.min(NAMED, elements.size())));
        return elements.size() > NAMED ? names + ", et " + (elements.size() - NAMED) + " autres" : names;
    }

    private static Set<String> texts(List<CountListing.Element> elements) {
        Set<String> texts = new LinkedHashSet<>();
        elements.forEach(e -> texts.add(e.text()));
        return texts;
    }

    private static String norm(String text) {
        return CountWords.plain(text).replaceAll("\\s+", " ").strip();
    }
}
