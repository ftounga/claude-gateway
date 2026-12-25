package fr.claudegateway.atelier.measure;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import fr.claudegateway.agent.AgentTool;

/** Les empreintes de la consigne et des outils envoyés (F-305 / SF-305-01). */
class PrefixHashesTest {

    private static AgentTool tool(String name, String description, Map<String, Object> schema) {
        return new AgentTool(name, description, schema);
    }

    @Test
    void theSameSystemGivesTheSameHashAndOneCharacterChangesIt() {
        String system = "Consigne.\n--- Environnement ---\nDate du jour : 2026-12-18\n";
        assertThat(PrefixHashes.system(system)).hasSize(16).isEqualTo(PrefixHashes.system(new String(system)));
        assertThat(PrefixHashes.system(system.replace("18", "19"))).isNotEqualTo(PrefixHashes.system(system));
        assertThat(PrefixHashes.system(null)).isEqualTo(PrefixHashes.system(""));
    }

    @Test
    void toolsChangeWithTheirOrderDescriptionOrSchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", Map.of("path", Map.of("type", "string")));
        Map<String, Object> sameSchemaOtherOrder = new LinkedHashMap<>();
        sameSchemaOtherOrder.put("properties", Map.of("path", Map.of("type", "string")));
        sameSchemaOtherOrder.put("type", "object");
        AgentTool read = tool("read_file", "Lire un fichier.", schema);
        AgentTool bash = tool("bash", "Lancer une commande.", Map.of("type", "object"));

        String base = PrefixHashes.tools(List.of(read, bash));
        assertThat(base).hasSize(16);
        assertThat(PrefixHashes.tools(List.of(tool("read_file", "Lire un fichier.", sameSchemaOtherOrder), bash)))
                .isEqualTo(base);
        assertThat(PrefixHashes.tools(List.of(bash, read))).isNotEqualTo(base);
        assertThat(PrefixHashes.tools(List.of(tool("read_file", "Lire un fichier !", schema), bash)))
                .isNotEqualTo(base);
        assertThat(PrefixHashes.tools(List.of(tool("read_file", "Lire un fichier.", Map.of("type", "object")),
                bash))).isNotEqualTo(base);
        assertThat(PrefixHashes.tools(List.of(read))).isNotEqualTo(base);
        assertThat(PrefixHashes.tools(null)).isEqualTo(PrefixHashes.tools(List.of()));
    }
}
