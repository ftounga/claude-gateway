package fr.claudegateway.atelier.sends;

import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * <b>Reconnaître un message préparé dans ce que Teams montre</b> (F-302 / SF-302-01).
 *
 * <p>Le texte d'un bloc ```` ```message ```` et celui d'un message « Moi » relevé par l'accessibilité diffèrent :
 * Markdown ôté par Teams, retouches du PO, mention rendue comme un nom. On compare donc des textes <b>normalisés</b>
 * (minuscules, accents et marques Markdown ôtés, ponctuation ⇒ espace) par le <b>coefficient de Dice sur les
 * trigrammes de caractères</b> : 1 pour deux textes égaux, ≈ 0,8 pour une retouche de quelques mots, &lt; 0,4 pour
 * deux messages sans rapport.</p>
 *
 * <p>Pur et déterministe : aucune dépendance.</p>
 */
public final class SentDetector {

    /** En dessous, un texte normalisé est trop court pour être reconnu sans risque (« Merci ! »). */
    public static final int MIN_CHARS = 20;
    /** Tolérance d'horloge entre le poste et la gateway. */
    public static final long CLOCK_TOLERANCE_MINUTES = 5;

    private static final Pattern LINK = Pattern.compile("\\[([^\\]]*)\\]\\(([^)\\s]*)\\)");
    private static final Pattern LIST_MARK = Pattern.compile("(?m)^\\s*(?:[-*+•]|\\d+[.)])\\s+");
    private static final Pattern QUOTE_MARK = Pattern.compile("(?m)^\\s*>\\s?");
    private static final Pattern EMPHASIS = Pattern.compile("(\\*\\*|__|\\*|_|~~|`)");
    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");

    private SentDetector() {
    }

    /** Un bloc candidat : son repère, son texte, l'instant où l'agent l'a proposé (heure locale du poste). */
    public record Candidate(String key, String text, LocalDateTime proposedAt) {
    }

    /** Un message « Moi » de la capture : identifiant Teams, texte, heure (locale du poste, peut manquer). */
    public record Sent(String id, String text, LocalDateTime at) {
    }

    /** Une paire retenue : un message Teams ↔ un bloc, avec son score (0..1). */
    public record Match(String candidateKey, String sentId, double score) {
    }

    /** Le texte tel qu'on le compare. */
    public static String normalize(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String t = LINK.matcher(text).replaceAll("$1 $2");
        t = LIST_MARK.matcher(t).replaceAll(" ");
        t = QUOTE_MARK.matcher(t).replaceAll(" ");
        t = EMPHASIS.matcher(t).replaceAll(" ");
        t = Normalizer.normalize(t, Normalizer.Form.NFD);
        t = DIACRITICS.matcher(t).replaceAll("");
        t = t.toLowerCase(Locale.ROOT);
        t = NON_WORD.matcher(t).replaceAll(" ");
        return t.strip();
    }

    /** Dice sur les trigrammes des textes normalisés ; 0 si l'un est trop court. */
    public static double score(String a, String b) {
        String na = normalize(a);
        String nb = normalize(b);
        if (na.length() < MIN_CHARS || nb.length() < MIN_CHARS) {
            return 0;
        }
        if (na.equals(nb)) {
            return 1;
        }
        Map<String, Integer> ga = grams(na);
        Map<String, Integer> gb = grams(nb);
        int common = 0;
        for (Map.Entry<String, Integer> e : ga.entrySet()) {
            Integer other = gb.get(e.getKey());
            if (other != null) {
                common += Math.min(e.getValue(), other);
            }
        }
        int total = count(ga) + count(gb);
        return total == 0 ? 0 : (2.0 * common) / total;
    }

    /**
     * Les meilleures paires au-dessus de {@code floor}, chaque message et chaque bloc servant une fois (glouton par
     * score décroissant). Un message Teams antérieur au bloc (au-delà de la tolérance d'horloge) ne peut pas le servir.
     */
    public static List<Match> match(List<Candidate> candidates, List<Sent> sent, double floor) {
        List<Match> all = new ArrayList<>();
        for (Candidate c : candidates) {
            for (Sent s : sent) {
                if (c.proposedAt() != null && s.at() != null
                        && s.at().isBefore(c.proposedAt().minusMinutes(CLOCK_TOLERANCE_MINUTES))) {
                    continue;
                }
                double sc = score(c.text(), s.text());
                if (sc >= floor) {
                    all.add(new Match(c.key(), s.id(), sc));
                }
            }
        }
        all.sort(Comparator.comparingDouble(Match::score).reversed());
        Set<String> usedCandidates = new HashSet<>();
        Set<String> usedSent = new HashSet<>();
        List<Match> kept = new ArrayList<>();
        for (Match m : all) {
            if (usedCandidates.contains(m.candidateKey()) || usedSent.contains(m.sentId())) {
                continue;
            }
            usedCandidates.add(m.candidateKey());
            usedSent.add(m.sentId());
            kept.add(m);
        }
        return kept;
    }

    /** Vrai si au moins un mot (≥ 3 lettres) du nom figure dans le titre de la conversation. */
    public static boolean recipientMatches(String recipient, String conversationTitle) {
        String r = normalize(recipient);
        String t = " " + normalize(conversationTitle) + " ";
        if (r.isEmpty()) {
            return true;
        }
        for (String word : r.split(" ")) {
            if (word.length() >= 3 && t.contains(" " + word + " ")) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Integer> grams(String text) {
        Map<String, Integer> out = new HashMap<>();
        String padded = " " + text + " ";
        for (int i = 0; i + 3 <= padded.length(); i++) {
            out.merge(padded.substring(i, i + 3), 1, Integer::sum);
        }
        return out;
    }

    private static int count(Map<String, Integer> grams) {
        int n = 0;
        for (int v : grams.values()) {
            n += v;
        }
        return n;
    }
}
