package fr.claudegateway.atelier.releve;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Les comptes écrits dans un message</b> (F-314 / SF-314-01) : « 11 sites », « 75 candidats », « 6 sites sur 9 ». Un
 * compte = un entier suivi d'une chose au pluriel ou d'un sigle. Durées, dates, ports, codes, adresses et pourcentages
 * n'en sont pas. Pur.
 */
public final class CountClaims {

    /**
     * Un compte.
     *
     * @param value   le nombre
     * @param text    tel qu'écrit (« 11 sites »)
     * @param noun    ce qui est compté, au singulier et sans accents
     * @param line    la ligne qui le porte
     * @param context les mots de cette ligne
     * @param subset  vrai s'il est donné comme une partie (« 6 sites sur 9 », « 2 des 3 LB »)
     */
    public record Claim(int value, String text, String noun, String line, Set<String> context, boolean subset) {
    }

    private static final Pattern LINK_TARGET = Pattern.compile("\\]\\([^)]*\\)");
    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?://|www\\.)\\S+");
    private static final String NUMBER = "(\\d{1,3}(?:[ \\u00A0\\u202F]\\d{3})+|\\d{1,5})";
    private static final String WORD = "([\\p{L}][\\p{L}'’-]+)";
    private static final Pattern COUNT = Pattern.compile("(?<![\\p{L}\\d.,/:;+#°_-])(?<!\\d[ \\u00A0\\u202F])" + NUMBER
            + "[ \\u00A0\\u202F]+(?:(sur|des?|of)[ \\u00A0]+(?:les[ \\u00A0]+|the[ \\u00A0]+)?" + NUMBER + "[ \\u00A0]+)?"
            + WORD + "(?:[ \\u00A0]+(?!sur[ \\u00A0]|out of[ \\u00A0])" + WORD + ")?(?:[ \\u00A0]+(?:\\p{L}+[ \\u00A0]+){0,3}?(?:sur|out of)[ \\u00A0]+"
            + NUMBER + "(?![\\d/:%]|[.,]\\d))?");
    /** Juste avant le nombre : ce n'est pas un compte, c'est un repère. */
    private static final Pattern MARKER_BEFORE = Pattern.compile(
            "(?iu)(?:^|[^\\p{L}])(?:ports?|codes?|http|erreurs?|errors?|le|du|au|en|n°|page|ligne|line|étape|step|avant|"
                    + "après|vers|jusqu'au|version|v|rang|vague|phase|niveau|priorité|règle|rule|ticket)[ \\u00A0]$");
    private static final Set<String> NOT_COUNTED = Set.of("seconde", "minute", "heure", "jour", "semaine", "moi", "mois",
            "an", "annee", "mar", "mars", "foi", "fois", "pui", "puis", "san", "sans", "sou", "sous", "dan", "dans",
            "de", "des", "le", "les", "au", "aux", "mai", "mais", "ver", "vers", "tre", "tres", "plu", "plus", "moin",
            "pa", "pas", "alor", "apre", "depui", "lor", "lors", "nou", "vou", "il", "ils", "elle", "tou", "tous",
            "toute", "se", "ses", "ce", "ces", "no", "nos", "vo", "vos", "leur", "euro", "dollar", "million", "milliard",
            "day", "hour", "week", "month", "year", "time", "is", "doe", "this", "has", "hors", "hor", "desormai",
            "point", "action", "question", "option", "choix", "etape", "step", "raison", "utc", "cet", "cest", "gmt", "am", "pm", "ko", "mo", "go", "to", "kb", "mb", "gb", "ms", "hz");

    private CountClaims() {
    }

    static List<Claim> of(String text) {
        List<Claim> claims = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return claims;
        }
        String clean = URL.matcher(LINK_TARGET.matcher(text).replaceAll("]")).replaceAll(" ").replaceAll("[*`_]{1,3}", "");
        for (String line : clean.split("\\n")) {
            Set<String> context = CountWords.of(line);
            Matcher m = COUNT.matcher(line);
            int from = 0;
            while (from <= line.length() && m.find(from)) {
                from = m.end(1); // les mots qui suivent peuvent porter un autre compte
                String thing = counted(m.group(4), m.group(5));
                if (thing == null || MARKER_BEFORE.matcher(line.substring(0, m.start())).find()) {
                    continue;
                }
                String noun = CountWords.stem(thing);
                boolean partOfTotal = m.group(3) != null || m.group(6) != null
                        || line.substring(m.end(1)).matches("^[ \\u00A0]+(?:des?|of)[ \\u00A0].*");
                add(claims, m.group(1), thing, noun, line, context, partOfTotal);
                if (m.group(3) != null) {
                    add(claims, m.group(3), thing, noun, line, context, false);
                    from = m.end(3);
                }
                if (m.group(6) != null && !ownThing(line.substring(m.end(6)))) {
                    add(claims, m.group(6), thing, noun, line, context, false);
                    from = m.end(6);
                }
            }
        }
        return claims;
    }

    private static void add(List<Claim> claims, String digits, String thing, String noun, String line, Set<String> context,
            boolean subset) {
        int value = Integer.parseInt(digits.replaceAll("\\D", ""));
        boolean year = digits.length() == 4 && value >= 1990 && value < 2100;
        if (!year && value > 1 && claims.stream().noneMatch(c -> c.value() == value && c.noun().equals(noun)
                && c.line().equals(line))) {
            claims.add(new Claim(value, digits + " " + thing, noun, line.strip(), context, subset));
        }
    }

    /** « 31 types sur 10 LB » : le second nombre compte autre chose, il sera lu pour lui-même. */
    private static boolean ownThing(String rest) {
        Matcher next = Pattern.compile("^[ \\u00A0]+" + WORD).matcher(rest);
        return next.find() && isThing(next.group(1));
    }

    /** Le mot compté : le premier pluriel ou sigle, au plus un mot plus loin (« 7 nouveaux sites »). */
    private static String counted(String first, String second) {
        if (isThing(first)) {
            boolean adjective = first.matches("(?iu)autres?|nouve(?:aux|lles)|derni[eè]re?s|premi[eè]re?s|others?|new");
            if (adjective && second != null && isThing(second)) {
                return second;
            }
            return first.matches("(?iu)autres?|others?") ? null : first; // « 37 autres » : un reste, pas un objet
        }
        boolean linking = first.matches("(?iu)des?|du|sur|et|ou|en|à|a|au|dans|par|pour|qui|que|dont|of|in|on|and|or|to|"
                + "from|with|with(?:out)?|est|sont|is|are|ne|n");
        return !linking && !NOT_COUNTED.contains(CountWords.stem(first)) && second != null && isThing(second) ? second : null;
    }

    private static boolean isThing(String word) {
        String plain = CountWords.plain(word);
        boolean acronym = word.length() <= 6 && word.equals(word.toUpperCase(java.util.Locale.ROOT));
        boolean plural = plain.length() >= 3 && (plain.endsWith("s") || plain.endsWith("x"));
        return (acronym || plural) && !NOT_COUNTED.contains(plain) && !NOT_COUNTED.contains(CountWords.stem(word));
    }
}
