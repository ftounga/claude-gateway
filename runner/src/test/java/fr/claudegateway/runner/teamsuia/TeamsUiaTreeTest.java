package fr.claudegateway.runner.teamsuia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * F-283 / SF-283-02 — l'arbre UI Automation simulé d'après la forme relevée à l'essai SF-283-01 (2026-12-06).
 */
class TeamsUiaTreeTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Petit constructeur d'arbre à plat (profondeur d'abord), comme le script le rend. */
    private static final class Tree {
        final ArrayNode nodes = MAPPER.createArrayNode();

        Tree node(int depth, String type, String name, String id, String cls) {
            ObjectNode n = nodes.addObject();
            n.put("d", depth).put("t", type).put("n", name).put("i", id).put("c", cls);
            return this;
        }

        Tree link(int depth, String name, String value) {
            ObjectNode n = nodes.addObject();
            n.put("d", depth).put("t", "Hyperlink").put("n", name).put("i", "").put("c", "");
            if (value != null) {
                n.put("v", value);
            }
            return this;
        }

        JsonNode raw(String window) {
            ObjectNode raw = MAPPER.createObjectNode();
            raw.put("window", window).put("process", "ms-teams").put("ms", 1900);
            raw.set("nodes", nodes);
            return raw;
        }
    }

    /** Un message reçu de David (2 paragraphes, un lien), un envoyé, un reçu enchaîné sans auteur, une image. */
    private static JsonNode conversation() {
        return new Tree()
                .node(0, "Window", "Conversation | David Martin | Microsoft Teams", "", "TeamsWebView")
                .node(1, "Pane", "", "", "")
                .node(2, "List", "Messages", "", "")
                // message reçu
                .node(3, "ListItem", "", "", "fui-ChatMessage ___abc")
                .node(4, "Group", "David Martin", "author-1733130000001", "")
                .node(4, "Group", "mercredi 2 décembre 2026 10:39.", "timestamp-1733130000001", "")
                .node(4, "Group", "Salut, le ticket ER1J-588480 bloque. mercredi 2 décembre 2026 10:39.",
                        "message-body-1733130000001", "fui-ChatMessage__body")
                .node(5, "Group", "", "", "")
                .node(6, "Text", "Salut, le ticket ER1J-588480 bloque.", "", "")
                .node(5, "Group", "", "", "")
                .node(6, "Text", "Voir ", "", "")
                .link(6, "le correctif", "https://jira.example.com/browse/ER1J-588483")
                .node(7, "Text", "le correctif", "", "")
                .node(6, "Text", " avant midi.", "", "")
                // séparateur « Dernière lecture »
                .node(3, "Text", "Dernière lecture", "", "")
                // message envoyé
                .node(3, "ListItem", "", "", "fui-ChatMyMessage ___def")
                .node(4, "Group", "mercredi 2 décembre 2026 10:41.", "timestamp-1733130000002", "")
                .node(4, "Group", "Je regarde.", "message-body-1733130000002", "")
                .node(5, "Text", "Je regarde.", "", "")
                // reçu enchaîné : pas d'auteur affiché
                .node(3, "ListItem", "", "", "fui-ChatMessage")
                .node(4, "Group", "02/12/2026 10:45", "timestamp-1733130000003", "")
                .node(4, "Group", "", "message-body-1733130000003", "")
                .node(5, "List", "", "", "")
                .node(6, "ListItem", "", "", "")
                .node(7, "Text", "point un", "", "")
                .node(6, "ListItem", "", "", "")
                .node(7, "Text", "point deux", "", "")
                .node(5, "Image", "image", "", "")
                // le même message relu une seconde fois (doublon d'affichage)
                .node(3, "ListItem", "", "", "fui-ChatMessage")
                .node(4, "Group", "", "message-body-1733130000003", "")
                .raw("Conversation | David Martin | Microsoft Teams");
    }

    @Test
    void structureLesMessagesParIdentifiant() {
        JsonNode out = TeamsUiaTree.structure(conversation(), MAPPER);

        assertEquals("David Martin", out.path("title").asText());
        assertEquals(1900, out.path("durationMs").asLong());
        JsonNode messages = out.path("messages");
        assertEquals(3, messages.size(), "le doublon d'affichage est écarté");

        JsonNode first = messages.get(0);
        assertEquals("1733130000001", first.path("id").asText());
        assertEquals("David Martin", first.path("author").asText());
        assertFalse(first.path("mine").asBoolean());
        assertEquals("mercredi 2 décembre 2026 10:39", first.path("timestamp").asText());
        assertEquals("2026-12-02T10:39", first.path("timestampIso").asText());
        assertEquals("Salut, le ticket ER1J-588480 bloque.\nVoir le correctif avant midi.",
                first.path("text").asText());
        assertEquals("https://jira.example.com/browse/ER1J-588483", first.path("links").get(0).asText());
        assertFalse(first.path("hasImage").asBoolean());

        JsonNode mine = messages.get(1);
        assertTrue(mine.path("mine").asBoolean());
        assertEquals("Moi", mine.path("author").asText());
        assertEquals("Je regarde.", mine.path("text").asText());
        assertEquals("2026-12-02T10:41", mine.path("timestampIso").asText());

        JsonNode chained = messages.get(2);
        assertEquals("David Martin", chained.path("author").asText(), "hérite de l'auteur du reçu précédent");
        assertEquals("- point un\n- point deux", chained.path("text").asText());
        assertTrue(chained.path("hasImage").asBoolean());
        assertEquals("2026-12-02T10:45", chained.path("timestampIso").asText());
    }

    @Test
    void sansTexteLeNomDuGroupeSansLaDateFaitFoi() {
        JsonNode raw = new Tree()
                .node(0, "Window", "", "", "")
                .node(1, "Group", "Alice", "author-9", "fui-ChatMessage")
                .node(1, "Group", "lundi 30 novembre 2026 09:05.", "timestamp-9", "")
                .node(1, "Group", "Bonjour à tous lundi 30 novembre 2026 09:05.", "message-body-9", "")
                .raw("Chat | Équipe Paiement | Microsoft Teams");
        JsonNode out = TeamsUiaTree.structure(raw, MAPPER);
        assertEquals("Équipe Paiement", out.path("title").asText());
        assertEquals("Bonjour à tous", out.path("messages").get(0).path("text").asText());
    }

    @Test
    void unLienSansValeurGardeSonNom() {
        JsonNode raw = new Tree()
                .node(0, "Window", "", "", "")
                .node(1, "Group", "", "message-body-5", "fui-ChatMessage")
                .link(2, "https://exemple.fr/a?b=c", null)
                .raw("Microsoft Teams");
        JsonNode message = TeamsUiaTree.structure(raw, MAPPER).path("messages").get(0);
        assertEquals("https://exemple.fr/a?b=c", message.path("links").get(0).asText());
        assertEquals("https://exemple.fr/a?b=c", message.path("text").asText());
        assertNull(message.path("author").textValue());
    }

    @Test
    void aucuneConversationOuverte() {
        JsonNode raw = new Tree()
                .node(0, "Window", "", "", "")
                .node(1, "TreeItem", "Message non lu David Martin", "", "")
                .raw("Activité | Microsoft Teams");
        assertThrows(TeamsUiaTree.NoConversationException.class, () -> TeamsUiaTree.structure(raw, MAPPER));
    }

    @Test
    void titresEtDates() {
        assertEquals("Conversation Teams", TeamsUiaTree.titleOf("Microsoft Teams"));
        assertEquals("Projet X | Général", TeamsUiaTree.titleOf("Projet X | Général | Microsoft Teams"));
        assertNull(TeamsUiaTree.isoOf("Hier"));
        assertEquals("2026-08-15T08:05", TeamsUiaTree.isoOf("samedi 15 août 2026 08:05"));
    }
}
