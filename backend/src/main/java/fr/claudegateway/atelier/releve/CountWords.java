package fr.claudegateway.atelier.releve;

import java.text.Normalizer;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** Les mots qui portent le sens d'un objet compté (F-314) : sans accents, au singulier, sans mots-outils. Pur. */
final class CountWords {

    /** Au-delà, deux objets sont le même : mêmes mots, à une nuance près. */
    static final double SAME_SUBJECT = 0.6;

    private static final Set<String> EMPTY_WORDS = Set.of("de", "du", "des", "le", "la", "les", "un", "une", "et", "ou",
            "en", "au", "aux", "sur", "par", "pour", "avec", "sans", "dans", "qui", "que", "est", "sont", "ont", "a",
            "the", "of", "in", "on", "and", "are", "is", "to", "with", "nombre", "total", "liste", "d", "l", "n", "s");

    private CountWords() {
    }

    static String plain(String text) {
        return Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT);
    }

    static String stem(String word) {
        String w = plain(word);
        boolean acronymPlural = word.matches("[A-Z]{2,}s");
        return (w.length() > 3 || acronymPlural) && (w.endsWith("s") || w.endsWith("x"))
                ? w.substring(0, w.length() - 1) : w;
    }

    static Set<String> of(String text) {
        Set<String> words = new LinkedHashSet<>();
        for (String word : (text == null ? "" : text).split("[^\\p{L}\\p{N}]+")) {
            if (!word.isEmpty() && !EMPTY_WORDS.contains(plain(word)) && !word.chars().allMatch(Character::isDigit)) {
                words.add(stem(word));
            }
        }
        return words;
    }

    static boolean sameSubject(String a, String b) {
        Set<String> left = of(a);
        Set<String> right = of(b);
        if (left.isEmpty() || right.isEmpty()) {
            return plain(a).strip().equals(plain(b).strip());
        }
        long common = left.stream().filter(right::contains).count();
        return (double) common / (left.size() + right.size() - common) >= SAME_SUBJECT;
    }

    /** Part des mots de l'objet présents dans {@code context}. */
    static double coverage(Set<String> subject, Set<String> context) {
        return subject.isEmpty() ? 0 : (double) subject.stream().filter(context::contains).count() / subject.size();
    }
}
