package fr.claudegateway.atelier.skills;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

/** F-296 / SF-296-06 — l'en-tête {@code sortie:} et le contrôle mécanique de la réponse. */
class OutputContractCheckTest {

    private static final String SKILL = """
            ---
            name: suivi-hebdo
            description: Suivi. Déclenché par « suivi du jour ».
            sortie:
              controle: python3 ~/dev/reporting-securite/notes/registre/controle_suivi.py
              actions: ~/dev/reporting-securite/livrables/{date}/actions-franck.md
              pages: [Vue 360 sécurité, Dossier]
            clic: envoyer
            ---
            # Suivi
            """;

    private static final SkillOutputContract CONTRACT = SkillOutputContract.parse(SKILL).orElseThrow();

    private static OutputContractCheck.Facts facts(String reply, Integer exit, String actions, List<String> pages,
            List<String> outputs, List<String> open) {
        return new OutputContractCheck.Facts(reply, exit, null, "actions.md", actions, null, pages, outputs, open);
    }

    @Test
    void the_header_declares_the_control_the_actions_file_and_the_pages() {
        assertThat(CONTRACT.control()).isEqualTo("python3 ~/dev/reporting-securite/notes/registre/controle_suivi.py");
        assertThat(CONTRACT.actionsFileFor(LocalDate.of(2026, 12, 10)))
                .isEqualTo("~/dev/reporting-securite/livrables/2026-12-10/actions-franck.md");
        assertThat(CONTRACT.pages()).containsExactly("Vue 360 sécurité", "Dossier");
    }

    @Test
    void pages_can_be_a_yaml_list_and_no_sortie_means_no_contract() {
        SkillOutputContract listed = SkillOutputContract.parse("---\nsortie:\n  pages:\n    - Vue 360\n    - Dossier\n"
                + "autre: x\n---\n").orElseThrow();
        assertThat(listed.pages()).containsExactly("Vue 360", "Dossier");
        assertThat(SkillOutputContract.parse("---\nname: x\ndescription: y\n---\n# x")).isEmpty();
        assertThat(SkillOutputContract.parse("# pas d'en-tête")).isEmpty();
    }

    @Test
    void the_10_12_answer_fails_the_contract_on_every_point() {
        String actions = """
                # Actions du 10/12
                message : AppSec RH — SECU-1597 et SECU-1598 non assignés
                message : E.B. — AA2 Skynet en retard
                relance : SIP-10703 J.J.
                porteur : AA4 — 20 applications sans porteur
                """;
        String reply = "**Pour toi**\n- Aucun message à envoyer ce jour.\n";

        List<String> kos = OutputContractCheck.kos(CONTRACT, facts(reply, 1, actions, List.of(),
                List.of("curl: HTTP/1.1 401 Unauthorized"), List.of("Relancer D.V. sur ECS-1838")));

        assertThat(kos).hasSize(9);
        assertThat(kos.get(0)).contains("code de sortie 1");
        assertThat(kos).anySatisfy(ko -> assertThat(ko).startsWith("message attendu").contains("SECU-1597"));
        assertThat(kos).anySatisfy(ko -> assertThat(ko).startsWith("message attendu").contains("AA2"));
        assertThat(kos).anySatisfy(ko -> assertThat(ko).startsWith("action absente").contains("SIP-10703"));
        assertThat(kos).anySatisfy(ko -> assertThat(ko).startsWith("action absente").contains("AA4"));
        assertThat(kos).anySatisfy(ko -> assertThat(ko).contains("page « Vue 360 sécurité »"));
        assertThat(kos).anySatisfy(ko -> assertThat(ko).contains("page « Dossier »"));
        assertThat(kos).anySatisfy(ko -> assertThat(ko).contains("non concluant"));
        assertThat(kos).anySatisfy(ko -> assertThat(ko).contains("ECS-1838"));
    }

    @Test
    void an_answer_that_keeps_the_contract_has_no_ko() {
        String actions = """
                message : AppSec RH — SECU-1597 et SECU-1598 non assignés
                relance : SIP-10703 J.J.
                """;
        String reply = """
                **Fait** : relance SIP-10703 postée.
                **Non concluant** : SIP-11464, jeton expiré.
                ```message
                À : AppSec RH
                SECU-1597 et SECU-1598 ne sont pas assignés.
                ```
                ECS-1838 : relance faite à D.V.
                """;

        List<String> kos = OutputContractCheck.kos(CONTRACT, facts(reply, 0, actions,
                List.of("Vue 360 sécurité", "Dossier comité 16/12"), List.of("HTTP/1.1 403 Forbidden"),
                List.of("Relancer D.V. sur ECS-1838", "Une attente sans clé")));

        assertThat(kos).isEmpty();
    }

    @Test
    void an_unlaunchable_control_or_an_unreadable_file_is_a_ko() {
        OutputContractCheck.Facts facts = new OutputContractCheck.Facts("ok", null, "poste hors ligne", "a.md", null,
                "absent", List.of("Vue 360 sécurité", "Dossier"), List.of(), List.of());

        assertThat(OutputContractCheck.kos(CONTRACT, facts))
                .containsExactly("contrôle « " + CONTRACT.control() + " » non lancé : poste hors ligne",
                        "fichier d'actions « a.md » illisible : absent");
    }

    @Test
    void relaunch_and_banner_list_the_kos() {
        assertThat(OutputContractCheck.relaunchMessage(List.of("A", "B"))).contains("- A\n- B\n");
        assertThat(OutputContractCheck.incompleteBanner(List.of("A"))).contains("**INCOMPLET — contrôle de sortie**")
                .contains("(1 écart(s))").contains("- A");
    }

    // ------------------------------------------------------------------ F-296 / SF-296-07

    private static final String MODES = """
            ---
            name: suivi
            sortie:
              suivi du jour: {controle: python3 ~/r/controle.py, actions: ~/r/{date}/actions.md, pages: [Vue 360]}
              « point hebdo »:
                controle: python3 ~/r/controle.py
                pages:
                  - Vue 360
                  - Dossier du comité
            sujets: [a]
            ---
            # Suivi
            """;

    @Test
    void each_trigger_has_its_own_contract_and_an_absent_trigger_has_none() {
        SkillOutputContract day = SkillOutputContract.parse(MODES, "Suivi  du jour").orElseThrow();
        assertThat(day.control()).isEqualTo("python3 ~/r/controle.py");
        assertThat(day.actionsFileFor(LocalDate.of(2026, 12, 11))).isEqualTo("~/r/2026-12-11/actions.md");
        assertThat(day.pages()).containsExactly("Vue 360");
        SkillOutputContract weekly = SkillOutputContract.parse(MODES, "point hebdo").orElseThrow();
        assertThat(weekly.actionsFile()).isNull();
        assertThat(weekly.pages()).containsExactly("Vue 360", "Dossier du comité");
        assertThat(SkillOutputContract.parse(MODES, "après comité")).isEmpty();
        assertThat(SkillOutputContract.parse(MODES, null)).isEmpty();
        assertThat(SkillOutputContract.triggers(MODES)).containsExactly("suivi du jour", "point hebdo");
    }

    @Test
    void the_global_form_applies_to_every_trigger_and_to_slash_but_a_trigger_contract_wins() {
        String mixed = "---\nsortie:\n  pages: [Vue 360]\n  point hebdo: {pages: [Dossier]}\n---\n";
        assertThat(SkillOutputContract.parse(mixed, null).orElseThrow().pages()).containsExactly("Vue 360");
        assertThat(SkillOutputContract.parse(mixed, "après comité").orElseThrow().pages()).containsExactly("Vue 360");
        assertThat(SkillOutputContract.parse(mixed, "point hebdo").orElseThrow().pages()).containsExactly("Dossier");
        assertThat(SkillOutputContract.parse(SKILL, "suivi du jour").orElseThrow().pages())
                .containsExactly("Vue 360 sécurité", "Dossier");
    }

    /** Extrait au format réel du fichier d'actions (sections « catégorie (N) », champs séparés par « | »). */
    private static final String SECTIONED = """
            # Actions — 2026-12-11

            ## jeton (1)

            - U | Azure DevOps code | remède : jeton avec Code: Read | HTTP 401 portée insuffisante

            ## message (3)

            - AppSec RH | 2 point(s) | destinataire à désigner | Bonjour AppSec, (1) SECU-1597 non assigné
            - S.D. | 1 point(s) | message prêt | Bonjour S., tu es owner dans Entra de AzureDevOps-APAC.
            relance : SIP-10703 (déclarée par la ligne)

            ## application Azure (2)

            - AzureDevOps-APAC | owner S.D. | secret expiré
            - AzureDevOps-EMEA | owner S.D. | secret expiré
            """;

    @Test
    void a_section_title_sets_the_category_of_the_lines_that_follow() {
        List<OutputContractCheck.ActionItem> items = OutputContractCheck.actionItems(SECTIONED);
        assertThat(items).extracting(OutputContractCheck.ActionItem::category).containsExactly(
                "jeton", "message", "message", "relance", "application azure", "application azure");
        assertThat(items).extracting(OutputContractCheck.ActionItem::key).containsExactly(
                "U", "SECU-1597", "Bonjour S., tu es owner dans Entra de Az", "SIP-10703",
                "AzureDevOps-APAC", "AzureDevOps-EMEA");
    }

    @Test
    void a_sectioned_file_is_checked_line_by_line_with_message_blocks() {
        SkillOutputContract actionsOnly = new SkillOutputContract(null, "a.md", List.of());
        String good = """
                Jeton : U, à renouveler. Relance SIP-10703. AzureDevOps-APAC et AzureDevOps-EMEA : secrets expirés.
                ```message
                Bonjour AppSec, (1) SECU-1597 non assigné
                ```
                ```message
                Bonjour S., tu es owner dans Entra de AzureDevOps-APAC.
                ```
                """;
        assertThat(OutputContractCheck.kos(actionsOnly, facts(good, null, SECTIONED, List.of(), List.of(), List.of())))
                .isEmpty();
        List<String> kos = OutputContractCheck.kos(actionsOnly,
                facts("Aucun message. U.", null, SECTIONED, List.of(), List.of(), List.of()));
        assertThat(kos).hasSize(5);
        assertThat(kos.get(0)).startsWith("message attendu sans bloc ```message").contains("SECU-1597");
    }
}
