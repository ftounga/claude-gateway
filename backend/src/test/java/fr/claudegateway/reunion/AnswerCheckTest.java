package fr.claudegateway.reunion;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** F-306 / SF-306-02 — un nombre inventé se voit, un nombre recopié ne déclenche rien. */
class AnswerCheckTest {

    private static final String READ = "- 1 250 serveurs migrés, 08 en attente (18/12, LDIC-325)\n- budget 2,5 M€";

    @Test
    void copiedNumbersAreKnownWhateverTheirWriting() {
        assertThat(AnswerCheck.unknownNumbers("1250 serveurs, 1\u202F250, 1,250 ; 8 en attente (fait du 18/12)", READ))
                .isEmpty();
        assertThat(AnswerCheck.unknownNumbers("Budget 2,5 M€, ticket LDIC-325.", READ)).isEmpty();
        // Un nombre collé à une date dans la source n'est pas pris pour un millier.
        assertThat(AnswerCheck.unknownNumbers("250 tickets", "le 18/12 250 tickets")).isEmpty();
    }

    @Test
    void anInventedNumberIsReportedOnce() {
        assertThat(AnswerCheck.unknownNumbers("1 300 serveurs, 1 300 vraiment, 42 en attente", READ))
                .containsExactly("1 300", "42");
        assertThat(AnswerCheck.unknownNumbers("un 7", READ)).containsExactly("7");
    }

    @Test
    void recognisesAMissingAnswerAndADate() {
        assertThat(AnswerCheck.missing("« Pas dans la fiche. » Le plus proche…")).isTrue();
        assertThat(AnswerCheck.missing("**Pas dans la fiche.**")).isTrue();
        assertThat(AnswerCheck.missing("Livré. Pas dans la fiche : le coût.")).isFalse();
        assertThat(AnswerCheck.dated("Livré (fait du 18/12).")).isTrue();
        assertThat(AnswerCheck.dated("Livré (date inconnue).")).isTrue();
        assertThat(AnswerCheck.dated("Livré la semaine dernière.")).isFalse();
    }
}
