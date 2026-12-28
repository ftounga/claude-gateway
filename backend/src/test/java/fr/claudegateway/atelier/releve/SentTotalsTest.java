package fr.claudegateway.atelier.releve;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.sends.MessageBlocks;

/** F-314 / SF-314-02 — quels messages partis portaient un ancien total, et ce qui est proposé. Données fictives. */
class SentTotalsTest {

    private static final String SUBJECT = "sites de prod joignables en direct";
    private static final String OLD = "Il reste 10 sites de prod joignables en direct.";

    private static SentTotals.Sent sent(String to, String at, String body) {
        return new SentTotals.Sent(UUID.randomUUID(), to, OffsetDateTime.parse(at), body);
    }

    private static DatedCount now(int total) {
        return CountCheckTest.count(SUBJECT, "2026-12-23T09:39:00Z", CountCheckTest.sites(total));
    }

    /** Un relevé d'alors, compté autrement. */
    private static DatedCount then(int total) {
        DatedCount count = CountCheckTest.count(SUBJECT, "2026-12-21T09:00:00Z", CountCheckTest.sites(total));
        count.setCommand("./autre.sh");
        return count;
    }

    private static List<SentTotals.Outdated> find(DatedCount now, List<DatedCount> before, SentTotals.Sent... sent) {
        List<DatedCount> all = new java.util.ArrayList<>(List.of(now));
        all.addAll(before);
        return SentTotals.find(List.of(now), all, List.of(sent));
    }

    @Test
    void theOldTotalIsFoundAndTheCorrectionProposed() {
        List<SentTotals.Outdated> found = find(now(14), List.of(then(10)), sent("Paul Martin", "2026-12-21T09:43:00Z", OLD));

        String section = SentTotals.section(found, "Voici le relevé.");
        assertThat(section).contains("**Déjà envoyé avec un ancien total**")
                .contains("à Paul Martin, le 21/12 à 10:43 : « 10 sites », le relevé du 23/12/2026 à 10:39 en compte 14");
        MessageBlocks.Block block = MessageBlocks.parse(section).get(0);
        assertThat(block.recipient()).isEqualTo("Paul Martin");
        assertThat(block.body()).contains("Rectification de mon message du 21/12 à 10:43").contains("« 10 sites »")
                .contains("en compte 14").doesNotContain("liste.sh").doesNotContain("code HTTP");
    }

    @Test
    void aTotalThatWasRightThenIsNotAnError() {
        DatedCount same = CountCheckTest.count(SUBJECT, "2026-12-21T09:00:00Z", CountCheckTest.sites(10));

        assertThat(find(now(14), List.of(same), sent("Paul", "2026-12-21T09:43:00Z", OLD))).isEmpty();
        assertThat(find(now(14), List.of(then(10)), sent("Paul", "2026-12-21T09:43:00Z", OLD))).hasSize(1);

        // Le même critère réécrit avec une autre casse reste la même méthode (comme l'écart entre deux relevés).
        same.setCriteria("  code http AUTRE que 000");
        assertThat(find(now(14), List.of(same), sent("Paul", "2026-12-21T09:43:00Z", OLD))).isEmpty();
    }

    @Test
    void aPartOrAnotherSubjectIsNotAnOldTotal() {
        assertThat(find(now(14), List.of(then(10)),
                sent("Paul", "2026-12-21T09:43:00Z", "J'ai fermé 2 des sites de prod joignables en direct."),
                sent("Paul", "2026-12-21T09:44:00Z", "Les 40 LB sont en blocage."),
                sent("Paul", "2026-12-21T09:45:00Z", "Relance pour 12 sites."),
                sent("Paul", "2026-12-21T09:46:00Z", "14 sites de prod joignables en direct, dont 10 sites connus."))).isEmpty();
    }

    /** Mesuré sur de vrais messages : les mots seuls trompent, ils ne suffisent jamais à rédiger une rectification. */
    @Test
    void withoutACountAtTheTimeTheMessageIsOnlyToBeChecked() {
        String section = SentTotals.section(find(now(14), List.of(), sent("Paul", "2026-12-21T09:43:00Z", OLD)), "");

        assertThat(section).contains("à Paul").contains("à vérifier : aucun relevé à l'époque").doesNotContain("```");
        assertThat(find(now(14), List.of(),
                sent("Paul", "2026-12-21T09:43:00Z", "Les 40 sites de prod sont protégés."),
                sent("Paul", "2026-12-21T09:43:00Z", "15 sites de prod sur 65 sont joignables en direct."),
                sent("Paul", "2026-12-21T09:43:00Z", "Les 3 sites de prod joignables en direct sont connus."))).isEmpty();
    }

    @Test
    void aMessageAlreadyCorrectedToTheSamePersonIsLeftAlone() {
        SentTotals.Sent old = sent("Paul", "2026-12-21T09:43:00Z", OLD);
        List<DatedCount> before = List.of(then(10));
        String right = "En fait 14 sites de prod joignables en direct.";

        assertThat(find(now(14), before, old, sent("paul", "2026-12-22T09:43:00Z", right))).isEmpty();
        assertThat(find(now(14), before, old, sent("Léa", "2026-12-22T09:43:00Z", right))).hasSize(1);
    }

    @Test
    void theAgentsOwnCorrectionIsNotDoubled() {
        List<SentTotals.Outdated> found = find(now(14), List.of(then(10)), sent("Paul", "2026-12-21T09:43:00Z", OLD));

        String section = SentTotals.section(found,
                "```message\nÀ : Paul\nRectification : 14 sites de prod joignables en direct.\n```");

        assertThat(section).contains("à Paul").doesNotContain("```");
    }

    @Test
    void anEnglishMessageIsCorrectedInEnglishAndAnUnknownRecipientIsSaid() {
        DatedCount before = CountCheckTest.count("published LBs", "2026-12-21T09:00:00Z", CountCheckTest.sites(10));
        before.setCriteria("every namespace");
        List<SentTotals.Outdated> found = SentTotals.find(List.of(CountCheckTest.count("published LBs", "2026-12-23T09:39:00Z",
                CountCheckTest.sites(12))), List.of(before), List.of(sent(null, "2026-12-21T09:43:00Z", "The 10 published LBs are fine.")));

        assertThat(SentTotals.section(found, "")).contains("destinataire non indiqué").doesNotContain("À :")
                .contains("Correction to my message of 21 December at 10:43").contains("gives 12 (published LBs)");
    }

    @Test
    void atMostThreeProposalsAllNamed() {
        SentTotals.Sent[] five = IntStream.range(0, 5).mapToObj(i -> sent("P" + i, "2026-12-21T09:43:00Z", OLD))
                .toArray(SentTotals.Sent[]::new);

        String section = SentTotals.section(find(now(14), List.of(then(10)), five), "");

        assertThat(MessageBlocks.parse(section)).hasSize(3);
        assertThat(section).contains("- à P0").contains("- à P4");
        assertThat(SentTotals.section(List.of(), "")).isEmpty();
    }
}
