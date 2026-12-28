package fr.claudegateway.atelier.review;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.review.ReviewVerdict.Nature;

/** F-313 / SF-313-01 — la conclusion du relecteur : forme exigée, citations vérifiées. */
class ReviewVerdictTest {

    private static final String MESSAGE = "Il reste **7 sites** à migrer, l’accès est ouvert.";
    private static final String EVIDENCE = "[P1] bash\nsite-a à faire\nsite-b à faire\ntotal : 9 sites\n";
    private static final String REST = "Je n'ai pas pu vérifier l'accès.";

    private static String answer(String constats) {
        return "Je compte.\n===VERDICT===\n{\"constats\":[" + constats + "]}";
    }

    private static String constat(String nature, String passage, String preuve) {
        return "{\"nature\":\"" + nature + "\",\"passage\":\"" + passage + "\",\"preuve\":\"" + preuve
                + "\",\"source\":\"P1\",\"explication\":\"Neuf, pas sept.\"}";
    }

    private static ReviewVerdict parse(String answer) {
        return ReviewVerdict.parse(answer, MESSAGE, EVIDENCE, REST);
    }

    @Test
    @DisplayName("un constat cité des deux côtés est gardé, mise en forme et casse ignorées")
    void keepsASupportedFinding() {
        ReviewVerdict verdict = parse(answer(constat("CONTREDIT", "7 sites à migrer", "Total : 9 sites")));

        assertThat(verdict.readable()).isTrue();
        assertThat(verdict.worst()).isEqualTo(Nature.CONTREDIT);
        assertThat(verdict.findings()).singleElement().satisfies(finding -> {
            assertThat(finding.source()).isEqualTo("P1");
            assertThat(finding.explication()).isEqualTo("Neuf, pas sept.");
        });
        assertThat(ReviewVerdict.findingsFrom(verdict.findingsJson())).isEqualTo(verdict.findings());
    }

    @Test
    @DisplayName("plusieurs extraits séparés par « … » doivent tous exister")
    void severalExcerpts() {
        assertThat(parse(answer(constat("CONTREDIT", "7 sites", "site-a à faire … site-b à faire"))).findings())
                .hasSize(1);
        assertThat(parse(answer(constat("CONTREDIT", "7 sites", "site-a à faire … site-z à faire"))).findings())
                .isEmpty();
    }

    @Test
    @DisplayName("passage ou preuve inventés, nature inconnue, preuve vide : écartés et comptés")
    void discardsWhatIsNotQuoted() {
        ReviewVerdict verdict = parse(answer(constat("CONTREDIT", "8 sites", "total : 9 sites") + ","
                + constat("CONTREDIT", "7 sites", "total : 12 sites") + ","
                + constat("AUTRE", "7 sites", "total : 9 sites") + ","
                + constat("CONTREDIT", "7 sites", "")));

        assertThat(verdict.readable()).isTrue();
        assertThat(verdict.worst()).isEqualTo(Nature.RIEN);
        assertThat(verdict.discarded()).isEqualTo(4);
    }

    @Test
    @DisplayName("la parole de l'agent n'appuie qu'une réserve absente")
    void theRestOnlySupportsAMissingReserve() {
        String quote = "Je n'ai pas pu vérifier l'accès";
        assertThat(parse(answer(constat("RESERVE_ABSENTE", "l'accès est ouvert", quote))).worst())
                .isEqualTo(Nature.RESERVE_ABSENTE);
        assertThat(parse(answer(constat("CONTREDIT", "l'accès est ouvert", quote))).worst()).isEqualTo(Nature.RIEN);
    }

    @Test
    @DisplayName("aucun constat : relu, rien à signaler")
    void nothing() {
        assertThat(parse(answer(""))).isEqualTo(new ReviewVerdict(true, java.util.List.of(), 0));
    }

    @Test
    @DisplayName("sans marqueur, sans JSON ou JSON cassé : illisible, jamais « rien »")
    void unreadable() {
        assertThat(parse(null).readable()).isFalse();
        assertThat(parse("Rien à signaler.").readable()).isFalse();
        assertThat(parse("===VERDICT===\nAUCUN").readable()).isFalse();
        assertThat(parse("===VERDICT===\n{\"constats\":[}").readable()).isFalse();
        assertThat(parse("===VERDICT===\n{\"autre\":1}").readable()).isFalse();
    }
}
