package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** F-282 / SF-282-01 — un complément de la demande : chemins des marqueurs, note conditionnelle, fenêtre. */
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
    void theNoteIsGenericConditionalAndSaysTheDelay() {
        assertThat(ComplementFollowUp.afterReplyNote(45))
                .startsWith("[Message envoyé 45 s après ta réponse précédente")
                .contains("mail arrivé entre-temps, capture, fichier ou texte collé")
                .contains("c'est une SUITE : n'analyse que ce qui est nouveau")
                .contains("Sinon, traite-le comme une demande nouvelle.]")
                .doesNotContain("Teams");
        assertThat(ComplementFollowUp.afterReplyNote(125)).contains("2 min 5 s");
        assertThat(ComplementFollowUp.afterReplyNote(-3)).contains("0 s");
    }

    @Test
    void theWindowIsClosedAtZeroAndInclusiveAtItsEdge() {
        assertThat(ComplementFollowUp.withinWindow(300, 300)).isTrue();
        assertThat(ComplementFollowUp.withinWindow(301, 300)).isFalse();
        assertThat(ComplementFollowUp.withinWindow(-5, 300)).isTrue();
        assertThat(ComplementFollowUp.withinWindow(1, 0)).isFalse();
    }
}
