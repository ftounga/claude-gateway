package fr.claudegateway.atelier.releve;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

/** F-314 / SF-314-01 — la sortie d'une commande, lue comme une liste : c'est la passerelle qui compte. */
class CountListingTest {

    @Test
    void onePerLineIgnoringBlanksCrlfAndDuplicates() {
        CountListing.Reading reading = CountListing.read("a.exemple.fr\r\n\r\nb.exemple.fr\r\na.exemple.fr\r\n");

        assertThat(reading.refused()).isFalse();
        assertThat(reading.elements()).extracting(CountListing.Element::text).containsExactly("a.exemple.fr", "b.exemple.fr");
        assertThat(reading.duplicates()).isEqualTo(1);
    }

    @Test
    void secondColumnGivesSubtotals() {
        CountListing.Reading reading = CountListing.read("a\touvert\nb\tfermé\nc\touvert\n");

        assertThat(CountListing.groups(reading.elements())).containsExactlyInAnyOrderEntriesOf(Map.of("ouvert", 2, "fermé", 1));
    }

    @Test
    void tooManyGroupsAreDetailsNotGroups() {
        String output = IntStream.range(0, 20).mapToObj(i -> "site" + i + "\t10.0.0." + i).collect(Collectors.joining("\n"));

        assertThat(CountListing.groups(CountListing.read(output).elements())).isEmpty();
        assertThat(CountListing.read(output).elements()).hasSize(20);
    }

    @Test
    void anEmptyOutputIsZeroElements() {
        assertThat(CountListing.read("\n").elements()).isEmpty();
        assertThat(CountListing.read(null).refused()).isFalse();
    }

    @Test
    void anErrorLineRefusesTheWholeCount() {
        for (String line : new String[] {"curl: (28) timed out", "Traceback (most recent call last):", "bash: jq: command not found",
                "cat: x.txt: No such file or directory", "ERROR: accès refusé"}) {
            CountListing.Reading reading = CountListing.read("a\n" + line);
            assertThat(reading.refused()).as(line).isTrue();
            assertThat(reading.refusal()).contains("ligne 2").doesNotContain(line);
        }
    }

    @Test
    void aTotalLineIsNotAnElement() {
        assertThat(CountListing.read("a\nb\nTotal : 2").refusal()).contains("ligne 3").contains("total");
        assertThat(CountListing.read("total-energies.exemple.fr\nerreurs.exemple.fr").refused()).isFalse();
    }

    @Test
    void beyondTheCapItIsRefusedNeverCut() {
        String output = IntStream.rangeClosed(0, CountListing.MAX_ELEMENTS).mapToObj(i -> "e" + i).collect(Collectors.joining("\n"));

        assertThat(CountListing.read(output).refused()).isTrue();
    }

    @Test
    void longElementsStayDistinctInTheTotal() {
        String prefix = "x".repeat(400);

        assertThat(CountListing.read(prefix + "1\n" + prefix + "2").elements()).hasSize(2);
    }

    @Test
    void jsonRoundTrip() {
        CountListing.Reading reading = CountListing.read("a\tg\nb");

        assertThat(CountListing.fromJson(CountListing.toJson(reading.elements()))).isEqualTo(reading.elements());
        assertThat(CountListing.fromJson("illisible")).isEmpty();
    }
}
