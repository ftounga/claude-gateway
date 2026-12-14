package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.skills.SkillOutputContract;

/** F-301 / SF-301-02 — la sélection de sujets : transport, répartition, note, variable du contrôle. */
class SubjectSelectionTest {

    @Test
    void theSelectionTravelsWithTheTextAndIsStrippedWithTheOtherMarks() {
        String transported = SubjectSelection.attach("suivi du jour", List.of("alarm4tech", "waf"));

        assertThat(SubjectSelection.of(transported)).containsExactly("alarm4tech", "waf");
        assertThat(SubjectSelection.strip(transported)).isEqualTo("suivi du jour");
        // Le chemin commun de retrait des marques (« suite », carte Teams) retire aussi la sélection.
        String all = TeamsCardRef.attach(SubjectSelection.attach(ComplementFollowUp.forTransport("suivi du jour", true),
                List.of("alarm4tech", "waf")), UUID.randomUUID());
        assertThat(ComplementFollowUp.withoutMark(all)).isEqualTo("suivi du jour");
        assertThat(SubjectSelection.of(all)).containsExactly("alarm4tech", "waf");
    }

    @Test
    void noOrEmptySelectionLeavesTheTextUntouched() {
        assertThat(SubjectSelection.attach("suivi du jour", null)).isEqualTo("suivi du jour");
        assertThat(SubjectSelection.attach("suivi du jour", List.of())).isEqualTo("suivi du jour");
        assertThat(SubjectSelection.attach("suivi du jour", List.of(" ", ""))).isEqualTo("suivi du jour");
        assertThat(SubjectSelection.of("suivi du jour")).isNull();
    }

    @Test
    void theChoiceKeepsTheDeclaredOrderIgnoresCaseAndAlwaysFollowsTheLaunchSubject() {
        List<String> declared = List.of("alarm4tech", "vulnman", "reporting-securite", "waf");

        SubjectSelection.Choice choice = SubjectSelection.apply(declared, List.of("WAF", "alarm4tech", "inconnu"),
                "reporting-securite"::equals);

        assertThat(choice.followed()).containsExactly("alarm4tech", "reporting-securite", "waf");
        assertThat(choice.skipped()).containsExactly("vulnman");
        assertThat(choice.partial()).isTrue();
    }

    @Test
    void withoutSelectionAllSubjectsAreFollowed() {
        List<String> declared = List.of("alarm4tech", "vulnman");

        assertThat(SubjectSelection.apply(declared, null, s -> false).followed()).isEqualTo(declared);
        assertThat(SubjectSelection.apply(declared, List.of(), s -> false).partial()).isFalse();
        SubjectSelection.Choice unknown = SubjectSelection.apply(declared, List.of("inconnu"), s -> false);
        assertThat(unknown.followed()).isEqualTo(declared);
        assertThat(unknown.ignored()).isTrue();
        assertThat(SubjectSelection.aggregationNote(unknown)).isEmpty();
        assertThat(SubjectSelection.label(unknown)).isNull();
    }

    @Test
    void theAggregationNoteAndTheTraceSayWhatWasNotFollowed() {
        SubjectSelection.Choice choice = SubjectSelection.apply(List.of("alarm4tech", "vulnman", "waf"),
                List.of("alarm4tech"), s -> false);

        assertThat(SubjectSelection.aggregationNote(choice))
                .contains("suivi sur 1 sujets sur 3 (alarm4tech)")
                .contains("Non suivis aujourd'hui, sans passage et par son choix : vulnman, waf")
                .contains("« suivi sur 1 sujets sur 3 : alarm4tech ; non suivis aujourd'hui : vulnman, waf »");
        assertThat(SubjectSelection.label(choice)).isEqualTo("sujets choisis : 1 sur 3 · non suivis : vulnman, waf");
    }

    @Test
    void theControlCommandOnlyClaimsTheFollowedSubjects() {
        SkillOutputContract contract = new SkillOutputContract(
                "python3 ~/dev/r/controle_suivi.py --sujets={sujets}", "~/a/{date}.md", List.of());

        String value = SubjectSelection.commandValue(List.of("alarm4tech", "reporting-securite", "nom; rm -rf"));

        assertThat(value).isEqualTo("alarm4tech,reporting-securite");
        assertThat(SubjectSelection.unsafeNames(List.of("ok", "nom; rm -rf"))).containsExactly("nom; rm -rf");
        assertThat(contract.withSubjects(value).control())
                .isEqualTo("python3 ~/dev/r/controle_suivi.py --sujets=alarm4tech,reporting-securite");
        assertThat(contract.withSubjects(value).actionsFile()).isEqualTo("~/a/{date}.md");
        SkillOutputContract plain = new SkillOutputContract("python3 c.py", null, List.of());
        assertThat(plain.withSubjects(value)).isSameAs(plain);
    }

    @Test
    void aSubjectDesignatesATerminalByNameOrByTheLastFolderSegment() {
        assertThat(SubjectSelection.designates("Reporting-Securite", "reporting-securite", null)).isTrue();
        assertThat(SubjectSelection.designates("waf", "Pare-feu", "dev/clients/waf/")).isTrue();
        assertThat(SubjectSelection.designates("waf", "vulnman", "dev/vulnman")).isFalse();
    }
}
