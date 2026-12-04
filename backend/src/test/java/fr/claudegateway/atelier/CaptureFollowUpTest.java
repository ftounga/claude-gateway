package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** F-282 / SF-282-01 — une capture qui prolonge un fil : chemins des marqueurs, détection, note, fenêtre. */
class CaptureFollowUpTest {

    @Test
    void markedPathsAreTheResolvedMarkersInOrderWithoutDuplicates() {
        String text = "entre temps [Image #2 = .atelier/entrees/capture-121915.png] et "
                + "[Vidéo #1 = .atelier/entrees/demo.mp4] puis [Image #2 = .atelier/entrees/capture-121915.png]"
                + " [Image #3] [Fichier #1 = .atelier/entrees/log.txt]";

        assertThat(CaptureFollowUp.markedPaths(text)).containsExactly(
                ".atelier/entrees/capture-121915.png", ".atelier/entrees/demo.mp4", ".atelier/entrees/log.txt");
        assertThat(CaptureFollowUp.markedPaths("[Image #1] sans chemin")).isEmpty();
        assertThat(CaptureFollowUp.markedPaths(null)).isEmpty();
    }

    @Test
    void anImageIsAMarkerOrADepositNoteLineNeverANameInASentence() {
        assertThat(CaptureFollowUp.mentionsImage("[Image #1 = .atelier/entrees/a.png]")).isTrue();
        assertThat(CaptureFollowUp.mentionsImage("Fichiers déposés :\n- .atelier/entrees/capture.PNG\n\nquoi ?"))
                .isTrue();
        assertThat(CaptureFollowUp.mentionsImage("Fichiers déposés :\n- .atelier/entrees/log.txt")).isFalse();
        assertThat(CaptureFollowUp.mentionsImage("corrige le logo.png du site")).isFalse();
        assertThat(CaptureFollowUp.mentionsImage(null)).isFalse();
    }

    @Test
    void imagePathIsJudgedByItsExtension() {
        assertThat(CaptureFollowUp.isImagePath(".atelier/entrees/Capture d'écran.jpeg")).isTrue();
        assertThat(CaptureFollowUp.isImagePath("a.webp")).isTrue();
        assertThat(CaptureFollowUp.isImagePath("a.mp4")).isFalse();
        assertThat(CaptureFollowUp.isImagePath(null)).isFalse();
    }

    @Test
    void theNoteSaysTheDelayAndAsksForTheNewMessagesOnly() {
        assertThat(CaptureFollowUp.afterReplyNote(45)).startsWith("[Capture envoyée 45 s après ta réponse précédente")
                .contains("c'est une suite — n'analyse que les messages nouveaux.]");
        assertThat(CaptureFollowUp.afterReplyNote(125)).contains("2 min 5 s");
        assertThat(CaptureFollowUp.afterReplyNote(-3)).contains("0 s");
    }

    @Test
    void theWindowIsClosedAtZeroAndInclusiveAtItsEdge() {
        assertThat(CaptureFollowUp.withinWindow(300, 300)).isTrue();
        assertThat(CaptureFollowUp.withinWindow(301, 300)).isFalse();
        assertThat(CaptureFollowUp.withinWindow(-5, 300)).isTrue();
        assertThat(CaptureFollowUp.withinWindow(1, 0)).isFalse();
    }
}
