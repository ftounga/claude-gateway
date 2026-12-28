package fr.claudegateway.reunion;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.routine.RoutineService;

/** F-306 / SF-306-01 — la consigne de la fiche dit ce qui fait sa justesse. */
class MeetingBriefInstructionTest {

    @Test
    void asksForDatedSourcedFactsAndAFixedForm() {
        String text = MeetingBriefInstruction.TEXT;
        assertThat(text)
                .contains("sa date et sa source")
                .contains("n'invente rien")
                .contains("Ce que la fiche ne sait pas")
                .contains("6 000 caractères")
                .contains("n'envoie aucun message")
                .contains("```fiche-reunion")
                .contains("## Questions probables");
        // La forme d'exemple elle-même est une fiche lisible.
        assertThat(MeetingBriefs.extract(text)).isPresent();
    }

    @Test
    void fitsInARoutineInstruction() {
        assertThat(MeetingBriefInstruction.TEXT.length()).isLessThanOrEqualTo(RoutineService.MAX_INSTRUCTION);
        assertThat(MeetingBriefInstruction.ROUTINE_NAME.length()).isLessThanOrEqualTo(RoutineService.MAX_NAME);
    }
}
