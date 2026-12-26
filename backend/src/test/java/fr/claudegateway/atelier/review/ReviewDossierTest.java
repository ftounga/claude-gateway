package fr.claudegateway.atelier.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.review.ReviewDossier.Piece;

/** F-313 / SF-313-01 — le dossier de preuves : choix, coupures annoncées, plafond, ordre du temps. */
class ReviewDossierTest {

    private static final Instant T0 = Instant.parse("2026-01-10T09:00:00Z");

    private static Piece old(String output, int minutes) {
        return new Piece("bash", T0.plusSeconds(60L * minutes), "liste", output, false, false);
    }

    @Test
    @DisplayName("une pièce ancienne sans rapport est écartée, une pièce qui parle du message est gardée")
    void keepsWhatSharesTheSubject() {
        ReviewDossier.Dossier dossier = ReviewDossier.of("Le ticket DEMO-12 est fermé.",
                List.of(old("rien à voir", 1), old("DEMO-12 ouvert", 2)), 10_000);

        assertThat(dossier.pieces()).isEqualTo(1);
        assertThat(dossier.text()).contains("DEMO-12 ouvert").contains("10/01/2026 10:02").doesNotContain("rien à voir");
        assertThat(dossier.cut()).isFalse();
    }

    @Test
    @DisplayName("les pièces de l'échange en cours sont gardées même sans mot commun, erreur annoncée")
    void keepsTheCurrentTurn() {
        ReviewDossier.Dossier dossier = ReviewDossier.of("Tout va bien.",
                List.of(new Piece("bash", T0, "ping", "timeout", true, true)), 10_000);

        assertThat(dossier.text()).contains("échange en cours").contains("EN ERREUR").contains("demande : ping");
    }

    @Test
    @DisplayName("ordre du temps, numéros continus")
    void chronological() {
        String text = ReviewDossier.of("DEMO-12", List.of(old("DEMO-12 ouvert", 1), old("DEMO-12 fermé", 9)), 10_000)
                .text();

        assertThat(text.indexOf("[P1]")).isLessThan(text.indexOf("ouvert"));
        assertThat(text.indexOf("ouvert")).isLessThan(text.indexOf("[P2]"));
        assertThat(text.indexOf("[P2]")).isLessThan(text.indexOf("fermé"));
    }

    @Test
    @DisplayName("une longue sortie est donnée par extraits : la ligne utile y est, la coupure est écrite")
    void excerptsSayWhatIsMissing() {
        StringBuilder output = new StringBuilder();
        for (int i = 0; i < 2_000; i++) {
            output.append(i == 1_200 ? "DEMO-12 expire bientôt\n" : "remplissage quelconque\n");
        }
        ReviewDossier.Dossier dossier = ReviewDossier.of("DEMO-12", List.of(old(output.toString(), 1)), 20_000);

        assertThat(dossier.text()).contains("DEMO-12 expire bientôt").contains(ReviewDossier.CUT);
        assertThat(dossier.text().length()).isLessThan(8_000);
        assertThat(dossier.cut()).isTrue();
    }

    @Test
    @DisplayName("une longue ligne unique (JSON) garde les fenêtres autour des mots du message")
    void longSingleLine() {
        String line = "x ".repeat(6_000) + "\"key\":\"DEMO-12\",\"status\":\"ouvert\"" + " y".repeat(6_000);

        assertThat(ReviewDossier.of("DEMO-12", List.of(old(line, 1)), 20_000).text())
                .contains("\"status\":\"ouvert\"").contains(ReviewDossier.CUT);
    }

    @Test
    @DisplayName("au plafond, la pièce la plus parlante reste et la coupe est signalée")
    void budget() {
        ReviewDossier.Dossier dossier = ReviewDossier.of("DEMO-12 et serveur alpha01",
                List.of(old("serveur " + "z ".repeat(1_500), 1), old("DEMO-12 alpha01 " + "z ".repeat(1_500), 2)),
                4_000);

        assertThat(dossier.pieces()).isEqualTo(1);
        assertThat(dossier.text()).contains("alpha01");
        assertThat(dossier.cut()).isTrue();
    }

    @Test
    @DisplayName("aucune preuve : dossier vide")
    void empty() {
        assertThat(ReviewDossier.of("DEMO-12", List.of(), 10_000)).isEqualTo(new ReviewDossier.Dossier("", 0, false));
    }
}
