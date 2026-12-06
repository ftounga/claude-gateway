package fr.claudegateway.atelier;

import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>La carte Teams d'un message</b> (F-285 / SF-285-01) — fonctions pures.
 *
 * <p>Quand un envoi porte une collecte Teams validée, le contrôleur pose dans le texte transporté une marque
 * invisible : {@code U+2064 <uuid> U+2064}. Même patron que la marque « suite » de SF-282-04 : elle traverse la file
 * des précisions, leur coalescence, le relais vers le pod pair et le tour de suite sans changer aucun protocole. Elle
 * est lue au moment où le message est enregistré (la collecte est rattachée au message, pour son rendu en carte),
 * puis <b>retirée</b> par {@link ComplementFollowUp#withoutMark} avant toute persistance, tout envoi au modèle et toute
 * publication : l'agent reçoit le même texte qu'avant F-285, et la consigne système n'en sait rien.</p>
 */
public final class TeamsCardRef {

    /** Le délimiteur (INVISIBLE PLUS), qu'aucun clavier ne tape. */
    public static final String MARK = "⁤";

    private static final Pattern REF = Pattern.compile(MARK + "([0-9a-fA-F-]{36})" + MARK);

    private TeamsCardRef() {
    }

    /** Le texte et la marque de la collecte, posée en fin (le texte reste lisible tel quel). */
    public static String attach(String text, UUID collectionId) {
        if (collectionId == null) {
            return text;
        }
        return (text == null ? "" : text) + MARK + collectionId + MARK;
    }

    /** La première collecte marquée dans le texte, ou {@code null}. */
    public static UUID idIn(String text) {
        if (text == null || !text.contains(MARK)) {
            return null;
        }
        Matcher matcher = REF.matcher(text);
        while (matcher.find()) {
            try {
                return UUID.fromString(matcher.group(1));
            } catch (IllegalArgumentException e) {
                // marque mal formée : ignorée, on cherche la suivante
            }
        }
        return null;
    }

    /** Le texte sans aucune marque de carte, ni délimiteur isolé ({@code null} reste {@code null}). */
    public static String strip(String text) {
        if (text == null || !text.contains(MARK)) {
            return text;
        }
        return REF.matcher(text).replaceAll("").replace(MARK, "");
    }
}
