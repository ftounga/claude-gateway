package fr.claudegateway.atelier.skills;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** F-275 / SF-275-01 — les déclencheurs déclarés dans l'en-tête d'un skill, sans configuration. */
public class SkillTriggersTest {

    /** L'en-tête réel du skill de poste suivi-hebdo (EDENRED), lu en prod le 2026-11-21. */
    static final String SUIVI_HEBDO = """
            ---
            description: Point hebdo des remédiations Critical/High (Alarm4Tech, lot secrets, VulnMan) : relevé, \
            registre, escalades, dashboards PNG du comité, vérification au dashboard ALARM. Déclenché par « point \
            hebdo », « suivi du jour » ou « prépare le comité ».
            ---

            # suivi-hebdo

            ## Chaque jour : « suivi du jour » (5 minutes)
            """;

    /**
     * SF-275-04 (besoin a94a236f) — le début réel du skill de sujet tour-tickets (data-platform), lu en prod le
     * 2026-12-07 : en-tête {@code description} seul, titre, puis « Déclenché par » en ligne 7 du fichier.
     */
    public static final String TOUR_TICKETS = """
            ---
            description: Tour complet des tickets LDIC : relevé live, tri, commentaires et relances, backlog prenable, \
            puis LIVRAISON de bout en bout dans le même fil (3 au plus par tour, reprise depuis STATE.md).
            ---

            # Tour des tickets LDIC

            Déclenché par « Tour des tickets », « Tour des tickets : relances », « Tour des tickets : backlog ».

            Options : **complet** (défaut), **relances**, **backlog**. Le clic vaut demande.

            ## 0. Cadre du tour

            - **Hors chantier sur le clic** : appeler d'abord `geste_hors_chantier` avec les mots exacts de la phrase \
            déclenchante, l'objet « Tour des tickets LDIC ».
            """;

    @Test
    void theRealTourTicketsBodyLineDeclaresItsThreeTriggers() {
        assertThat(TOUR_TICKETS.lines().toList().get(6)).startsWith("Déclenché par « Tour des tickets »");

        SkillLaunch launch = SkillTriggers.parse(TOUR_TICKETS);

        assertThat(launch.triggers())
                .containsExactly("Tour des tickets", "Tour des tickets : relances", "Tour des tickets : backlog");
        assertThat(launch.subject()).isNull();
        assertThat(launch.send()).isFalse();
    }

    @Test
    void theHeaderStillWinsOverTheBody() {
        assertThat(SkillTriggers.parse("---\ndeclencheurs: a, b\n---\nDéclenché par « c ».\n").triggers())
                .containsExactly("a", "b");
        assertThat(SkillTriggers.parse(SUIVI_HEBDO.replace("# suivi-hebdo", "# x\nDéclenché par « autre ».")).triggers())
                .containsExactly("point hebdo", "suivi du jour", "prépare le comité");
    }

    @Test
    void aBodyAnnounceInTheMiddleOfASentenceDeclaresNothing() {
        assertThat(SkillTriggers.parse("---\ndescription: x\n---\nAppeler avec la phrase déclenchante « a ».\n")
                .declared()).isFalse();
    }

    @Test
    void aBodyAnnounceInACodeBlockOrTooFarDeclaresNothing() {
        assertThat(SkillTriggers.parse("---\ndescription: x\n---\n```\nDéclenché par « a ».\n```\n").declared())
                .isFalse();
        StringBuilder far = new StringBuilder("---\ndescription: x\n---\n");
        for (int i = 0; i < SkillTriggers.MAX_BODY_LINES; i++) {
            far.append("ligne ").append(i).append('\n');
        }
        far.append("Déclenché par « a ».\n");
        assertThat(SkillTriggers.parse(far.toString()).declared()).isFalse();
    }

    @Test
    void aQuotedOrBoldBodyAnnounceIsRead() {
        assertThat(SkillTriggers.parse("---\ndescription: x\n---\n> **Déclenché par** « a » ou \"b\".\n").triggers())
                .containsExactly("a", "b");
        assertThat(SkillTriggers.parse("---\n---\n- Triggers: \"weekly review\"\n").triggers())
                .containsExactly("weekly review");
    }

    @Test
    void theRealSuiviHebdoHeaderDeclaresItsThreeTriggers() {
        SkillLaunch launch = SkillTriggers.parse(SUIVI_HEBDO);

        assertThat(launch.triggers()).containsExactly("point hebdo", "suivi du jour", "prépare le comité");
        assertThat(launch.subject()).isNull();
        assertThat(launch.send()).isFalse();
    }

    @Test
    void anInlineListKeyIsRead() {
        SkillLaunch launch = SkillTriggers.parse("---\ndescription: x\ndeclencheurs: [point hebdo, après comité]\n---\n");

        assertThat(launch.triggers()).containsExactly("point hebdo", "après comité");
    }

    @Test
    void aYamlListAndTheSubjectAndClickKeysAreRead() {
        SkillLaunch launch = SkillTriggers.parse("""
                ---
                description: Suivi.
                déclencheurs:
                  - « suivi du jour »
                  - point hebdo
                sujet: reporting-securite
                clic: envoyer
                ---
                """);

        assertThat(launch.triggers()).containsExactly("suivi du jour", "point hebdo");
        assertThat(launch.subject()).isEqualTo("reporting-securite");
        assertThat(launch.send()).isTrue();
    }

    @Test
    void anEnglishTriggersKeyWithCommasIsRead() {
        assertThat(SkillTriggers.parse("---\ntriggers: weekly review, daily check\n---\n").triggers())
                .containsExactly("weekly review", "daily check");
    }

    @Test
    void straightQuotesAfterTheAnnounceWordAreRead() {
        assertThat(SkillTriggers.parse("---\ndescription: Revue \"hors\" sujet. Se lance par \"revue MR\".\n---\n")
                .triggers()).containsExactly("revue MR");
    }

    @Test
    void aDescriptionWithoutAnnounceWordDeclaresNothing() {
        assertThat(SkillTriggers.parse("---\ndescription: Rédige un « ticket » Jira.\n---\n").declared()).isFalse();
    }

    @Test
    void aSkillWithoutFrontMatterDeclaresNothingEvenWithQuotes() {
        assertThat(SkillTriggers.parse("# x\nDéclenché par « point hebdo ».").declared()).isFalse();
        assertThat(SkillTriggers.parse(null)).isEqualTo(SkillLaunch.NONE);
    }

    @Test
    void triggersAreDeduplicatedAndCappedAtFive() {
        SkillLaunch launch = SkillTriggers.parse(
                "---\ndeclencheurs: a, A, b, c, d, e, f\n---\n");

        assertThat(launch.triggers()).containsExactly("a", "b", "c", "d", "e");
    }
}
