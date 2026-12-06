package fr.claudegateway.runner.teamsuia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * F-283 / SF-283-06 — le parseur sur l'arbre UI Automation <b>réel</b> du nouveau Teams (essai du 2026-12-06),
 * rendu anonyme : structure, classes et identifiants conservés ; textes, noms et contenus fictifs. Pour exercer le
 * repli et l'héritage, le groupe {@code author-<id>} a été retiré du premier et du troisième message reçu.
 */
class TeamsUiaTreeRealTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** La lecture a eu lieu le dimanche 6 décembre 2026. */
    private static final LocalDate READ_ON = LocalDate.of(2026, 12, 6);

    private static JsonNode out;

    @BeforeAll
    static void read() throws IOException {
        try (InputStream in = TeamsUiaTreeRealTest.class
                .getResourceAsStream("/teamsuia/conversation-reelle-anonymisee.json")) {
            assertNotNull(in, "fixture absente");
            out = TeamsUiaTree.structure(MAPPER.readTree(in), MAPPER, READ_ON);
        }
    }

    private static JsonNode message(String id) {
        for (JsonNode m : out.path("messages")) {
            if (id.equals(m.path("id").asText())) {
                return m;
            }
        }
        throw new AssertionError("message absent : " + id);
    }

    @Test
    void lesMessagesSontLus() {
        assertEquals("Camille Durand", out.path("title").asText());
        assertEquals(26, out.path("messages").size());
    }

    @Test
    void chaqueMessageRecuAUnAuteur() {
        for (JsonNode m : out.path("messages")) {
            String expected = m.path("mine").asBoolean() ? "Moi" : "Camille Durand";
            assertEquals(expected, m.path("author").textValue(), "auteur du message " + m.path("id").asText());
        }
        assertEquals("Camille Durand", message("1796133956080").path("author").asText(), "repli sur le titre");
        assertEquals("Camille Durand", message("1796204388252").path("author").asText(), "hérité");
        assertEquals("Camille Durand", message("1796204353310").path("author").asText(), "lu dans l'enfant Text");
    }

    @Test
    void seulesLesVraiesImagesComptent() {
        List<String> withImage = new ArrayList<>();
        for (JsonNode m : out.path("messages")) {
            if (m.path("hasImage").asBoolean()) {
                withImage.add(m.path("id").asText());
            }
        }
        assertEquals(List.of("1796400084174", "1796457390306"), withImage,
                "image citée (fui-Card) et image en ligne ; réactions et émojis ignorés");
        assertFalse(message("1796204471167").path("hasImage").asBoolean(), "réaction 👍");
        assertFalse(message("1796372280831").path("hasImage").asBoolean(), "émoji 🙂 en ligne");
    }

    @Test
    void lesDatesRelativesSontResolues() {
        assertEquals("2026-12-05T08:56", message("1796457390306").path("timestampIso").asText(), "Hier à 08:56");
        assertEquals("2026-12-06T14:12", message("1796562741574").path("timestampIso").asText(),
                "Aujourd'hui à 14:12");
        for (JsonNode m : out.path("messages")) {
            assertTrue(m.hasNonNull("timestampIso"), "date du message " + m.path("id").asText());
        }
    }
}
