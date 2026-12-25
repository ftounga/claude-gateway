package fr.claudegateway.atelier.decisions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.mcp.McpSecretFilter;

/** F-311 / SF-311-01 — les gardes du relevé : rien n'est retenu sans preuve dans l'échange. */
class DecisionDetectionTest {

    private static final Set<String> SUBJECTS = Set.of("facturation", "annuaire");
    private static final DecisionDetection.Exchange X = new DecisionDetection.Exchange("pilotage",
            OffsetDateTime.parse("2026-11-03T10:00:00+01:00"), "Je propose le mardi.",
            "[00:00] Pour la facturation on met [00:04] « activé », pas partiel.",
            "C'est noté. Le contrôle rend **12 sites**, et non 7. Jeton : glpat-abcdefghijklmnopqrstuv");

    private static String note(String subject, boolean certain, String text, String quote) {
        return "{\"type\":\"DECISION\",\"sujet\":\"" + subject + "\",\"sujet_certain\":" + certain + ",\"texte\":\""
                + text + "\",\"ancienne_valeur\":\"partiel\",\"source\":\"UTILISATEUR\",\"citation\":\"" + quote
                + "\"}";
    }

    private static List<DecisionDetection.Found> check(String... notes) {
        return DecisionDetection.check("{\"notes\":[" + String.join(",", notes) + "]}", X, SUBJECTS,
                new McpSecretFilter()::maskString);
    }

    @Test
    @DisplayName("citation retrouvée malgré les horodatages de dictée et la mise en forme")
    void quoteSurvivesDictationMarks() {
        assertThat(check(note("facturation", true, "La facturation est « activée ».", "on met « activé », pas partiel"),
                note("annuaire", true, "12 sites au contrôle.", "Le contrôle rend 12 sites")))
                .hasSize(2).first().satisfies(f -> {
                    assertThat(f.subject()).isEqualTo("facturation");
                    assertThat(f.doubtful()).isFalse();
                    assertThat(f.oldValue()).isEqualTo("partiel");
                    assertThat(f.saidBy()).isEqualTo(DecisionNote.SaidBy.UTILISATEUR);
                });
    }

    @Test
    @DisplayName("citation absente de l'échange, ou présente seulement dans la réponse précédente : rejetée")
    void inventedQuoteIsRejected() {
        assertThat(check(note("facturation", true, "Tout est validé.", "le directeur valide tout"),
                note("facturation", true, "Ce sera le mardi.", "Je propose le mardi"))).isEmpty();
    }

    @Test
    @DisplayName("sujet incertain ou hors liste : sujet du terminal, douteux")
    void unknownSubjectFallsBack() {
        assertThat(check(note("annuaire", false, "Une décision.", "on met « activé », pas partiel"),
                note("inconnu", true, "Une autre.", "on met « activé », pas partiel")))
                .hasSize(2).allSatisfy(f -> {
                    assertThat(f.subject()).isEmpty();
                    assertThat(f.doubtful()).isTrue();
                });
    }

    @Test
    @DisplayName("un secret dans la note ou sa citation : rejetée")
    void secretIsRejected() {
        assertThat(check(note("annuaire", true, "Le jeton est glpat-abcdefghijklmnopqrstuv.", "C'est noté. Le contrôle"),
                note("annuaire", true, "Un jeton sert.", "Jeton : glpat-abcdefghijklmnopqrstuv"))).isEmpty();
    }

    @Test
    @DisplayName("bornes : six notes au plus, doublons retirés, texte sur une ligne")
    void bounds() {
        String[] eight = new String[8];
        for (int i = 0; i < 8; i++) {
            eight[i] = note("annuaire", true, "Note\\n" + i, "Le contrôle rend 12 sites");
        }
        assertThat(check(eight)).hasSize(6).first().extracting(DecisionDetection.Found::body).isEqualTo("Note 0");
        assertThat(check(eight[0], eight[0])).hasSize(1);
        assertThat(check(note("annuaire", true, "x".repeat(900), "Le contrôle rend 12 sites"))).singleElement()
                .satisfies(f -> assertThat(f.body()).hasSize(DecisionNote.MAX_BODY));
    }

    @Test
    @DisplayName("réponse entourée de texte : lue ; réponse illisible : erreur, l'échange sera relu")
    void rawAnswer() {
        assertThat(DecisionDetection.check("```json\n{\"notes\":[]}\n```", X, SUBJECTS, s -> s)).isEmpty();
        for (String bad : new String[] {null, "", "je ne sais pas", "{\"notes\":[", "{\"rien\":1}"}) {
            assertThatThrownBy(() -> DecisionDetection.check(bad, X, SUBJECTS, s -> s))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    @DisplayName("un sujet se décrit par sa section « Le sujet », sinon par ses premières lignes")
    void describe() {
        assertThat(DecisionDetection.describe("# État\n## Statut\nen cours\n## Le sujet\n_aide_\nLa facturation.\n## Suite\nx"))
                .isEqualTo("La facturation.");
        assertThat(DecisionDetection.describe("# Annuaire\n\n> aide\nLes comptes.\n")).isEqualTo("Les comptes.");
        assertThat(DecisionDetection.describe(null)).isEmpty();
        assertThat(DecisionDetection.describe("mot ".repeat(500))).hasSizeLessThanOrEqualTo(300);
    }

    @Test
    @DisplayName("le message porte les sujets, le terminal, la date et l'échange")
    void message() {
        assertThat(DecisionDetection.message(Map.of("annuaire", "Les comptes."), X))
                .contains("- annuaire : Les comptes.", "<terminal>pilotage</terminal>", "<date>2026-11-03 09:00 UTC</date>",
                        "Je propose le mardi.", "12 sites");
    }
}
