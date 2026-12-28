package fr.claudegateway.reunion;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>La fiche d'une réponse d'agent</b> (F-306 / SF-306-01) : son dernier bloc {@code ```fiche-reunion} non vide, découpé
 * avec la même fence que les blocs « message » ({@code atelier.sends.MessageBlocks}). Pur et déterministe.
 */
public final class MeetingBriefs {

    /** La balise du bloc. */
    public static final String FENCE_TAG = "fiche-reunion";

    /** Une page : au-delà, la fiche est coupée et la coupe se dit. */
    public static final int MAX_CHARS = 6_000;

    /** Ce qui remplace la fin coupée d'une fiche trop longue. */
    public static final String CUT_NOTE = "\n[fiche coupée à 6 000 caractères]";

    private static final Pattern FENCE = Pattern.compile(
            "(^|\\n)(`{3,})[ \\t]*([^\\n`]*)\\n([\\s\\S]*?)\\n\\2[ \\t]*(?=\\n|\\z)");

    private MeetingBriefs() {
    }

    /** La fiche de {@code reply} : le contenu de son dernier bloc {@code ```fiche-reunion} non vide, borné. */
    public static Optional<String> extract(String reply) {
        if (reply == null || reply.isEmpty()) {
            return Optional.empty();
        }
        String found = null;
        Matcher matcher = FENCE.matcher(reply);
        while (matcher.find()) {
            String info = matcher.group(3) == null ? "" : matcher.group(3).strip();
            String inner = matcher.group(4) == null ? "" : matcher.group(4).strip();
            if (isBriefTag(info) && !inner.isEmpty()) {
                found = inner;
            }
        }
        return Optional.ofNullable(found).map(MeetingBriefs::bounded);
    }

    static boolean isBriefTag(String info) {
        String first = info.isEmpty() ? "" : info.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        return FENCE_TAG.equals(first) || "fiche-réunion".equals(first);
    }

    static String bounded(String content) {
        if (content.length() <= MAX_CHARS) {
            return content;
        }
        return content.substring(0, MAX_CHARS - CUT_NOTE.length()).stripTrailing() + CUT_NOTE;
    }
}
