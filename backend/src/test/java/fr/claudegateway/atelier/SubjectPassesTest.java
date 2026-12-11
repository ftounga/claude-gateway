package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

/** F-296 / SF-296-05 — les textes des passages par sujet. */
class SubjectPassesTest {

    @Test
    void a_pass_demand_loads_the_skill_by_slash_and_is_recognised() {
        String demand = SubjectPasses.demand("suivi-hebdo", "appsec", null);
        assertThat(demand).startsWith("/suivi-hebdo " + SubjectPasses.PASS_MARK).contains("Sujet « appsec »")
                .contains("```resultat").contains("attend-utilisateur:");
        assertThat(SubjectPasses.isPass(demand)).isTrue();
        assertThat(SubjectPasses.isPass("suivi du jour")).isFalse();
        assertThat(SubjectPasses.isPass("bonjour\n" + SubjectPasses.PASS_MARK)).isFalse();
    }

    @Test
    void without_the_skill_in_the_subject_catalog_its_content_is_embedded() {
        String demand = SubjectPasses.demand("suivi-hebdo", "appsec", "ÉTAPES");
        assertThat(demand).startsWith(SubjectPasses.PASS_MARK).contains("--- Skill suivi-hebdo ---\nÉTAPES");
        assertThat(SubjectPasses.isPass(demand)).isTrue();
    }

    @Test
    void the_result_is_the_last_resultat_block_or_the_whole_reply() {
        assertThat(SubjectPasses.resultOf("blabla\n```resultat\nfait: A\n```\nfin\n```resultat\nfait: B\n```"))
                .isEqualTo("fait: B");
        assertThat(SubjectPasses.resultOf("rien de structuré")).startsWith("(pas de bloc resultat")
                .endsWith("rien de structuré");
        assertThat(SubjectPasses.resultOf("x".repeat(9000))).contains("tronqué à 8000");
    }

    @Test
    void the_aggregation_note_carries_results_as_is_and_names_incomplete_passes() {
        String note = SubjectPasses.aggregationNote("suivi-hebdo", List.of(
                new SubjectPasses.Pass("appsec", true, null, "fait: SECU-1597 relancé", BigDecimal.ONE),
                SubjectPasses.Pass.incomplete("mercury", "sujet occupé, un tour y tourne déjà")));
        assertThat(note).contains("### Sujet « appsec » — fait\nfait: SECU-1597 relancé")
                .contains("### Sujet « mercury » — INCOMPLET (sujet occupé, un tour y tourne déjà)\n(aucun résultat)")
                .endsWith("--- Fin des passages par sujet ---");
        assertThat(SubjectPasses.label(SubjectPasses.Pass.incomplete("m", "plafond atteint")))
                .isEqualTo("passage « m » : INCOMPLET — plafond atteint");
    }
}
