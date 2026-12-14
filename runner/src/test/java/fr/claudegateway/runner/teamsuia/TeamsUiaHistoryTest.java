package fr.claudegateway.runner.teamsuia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.runner.ToolOutcome;
import fr.claudegateway.runner.teams.ProcessRunner;

/** F-298 / SF-298-01 — remonter l'historique Teams : paramètres, transport, fusion des fragments, bornes. */
class TeamsUiaHistoryTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 14);

    /** Un fragment : l'enfant de la liste qui porte un message (profondeur relative). */
    private static ObjectNode chunk(String id, String author, boolean mine, String text) {
        ObjectNode chunk = MAPPER.createObjectNode();
        chunk.put("id", id);
        ArrayNode nodes = chunk.putArray("nodes");
        String kind = mine ? "fui-ChatMyMessage" : "fui-ChatMessage";
        nodes.addObject().put("d", 0).put("t", "Group").put("n", "").put("i", "menur" + id).put("c", "fui-Primitive");
        if (author != null) {
            nodes.addObject().put("d", 1).put("t", "Group").put("n", "").put("i", "").put("c", kind + "__author");
            nodes.addObject().put("d", 2).put("t", "Group").put("n", "").put("i", "author-" + id).put("c", "fui-StyledText");
            nodes.addObject().put("d", 3).put("t", "Text").put("n", author).put("i", "").put("c", "");
        }
        nodes.addObject().put("d", 1).put("t", "Group").put("n", text).put("i", "message-body-" + id)
                .put("c", kind + "__body");
        nodes.addObject().put("d", 2).put("t", "Text").put("n", text).put("i", "").put("c", "");
        return chunk;
    }

    private static ObjectNode raw(List<ObjectNode> chunks, String stop, long floor) {
        ObjectNode raw = MAPPER.createObjectNode();
        raw.put("window", "Conversation | Projet X | Microsoft Teams");
        raw.put("process", "ms-teams");
        raw.put("ms", 9000);
        ArrayNode array = raw.putArray("chunks");
        chunks.forEach(array::add);
        ObjectNode history = raw.putObject("history");
        history.put("steps", 3).put("stop", stop).put("scrolled", true).put("restored", true)
                .put("method", "scroll_pattern").put("floor", floor).put("ms", 9000);
        return raw;
    }

    @Test
    void fragmentsRangesParIdentifiantSansDoublon() {
        // Relevés dans le désordre (le bas d'abord, puis les pas vers le haut), avec un recouvrement.
        List<ObjectNode> chunks = List.of(chunk("300", "Alice", false, "trois"), chunk("400", null, false, "quatre"),
                chunk("100", "Bob", false, "un"), chunk("200", null, true, "deux"), chunk("300", "Alice", false, "trois"));
        ObjectNode out = TeamsUiaHistory.structure(raw(chunks, "top", 0), "last_read", MAPPER, TODAY);

        JsonNode messages = out.path("messages");
        assertEquals(4, messages.size());
        assertEquals(List.of("100", "200", "300", "400"), ids(messages));
        assertEquals("Bob", messages.get(0).path("author").asText());
        assertEquals("Moi", messages.get(1).path("author").asText());
        // Un message enchaîné sans auteur hérite de l'auteur reçu qui le précède (règle F-283).
        assertEquals("Alice", messages.get(3).path("author").asText());
        assertEquals("Projet X", out.path("title").asText());
        JsonNode history = out.path("history");
        assertEquals("last_read", history.path("scope").asText());
        assertEquals(3, history.path("steps").asInt());
        assertEquals("top", history.path("stop").asText());
        assertTrue(history.path("scrolled").asBoolean());
        assertTrue(history.path("restored").asBoolean());
    }

    @Test
    void aujourdhuiGardeLesMessagesDepuisLePlancher() {
        List<ObjectNode> chunks = List.of(chunk("100", "Bob", false, "hier"), chunk("500", "Bob", false, "ce matin"),
                chunk("600", "Bob", false, "midi"));
        ObjectNode out = TeamsUiaHistory.structure(raw(chunks, "floor", 500), "today", MAPPER, TODAY);
        assertEquals(List.of("500", "600"), ids(out.path("messages")));
    }

    @Test
    void lesCinquanteDerniers() {
        List<ObjectNode> chunks = new ArrayList<>();
        for (int k = 1; k <= 60; k++) {
            chunks.add(chunk(String.valueOf(1000 + k), "Bob", false, "m" + k));
        }
        ObjectNode out = TeamsUiaHistory.structure(raw(chunks, "max", 0), "last50", MAPPER, TODAY);
        JsonNode messages = out.path("messages");
        assertEquals(50, messages.size());
        assertEquals("1011", messages.get(0).path("id").asText());
        assertEquals("1060", messages.get(49).path("id").asText());
    }

    @Test
    void parametresParPortee() {
        ArrayNode known = MAPPER.createArrayNode().add("1797201489024").add("x; Remove-Item").add("");
        ObjectNode lastRead = TeamsUiaHistory.params("last_read", known, MAPPER);
        assertEquals(100, lastRead.path("maxMessages").asInt());
        assertEquals(7, lastRead.path("floorDays").asInt());
        assertEquals(1, lastRead.path("knownIds").size(), "seuls les identifiants numériques passent");
        assertEquals(30, lastRead.path("maxSteps").asInt());
        assertEquals(60, lastRead.path("maxSeconds").asInt());

        ObjectNode today = TeamsUiaHistory.params("TODAY", known, MAPPER);
        assertTrue(today.path("today").asBoolean());
        assertEquals(0, today.path("knownIds").size());
        assertEquals(50, TeamsUiaHistory.params("last50", null, MAPPER).path("maxMessages").asInt());
        assertEquals(100, TeamsUiaHistory.params(null, null, MAPPER).path("maxMessages").asInt());
        assertThrows(TeamsUiaHistory.InvalidScopeException.class, () -> TeamsUiaHistory.params("tout", null, MAPPER));

        ArrayNode many = MAPPER.createArrayNode();
        for (int k = 0; k < 400; k++) {
            many.add(String.valueOf(1_700_000_000_000L + k));
        }
        assertEquals(TeamsUiaHistory.MAX_KNOWN, TeamsUiaHistory.params("last_read", many, MAPPER)
                .path("knownIds").size());
    }

    @Test
    void amorcageCompresseSousLaLimiteDeWindows() throws Exception {
        ArrayNode many = MAPPER.createArrayNode();
        for (int k = 0; k < 400; k++) {
            many.add(String.valueOf(1_797_000_000_000L + k * 7919L));
        }
        ObjectNode params = TeamsUiaHistory.params("last_read", many, MAPPER);
        String script = TeamsUiaTools.script("teams-uia-history.ps1");
        String boot = TeamsUiaHistory.bootstrap(script, params, MAPPER);
        List<String> line = TeamsUiaTools.commandLine("powershell.exe", boot);
        int length = String.join(" ", line).length();
        assertTrue(length < 32_000, "ligne de commande Windows bornée à 32 767 caractères : " + length);

        Matcher m = Pattern.compile("FromBase64String\\('([^']+)'\\)").matcher(boot);
        assertTrue(m.find());
        String inner;
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(m.group(1))))) {
            inner = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertTrue(inner.startsWith("$CgParams = '"));
        assertTrue(inner.endsWith(script));
    }

    @Test
    void leScriptNeCliqueNiNEcritEtRemetLaVueEnBas() throws Exception {
        String script = TeamsUiaTools.script("teams-uia-history.ps1");
        for (String forbidden : List.of("SendKeys", "SetFocus", "SetForegroundWindow", "InvokePattern", ".Invoke(",
                "Set-Content", "Out-File", "remote-debugging", "chrome")) {
            assertFalse(script.contains(forbidden), "interdit dans le script : " + forbidden);
        }
        int fin = script.indexOf("} finally {");
        assertTrue(fin > 0, "la vue est remise en bas dans un finally");
        assertTrue(script.indexOf("SetScrollPercent($noScroll, 100)", fin) > fin);
        assertTrue(script.contains("SetScrollPercent($noScroll, [Math]::Max(0, $now - $PageFactor * $view))"),
                "remontée par hauteurs de vue (ScrollPattern)");
        assertTrue(script.contains("ScrollIntoView()"), "repli ScrollItemPattern");
    }

    @Test
    void outilAvecHistoriqueLanceLeScriptCompresseAvecUnDelaiLong() throws Exception {
        List<ObjectNode> chunks = List.of(chunk("100", "Bob", false, "un"), chunk("200", "Bob", false, "deux"));
        String encoded = Base64.getEncoder().encodeToString(
                MAPPER.writeValueAsString(raw(chunks, "known", 0)).getBytes(StandardCharsets.UTF_8));
        AtomicReference<List<String>> seen = new AtomicReference<>();
        AtomicReference<Long> timeout = new AtomicReference<>();
        TeamsUiaTools tools = new TeamsUiaTools("powershell.exe", (command, dir, ms) -> {
            seen.set(command);
            timeout.set(ms);
            return new ProcessRunner.ProcessResult(0, List.of("CGUIA:" + encoded), List.of(), false);
        });
        ObjectNode input = MAPPER.createObjectNode();
        input.putObject("history").put("scope", "last_read").putArray("knownIds").add("100");

        ToolOutcome outcome = tools.execute(TeamsUiaTools.READ, input, null);

        assertTrue(outcome.ok(), outcome.errorMessage());
        JsonNode out = MAPPER.readTree(outcome.content());
        assertEquals(2, out.path("messages").size());
        assertEquals("known", out.path("history").path("stop").asText());
        assertEquals(TeamsUiaTools.HISTORY_TIMEOUT_MS, timeout.get());
        String boot = new String(Base64.getDecoder().decode(seen.get().get(seen.get().size() - 1)),
                StandardCharsets.UTF_16LE);
        assertTrue(boot.contains("Invoke-Expression $cgSource"));

        ObjectNode bad = MAPPER.createObjectNode();
        bad.putObject("history").put("scope", "tout");
        assertEquals("invalid_input", tools.execute(TeamsUiaTools.READ, bad, null).errorCode());
    }

    @Test
    void outilSansHistoriqueGardeLaLectureDeLEcran() {
        AtomicReference<Long> timeout = new AtomicReference<>();
        TeamsUiaTools tools = new TeamsUiaTools("powershell.exe", (command, dir, ms) -> {
            timeout.set(ms);
            return new ProcessRunner.ProcessResult(0, List.of("CGERR:teams_closed:x"), List.of(), false);
        });
        tools.execute(TeamsUiaTools.READ, MAPPER.createObjectNode(), null);
        assertEquals(TeamsUiaTools.PROCESS_TIMEOUT_MS, timeout.get());
    }

    private static List<String> ids(JsonNode messages) {
        List<String> ids = new ArrayList<>();
        messages.forEach(m -> ids.add(m.path("id").asText()));
        return ids;
    }
}
