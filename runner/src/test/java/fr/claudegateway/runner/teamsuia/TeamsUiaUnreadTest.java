package fr.claudegateway.runner.teamsuia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * F-299 / SF-299-01 — classer le panneau des conversations et relever les non lues. Les noms reprennent la forme
 * exacte mesurée sur le poste EDENRED le 14/12 (personnes remplacées par des noms fictifs).
 */
class TeamsUiaUnreadTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ORIGIN_WINDOW = "Conversation | MARTIN Emma | Microsoft Teams";

    /** Le panneau mesuré (forme réelle, noms fictifs). */
    private static List<TeamsUiaUnread.Item> panel() {
        List<TeamsUiaUnread.Item> items = new ArrayList<>();
        items.add(item("Vues rapides", "", 0));
        items.add(item("Mentions 3 Non lu(e)s", "q1", 2));
        items.add(item("Brouillons", "q2", 2));
        items.add(item("Favoris", "s1", 0));
        items.add(item("Conversation instantanée DUPONT Paul (Consulting) (Vous)", "self", 2));
        items.add(item("Conversations", "s2", 0));
        items.add(item("Message non lu Conversation de groupe CVE-2026-0001 (\"Projet\")", "u1", 2));
        items.add(item("Conversation instantanée MARTIN Emma En communication", "orig", 2));
        items.add(item("Message non lu Conversation de la réunion CYBER Weekly Mention arobase du personnel", "u2", 2));
        items.add(item("Conversation de groupe SECOPS-1 - Faille A épinglé des messages", "r1", 2));
        items.add(item("Message non lu Conversation de groupe Roster Tout le monde à la mention", "u3", 2));
        items.add(item("Conversation de groupe BERNARD Luc, +6", "r2", 2));
        items.add(item("Conversation instantanée DUPONT Paul (Consulting) (Vous)", "self2", 2));
        items.add(item("Message non lu Conversation de la réunion Bi-Monthly activités RH", "u4", 2));
        items.add(item("Voir plus 1 Conversation avec badge", "", 2));
        items.add(item("Teams et canaux", "s3", 0));
        items.add(item("Teams et canaux Non lu(e)s Équipe Sécurité Comporte un menu contextuel", "t1", 2));
        items.add(item("Teams et canaux Sécurité Non lu(e)s Canal Général", "c1", 4));
        items.add(item("Teams et canaux Sécurité Privé Canal 01 - Org", "c2", 4));
        items.add(item("Teams et canaux Sécurité Non lu(e)s Privé Canal 18 - CSE", "c3", 4));
        items.add(item("Afficher tous les canaux", "", 4));
        return items;
    }

    private static TeamsUiaUnread.Item item(String name, String aid, int depth) {
        return new TeamsUiaUnread.Item(name, aid, depth, false);
    }

    @Test
    void classeLePanneauMesure() {
        TeamsUiaUnread.Listing listing = TeamsUiaUnread.classify(ORIGIN_WINDOW, panel());

        List<TeamsUiaUnread.Entry> unread = listing.unread();
        assertEquals(List.of("u1", "u2", "u3", "u4"), unread.stream().map(TeamsUiaUnread.Entry::aid).toList());
        assertEquals("CVE-2026-0001 (\"Projet\")", unread.get(0).label());
        assertEquals("group", unread.get(0).type());
        assertEquals("CYBER Weekly", unread.get(1).label());
        assertEquals("meeting", unread.get(1).type());
        assertTrue(unread.get(1).mention());
        assertEquals("Roster", unread.get(2).label());
        assertFalse(unread.get(0).mention());
        // Vues rapides ignorées, doublon (Favoris / Conversations) fusionné.
        assertEquals(1, listing.conversations().stream().filter(e -> e.label().contains("(Vous)")).count());
        assertTrue(listing.conversations().stream().noneMatch(e -> e.aid().startsWith("q")));
        // Canaux non lus comptés (jamais ouverts), non lue masquée derrière « Voir plus » comptée.
        assertEquals(2, listing.channels());
        assertEquals(1, listing.hidden());
        assertEquals("orig", listing.origin().aid());
        assertEquals("MARTIN Emma", listing.origin().label());
        assertEquals("person", listing.origin().type());
    }

    @Test
    void libelleSansPresenceNiMarqueurs() {
        assertEquals("MARTIN Emma", TeamsUiaUnread.labelOf("MARTIN Emma Absent du bureau"));
        assertEquals("MARTIN Emma", TeamsUiaUnread.labelOf("MARTIN Emma De retour bientôt"));
        assertEquals("SECOPS-1 - Faille", TeamsUiaUnread.labelOf("SECOPS-1 - Faille A épinglé des messages"));
        assertEquals("BERNARD Luc, +6", TeamsUiaUnread.labelOf("BERNARD Luc, +6"));
    }

    @Test
    void verifieLaBasculeParLeTitre() {
        assertTrue(TeamsUiaUnread.matches("Conversation instantanée MARTIN Emma En communication", "MARTIN Emma"));
        // Groupe sans nom : la fenêtre liste plus de noms que l'élément (mesuré).
        assertTrue(TeamsUiaUnread.matches("Conversation de groupe BERNARD Luc, +6",
                "BERNARD Luc, PETIT Jean, ROUX Ana +4"));
        assertFalse(TeamsUiaUnread.matches("Conversation instantanée MARTIN Emma", "DURAND Léa"));
        assertFalse(TeamsUiaUnread.matches("Conversation instantanée MARTIN Emma", ""));
    }

    @Test
    void origineIntrouvableQuandLaFenetreNestPasUneConversation() {
        assertNull(TeamsUiaUnread.classify("Calendrier | Microsoft Teams", panel()).origin());
    }

    // ------------------------------------------------------------------ relevé simulé

    /** Un Teams simulé : la fenêtre suit la dernière sélection ; les scripts sont journalisés. */
    private static final class FakeTeams implements TeamsUiaUnread.Scripts {
        final List<String> calls = new ArrayList<>();
        final AtomicLong clock = new AtomicLong(0);
        String window = ORIGIN_WINDOW;
        String failSelectAid;
        boolean historyThrows;
        boolean backFails;
        long stepMs = 1_000L;

        @Override
        public JsonNode run(String script, ObjectNode params, long timeoutMs) throws TeamsUiaUnread.ScriptFailure {
            clock.addAndGet(stepMs);
            switch (script) {
                case TeamsUiaUnread.LIST_SCRIPT -> {
                    calls.add("list");
                    ObjectNode out = MAPPER.createObjectNode();
                    out.put("window", window);
                    ArrayNode items = out.putArray("items");
                    for (TeamsUiaUnread.Item i : panel()) {
                        items.addObject().put("n", i.name()).put("a", i.aid()).put("d", i.depth()).put("o", false);
                    }
                    return out;
                }
                case TeamsUiaUnread.SELECT_SCRIPT -> {
                    String aid = params.path("aid").asText();
                    calls.add("select:" + aid);
                    if (aid.equals(failSelectAid)) {
                        throw new TeamsUiaUnread.ScriptFailure("not_found", "Conversation introuvable.");
                    }
                    String before = window;
                    if ("orig".equals(aid)) {
                        window = backFails ? window : ORIGIN_WINDOW;
                    } else {
                        window = "Conversation | " + params.path("label").asText() + " | Microsoft Teams";
                    }
                    return MAPPER.createObjectNode().put("title", window).put("before", before)
                            .put("changed", !before.equals(window));
                }
                case TeamsUiaUnread.HISTORY_SCRIPT -> {
                    calls.add("history:" + params.path("maxMessages").asInt() + ":" + params.path("floorAlways").asBoolean());
                    if (historyThrows) {
                        throw new IllegalStateException("boum");
                    }
                    return history(window);
                }
                default -> throw new TeamsUiaUnread.ScriptFailure("uia_failed", script);
            }
        }
    }

    /** Une sortie d'historique : 25 messages, pour vérifier la borne à 20. */
    private static JsonNode history(String window) {
        ObjectNode raw = MAPPER.createObjectNode();
        raw.put("window", window);
        ArrayNode chunks = raw.putArray("chunks");
        for (int k = 0; k < 25; k++) {
            String id = String.valueOf(1_796_000_000_000L + k * 60_000L);
            ObjectNode chunk = chunks.addObject().put("id", id);
            ArrayNode nodes = chunk.putArray("nodes");
            nodes.addObject().put("d", 0).put("t", "Group").put("n", "").put("i", "menur" + id).put("c", "fui-Primitive");
            nodes.addObject().put("d", 1).put("t", "Group").put("n", "").put("i", "").put("c", "fui-ChatMessage__author");
            nodes.addObject().put("d", 2).put("t", "Group").put("n", "").put("i", "author-" + id).put("c", "fui-StyledText");
            nodes.addObject().put("d", 3).put("t", "Text").put("n", "Alice").put("i", "").put("c", "");
            nodes.addObject().put("d", 1).put("t", "Group").put("n", "msg " + k).put("i", "message-body-" + id)
                    .put("c", "fui-ChatMessage__body");
            nodes.addObject().put("d", 2).put("t", "Text").put("n", "msg " + k).put("i", "").put("c", "");
        }
        raw.putObject("history").put("steps", 1).put("stop", "max").put("scrolled", true).put("restored", true);
        return raw;
    }

    private static TeamsUiaUnread unread(FakeTeams teams) {
        return new TeamsUiaUnread(teams, MAPPER, teams.clock::get);
    }

    @Test
    void laListeNOuvreRien() throws Exception {
        FakeTeams teams = new FakeTeams();
        ObjectNode out = unread(teams).list();

        assertEquals(List.of("list"), teams.calls);
        assertEquals(4, out.path("conversations").size());
        assertEquals("MARTIN Emma", out.path("originTitle").asText());
        assertTrue(out.path("originFound").asBoolean());
        assertEquals(2, out.path("channels").asInt());
        assertEquals(1, out.path("hidden").asInt());
        assertEquals(6 + 9 * 4, out.path("estimateSeconds").asInt());
    }

    @Test
    void releveSeulementLesNonLuesPuisRevientALOrigine() throws Exception {
        FakeTeams teams = new FakeTeams();
        ObjectNode out = unread(teams).sweep(MAPPER.createArrayNode().add("123"));

        assertEquals(List.of("list", "select:u1", "history:20:true", "select:u2", "history:20:true", "select:u3",
                "history:20:true", "select:u4", "history:20:true", "select:orig"), teams.calls);
        assertEquals(ORIGIN_WINDOW, teams.window);
        assertTrue(out.path("origin").path("restored").asBoolean());
        JsonNode first = out.path("conversations").get(0);
        assertTrue(first.path("ok").asBoolean());
        assertEquals("group", first.path("type").asText());
        assertEquals(20, first.path("messages").size(), "bornée aux 20 plus récents");
        assertEquals("msg 24", first.path("messages").get(19).path("text").asText());
        assertEquals(2, out.path("channels").asInt());
    }

    @Test
    void unEchecEstNommeEtNArretePasLesSuivantes() throws Exception {
        FakeTeams teams = new FakeTeams();
        teams.failSelectAid = "u2";
        ObjectNode out = unread(teams).sweep(null);

        JsonNode failed = out.path("conversations").get(1);
        assertFalse(failed.path("ok").asBoolean());
        assertEquals("CYBER Weekly", failed.path("label").asText());
        assertTrue(failed.path("error").asText().contains("introuvable"));
        assertTrue(out.path("conversations").get(2).path("ok").asBoolean());
        assertEquals("select:orig", teams.calls.get(teams.calls.size() - 1));
    }

    @Test
    void retourTenteMemeSiUneLectureLeve() throws Exception {
        FakeTeams teams = new FakeTeams();
        teams.historyThrows = true;
        ObjectNode out = unread(teams).sweep(null);

        assertTrue(out.path("conversations").get(0).path("error").asText().contains("interrompue"));
        assertEquals(ORIGIN_WINDOW, teams.window);
        assertTrue(out.path("origin").path("restored").asBoolean());
    }

    @Test
    void retourNonVerifieEstDit() throws Exception {
        FakeTeams teams = new FakeTeams();
        teams.backFails = true;
        ObjectNode out = unread(teams).sweep(null);

        assertFalse(out.path("origin").path("restored").asBoolean());
        assertEquals(2, teams.calls.stream().filter("select:orig"::equals).count(), "deux essais");
    }

    @Test
    void budgetAtteintNommeLesRestantes() throws Exception {
        FakeTeams teams = new FakeTeams();
        teams.stepMs = 50_000L;
        ObjectNode out = unread(teams).sweep(null);

        assertTrue(out.path("budgetSkipped").size() > 0);
        assertTrue(out.path("conversations").size() < 4);
        assertEquals("select:orig", teams.calls.get(teams.calls.size() - 1));
    }

    @Test
    void origineIntrouvableRefuseSansRienOuvrir() {
        FakeTeams teams = new FakeTeams();
        teams.window = "Calendrier | Microsoft Teams";
        TeamsUiaUnread.Refused refused = assertThrows(TeamsUiaUnread.Refused.class, () -> unread(teams).sweep(null));

        assertEquals("origin_unknown", refused.code());
        assertEquals(List.of("list"), teams.calls);
    }

    // ------------------------------------------------------------------ scripts et outil

    @Test
    void lesScriptsNeTapentNiNEcrivent() throws Exception {
        for (String name : List.of(TeamsUiaUnread.LIST_SCRIPT, TeamsUiaUnread.SELECT_SCRIPT)) {
            String script = TeamsUiaTools.script(name);
            for (String forbidden : List.of("SendKeys", "SetFocus", "SetForegroundWindow", "InvokePattern",
                    ".Invoke(", "SetValue", "ValuePattern", "Set-Content", "Out-File", "remote-debugging", "chrome")) {
                assertFalse(script.contains(forbidden), name + " : interdit " + forbidden);
            }
        }
        assertFalse(TeamsUiaTools.script(TeamsUiaUnread.LIST_SCRIPT).contains("Select("), "la liste n'ouvre rien");
        assertTrue(TeamsUiaTools.script(TeamsUiaUnread.SELECT_SCRIPT).contains("$pattern.Select()"));
        assertTrue(TeamsUiaTools.script(TeamsUiaUnread.HISTORY_SCRIPT).contains("GetParam 'floorAlways'"));
    }

    private static String cguia(JsonNode json) throws Exception {
        return "CGUIA:" + java.util.Base64.getEncoder().encodeToString(
                MAPPER.writeValueAsString(json).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void outilListeParLeScriptDeListe() throws Exception {
        FakeTeams teams = new FakeTeams();
        JsonNode listing = teams.run(TeamsUiaUnread.LIST_SCRIPT, MAPPER.createObjectNode(), 0);
        String line = cguia(listing);
        TeamsUiaTools tools = new TeamsUiaTools("powershell.exe", (command, dir, ms) ->
                new fr.claudegateway.runner.teams.ProcessRunner.ProcessResult(0, List.of(line), List.of(), false));
        ObjectNode input = MAPPER.createObjectNode();
        input.putObject("unread").put("mode", "list");

        fr.claudegateway.runner.ToolOutcome outcome = tools.execute(TeamsUiaTools.READ, input, null);

        assertTrue(outcome.ok(), outcome.errorMessage());
        JsonNode out = MAPPER.readTree(outcome.content());
        assertEquals(4, out.path("conversations").size());
        assertEquals("Roster", out.path("conversations").get(2).path("label").asText());
    }

    @Test
    void unSeulReleveALaFois() throws Exception {
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        TeamsUiaTools tools = new TeamsUiaTools("powershell.exe", (command, dir, ms) -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new fr.claudegateway.runner.teams.ProcessRunner.ProcessResult(0,
                    List.of("CGERR:teams_closed:x"), List.of(), false);
        });
        ObjectNode input = MAPPER.createObjectNode();
        input.putObject("unread").put("mode", "sweep");
        Thread first = new Thread(() -> tools.execute(TeamsUiaTools.READ, input, null));
        first.start();
        try {
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("busy", tools.execute(TeamsUiaTools.READ, input, null).errorCode());
        } finally {
            release.countDown();
            first.join(5_000);
        }
        assertEquals("teams_closed", tools.execute(TeamsUiaTools.READ, input, null).errorCode());
    }
}
