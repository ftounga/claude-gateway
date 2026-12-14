package fr.claudegateway.atelier.sends;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** F-302 / SF-302-01 — reconnaître un message préparé dans ce que Teams montre. */
class SentDetectorTest {

    private static final String BLOCK = "Bonjour Monica,\n\nPeux-tu **valider** la demande d'accès à la forge "
            + "pour Zahi avant jeudi ?\n- compte de service\n- droits lecture\n\nMerci !";

    @Test
    @DisplayName("le même texte, Markdown ôté par Teams : 1")
    void sameText() {
        String teams = "Bonjour Monica, Peux-tu valider la demande d'accès à la forge pour Zahi avant jeudi ? "
                + "compte de service droits lecture Merci !";
        assertThat(SentDetector.score(BLOCK, teams)).isEqualTo(1.0);
    }

    @Test
    @DisplayName("retouché de quelques mots : au-dessus du seuil de marquage")
    void lightEdit() {
        String teams = "Bonjour Monica, peux-tu valider la demande d'accès forge pour Zahi avant vendredi ? "
                + "compte de service, droits lecture. Merci beaucoup";
        assertThat(SentDetector.score(BLOCK, teams)).isGreaterThanOrEqualTo(SentDetectionService.MARK_THRESHOLD);
    }

    @Test
    @DisplayName("un autre message : sous le seuil de proposition")
    void unrelated() {
        String teams = "Je suis en réunion jusqu'à 15h, on se rappelle après pour le budget du trimestre.";
        assertThat(SentDetector.score(BLOCK, teams)).isLessThan(SentDetectionService.PROPOSE_THRESHOLD);
    }

    @Test
    @DisplayName("accents, casse, liens et puces sont neutres")
    void normalization() {
        assertThat(SentDetector.normalize("**Équipe** : voir [le ticket](https://x/ER1J-1)\n- Point À"))
                .isEqualTo("equipe voir le ticket https x er1j 1 point a");
    }

    @Test
    @DisplayName("un texte court n'est jamais reconnu (« Merci ! »)")
    void shortTextIgnored() {
        assertThat(SentDetector.score("Merci !", "Merci !")).isZero();
    }

    @Test
    @DisplayName("un message Teams antérieur au bloc (au-delà de 5 min) ne le sert pas ; un-à-un, meilleur d'abord")
    void matchRules() {
        LocalDateTime proposed = LocalDateTime.of(2026, 12, 14, 10, 0);
        SentDetector.Candidate block = new SentDetector.Candidate("b1", BLOCK, proposed);
        SentDetector.Candidate other = new SentDetector.Candidate("b2",
                "Salut Paul, la recette du lot 2 est décalée à lundi, je te tiens au courant.", proposed);
        String same = "Bonjour Monica, Peux-tu valider la demande d'accès à la forge pour Zahi avant jeudi ? "
                + "compte de service droits lecture Merci !";

        assertThat(SentDetector.match(List.of(block),
                List.of(new SentDetector.Sent("t0", same, proposed.minusMinutes(10))), 0.5)).isEmpty();
        assertThat(SentDetector.match(List.of(block),
                List.of(new SentDetector.Sent("t0", same, proposed.minusMinutes(3))), 0.5)).hasSize(1);

        List<SentDetector.Match> kept = SentDetector.match(List.of(block, other), List.of(
                new SentDetector.Sent("t1", same, proposed.plusMinutes(5)),
                new SentDetector.Sent("t2", same + " Bonne journée", proposed.plusMinutes(6)),
                new SentDetector.Sent("t3", "Salut Paul, la recette du lot 2 est décalée à lundi.", null)), 0.5);
        assertThat(kept).extracting(SentDetector.Match::candidateKey, SentDetector.Match::sentId)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("b1", "t1"),
                        org.assertj.core.groups.Tuple.tuple("b2", "t3"));
    }

    @Test
    @DisplayName("destinataire : un mot du nom dans le titre de la conversation")
    void recipient() {
        assertThat(SentDetector.recipientMatches("Monica Dupont", "DUPONT Monica (Edenred)")).isTrue();
        assertThat(SentDetector.recipientMatches("Hélène Martin", "Conversation de groupe Projet helene")).isTrue();
        assertThat(SentDetector.recipientMatches("Monica Dupont", "Paul Durand")).isFalse();
        assertThat(SentDetector.recipientMatches(null, "Paul Durand")).isTrue();
    }
}
