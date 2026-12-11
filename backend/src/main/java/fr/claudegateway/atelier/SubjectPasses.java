package fr.claudegateway.atelier;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * <b>Un sujet, un passage</b> (F-296 / SF-296-05) — le port par lequel le tour qui a chargé un skill déclarant
 * {@code sujets:} fait lancer ce skill <b>un tour par sujet</b>, dans le terminal du sujet, l'un après l'autre, puis
 * reçoit leurs résultats <b>tels quels</b> dans son message (tour d'agrégation). Le lanceur vit dans
 * {@code atelier.routine} ; ce port évite la dépendance circulaire avec {@link AtelierChatService}.
 *
 * <p>Les textes (demande d'un passage, extraction du résultat, note d'agrégation) sont ici, purs.</p>
 */
public interface SubjectPasses {

    /** Marque d'un tour de passage : jamais de nouveaux passages, jamais de contrat de sortie, contexte neuf. */
    String PASS_MARK = "[passage par sujet]";

    /** Plafond d'un résultat rapporté au tour d'agrégation. */
    int MAX_RESULT_CHARS = 8_000;

    /**
     * Le résultat d'un passage.
     *
     * @param subject  le sujet tel que déclaré
     * @param complete vrai si le passage est allé au bout
     * @param reason   le motif d'un passage INCOMPLET, sinon {@code null}
     * @param result   le résultat rendu par le passage (bloc {@code resultat}), éventuellement vide
     * @param costUsd  coût du passage
     */
    record Pass(String subject, boolean complete, String reason, String result, BigDecimal costUsd) {

        public static Pass incomplete(String subject, String reason) {
            return new Pass(subject, false, reason, "", BigDecimal.ZERO);
        }
    }

    /**
     * Lance les passages, l'un après l'autre.
     *
     * @param capUsd   plafond en dollars de la routine (réparti entre les passages et l'agrégation), ou {@code null}
     * @param progress reçoit une ligne de trace par passage terminé
     */
    List<Pass> run(UUID userId, Workspace launch, String skill, String skillContent, List<String> subjects,
            BigDecimal capUsd, Consumer<String> progress);

    /** Vrai si {@code userText} est la demande d'un passage. */
    static boolean isPass(String userText) {
        if (userText == null) {
            return false;
        }
        String first = userText.strip().lines().findFirst().orElse("");
        return first.contains(PASS_MARK);
    }

    /**
     * La demande d'un passage. {@code embeddedContent} {@code null} : le skill est chargé par {@code /nom} (présent
     * dans le catalogue du sujet) ; sinon son contenu est joint tel quel.
     */
    static String demand(String skill, String subject, String embeddedContent) {
        String head = (embeddedContent == null ? "/" + skill + " " : "") + PASS_MARK + " Sujet « " + subject + " ».\n"
                + "Applique le skill « " + skill + " » à CE sujet seulement : la gateway le lance sujet par sujet, puis "
                + "un tour d'agrégation reçoit ton résultat tel quel. Fais le travail complet du skill pour ce sujet, "
                + "puis termine ta réponse par un bloc ```resultat avec exactement ces lignes :\n"
                + "fait: …\n"
                + "attend-utilisateur: … (avec le message à envoyer, en entier)\n"
                + "attend-tiers: …\n"
                + "sources-lues: …\n"
                + "non-concluant: … (accès refusé, source illisible)";
        if (embeddedContent == null) {
            return head;
        }
        return head + "\n\n--- Skill " + skill + " ---\n" + embeddedContent.strip() + "\n--- Fin du skill ---";
    }

    /** Le résultat d'un passage : son dernier bloc {@code resultat}, sinon sa réponse entière (bornée). */
    static String resultOf(String reply) {
        if (reply == null || reply.isBlank()) {
            return "";
        }
        String lower = reply.toLowerCase(Locale.ROOT);
        int start = Math.max(lower.lastIndexOf("```resultat"), lower.lastIndexOf("```résultat"));
        if (start >= 0) {
            int bodyStart = reply.indexOf('\n', start);
            if (bodyStart >= 0) {
                int end = reply.indexOf("```", bodyStart + 1);
                String body = (end < 0 ? reply.substring(bodyStart + 1) : reply.substring(bodyStart + 1, end)).strip();
                if (!body.isEmpty()) {
                    return bounded(body);
                }
            }
        }
        return bounded("(pas de bloc resultat ; réponse du passage)\n" + reply.strip());
    }

    /** La ligne de trace d'un passage. */
    static String label(Pass pass) {
        return "passage « " + pass.subject() + " » : " + (pass.complete() ? "fait" : "INCOMPLET — " + pass.reason());
    }

    /** La note jointe au message du tour d'agrégation : les résultats tels quels. */
    static String aggregationNote(String skill, List<Pass> passes) {
        StringBuilder sb = new StringBuilder();
        sb.append("--- Passages par sujet : la gateway a lancé le skill « ").append(skill)
                .append(" » sujet par sujet, chacun dans son terminal et en contexte neuf. Leurs résultats suivent TELS "
                        + "QUELS. Agrège-les selon le skill ; un passage INCOMPLET ou non concluant se dit tel quel dans "
                        + "ta réponse, et tu peux relire ce sujet toi-même. ---");
        for (Pass pass : passes) {
            sb.append("\n\n### Sujet « ").append(pass.subject()).append(" » — ")
                    .append(pass.complete() ? "fait" : "INCOMPLET (" + pass.reason() + ")").append('\n')
                    .append(pass.result() == null || pass.result().isBlank() ? "(aucun résultat)" : pass.result());
        }
        sb.append("\n--- Fin des passages par sujet ---");
        return sb.toString();
    }

    private static String bounded(String text) {
        return text.length() <= MAX_RESULT_CHARS ? text
                : text.substring(0, MAX_RESULT_CHARS) + "\n[… résultat tronqué à " + MAX_RESULT_CHARS + " caractères]";
    }
}
