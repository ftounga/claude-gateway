package fr.claudegateway.atelier.factcheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** F-312 / SF-312-03 — un constat demande deux voies et un témoin, ou une réserve. */
class FindingsTest {

    private static final String CURL = "curl -I https://app.example.fr";
    private static final String CONFIG = "aws wafv2 list-web-acls";
    private static final String WITNESS = "curl -I https://192.0.2.1 # témoin";

    @Test
    @DisplayName("tournure et cible dans la même phrase : un constat")
    void claims() {
        for (String body : List.of("Le site est fermé.", "app.example.fr reste ouvert.", "3 ALB sans WAF.",
                "L'API est encore joignable.", "10.1.2.3 ne répond plus.", "The origin is still reachable.",
                "Le port 80 est corrigé.")) {
            assertThat(Findings.unsupported("Bonjour,\n" + body, List.of(CURL))).as(body).isEqualTo(body);
        }
    }

    @Test
    @DisplayName("ni question, ni réserve écrite, ni phrase sans cible ou sans constat")
    void notClaims() {
        for (String body : List.of("Le site est fermé ?", "Le site est fermé, à confirmer hors réseau.",
                "J'ai ouvert le ticket.", "La réunion est ouverte à tous.", "Tu peux regarder l'API demain.",
                "Voir [le ticket](https://jira.example.com/x) : c'est noté.")) {
            assertThat(Findings.unsupported(body, List.of())).as(body).isNull();
        }
    }

    @Test
    @DisplayName("deux voies et un témoin étayent ; une voie, ou aucun témoin, non")
    void support() {
        String body = "Le site est fermé.";
        assertThat(Findings.unsupported(body, List.of(CURL, CONFIG, WITNESS))).isNull();
        assertThat(Findings.unsupported(body, List.of(CURL, CURL + " --proxy http://p:3128", WITNESS))).isNull();
        assertThat(Findings.unsupported(body, List.of(CURL, CURL))).isNotNull();
        assertThat(Findings.unsupported(body, List.of(CURL, CONFIG))).isNotNull();
        assertThat(Findings.unsupported(body, List.of(CURL, WITNESS))).isNotNull();
        assertThat(Findings.unsupported(body, List.of("cat temoin.txt", "ls"))).isNotNull();
    }

    @Test
    @DisplayName("phrase rapportée bornée")
    void bounded() {
        assertThat(Findings.unsupported("Le site est fermé " + "x".repeat(300), List.of()))
                .hasSize(Findings.MAX_CHARS + 1).endsWith("…");
    }
}
