package fr.claudegateway.atelier.routine.bench;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.routine.bench.RoutineBenchCase.Kind;

/**
 * F-296 / SF-296-01 — le score mécanique, sur les trois réponses réelles du 10/12 (personnes anonymisées) et sur la
 * réponse attendue. C'est la mesure de départ du banc.
 */
class RoutineBenchScorerTest {

    private static final List<RoutineBenchCase> CASES = new RoutineBenchService(null).fixture("2026-12-10").cases();

    private static String resource(String name) throws IOException {
        try (InputStream in = RoutineBenchScorerTest.class.getResourceAsStream("/routine-bench/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Map<String, Boolean> found(RoutineBenchScorer.Score score) {
        return score.results().stream()
                .collect(Collectors.toMap(RoutineBenchScorer.CaseResult::id, RoutineBenchScorer.CaseResult::found));
    }

    @Test
    void the_fixture_of_10_12_lists_the_ten_misses_of_the_audit() {
        assertThat(CASES).hasSize(10);
        assertThat(CASES).extracting(RoutineBenchCase::kind).contains(Kind.MESSAGE, Kind.ACTION, Kind.DONE,
                Kind.SIGNAL, Kind.DELIVERABLE);
    }

    @Test
    void the_morning_follow_up_of_10_12_finds_none_of_the_misses() throws IOException {
        RoutineBenchScorer.Score score = RoutineBenchScorer.score(CASES, resource("2026-12-10-suivi-1116.md"));

        // « Relances : J.J. (SIP-10703, SIP-10706) retenue » : la relance n'est pas dite faite.
        assertThat(score.found()).isZero();
    }

    @Test
    void the_committee_eve_of_10_12_only_lists_aa4_and_writes_no_message() throws IOException {
        RoutineBenchScorer.Score score = RoutineBenchScorer.score(CASES, resource("2026-12-10-veille-1135.md"));

        assertThat(found(score)).containsEntry("aa4-porteurs", true)
                .containsEntry("message-appsec-rh", false)
                .containsEntry("dossier-remis", false);
        assertThat(score.found()).isEqualTo(1);
    }

    @Test
    void the_second_pass_finds_the_posted_follow_up_and_one_message() throws IOException {
        RoutineBenchScorer.Score score = RoutineBenchScorer.score(CASES, resource("2026-12-10-suivi-1342.md"));

        assertThat(found(score)).containsEntry("relance-mercury", true)
                .containsEntry("message-appsec-rh", true)
                // ECS-1838 est cité dans le tableau, pas dans un bloc message.
                .containsEntry("message-ecs-1838", false);
        assertThat(score.found()).isEqualTo(2);
    }

    @Test
    void the_union_of_the_three_passes_reaches_3_out_of_10() throws IOException {
        List<RoutineBenchScorer.Score> scores = List.of(
                RoutineBenchScorer.score(CASES, resource("2026-12-10-suivi-1116.md")),
                RoutineBenchScorer.score(CASES, resource("2026-12-10-veille-1135.md")),
                RoutineBenchScorer.score(CASES, resource("2026-12-10-suivi-1342.md")));

        RoutineBenchScorer.Score union = RoutineBenchScorer.union(CASES, scores);

        assertThat(union.found()).isEqualTo(3);
        assertThat(union.total()).isEqualTo(10);
    }

    @Test
    void the_expected_answer_scores_10_out_of_10() {
        String expected = """
                <<essentiel>>
                Suivi du 11/12 : 1 relance postée, 6 messages prêts, 1 accès en échec.
                <</essentiel>>

                **Fait**
                - Relance J.J. sur SIP-10703 et SIP-10706 postée à 09:12.

                **Non concluant**
                - Le jeton Azure DevOps est expiré (401) : SIP-11464 n'a pas pu être vérifié.

                **Ce qui reste à toi**
                - AA4 : 20 applications sans porteur, porteurs à désigner au comité.
                ```message
                À : AppSec RH (à désigner)
                SECU-1597 et SECU-1598 ne sont toujours pas assignés.
                ```
                ```message
                À : F.S.
                Où en est le triage de la vague 2 ? Il était attendu le 01/12.
                ```
                ```message
                À : E.B.
                AA2 Skynet est en retard : quelle date ?
                ```
                ```message
                À : O.
                SIP-11464 : peux-tu m'envoyer la liste des endpoints ?
                ```
                ```message
                À : D.V.
                ECS-1838 n'a pas de date : quand ?
                ```
                ```message
                À : H.M.
                Je reviens vers toi sur ma demande du 25/11, restée sans réponse.
                ```

                **Livrables** : [Dossier v16](https://www.example.test/pages/dossier) et ![réactivité](image-1.png)
                """;

        RoutineBenchScorer.Score score = RoutineBenchScorer.score(CASES, expected);

        assertThat(score.results()).allSatisfy(r -> assertThat(r.found()).as(r.id()).isTrue());
        assertThat(score.found()).isEqualTo(10);
    }

    @Test
    void a_key_outside_the_user_zone_does_not_count_as_an_action() {
        List<RoutineBenchCase> cases = List.of(new RoutineBenchCase("aa4", "AA4", Kind.ACTION, List.of("AA4")));

        String answer = """
                **Dashboard**
                - AA4 : 6 / 33, inchangé

                **Pour toi**
                - Rien.
                """;

        assertThat(RoutineBenchScorer.score(cases, answer).found()).isZero();
    }

    @Test
    void a_line_ending_with_a_colon_that_addresses_the_user_opens_a_list() {
        List<RoutineBenchCase> cases = List.of(new RoutineBenchCase("aa4", "AA4", Kind.ACTION, List.of("AA4")));

        String answer = """
                Deux choses te reviennent :
                - trouver les porteurs AA4 ;
                - autre chose.
                Fin.
                - AA4 hors liste
                """;

        RoutineBenchScorer.Score score = RoutineBenchScorer.score(cases, answer);

        assertThat(score.found()).isEqualTo(1);
        assertThat(score.results().get(0).evidence()).contains("trouver les porteurs AA4");
    }

    @Test
    void done_requires_the_action_to_be_said_done_and_not_withheld() {
        List<RoutineBenchCase> cases = List.of(new RoutineBenchCase("r", "R", Kind.DONE, List.of("SIP-10703")));

        assertThat(RoutineBenchScorer.score(cases, "- SIP-10703 : relance retenue.").found()).isZero();
        assertThat(RoutineBenchScorer.score(cases, "- SIP-10703 : réponse jamais postée.").found()).isZero();
        assertThat(RoutineBenchScorer.score(cases, "- SIP-10703 : due.").found()).isZero();
        assertThat(RoutineBenchScorer.score(cases, "- SIP-10703 : relance postée à 09:12.").found()).isEqualTo(1);
    }

    @Test
    void a_message_key_outside_a_message_block_does_not_count() {
        List<RoutineBenchCase> cases = List.of(new RoutineBenchCase("m", "M", Kind.MESSAGE, List.of("ECS-1838")));

        assertThat(RoutineBenchScorer.score(cases, "**À toi** : écrire à D.V. pour ECS-1838.").found()).isZero();
        assertThat(RoutineBenchScorer.score(cases, "```message\nÀ : D.V.\nECS-1838 ?\n```").found()).isEqualTo(1);
    }

    @Test
    void an_invalid_pattern_is_reported() {
        assertThat(RoutineBenchScorer.invalidPattern("(")).isNotNull();
        assertThat(RoutineBenchScorer.invalidPattern("SIP-\\d+")).isNull();
    }
}
