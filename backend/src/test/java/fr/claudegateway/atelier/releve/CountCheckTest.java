package fr.claudegateway.atelier.releve;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.releve.CountCheck.Status;

/** F-314 / SF-314-01 — le verdict de chaque compte face aux relevés datés. Données fictives. */
class CountCheckTest {

    private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");
    private static final String SUBJECT = "sites de prod joignables en direct";

    static DatedCount count(String subject, String takenAt, String... elements) {
        return DatedCount.builder().id(UUID.randomUUID()).subject(subject).criteria("code HTTP autre que 000").command("./liste.sh")
                .total(elements.length).elements(CountListing.toJson(CountListing.read(String.join("\n", elements)).elements()))
                .changeKind(CountDelta.Kind.FIRST).takenAt(OffsetDateTime.parse(takenAt)).build();
    }

    static String[] sites(int n) {
        return IntStream.rangeClosed(1, n).mapToObj(i -> "site" + i + ".exemple.fr").toArray(String[]::new);
    }

    private static CountCheck.Verdict check(String body, List<DatedCount> counts, String... said) {
        return CountCheck.check("Voici :\n\n```message\nÀ : Paul\n" + body + "\n```", counts, Arrays.asList(said), 5, 60, NOW);
    }

    private static List<Status> statuses(CountCheck.Verdict verdict) {
        return verdict.blocks().stream().flatMap(b -> b.findings().stream()).map(CountCheck.Finding::status).toList();
    }

    @Test
    void theTotalOfAFreshCountIsBacked() {
        CountCheck.Verdict verdict = check("Il reste 9 sites joignables en direct.",
                List.of(count(SUBJECT, "2026-12-23T09:30:00Z", sites(9))));

        assertThat(statuses(verdict)).containsExactly(Status.BACKED);
        assertThat(verdict.hasIssues()).isFalse();
        assertThat(CountCheck.banner(verdict)).isEmpty();
    }

    @Test
    void withoutAnyCountTheTotalIsMissing() {
        CountCheck.Verdict verdict = check("Il y a 75 candidats à clore.", List.of());

        assertThat(statuses(verdict)).containsExactly(Status.MISSING);
        assertThat(CountCheck.relaunchMessage(verdict)).contains("75 candidats").contains("releve {objet, criteres}");
        assertThat(CountCheck.banner(verdict)).contains("**Total sans relevé**").contains("message n° 1 à Paul");
    }

    @Test
    void anotherTotalForTheSameSubjectIsContradicted() {
        CountCheck.Verdict verdict = check("Il reste 10 sites joignables en direct.",
                List.of(count(SUBJECT, "2026-12-23T09:30:00Z", sites(9))));

        assertThat(statuses(verdict)).containsExactly(Status.CONTRADICTED);
        assertThat(CountCheck.banner(verdict)).contains(": 9, relevé le 23/12/2026 à 10:30");
    }

    @Test
    void theTotalOfASupersededCountIsRefusedUnlessDated() {
        List<DatedCount> counts = List.of(count(SUBJECT, "2026-12-23T09:30:00Z", sites(9)),
                count(SUBJECT, "2026-12-21T05:40:00Z", sites(10)));

        assertThat(statuses(check("10 sites joignables en direct.", counts))).containsExactly(Status.CONTRADICTED);
        assertThat(statuses(check("10 sites joignables en direct le 21/12.\n9 sites aujourd'hui.", counts)))
                .containsExactly(Status.BACKED, Status.BACKED);
    }

    @Test
    void anOldCountIsStaleUnlessTheMessageDatesIt() {
        List<DatedCount> counts = List.of(count(SUBJECT, "2026-12-22T09:30:00Z", sites(9)));

        assertThat(statuses(check("9 sites joignables en direct.", counts))).containsExactly(Status.STALE);
        assertThat(statuses(check("Relevé du 22/12 : 9 sites joignables en direct.", counts))).containsExactly(Status.BACKED);
    }

    @Test
    void groupsBackSubtotals() {
        List<DatedCount> counts = List.of(count("candidats à clore", "2026-12-23T09:30:00Z",
                "T-1\tdate dépassée", "T-2\tdate dépassée", "T-3\tdate dépassée", "T-4\tdate dépassée", "T-5\tdate dépassée",
                "T-6\tsans date"));

        assertThat(statuses(check("6 candidats à clore, dont 5 dates dépassées.", counts)))
                .containsExactly(Status.BACKED, Status.BACKED);
    }

    @Test
    void whatTheUserSaidIsAccepted() {
        assertThat(statuses(check("Les 14 connexions restent.", List.of(), "il a demandé les 14 connexions")))
                .containsExactly(Status.SAID);
    }

    @Test
    void smallCountsOnlyWhenAnotherTotalContradictsThem() {
        List<DatedCount> counts = List.of(count(SUBJECT, "2026-12-23T09:30:00Z", sites(9)));

        assertThat(statuses(check("Les 3 LB sont éteints.", counts))).isEmpty();
        assertThat(statuses(check("3 des sites de prod joignables en direct sont à moi.", counts))).isEmpty();
        assertThat(statuses(check("Il reste 4 sites de prod joignables en direct.", counts))).containsExactly(Status.CONTRADICTED);
    }

    @Test
    void aListThatForgetsElementsIsReported() {
        List<DatedCount> counts = List.of(count(SUBJECT, "2026-12-23T09:30:00Z", sites(6)));
        String five = Arrays.stream(sites(5)).map(s -> "- " + s).collect(Collectors.joining("\n"));

        CountCheck.Verdict verdict = check("Les 6 sites joignables en direct :\n" + five, counts);

        assertThat(statuses(verdict)).containsExactly(Status.BACKED, Status.INCOMPLETE);
        assertThat(CountCheck.banner(verdict)).contains("oublie 1 élément(s)").contains("site6.exemple.fr");
        assertThat(statuses(check("Les 6 sites joignables en direct, dont :\n" + five, counts))).containsExactly(Status.BACKED);
        assertThat(statuses(check("Les 6 sites joignables en direct :\n" + five + "\n- site6.exemple.fr", counts)))
                .containsExactly(Status.BACKED);
    }

    @Test
    void nothingOutsideMessageBlocks() {
        assertThat(CountCheck.check("Il y a 75 candidats.", List.of(), List.of(), 5, 60, NOW)).isEqualTo(CountCheck.Verdict.EMPTY);
    }

    @Test
    void theReportCarriesTheSourceNextToTheFactCheck() throws Exception {
        CountCheck.Verdict verdict = check("Il reste 9 sites joignables en direct.",
                List.of(count(SUBJECT, "2026-12-23T09:30:00Z", sites(9))));

        JsonNode report = new ObjectMapper().readTree(CountCheck.attachTo(
                "{\"x\":1,\"factCheck\":{\"blocks\":[{\"index\":0,\"unverified\":[]}]}}", verdict));

        assertThat(report.path("x").asInt()).isEqualTo(1);
        assertThat(report.at("/factCheck/blocks")).hasSize(1);
        assertThat(report.at("/factCheck/blocks/0/unverified").isArray()).isTrue();
        JsonNode source = report.at("/factCheck/blocks/0/counts/0/releve");
        assertThat(source.path("total").asInt()).isEqualTo(9);
        assertThat(source.path("command").asText()).isEqualTo("./liste.sh");
        assertThat(source.path("elements")).hasSize(9);
        assertThat(source.path("moreElements").asInt()).isZero();
        assertThat(source.has("change")).isFalse();
        assertThat(CountCheck.attachTo("{\"x\":1}", CountCheck.Verdict.EMPTY)).isEqualTo("{\"x\":1}");
        assertThat(CountCheck.mergeInto(null, CountCheck.Verdict.EMPTY)).isNull();
    }

    @Test
    void theReportSaysTheChangeAndHowManyElementsAreNotShown() {
        DatedCount large = count(SUBJECT, "2026-12-23T09:30:00Z", sites(203));
        large.setChangeNote("relevé du 21/12/2026 à 06:40 (200) : + 3 ajoutés");

        JsonNode source = CountCheck.mergeInto(null, check("Il reste 203 sites joignables en direct.", List.of(large)))
                .at("/blocks/0/counts/0/releve");

        assertThat(source.path("change").asText()).endsWith("+ 3 ajoutés");
        assertThat(source.path("elements")).hasSize(200);
        assertThat(source.path("moreElements").asInt()).isEqualTo(3);
    }
}
