package fr.claudegateway.atelier.decisions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.decisions.DecisionReconciliation.Source;
import fr.claudegateway.atelier.decisions.DecisionReconciliation.Verdict;

/** F-311 / SF-311-03 — le verdict du modèle n'est cru que sur des lignes qui existent ; livrables contredits. */
class DecisionReconciliationTest {

    private static final List<Source> SOURCES = List.of(new Source("STATE.md", List.of("un", "", "trois")),
            new Source("PLAN-ACTION.md", List.of("quatre")));

    private static DecisionNote note(String body, String old) {
        return DecisionNote.builder().kind(DecisionNote.Kind.CORRECTION).body(body).oldValue(old)
                .saidAt(OffsetDateTime.parse("2026-11-03T10:00:00Z")).build();
    }

    @Test
    @DisplayName("« déjà » sur une ligne vide ou absente, note oubliée : nouvelle ; lignes hors fiche ignorées")
    void onlyTrustsExistingLines() {
        assertThat(DecisionReconciliation.read("""
                {"notes":[{"n":1,"etat":"DEJA","ligne_deja":3},{"n":2,"etat":"DEJA","ligne_deja":2},
                {"n":3,"etat":"NOUVEAU","ligne_deja":0,"lignes_perimees":[4,9,1,2]},{"n":7,"etat":"DEJA"}]}""", 4,
                SOURCES)).containsExactly(new Verdict(true, List.of()), Verdict.NEW, new Verdict(false, List.of(1, 4)),
                        Verdict.NEW);
        assertThatThrownBy(() -> DecisionReconciliation.read("je ne sais pas", 1, SOURCES))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("fiche courte : entière ; fiche longue : bornée, avec la ligne utile et son vrai numéro")
    void excerpt() {
        assertThat(DecisionReconciliation.message(List.of(note("Le quota passe à 40.", "20")), SOURCES))
                .contains("1. [CORRECTION] Le quota passe à 40. (remplace : 20)", "3| trois", "4| quatre");
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 2_000; i++) {
            lines.add(i == 1_500 ? "- le quota du portail vaut 20" : "- ligne sans rapport numéro " + i + " remplissage");
        }
        assertThat(DecisionReconciliation.message(List.of(note("Le quota du portail passe à 40.", "20")),
                List.of(new Source("STATE.md", lines)))).contains("1501| - le quota du portail vaut 20")
                .hasSizeLessThan(DecisionReconciliation.MAX_EXCERPT * 2);
    }

    @Test
    @DisplayName("ancienne valeur entourée de mots de la note : signalée ; isolée ou dans un autre mot : non")
    void contradicts() {
        String body = "Le blocage du portail Annuaire est activé.";
        assertThat(StaleDeliverables.contradicts(StaleDeliverables.plain(
                "<tr><td>Annuaire</td><td>Blocage</td><td>Partiel</td></tr>"), "partiel", body)).isTrue();
        assertThat(StaleDeliverables.contradicts("Annuaire : blocage partiellement en place", "partiel", body)).isFalse();
        assertThat(StaleDeliverables.contradicts("Sauvegarde : partiel", "partiel", body)).isFalse();
    }
}
