package fr.claudegateway.office;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.agent.AgentTool;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.journey.JourneyPlan;
import fr.claudegateway.atelier.journey.JourneyRiskClassifier;

/** F-297 / SF-297-01 — les deux outils, leur garde et leur risque. */
class SpreadsheetEditToolCatalogTest {

    private final SpreadsheetEditToolCatalog catalog = new SpreadsheetEditToolCatalog();

    @Test
    @DisplayName("ouverts dès qu'un sujet existe ; fermés sans utilisateur ou sans sujet")
    void gate() {
        Workspace workspace = new Workspace();
        assertThat(catalog.toolsFor(UUID.randomUUID(), workspace)).extracting(AgentTool::name)
                .containsExactly("read_spreadsheet", "edit_spreadsheet");
        assertThat(catalog.toolsFor(null, workspace)).isEmpty();
        assertThat(catalog.toolsFor(UUID.randomUUID(), null)).isEmpty();
    }

    @Test
    @DisplayName("le guide est un texte fixe qui interdit l'installation et impose le diff montré")
    void guide() {
        assertThat(SpreadsheetEditToolCatalog.GUIDE).contains("read_spreadsheet").contains("edit_spreadsheet")
                .contains("n'installe RIEN").contains("diff").doesNotContain("%s");
    }

    @Test
    @DisplayName("lire = lecture ; modifier = réversible (dépôt dans le projet)")
    void risk() {
        assertThat(JourneyRiskClassifier.classify("read_spreadsheet", null)).isEqualTo(JourneyPlan.Risk.LECTURE);
        assertThat(JourneyRiskClassifier.classify("edit_spreadsheet", null)).isEqualTo(JourneyPlan.Risk.REVERSIBLE);
        assertThat(SpreadsheetEditToolCatalog.isSpreadsheetEditTool("build_spreadsheet")).isFalse();
    }
}
