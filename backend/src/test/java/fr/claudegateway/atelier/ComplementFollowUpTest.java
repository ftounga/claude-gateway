package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** F-282 — un complément de la demande : chemins des marqueurs (SF-282-01), suite indiquée par l'utilisateur (SF-282-04). */
class ComplementFollowUpTest {

    @Test
    void markedPathsAreTheResolvedMarkersInOrderWithoutDuplicates() {
        String text = "entre temps [Image #2 = .atelier/entrees/capture-121915.png] et "
                + "[Vidéo #1 = .atelier/entrees/demo.mp4] puis [Image #2 = .atelier/entrees/capture-121915.png]"
                + " [Image #3] [Fichier #1 = .atelier/entrees/mail.eml]";

        assertThat(ComplementFollowUp.markedPaths(text)).containsExactly(
                ".atelier/entrees/capture-121915.png", ".atelier/entrees/demo.mp4", ".atelier/entrees/mail.eml");
        assertThat(ComplementFollowUp.markedPaths("[Image #1] sans chemin")).isEmpty();
        assertThat(ComplementFollowUp.markedPaths(null)).isEmpty();
    }

    @Test
    void theMarkTravelsAtTheHeadOnlyWhenTheUserSaidSoAndIsRemovedWithoutTrace() {
        String marked = ComplementFollowUp.forTransport("il a répondu", true);

        assertThat(marked).startsWith(ComplementFollowUp.CONTINUATION_MARK).endsWith("il a répondu");
        assertThat(ComplementFollowUp.isContinuation(marked)).isTrue();
        assertThat(ComplementFollowUp.withoutMark(marked)).isEqualTo("il a répondu");
        assertThat(marked.trim()).isEqualTo(marked); // trim() ne l'emporte pas : elle survit au relais
        assertThat(ComplementFollowUp.forTransport("question neuve", false)).isEqualTo("question neuve");
        assertThat(ComplementFollowUp.isContinuation("question neuve")).isFalse();
        assertThat(ComplementFollowUp.isContinuation(null)).isFalse();
        assertThat(ComplementFollowUp.withoutMark(null)).isNull();
    }

    @Test
    void aTypedMarkNeverMarksTheTextByItself() {
        String typed = ComplementFollowUp.CONTINUATION_MARK + "collé d'ailleurs";

        assertThat(ComplementFollowUp.forTransport(typed, false)).isEqualTo("collé d'ailleurs");
        assertThat(ComplementFollowUp.isContinuation(ComplementFollowUp.forTransport(typed, false))).isFalse();
        assertThat(ComplementFollowUp.forTransport(typed, true))
                .isEqualTo(ComplementFollowUp.CONTINUATION_MARK + "collé d'ailleurs");
    }

    @Test
    void twoCoalescedPrecisionsOneOfWhichIsMarkedFormASuite() {
        String coalesced = "en fait\n" + ComplementFollowUp.forTransport("voici la suite", true);

        assertThat(ComplementFollowUp.isContinuation(coalesced)).isTrue();
        assertThat(ComplementFollowUp.withoutMark(coalesced)).isEqualTo("en fait\nvoici la suite");
    }

    @Test
    void theNotesAreFixedAffirmativeAndSayTheUserIndicatedIt() {
        assertThat(ComplementFollowUp.CONTINUATION_NOTE)
                .startsWith("[Suite de ta réponse précédente, indiquée par l'utilisateur")
                .contains("n'analyse que ce qui est nouveau")
                .contains("« Suite du fil : »")
                .doesNotContain("Sinon")
                .doesNotContain("après ta réponse précédente.");
        assertThat(ComplementFollowUp.STEER_CONTINUATION_NOTE)
                .startsWith("[Complément de la demande en cours, indiqué par l'utilisateur")
                .contains("« Suite du fil : »");
    }
}
