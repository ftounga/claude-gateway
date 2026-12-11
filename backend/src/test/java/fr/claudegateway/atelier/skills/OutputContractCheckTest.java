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
}
