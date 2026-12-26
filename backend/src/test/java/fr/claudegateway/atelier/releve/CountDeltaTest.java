package fr.claudegateway.atelier.releve;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

/** F-314 / SF-314-01 — l'écart entre deux relevés du même objet. Données fictives. */
class CountDeltaTest {

    private static final String CRITERIA = "code HTTP autre que 000";
    private static final String COMMAND = "./liste.sh";
    private static final DatedCount BEFORE = CountCheckTest.count("sites ouverts", "2026-12-21T09:00:00Z", "a.fr", "b.fr", "c.fr");

    private static CountDelta between(String criteria, String command, String... elements) {
        return CountDelta.between(BEFORE, criteria, command, CountListing.read(String.join("\n", elements)).elements());
    }

    @Test
    void theFirstCountHasNoDelta() {
        assertThat(CountDelta.between(null, CRITERIA, COMMAND, List.of())).isSameAs(CountDelta.FIRST);
    }

    @Test
    void sameMethodAndOtherElementsIsAnEvolution() {
        CountDelta delta = between(CRITERIA, COMMAND, "a.fr", "b.fr", "d.fr", "e.fr");

        assertThat(delta.kind()).isEqualTo(CountDelta.Kind.EVOLUTION);
        assertThat(delta.describe()).isEqualTo("+ 2 ajoutés (d.fr, e.fr) ; − 1 retiré (c.fr) ; mêmes critères ; même commande");
    }

    @Test
    void anotherCriterionOrCommandIsSaid() {
        assertThat(between("code 200", COMMAND, "a.fr").kind()).isEqualTo(CountDelta.Kind.METHOD);
        assertThat(between("code 200", COMMAND, "a.fr").describe()).contains("critères changés ; même commande");
        assertThat(between(CRITERIA, "./autre.sh", "a.fr").kind()).isEqualTo(CountDelta.Kind.METHOD);
        assertThat(between("Code  HTTP autre que 000", COMMAND, "c.fr", "b.fr", "a.fr").describe())
                .isEqualTo("mêmes éléments ; mêmes critères ; même commande");
    }

    @Test
    void aLongListIsCutAndSaysHowManyAreLeft() {
        assertThat(CountDelta.named(IntStream.range(0, 20).mapToObj(i -> "s" + i).toList())).endsWith("s14, et 5 autres");
    }
}
